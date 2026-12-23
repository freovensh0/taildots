package protocol

import (
	"context"
	"encoding/json"
	"errors"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"net/netip"
	"strings"
	"testing"
)

func TestHashTokenAndRandomSecrets(t *testing.T) {
	hash := HashToken("secret-token")
	if len(hash) != 64 {
		t.Fatalf("hash length = %d, want 64", len(hash))
	}
	if hash != HashToken("secret-token") {
		t.Fatal("hash is not deterministic")
	}
	if hash == HashToken("secret-token-2") {
		t.Fatal("different tokens produced the same hash")
	}
	first, err := RandomToken()
	if err != nil {
		t.Fatal(err)
	}
	second, err := RandomToken()
	if err != nil {
		t.Fatal(err)
	}
	if len(first) != 64 || len(second) != 64 || first == second {
		t.Fatalf("tokens not 32 random bytes: %q %q", first, second)
	}
	id, err := RandomID()
	if err != nil {
		t.Fatal(err)
	}
	if len(id) != 36 {
		t.Fatalf("id length = %d, want 36", len(id))
	}
	if _, err := parseUUID(id); err != nil {
		t.Fatalf("id is not a valid uuid: %v", err)
	}
	if id[14] != '4' || (id[19] != '8' && id[19] != '9' && id[19] != 'a' && id[19] != 'b') {
		t.Fatalf("id is not a v4 uuid: %q", id)
	}
}

func parseUUID(s string) (string, error) {
	if len(s) != 36 {
		return "", errors.New("bad uuid length")
	}
	if s[8] != '-' || s[13] != '-' || s[18] != '-' || s[23] != '-' {
		return "", errors.New("bad uuid dashes")
	}
	return s, nil
}

func TestGrants(t *testing.T) {
	g := DefaultGrantsForPeer()
	if !g.Send || g.Clipboard || g.Shell {
		t.Fatalf("default grants = %+v", g)
	}
	if !g.Allows(CapSend) || g.Allows(CapClipboard) || g.Allows(CapShell) || g.Allows("other") {
		t.Fatalf("Allows mismatch for %+v", g)
	}
	all := Grants{Send: true, Clipboard: true, Shell: true}
	for _, c := range []string{CapSend, CapClipboard, CapShell} {
		if !all.Allows(c) {
			t.Fatalf("expected %s allowed", c)
		}
	}
}

func TestConstants(t *testing.T) {
	if ProtocolVersion != "taildots/1" {
		t.Fatalf("ProtocolVersion = %q", ProtocolVersion)
	}
	if PeerPort != 47821 || MaxTextBytes != 1<<20 || ChunkSize != 4<<20 {
		t.Fatalf("unexpected protocol constants")
	}
	if MaxFileBytes != 10*1024*1024*1024 {
		t.Fatalf("MaxFileBytes = %d", MaxFileBytes)
	}
	if MaxConcurrentIn != 2 || MaxConcurrentOut != 2 {
		t.Fatalf("unexpected concurrency limits")
	}
	if PairRequestTTL.Minutes() != 2 || DiscoveryTimeout != 800*1e6 || DiscoveryRefresh != 30*1e9 {
		t.Fatalf("unexpected pairing/discovery constants")
	}
	if UploadIdleTimeout != 30*1e9 || HistoryTTL.Hours() != 720 || OutboxTTL.Hours() != 168 {
		t.Fatalf("unexpected timeout constants")
	}
}

func TestWriteErrorAndReadAPIError(t *testing.T) {
	rec := httptest.NewRecorder()
	WriteError(rec, http.StatusForbidden, CodeForbidden, "no access")
	if rec.Code != http.StatusForbidden {
		t.Fatalf("status = %d", rec.Code)
	}
	if ct := rec.Header().Get("Content-Type"); ct != "application/json" {
		t.Fatalf("content type = %q", ct)
	}
	var env ErrorResponse
	if err := json.Unmarshal(rec.Body.Bytes(), &env); err != nil {
		t.Fatal(err)
	}
	if env.Error.Code != CodeForbidden || env.Error.Message != "no access" {
		t.Fatalf("error body = %+v", env.Error)
	}
	resp := rec.Result()
	err := ReadAPIError(resp)
	if ErrorCode(err) != CodeForbidden {
		t.Fatalf("ErrorCode = %q (%v)", ErrorCode(err), err)
	}
	var ae *APIError
	if !errors.As(err, &ae) || ae.Status != http.StatusForbidden {
		t.Fatalf("APIError = %+v", ae)
	}
}

