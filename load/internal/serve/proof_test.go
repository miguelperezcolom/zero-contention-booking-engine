package serve

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"
)

// fakeNode answers searches, /health, and the challenge path with whatever token is set.
type fakeNode struct {
	*httptest.Server
	mu       sync.Mutex
	token    string
	redirect string // if set, the challenge path redirects here
	searches int
}

func newFakeNode(t *testing.T) *fakeNode {
	n := &fakeNode{}
	n.Server = httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		n.mu.Lock()
		defer n.mu.Unlock()
		switch {
		case r.URL.Path == ChallengePath && n.redirect != "":
			http.Redirect(w, r, n.redirect, http.StatusFound)
		case r.URL.Path == ChallengePath && n.token != "":
			w.Write([]byte(n.token + "\n"))
		case r.URL.Path == "/health":
			w.Write([]byte(`{"status":"ok"}`))
		case strings.HasPrefix(r.URL.Path, "/v2/hotel/available"):
			n.searches++
			w.Write([]byte(`{"hotels":[]}`))
		default:
			http.NotFound(w, r)
		}
	}))
	t.Cleanup(n.Close)
	return n
}

func (n *fakeNode) set(token, redirect string) {
	n.mu.Lock()
	n.token, n.redirect = token, redirect
	n.mu.Unlock()
}

func (n *fakeNode) searchCount() int {
	n.mu.Lock()
	defer n.mu.Unlock()
	return n.searches
}

type harness struct {
	srv   *httptest.Server
	audit *bytes.Buffer
	amu   *sync.Mutex
}

type lockedWriter struct {
	mu *sync.Mutex
	b  *bytes.Buffer
}

func (l lockedWriter) Write(p []byte) (int, error) {
	l.mu.Lock()
	defer l.mu.Unlock()
	return l.b.Write(p)
}

func newHarness(t *testing.T, cfg Config) *harness {
	t.Helper()
	h := &harness{audit: new(bytes.Buffer), amu: new(sync.Mutex)}
	if cfg.MaxRate == 0 {
		cfg.MaxRate, cfg.MaxDuration, cfg.MaxStep = 1000, 10*time.Second, 5*time.Second
	}
	cfg.Timeout, cfg.MaxInFlight = 2*time.Second, 100
	cfg.Audit = NewAudit(lockedWriter{h.amu, h.audit})
	if cfg.Secret == nil {
		cfg.Secret = []byte("0123456789abcdef0123456789abcdef")
	}
	if cfg.LookupTXT == nil {
		cfg.LookupTXT = func(context.Context, string) ([]string, error) { return nil, errors.New("no such host") }
	}
	s, err := New(context.Background(), cfg)
	if err != nil {
		t.Fatal(err)
	}
	h.srv = httptest.NewServer(s.Handler())
	t.Cleanup(h.srv.Close)
	return h
}

func (h *harness) auditLines(t *testing.T) []AuditEntry {
	h.amu.Lock()
	defer h.amu.Unlock()
	var out []AuditEntry
	for _, l := range strings.Split(strings.TrimSpace(h.audit.String()), "\n") {
		if l == "" {
			continue
		}
		var e AuditEntry
		if err := json.Unmarshal([]byte(l), &e); err != nil {
			t.Fatalf("audit line %q: %v", l, err)
		}
		out = append(out, e)
	}
	return out
}

func postJSON(t *testing.T, url, body string) (*http.Response, map[string]any) {
	t.Helper()
	resp, err := http.Post(url, "application/json", strings.NewReader(body))
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	var m map[string]any
	json.NewDecoder(resp.Body).Decode(&m)
	return resp, m
}

func challengeFor(t *testing.T, h *harness, target string) Challenge {
	t.Helper()
	resp, err := http.Post(h.srv.URL+"/challenges", "application/json", strings.NewReader(`{"target":"`+target+`"}`))
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	if resp.StatusCode != 200 {
		t.Fatalf("challenge: %d", resp.StatusCode)
	}
	var c Challenge
	json.NewDecoder(resp.Body).Decode(&c)
	return c
}

