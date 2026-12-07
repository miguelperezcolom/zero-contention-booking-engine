package serve

import (
	"context"
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/url"
	"os"
	"strings"
	"syscall"
	"time"
)

// Ownership proof, as ACME's http-01 and dns-01: before loading a target that is not ours, the
// service hands out a token for the target's origin and the target must publish it, either as the
// body of GET <origin>/.well-known/zcbe-challenge or as a TXT record _zcbe-challenge.<host>. The
// proof is checked again right before every test, so the owner revokes it by removing the token.
//
// The token is an HMAC of the origin under the service's secret: stateless (nothing to store or
// expire, no memory to exhaust by asking for tokens) and stable across restarts when the secret is
// kept in a file (--secret-file). Without a login the token is per origin, not per requester:
// whoever publishes it opts the origin in for anyone who can reach this service.

// ChallengePath is where the HTTP proof is served, at the root of the target's origin.
const ChallengePath = "/.well-known/zcbe-challenge"

// ChallengeDNSPrefix is prepended to the target's host name for the DNS TXT proof.
const ChallengeDNSPrefix = "_zcbe-challenge."

const maxChallengeBody = 512

var (
	errNotAllowed = errors.New("target is not in the allow-list")
	errNoProof    = errors.New("no proof of ownership")
	errPrivate    = errors.New("target address is private, loopback or link-local")
)

// Origin reduces a normalized base URL to scheme://host[:port], the unit a proof covers.
func Origin(target string) (string, error) {
	u, err := url.Parse(target)
	if err != nil {
		return "", err
	}
	return u.Scheme + "://" + u.Host, nil
}

// Challenge tells the owner of an origin what to publish.
type Challenge struct {
	Target   string `json:"target"`
	Origin   string `json:"origin"`
	Token    string `json:"token"`
	HTTPURL  string `json:"http_url"` // GET here must answer 200 with the token as the body
	DNSName  string `json:"dns_name"` // or a TXT record here with the token as its value
	Note     string `json:"note"`
	Exempt   bool   `json:"exempt,omitempty"` // allow-listed: no proof needed
	Accepted bool   `json:"accepted"`         // whether this service loads proven targets at all
}

// prover issues and checks tokens.
type prover struct {
	secret    []byte
	client    *http.Client
	lookupTXT func(ctx context.Context, name string) ([]string, error)
	timeout   time.Duration
}

func (p *prover) token(origin string) string {
	m := hmac.New(sha256.New, p.secret)
	m.Write([]byte("zcbe-challenge\x00" + origin))
	return "zcbe-" + hex.EncodeToString(m.Sum(nil)[:16])
}

func (p *prover) challenge(target, origin string) Challenge {
	u, _ := url.Parse(origin)
	c := Challenge{
		Target: target, Origin: origin, Token: p.token(origin),
		HTTPURL: origin + ChallengePath,
		Note: "Publish the token, either as the whole body of a 200 response at http_url (no redirects) or as " +
			"a TXT record at dns_name. It is checked before every test; remove it to revoke. All load is test traffic: " +
			"searches only (GET /v2/hotel/available), no bookings.",
	}
	if net.ParseIP(u.Hostname()) == nil { // an IP address has no DNS name to hold a TXT record
		c.DNSName = ChallengeDNSPrefix + u.Hostname()
	}
	return c
}

// verify checks the HTTP proof, then the DNS one. It returns the method that passed.
func (p *prover) verify(ctx context.Context, origin string) (string, error) {
	want := p.token(origin)
	ctx, cancel := context.WithTimeout(ctx, p.timeout)
	defer cancel()
	httpErr := p.verifyHTTP(ctx, origin, want)
	if httpErr == nil {
		return "http", nil
	}
	u, _ := url.Parse(origin)
	host := u.Hostname()
	if net.ParseIP(host) != nil {
		return "", fmt.Errorf("%w: %s: %v (no DNS proof for an IP address)", errNoProof, origin+ChallengePath, httpErr)
	}
	dnsErr := p.verifyDNS(ctx, ChallengeDNSPrefix+host, want)
	if dnsErr == nil {
		return "dns", nil
	}
	return "", fmt.Errorf("%w: %s: %v; TXT %s: %v", errNoProof, origin+ChallengePath, httpErr, ChallengeDNSPrefix+host, dnsErr)
}