func TestReadAPIErrorFallback(t *testing.T) {
	rec := httptest.NewRecorder()
	rec.WriteHeader(http.StatusBadGateway)
	_, _ = rec.WriteString("not json")
	err := ReadAPIError(rec.Result())
	var ae *APIError
	if !errors.As(err, &ae) || ae.Code != CodeInternal || ae.Status != http.StatusBadGateway {
		t.Fatalf("fallback error = %#v", err)
	}
	if ae.Error() == "" || ErrorCode(errors.New("plain")) != "" {
		t.Fatal("unexpected error formatting")
	}
}

func TestDoJSONRoundTripAndErrors(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/echo":
			if r.Method != http.MethodPost || r.Header.Get("Authorization") != "Bearer tok" {
				WriteError(w, http.StatusBadRequest, CodeBadRequest, "bad request")
				return
			}
			var in struct {
				Value string `json:"value"`
			}
			data, _ := io.ReadAll(r.Body)
			_ = json.Unmarshal(data, &in)
			_ = json.NewEncoder(w).Encode(map[string]string{"value": in.Value})
		case "/fail":
			WriteError(w, http.StatusUnprocessableEntity, CodeChecksum, "checksum mismatch")
		case "/empty":
			w.WriteHeader(http.StatusOK)
		default:
			http.NotFound(w, r)
		}
	}))
	defer srv.Close()

	tr := &http.Transport{
		DialContext: func(ctx context.Context, network, addr string) (net.Conn, error) {
			return (&net.Dialer{}).DialContext(ctx, "tcp", srv.Listener.Addr().String())
		},
	}
	client := &http.Client{Transport: tr}
	var out struct {
		Value string `json:"value"`
	}
	if err := DoJSON(context.Background(), client, http.MethodPost, "http://peer/echo", "tok", map[string]string{"value": "hi"}, &out); err != nil {
		t.Fatal(err)
	}
	if out.Value != "hi" {
		t.Fatalf("value = %q", out.Value)
	}
	err := DoJSON(context.Background(), client, http.MethodPost, "http://peer/fail", "tok", map[string]string{"value": "hi"}, nil)
	if ErrorCode(err) != CodeChecksum {
		t.Fatalf("fail code = %q (%v)", ErrorCode(err), err)
	}
	if err := DoJSON(context.Background(), client, http.MethodPost, "http://peer/empty", "", nil, nil); err != nil {
		t.Fatalf("empty response: %v", err)
	}
}

func TestNewPeerClientRequiresDialer(t *testing.T) {
	client := NewPeerClient(nil, "node")
	req, _ := http.NewRequestWithContext(context.Background(), http.MethodGet, "http://peer/v1/hello", nil)
	if _, err := client.Do(req); err == nil || !strings.Contains(err.Error(), "no dialer") {
		t.Fatalf("expected no dialer error, got %v", err)
	}
}

func TestPeerClientUsesDialer(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		_ = json.NewEncoder(w).Encode(HelloResponse{DeviceID: "id-1", Name: "laptop", Version: "0.1.0", Protocol: ProtocolVersion})
	}))
	defer srv.Close()
	addr := srv.Listener.Addr().String()
	client := NewPeerClient(dialFunc(func(ctx context.Context, nodeID string) (net.Conn, error) {
		if nodeID != "target-node" {
			t.Fatalf("unexpected node id %q", nodeID)
		}
		return (&net.Dialer{}).DialContext(ctx, "tcp", addr)
	}), "target-node")
	var hello HelloResponse
	if err := DoJSON(context.Background(), client, http.MethodGet, "http://peer/v1/hello", "", nil, &hello); err != nil {
		t.Fatal(err)
	}
	if hello.Name != "laptop" || hello.Protocol != ProtocolVersion {
		t.Fatalf("hello = %+v", hello)
	}
}

type dialFunc func(ctx context.Context, nodeID string) (net.Conn, error)

func (f dialFunc) Dial(ctx context.Context, nodeID string) (net.Conn, error) {
	return f(ctx, nodeID)
}

func TestTokenHashAndShortNode(t *testing.T) {
	if TokenHash("abc") != HashToken("abc") {
		t.Fatal("TokenHash mismatch")
	}
	if shortNode("  node-1 ") != "node-1" {
		t.Fatal("shortNode did not trim")
	}
	if shortNode(netip.Addr{}.String()) == "" {
		t.Fatal("unexpected empty")
	}
}
