package api

import (
	"bytes"
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"testing"

	"github.com/freovensh0/taildots/internal/clipboard"
	"github.com/freovensh0/taildots/internal/pair"
	"github.com/freovensh0/taildots/internal/protocol"
	"github.com/freovensh0/taildots/internal/send"
	"github.com/freovensh0/taildots/internal/shell"
	"github.com/freovensh0/taildots/internal/store"
	"github.com/freovensh0/taildots/internal/tailnet"
)

type apiFixture struct {
	store *store.Store
	node  *tailnet.MockNode
	clip  *clipboard.Manager
	srv   *Server
}

func newAPIFixture(t *testing.T) *apiFixture {
	t.Helper()
	st, err := store.Open(filepath.Join(t.TempDir(), "taildots.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = st.Close() })
	_ = st.SetSetting("device_id", "local-id")
	_ = st.SetSetting("device_name", "laptop")
	node := &tailnet.MockNode{
		StatusVal: tailnet.Status{State: tailnet.StateRunning, DeviceID: "local-id", DeviceName: "laptop"},
		WhoIsMap:  map[string][2]string{"127.0.0.1": {"peer-id", "phone"}},
	}
	var written []string
	clip := clipboard.NewManager(st, node, &clipboard.FuncAdapter{
		AdapterName: "fake",
		WriteFunc:   func(ctx context.Context, text string) error { written = append(written, text); return nil },
	}, nil)
	_ = clip.SetMaster(true)
	sendSvc := send.NewService(st, node, "0.1.0-test", nil, t.TempDir(), nil)
	pairSvc := pair.NewService(st, node, "0.1.0-test", nil)
	return &apiFixture{store: st, node: node, clip: clip, srv: NewServer(st, node, pairSvc, sendSvc, clip, "0.1.0-test")}
}

func (f *apiFixture) do(t *testing.T, method, path, token, body string) *httptest.ResponseRecorder {
	t.Helper()
	var reader *strings.Reader
	if body == "" {
		reader = strings.NewReader("")
	} else {
		reader = strings.NewReader(body)
	}
	req := httptest.NewRequest(method, path, reader)
	req.RemoteAddr = "127.0.0.1:9999"
	if token != "" {
		req.Header.Set("Authorization", "Bearer "+token)
	}
	rec := httptest.NewRecorder()
	f.srv.Handler().ServeHTTP(rec, req)
	return rec
}

func (f *apiFixture) pairToken(t *testing.T, grants protocol.Grants) string {
	t.Helper()
	token := "secret-token"
	if err := f.store.UpsertDevice(protocol.Device{NodeID: "peer-id", Name: "phone"}); err != nil {
		t.Fatal(err)
	}
	if err := f.store.SetDevicePaired("peer-id", "phone", grants, protocol.HashToken(token), "out-token"); err != nil {
		t.Fatal(err)
	}
	return token
}

func TestHelloAndRouting(t *testing.T) {
	f := newAPIFixture(t)
	rec := f.do(t, http.MethodGet, "/v1/hello", "", "")
	if rec.Code != http.StatusOK || rec.Header().Get("Content-Type") != "application/json" {
		t.Fatalf("hello status=%d ct=%q", rec.Code, rec.Header().Get("Content-Type"))
	}
	var hello protocol.HelloResponse
	if err := json.Unmarshal(rec.Body.Bytes(), &hello); err != nil {
		t.Fatal(err)
	}
	if hello.DeviceID != "local-id" || hello.Name != "laptop" || hello.Protocol != protocol.ProtocolVersion || hello.Version != "0.1.0-test" {
		t.Fatalf("hello = %+v", hello)
	}
	if rec := f.do(t, http.MethodPost, "/v1/hello", "", ""); rec.Code != http.StatusMethodNotAllowed {
		t.Fatalf("hello post = %d", rec.Code)
	}
	if rec := f.do(t, http.MethodGet, "/v1/unknown", "", ""); rec.Code != http.StatusNotFound {
		t.Fatalf("unknown route = %d", rec.Code)
	}
	if rec := f.do(t, http.MethodPost, "/v1/pair/request", "", "{bad"); rec.Code != http.StatusBadRequest {
		t.Fatalf("pair bad json = %d", rec.Code)
	}
	if rec := f.do(t, http.MethodGet, "/v1/pair/request", "", ""); rec.Code != http.StatusMethodNotAllowed {
		t.Fatalf("pair wrong method = %d", rec.Code)
	}
	if rec := f.do(t, http.MethodGet, "/v1/pair/abc", "", ""); rec.Code != http.StatusNotFound {
		t.Fatalf("pair bad path = %d", rec.Code)
	}
	if rec := f.do(t, http.MethodPost, "/v1/pair/abc/status", "", ""); rec.Code != http.StatusNotFound {
		t.Fatalf("pair status wrong method = %d", rec.Code)
	}
}

func TestAuthErrors(t *testing.T) {
	f := newAPIFixture(t)
	token := f.pairToken(t, protocol.Grants{Send: true, Clipboard: true})
	if rec := f.do(t, http.MethodPost, "/v1/send", "", `{}`); rec.Code != http.StatusUnauthorized {
		t.Fatalf("missing token = %d", rec.Code)
	}
	if rec := f.do(t, http.MethodPost, "/v1/send", "wrong", `{}`); rec.Code != http.StatusUnauthorized {
		t.Fatalf("wrong token = %d", rec.Code)
	}
	delete(f.node.WhoIsMap, "127.0.0.1")
	if rec := f.do(t, http.MethodPost, "/v1/send", token, `{}`); rec.Code != http.StatusForbidden {
		t.Fatalf("unknown peer = %d", rec.Code)
	}
	if rec := f.do(t, http.MethodPost, "/v1/pair/request", "", `{}`); rec.Code != http.StatusForbidden {
		t.Fatalf("unknown peer pair = %d", rec.Code)
	}
	if rec := f.do(t, http.MethodGet, "/v1/pair/abc/status", "", ""); rec.Code != http.StatusForbidden {
		t.Fatalf("unknown peer status = %d", rec.Code)
	}
	if bearerToken(&http.Request{Header: http.Header{"Authorization": {"Basic abc"}}}) != "" {
		t.Fatal("basic auth parsed as bearer")
	}
	req := httptest.NewRequest(http.MethodGet, "/", nil)
	req.Header.Set("Authorization", "Bearer   spaced  ")
	if bearerToken(req) != "spaced" {
		t.Fatalf("bearer token = %q", bearerToken(req))
	}
}

func TestSendAndTransferEndpoints(t *testing.T) {
	f := newAPIFixture(t)
	token := f.pairToken(t, protocol.Grants{Send: true})
	if rec := f.do(t, http.MethodGet, "/v1/send", token, ""); rec.Code != http.StatusMethodNotAllowed {
		t.Fatalf("send GET = %d", rec.Code)
	}
	if rec := f.do(t, http.MethodPost, "/v1/send", token, "{bad"); rec.Code != http.StatusBadRequest {
		t.Fatalf("send bad json = %d", rec.Code)
	}
	// Default kind is text.
	rec := f.do(t, http.MethodPost, "/v1/send", token, `{"id":"item-1","text":"hi"}`)
	if rec.Code != http.StatusOK {
		t.Fatalf("send text = %d body=%s", rec.Code, rec.Body.String())
	}
	var sr protocol.SendResponse
	if err := json.Unmarshal(rec.Body.Bytes(), &sr); err != nil || sr.Status != protocol.StatusReceived {
		t.Fatalf("send response = %+v err=%v", sr, err)
	}
	if rec := f.do(t, http.MethodGet, "/v1/transfers", token, ""); rec.Code != http.StatusMethodNotAllowed {
		t.Fatalf("transfers GET = %d", rec.Code)
	}
	if rec := f.do(t, http.MethodPost, "/v1/transfers", token, `{"id":"t1","kind":"file","name":"a.bin","size":4}`); rec.Code != http.StatusOK {
		t.Fatalf("create transfer = %d body=%s", rec.Code, rec.Body.String())
	}
	if rec := f.do(t, http.MethodPut, "/v1/transfers/t1?offset=bad", token, ""); rec.Code != http.StatusBadRequest {
		t.Fatalf("bad offset = %d", rec.Code)
	}
	if rec := f.do(t, http.MethodPut, "/v1/transfers/t1?offset=-1", token, ""); rec.Code != http.StatusBadRequest {
		t.Fatalf("negative offset = %d", rec.Code)
	}
	if rec := f.do(t, http.MethodPut, "/v1/transfers/t1?offset=0", token, "abcd"); rec.Code != http.StatusOK {
		t.Fatalf("upload = %d", rec.Code)
	}
	if rec := f.do(t, http.MethodGet, "/v1/transfers/t1", token, ""); rec.Code != http.StatusOK {
		t.Fatalf("status = %d", rec.Code)
	}
	if rec := f.do(t, http.MethodDelete, "/v1/transfers/t1", token, ""); rec.Code != http.StatusMethodNotAllowed {
		t.Fatalf("delete transfer = %d", rec.Code)
	}
	if rec := f.do(t, http.MethodGet, "/v1/transfers/t1/finalize", token, ""); rec.Code != http.StatusMethodNotAllowed {
		t.Fatalf("finalize GET = %d", rec.Code)
	}
	if rec := f.do(t, http.MethodPost, "/v1/transfers/t1/finalize", token, ""); rec.Code != http.StatusOK {
		t.Fatalf("finalize = %d body=%s", rec.Code, rec.Body.String())
	}
	if rec := f.do(t, http.MethodGet, "/v1/transfers/", token, ""); rec.Code != http.StatusNotFound {
		t.Fatalf("empty transfer path = %d", rec.Code)
	}
	if rec := f.do(t, http.MethodPost, "/v1/transfers", token, `{"id":"t2","kind":"file","name":"b.bin","size":1}`); rec.Code != http.StatusOK {
		f.do(t, http.MethodPost, "/v1/transfers/t2/finalize", token, "")
	}
	if rec := f.do(t, http.MethodPost, "/v1/transfers/t2/finalize", token, ""); rec.Code != http.StatusConflict {
		t.Fatalf("incomplete finalize = %d", rec.Code)
	}
}

func TestGrantEnforcementAndBodyLimit(t *testing.T) {
	f := newAPIFixture(t)
	token := f.pairToken(t, protocol.Grants{Send: false, Clipboard: false})
	if rec := f.do(t, http.MethodPost, "/v1/send", token, `{"id":"x","text":"hi"}`); rec.Code != http.StatusForbidden {
		t.Fatalf("send without grant = %d", rec.Code)
	}
	if rec := f.do(t, http.MethodPost, "/v1/transfers", token, `{"id":"x","kind":"file","name":"a","size":1}`); rec.Code != http.StatusForbidden {
		t.Fatalf("transfers without grant = %d", rec.Code)
	}
	if rec := f.do(t, http.MethodPut, "/v1/transfers/x?offset=0", token, "a"); rec.Code != http.StatusForbidden {
		t.Fatalf("upload without grant = %d", rec.Code)
	}
	if rec := f.do(t, http.MethodPost, "/v1/transfers/x/finalize", token, ""); rec.Code != http.StatusForbidden {
		t.Fatalf("finalize without grant = %d", rec.Code)
	}
	if rec := f.do(t, http.MethodPost, "/v1/clipboard", token, `{"text":"hi"}`); rec.Code != http.StatusForbidden {
		t.Fatalf("clipboard without grant = %d", rec.Code)
	}
	if rec := f.do(t, http.MethodGet, "/v1/clipboard", token, ""); rec.Code != http.StatusMethodNotAllowed {
		t.Fatalf("clipboard GET = %d", rec.Code)
	}
	token = f.pairToken(t, protocol.Grants{Send: true, Clipboard: true})
	big := strings.Repeat("a", protocol.MaxTextBytes+2048)
	if rec := f.do(t, http.MethodPost, "/v1/send", token, `{"id":"x","text":"`+big+`"}`); rec.Code != http.StatusRequestEntityTooLarge {
		t.Fatalf("oversized send body = %d", rec.Code)
	}
	if rec := f.do(t, http.MethodPost, "/v1/clipboard", token, `{"text":"`+big+`"}`); rec.Code != http.StatusRequestEntityTooLarge {
		t.Fatalf("oversized clipboard body = %d", rec.Code)
	}
	_ = f.store.SetBoolSetting("clipboard.master", true)
	_ = f.clip.SetDeviceEnabled("peer-id", true)
	if rec := f.do(t, http.MethodPost, "/v1/clipboard", token, `{"text":"clip"}`); rec.Code != http.StatusOK {
		t.Fatalf("valid clipboard = %d body=%s", rec.Code, rec.Body.String())
	}
}

func TestDecodeBodyAndErrorHelpers(t *testing.T) {
	req := httptest.NewRequest(http.MethodPost, "/", nil)
	if err := decodeBody(req, &struct{}{}, 10); err == nil {
		t.Fatal("nil body should error")
	}
	req = httptest.NewRequest(http.MethodPost, "/", bytes.NewReader(nil))
	if err := decodeBody(req, &struct{}{}, 10); err == nil {
		t.Fatal("empty body should error")
	}
	req = httptest.NewRequest(http.MethodPost, "/", bytes.NewReader([]byte("01234567890")))
	if err := decodeBody(req, &struct{}{}, 10); protocol.ErrorCode(err) != protocol.CodeTooLarge {
		t.Fatalf("body limit error = %v", err)
	}
	rec := httptest.NewRecorder()
	writeAPIError(rec, &protocol.APIError{Code: protocol.CodeBusy, Message: "busy"})
	if rec.Code != http.StatusInternalServerError || rec.Header().Get("Retry-After") != "1" {
		t.Fatalf("busy error status=%d retry=%q", rec.Code, rec.Header().Get("Retry-After"))
	}
	rec = httptest.NewRecorder()
	writeAPIError(rec, &protocol.APIError{Code: "", Status: http.StatusTeapot})
	if rec.Code != http.StatusTeapot || !strings.Contains(rec.Body.String(), protocol.CodeInternal) {
		t.Fatalf("default error = %d %s", rec.Code, rec.Body.String())
	}
	rec = httptest.NewRecorder()
	writeAPIError(rec, context.DeadlineExceeded)
	if rec.Code != http.StatusInternalServerError {
		t.Fatalf("plain error = %d", rec.Code)
	}
}

func TestShellEndpointsApprovalAndWebSocket(t *testing.T) {
	f := newAPIFixture(t)
	shellMgr := shell.NewManager(f.store, nil)
	t.Cleanup(shellMgr.Close)
	f.srv.WithShell(shellMgr)
	noShell := f.pairToken(t, protocol.Grants{Send: true})
	req := httptest.NewRequest(http.MethodPost, "/v1/shell/requests", bytes.NewReader([]byte(`{"kind":"session"}`)))
	req.RemoteAddr = "127.0.0.1:9999"
	req.Header.Set("Authorization", "Bearer "+noShell)
	rec := httptest.NewRecorder()
	f.srv.Handler().ServeHTTP(rec, req)
	if rec.Code != http.StatusForbidden {
		t.Fatalf("no grant = %d body=%s", rec.Code, rec.Body.String())
	}
	token := f.pairToken(t, protocol.Grants{Send: true, Shell: true})
	if rec := f.do(t, http.MethodGet, "/v1/shell/requests", token, ""); rec.Code != http.StatusMethodNotAllowed {
		t.Fatalf("shell requests GET = %d", rec.Code)
	}
	if rec := f.do(t, http.MethodPost, "/v1/shell/requests", token, `{bad`); rec.Code != http.StatusBadRequest {
		t.Fatalf("shell requests bad json = %d", rec.Code)
	}
	if rec := f.do(t, http.MethodPost, "/v1/shell/requests", token, `{"kind":"bogus"}`); rec.Code != http.StatusBadRequest {
		t.Fatalf("shell bad kind = %d", rec.Code)
	}
	if rec := f.do(t, http.MethodPost, "/v1/shell/requests", token, `{"kind":"exec"}`); rec.Code != http.StatusBadRequest {
		t.Fatalf("shell exec no argv = %d", rec.Code)
	}
	rec = f.do(t, http.MethodPost, "/v1/shell/requests", token, `{"kind":"session","cols":100,"rows":30}`)
	if rec.Code != http.StatusOK {
		t.Fatalf("shell request = %d body=%s", rec.Code, rec.Body.String())
	}
	var resp protocol.ShellApprovalResponse
	if err := json.Unmarshal(rec.Body.Bytes(), &resp); err != nil || resp.Status != protocol.ShellStatusPending || resp.ApprovalID == "" {
		t.Fatalf("shell request resp = %+v err=%v", resp, err)
	}
	if rec := f.do(t, http.MethodGet, "/v1/shell/approvals/"+resp.ApprovalID, token, ""); rec.Code != http.StatusOK {
		t.Fatalf("poll pending = %d", rec.Code)
	}
	if rec := f.do(t, http.MethodPost, "/v1/shell/approvals/"+resp.ApprovalID, token, ""); rec.Code != http.StatusMethodNotAllowed {
		t.Fatalf("approval wrong method = %d", rec.Code)
	}
	if rec := f.do(t, http.MethodGet, "/v1/shell/approvals/", token, ""); rec.Code != http.StatusNotFound {
		t.Fatalf("empty approval id = %d", rec.Code)
	}
	if rec := f.do(t, http.MethodGet, "/v1/shell/sessions/abc", token, ""); rec.Code != http.StatusNotFound {
		t.Fatalf("bad session path = %d", rec.Code)
	}
	approved, err := shellMgr.Approve(resp.ApprovalID, false)
	if err != nil {
		t.Fatal(err)
	}
	if rec := f.do(t, http.MethodGet, "/v1/shell/sessions/"+approved.SessionID+"/attach", token, ""); rec.Code != http.StatusUnauthorized {
		t.Fatalf("attach without session token = %d body=%s", rec.Code, rec.Body.String())
	}
	if rec := f.do(t, http.MethodPost, "/v1/shell/sessions/"+approved.SessionID+"/close", token, ""); rec.Code != http.StatusOK {
		t.Fatalf("close session = %d body=%s", rec.Code, rec.Body.String())
	}
	if rec := f.do(t, http.MethodPost, "/v1/shell/sessions/"+approved.SessionID+"/close", token, ""); rec.Code != http.StatusNotFound {
		t.Fatalf("close missing session = %d", rec.Code)
	}
}

func TestShellDeletedApprovalAndNoManager(t *testing.T) {
	f := newAPIFixture(t)
	token := f.pairToken(t, protocol.Grants{Send: true, Shell: true})
	if rec := f.do(t, http.MethodPost, "/v1/shell/requests", token, `{"kind":"session"}`); rec.Code != http.StatusServiceUnavailable {
		t.Fatalf("no shell manager = %d", rec.Code)
	}
	shellMgr := shell.NewManager(f.store, nil)
	t.Cleanup(shellMgr.Close)
	f.srv.WithShell(shellMgr)
	rec := f.do(t, http.MethodPost, "/v1/shell/requests", token, `{"kind":"session"}`)
	var resp protocol.ShellApprovalResponse
	_ = json.Unmarshal(rec.Body.Bytes(), &resp)
	if rec := f.do(t, http.MethodDelete, "/v1/shell/approvals/"+resp.ApprovalID, token, ""); rec.Code != http.StatusOK {
		t.Fatalf("cancel approval = %d body=%s", rec.Code, rec.Body.String())
	}
}