func (p *prover) verifyHTTP(ctx context.Context, origin, want string) error {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, origin+ChallengePath, nil)
	if err != nil {
		return err
	}
	req.Header.Set("User-Agent", "zcbe-load ownership check")
	resp, err := p.client.Do(req)
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return fmt.Errorf("HTTP %d", resp.StatusCode)
	}
	b, err := io.ReadAll(io.LimitReader(resp.Body, maxChallengeBody+1))
	if err != nil {
		return err
	}
	if len(b) > maxChallengeBody {
		return errors.New("body too long")
	}
	if !hmac.Equal([]byte(strings.TrimSpace(string(b))), []byte(want)) {
		return errors.New("body is not the token")
	}
	return nil
}

func (p *prover) verifyDNS(ctx context.Context, name, want string) error {
	txts, err := p.lookupTXT(ctx, name)
	if err != nil {
		return err
	}
	for _, t := range txts {
		if hmac.Equal([]byte(strings.TrimSpace(t)), []byte(want)) {
			return nil
		}
	}
	return errors.New("no TXT record with the token")
}

// LoadSecret reads the token secret from path, creating it (32 random bytes, mode 0600) if it does
// not exist. With an empty path it returns a random secret: tokens then change on every restart.
func LoadSecret(path string) ([]byte, error) {
	if path == "" {
		return randomBytes(32), nil
	}
	b, err := os.ReadFile(path)
	if err == nil {
		if len(b) < 16 {
			return nil, fmt.Errorf("%s: secret shorter than 16 bytes", path)
		}
		return b, nil
	}
	if !errors.Is(err, os.ErrNotExist) {
		return nil, err
	}
	s := randomBytes(32)
	if err := os.WriteFile(path, s, 0o600); err != nil {
		return nil, err
	}
	return s, nil
}

func randomBytes(n int) []byte {
	b := make([]byte, n)
	if _, err := rand.Read(b); err != nil {
		panic(err)
	}
	return b
}

// publicOnly is a net.Dialer Control hook that refuses private, loopback, link-local, CGNAT,
// multicast and unspecified addresses. It runs after DNS resolution, at every connection, so a name
// that resolves to a public address for the proof and to an internal one later (DNS rebinding) is
// still refused.
func publicOnly(network, address string, _ syscall.RawConn) error {
	host, _, err := net.SplitHostPort(address)
	if err != nil {
		return err
	}
	ip := net.ParseIP(host)
	if ip == nil || !isPublic(ip) {
		return fmt.Errorf("%w: %s", errPrivate, host)
	}
	return nil
}

var cgnat = &net.IPNet{IP: net.IPv4(100, 64, 0, 0), Mask: net.CIDRMask(10, 32)}

func isPublic(ip net.IP) bool {
	return !(ip.IsLoopback() || ip.IsPrivate() || ip.IsLinkLocalUnicast() || ip.IsLinkLocalMulticast() ||
		ip.IsInterfaceLocalMulticast() || ip.IsMulticast() || ip.IsUnspecified() || cgnat.Contains(ip))
}

// noRedirects makes a client return a 3xx as is: a target must not bounce the load (or the proof)
// to a third party.
func noRedirects(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }

// guardedClient is an HTTP client for targets that are not ours: no redirects and, unless private
// addresses are allowed, public addresses only.
func guardedClient(base *http.Client, allowPrivate bool) *http.Client {
	c := *base
	c.CheckRedirect = noRedirects
	if tr, ok := base.Transport.(*http.Transport); ok && !allowPrivate {
		t := tr.Clone()
		timeout := base.Timeout
		if timeout <= 0 {
			timeout = 5 * time.Second
		}
		d := &net.Dialer{Timeout: timeout, KeepAlive: 30 * time.Second, Control: publicOnly}
		t.DialContext = d.DialContext
		c.Transport = t
	}
	return &c
}