func waitDone(t *testing.T, base, id string) {
	t.Helper()
	for deadline := time.Now().Add(15 * time.Second); time.Now().Before(deadline); time.Sleep(50 * time.Millisecond) {
		resp, err := http.Get(base + "/tests/" + id)
		if err != nil {
			t.Fatal(err)
		}
		var st struct {
			Done bool `json:"done"`
		}
		json.NewDecoder(resp.Body).Decode(&st)
		resp.Body.Close()
		if st.Done {
			return
		}
	}
	t.Fatal("test did not finish")
}

const oneStep = `","rates":[20],"step_s":1,"destination":1}`

// Default closed: without --accept-proven-targets nothing outside the allow-list is loaded, with or
// without a token, and no token is even handed out.
func TestDefaultClosed(t *testing.T) {
	node := newFakeNode(t)
	h := newHarness(t, Config{Allow: []string{"http://search-node:8080"}, AllowPrivate: true})
	if resp, _ := postJSON(t, h.srv.URL+"/challenges", `{"target":"`+node.URL+`"}`); resp.StatusCode != 403 {
		t.Fatalf("challenge: %d", resp.StatusCode)
	}
	if resp, m := postJSON(t, h.srv.URL+"/tests", `{"target":"`+node.URL+oneStep); resp.StatusCode != 403 {
		t.Fatalf("test: %d %v", resp.StatusCode, m)
	}
	if node.searchCount() != 0 {
		t.Fatal("the target was loaded")
	}
	refused := 0
	for _, e := range h.auditLines(t) {
		if e.Event == "refused" && e.Code == 403 {
			refused++
		}
	}
	if refused != 2 {
		t.Fatalf("audit: %d refusals", refused)
	}
}

func TestHTTPProof(t *testing.T) {
	node := newFakeNode(t)
	h := newHarness(t, Config{AcceptProven: true, AllowPrivate: true})

	// no token published: 403, and not a single search reaches the target
	resp, m := postJSON(t, h.srv.URL+"/tests", `{"target":"`+node.URL+oneStep)
	if resp.StatusCode != 403 || !strings.Contains(m["error"].(string), "no proof of ownership") {
		t.Fatalf("without proof: %d %v", resp.StatusCode, m)
	}
	c := challengeFor(t, h, node.URL+"/")
	if !strings.HasPrefix(c.Token, "zcbe-") || c.HTTPURL != node.URL+ChallengePath || c.Exempt || !c.Accepted {
		t.Fatalf("challenge %+v", c)
	}
	if again := challengeFor(t, h, node.URL+"/some/path"); again.Token != c.Token {
		t.Fatal("token is per origin: same origin, same token")
	}

	node.set("zcbe-not-the-token", "")
	if resp, _ := postJSON(t, h.srv.URL+"/tests", `{"target":"`+node.URL+oneStep); resp.StatusCode != 403 {
		t.Fatalf("wrong token: %d", resp.StatusCode)
	}
	if node.searchCount() != 0 {
		t.Fatal("the target was loaded without a proof")
	}

	node.set(c.Token, "")
	resp, m = postJSON(t, h.srv.URL+"/tests", `{"target":"`+node.URL+oneStep)
	if resp.StatusCode != 201 || m["proof"] != "http" {
		t.Fatalf("with proof: %d %v", resp.StatusCode, m)
	}
	waitDone(t, h.srv.URL, m["id"].(string))
	if node.searchCount() != 20 {
		t.Fatalf("searches %d", node.searchCount())
	}
	var events []string
	for _, e := range h.auditLines(t) {
		events = append(events, e.Event+"/"+e.Proof)
	}
	if got := strings.Join(events, " "); got != "refused/ challenge/ challenge/ refused/ started/http finished/http" {
		t.Fatalf("audit: %s", got)
	}
}

