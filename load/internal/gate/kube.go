package gate

import (
	"bytes"
	"context"
	"crypto/tls"
	"crypto/x509"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"os"
	"strings"
	"time"
)

// Scaler reads and sets the replicas of the machine's deployments.
type Scaler interface {
	// Replicas is the desired replica count of a deployment.
	Replicas(ctx context.Context, name string) (int, error)
	Scale(ctx context.Context, name string, replicas int) error
}

// Kube talks to the Kubernetes API from inside a pod (its service account): GET a deployment and
// PATCH its scale subresource, nothing else. No client library: two requests do not need one.
type Kube struct {
	Namespace string
	host      string
	tokenFile string
	client    *http.Client
}

const saDir = "/var/run/secrets/kubernetes.io/serviceaccount"

// InCluster configures Kube from the pod's environment and service account.
func InCluster(namespace string) (*Kube, error) {
	host, port := os.Getenv("KUBERNETES_SERVICE_HOST"), os.Getenv("KUBERNETES_SERVICE_PORT")
	if host == "" || port == "" {
		return nil, errors.New("not running inside Kubernetes (KUBERNETES_SERVICE_HOST unset)")
	}
	ca, err := os.ReadFile(saDir + "/ca.crt")
	if err != nil {
		return nil, err
	}
	pool := x509.NewCertPool()
	if !pool.AppendCertsFromPEM(ca) {
		return nil, errors.New("service account ca.crt: no certificate")
	}
	if namespace == "" {
		b, err := os.ReadFile(saDir + "/namespace")
		if err != nil {
			return nil, err
		}
		namespace = strings.TrimSpace(string(b))
	}
	if strings.Contains(host, ":") {
		host = "[" + host + "]"
	}
	return &Kube{Namespace: namespace, host: "https://" + host + ":" + port, tokenFile: saDir + "/token",
		client: &http.Client{Timeout: 10 * time.Second, Transport: &http.Transport{TLSClientConfig: &tls.Config{RootCAs: pool}}}}, nil
}

func (k *Kube) do(ctx context.Context, method, path, contentType string, body []byte) ([]byte, error) {
	token, err := os.ReadFile(k.tokenFile) // re-read: projected tokens rotate
	if err != nil {
		return nil, err
	}
	req, err := http.NewRequestWithContext(ctx, method, k.host+path, bytes.NewReader(body))
	if err != nil {
		return nil, err
	}
	req.Header.Set("Authorization", "Bearer "+strings.TrimSpace(string(token)))
	req.Header.Set("Accept", "application/json")
	if contentType != "" {
		req.Header.Set("Content-Type", contentType)
	}
	rs, err := k.client.Do(req)
	if err != nil {
		return nil, err
	}
	defer rs.Body.Close()
	b, _ := io.ReadAll(io.LimitReader(rs.Body, 1<<20))
	if rs.StatusCode/100 != 2 {
		return nil, fmt.Errorf("%s %s: HTTP %d: %s", method, path, rs.StatusCode, strings.TrimSpace(string(b)))
	}
	return b, nil
}

func (k *Kube) deployment(name string) string {
	return "/apis/apps/v1/namespaces/" + k.Namespace + "/deployments/" + name
}

func (k *Kube) Replicas(ctx context.Context, name string) (int, error) {
	b, err := k.do(ctx, http.MethodGet, k.deployment(name)+"/scale", "", nil)
	if err != nil {
		return 0, err
	}
	var sc struct {
		Spec struct {
			Replicas int `json:"replicas"`
		} `json:"spec"`
	}
	if err := json.Unmarshal(b, &sc); err != nil {
		return 0, err
	}
	return sc.Spec.Replicas, nil
}

func (k *Kube) Scale(ctx context.Context, name string, replicas int) error {
	body := fmt.Sprintf(`{"spec":{"replicas":%d}}`, replicas)
	_, err := k.do(ctx, http.MethodPatch, k.deployment(name)+"/scale", "application/merge-patch+json", []byte(body))
	return err
}