func TestDNSProof(t *testing.T) {
	node := newFakeNode(t)
	_, port, _ := net.SplitHostPort(strings.TrimPrefix(node.URL, "http://"))
	target := "http://localhost:" + port
	var asked string
	var token string
	h := newHarness(t, Config{AcceptProven: true, AllowPrivate: true,
		LookupTXT: func(_ context.Context, name string) ([]string, error) {
			asked = name
			return []string{"v=spf1 -all", token}, nil
		}})
	c := challengeFor(t, h, target)
	if c.DNSName != "_zcbe-challenge.localhost" {
		t.Fatalf("dns name %q", c.DNSName)
	}
	if resp, _ := postJSON(t, h.srv.URL+"/tests", `{"target":"`+target+oneStep); resp.StatusCode != 403 {
		t.Fatalf("no TXT yet: %d", resp.StatusCode)
	}
	token = c.Token
	resp, m := postJSON(t, h.srv.URL+"/tests", `{"target":"`+target+oneStep)
	if resp.StatusCode != 201 || m["proof"] != "dns" || asked != "_zcbe-challenge.localhost" {
		t.Fatalf("dns proof: %d %v (asked %q)", resp.StatusCode, m, asked)
	}
	waitDone(t, h.srv.URL, m["id"].(string))
}

// A public service must not be a way into the cluster: a proven target that resolves to a private
// or loopback address is refused at dial time, and a redirect is never followed.
func TestPrivateAddressesAndRedirects(t *testing.T) {
	node := newFakeNode(t)
	h := newHarness(t, Config{AcceptProven: true}) // AllowPrivate off
	c := challengeFor(t, h, node.URL)
	node.set(c.Token, "")
	resp, m := postJSON(t, h.srv.URL+"/tests", `{"target":"`+node.URL+oneStep)
	if resp.StatusCode != 403 || !strings.Contains(m["error"].(string), "private") {
		t.Fatalf("loopback target: %d %v", resp.StatusCode, m)
	}

	other := newFakeNode(t)
	h2 := newHarness(t, Config{AcceptProven: true, AllowPrivate: true})
	c2 := challengeFor(t, h2, node.URL)
	other.set(c2.Token, "")
	node.set("", other.URL+ChallengePath) // the token is only reachable through a redirect
	if resp, _ := postJSON(t, h2.srv.URL+"/tests", `{"target":"`+node.URL+oneStep); resp.StatusCode != 403 {
		t.Fatalf("redirected proof accepted: %d", resp.StatusCode)
	}

	for ip, public := range map[string]bool{"10.1.2.3": false, "192.168.1.1": false, "172.16.0.1": false,
		"127.0.0.1": false, "169.254.169.254": false, "100.64.0.1": false, "::1": false, "fd00::1": false,
		"fe80::1": false, "0.0.0.0": false, "8.8.8.8": true, "2a01:4f8::1": true} {
		if isPublic(net.ParseIP(ip)) != public {
			t.Errorf("%s public=%v", ip, !public)
		}
	}
}

func TestCooldownPerOrigin(t *testing.T) {
	node := newFakeNode(t)
	h := newHarness(t, Config{Allow: []string{node.URL, node.URL + "/other"}, Cooldown: time.Hour})
	resp, m := postJSON(t, h.srv.URL+"/tests", `{"target":"`+node.URL+oneStep)
	if resp.StatusCode != 201 {
		t.Fatalf("first: %d %v", resp.StatusCode, m)
	}
	waitDone(t, h.srv.URL, m["id"].(string))
	resp, m = postJSON(t, h.srv.URL+"/tests", `{"target":"`+node.URL+`/other`+oneStep) // same origin
	if resp.StatusCode != 429 || resp.Header.Get("Retry-After") == "" || !strings.Contains(m["error"].(string), "cool-down") {
		t.Fatalf("second: %d %v %q", resp.StatusCode, m, resp.Header.Get("Retry-After"))
	}
}

func TestResultsArePersistedAndShared(t *testing.T) {
	node := newFakeNode(t)
	dir := t.TempDir()
	h := newHarness(t, Config{Allow: []string{node.URL}, ResultsDir: dir})
	resp, m := postJSON(t, h.srv.URL+"/tests", `{"target":"`+node.URL+`","rates":[20,40],"step_s":1,"destination":1}`)
	if resp.StatusCode != 201 || m["share"] != "/results/"+m["id"].(string) {
		t.Fatalf("create: %d %v", resp.StatusCode, m)
	}
	id := m["id"].(string)
	if r, _ := http.Get(h.srv.URL + "/results/" + id); r.StatusCode != http.StatusConflict {
		t.Fatalf("running test result: %d", r.StatusCode)
	}
	waitDone(t, h.srv.URL, id)
	if _, err := os.Stat(filepath.Join(dir, id+".json")); err != nil {
		t.Fatal(err)
	}

	// another process with the same directory serves it (a restart, or a second replica)
	h2 := newHarness(t, Config{Allow: []string{node.URL}, ResultsDir: dir})
	r, err := http.Get(h2.srv.URL + "/results/" + id)
	if err != nil {
		t.Fatal(err)
	}
	var rec Record
	json.NewDecoder(r.Body).Decode(&rec)
	r.Body.Close()
	if r.StatusCode != 200 || rec.ID != id || rec.Proof != "allow-list" || rec.Result == nil ||
		len(rec.Result.Steps) != 2 || rec.Result.MaxSustainedRate != 40 || len(rec.Ticks) < 1 || !strings.Contains(rec.Note, "no bookings") {
		t.Fatalf("record: %d %+v", r.StatusCode, rec)
	}
	for _, bad := range []string{"../secret", "0123", "ZZZZZZZZZZZZZZZZ", "0123456789abcdef"} {
		if r, _ := http.Get(h2.srv.URL + "/results/" + bad); r.StatusCode != 404 {
			t.Errorf("%s: %d", bad, r.StatusCode)
		}
	}
}

func TestCORSAndConfig(t *testing.T) {
	h := newHarness(t, Config{Allow: []string{"http://search-node:8080"}, CORSOrigins: []string{"http://localhost:4321"}})
	req, _ := http.NewRequest(http.MethodOptions, h.srv.URL+"/tests", nil)
	req.Header.Set("Origin", "http://localhost:4321")
	req.Header.Set("Access-Control-Request-Method", "POST")
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	resp.Body.Close()
	if resp.StatusCode != 204 || resp.Header.Get("Access-Control-Allow-Origin") != "http://localhost:4321" {
		t.Fatalf("preflight: %d %v", resp.StatusCode, resp.Header)
	}
	req, _ = http.NewRequest(http.MethodGet, h.srv.URL+"/config", nil)
	req.Header.Set("Origin", "http://evil.example")
	resp, _ = http.DefaultClient.Do(req)
	var cfg map[string]any
	json.NewDecoder(resp.Body).Decode(&cfg)
	resp.Body.Close()
	if resp.Header.Get("Access-Control-Allow-Origin") != "" || cfg["accept_proven"] != false || cfg["max_rate"].(float64) != 1000 {
		t.Fatalf("config: %v %v", resp.Header, cfg)
	}
}

func TestTokenDependsOnSecretAndOrigin(t *testing.T) {
	a := &prover{secret: []byte("secret-one-xxxxxxxxx")}
	b := &prover{secret: []byte("secret-two-xxxxxxxxx")}
	if a.token("https://x.example") == a.token("https://y.example") || a.token("https://x.example") == b.token("https://x.example") {
		t.Fatal("tokens collide")
	}
	dir := t.TempDir()
	s1, err := LoadSecret(filepath.Join(dir, "key"))
	if err != nil {
		t.Fatal(err)
	}
	s2, _ := LoadSecret(filepath.Join(dir, "key"))
	if !bytes.Equal(s1, s2) || len(s1) != 32 {
		t.Fatal("secret file not reused")
	}
}
