package main

import (
	"bytes"
	"context"
	"crypto/ed25519"
	"crypto/rand"
	"crypto/tls"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"testing"
	"time"
)

type fixture struct {
	t    *testing.T
	r    *Relay
	s    *httptest.Server
	cfg  Config
	keys []ed25519.PrivateKey
	now  time.Time
}

func setup(t *testing.T, change func(*Config)) *fixture {
	t.Helper()
	f := &fixture{t: t, now: time.Unix(1800000000, 0)}
	f.cfg = Config{ServerID: strings.Repeat("a", 64), StorePath: filepath.Join(t.TempDir(), "relay.db")}
	f.cfg.defaults()
	for i := 0; i < 3; i++ {
		pub, priv, _ := ed25519.GenerateKey(rand.Reader)
		f.keys = append(f.keys, priv)
		if i < 2 {
			f.cfg.PublicKeys = append(f.cfg.PublicKeys, base64.StdEncoding.EncodeToString(pub))
		}
	}
	if change != nil {
		change(&f.cfg)
	}
	f.start()
	t.Cleanup(func() { f.s.Close(); f.r.Close() })
	return f
}
func (f *fixture) start() {
	var err error
	f.r, err = OpenRelay(f.cfg)
	if err != nil {
		f.t.Fatal(err)
	}
	f.r.now = func() time.Time { return f.now }
	f.s = httptest.NewUnstartedServer(f.r)
	f.s.TLS = relayTLSConfig()
	f.s.StartTLS()
}
func (f *fixture) restart()             { f.s.Close(); f.r.Close(); f.start() }
func (f *fixture) mailbox(i int) string { return digest(f.keys[i].Public().(ed25519.PublicKey)) }
func (f *fixture) message(s string) Message {
	return Message{ID: digest([]byte(s)), Recipient: f.mailbox(1), ExpiresAt: f.now.Unix() + 300, Payload: base64.StdEncoding.EncodeToString([]byte(s))}
}
func jsonBody(v any) []byte { b, _ := json.Marshal(v); return b }
func (f *fixture) request(i int, method, path string, body []byte) *http.Request {
	f.t.Helper()
	req, err := http.NewRequest(method, f.s.URL+path, bytes.NewReader(body))
	if err != nil {
		f.t.Fatal(err)
	}
	nonce := make([]byte, 16)
	rand.Read(nonce)
	stamp := strconv.FormatInt(f.now.Unix(), 10)
	n := hex.EncodeToString(nonce)
	req.Header.Set("X-TorX-Key", base64.StdEncoding.EncodeToString(f.keys[i].Public().(ed25519.PublicKey)))
	req.Header.Set("X-TorX-Time", stamp)
	req.Header.Set("X-TorX-Nonce", n)
	req.Header.Set("X-TorX-Signature", base64.StdEncoding.EncodeToString(ed25519.Sign(f.keys[i], canonical(f.cfg.ServerID, method, path, stamp, n, body))))
	return req
}
func (f *fixture) do(req *http.Request) (int, []byte) {
	f.t.Helper()
	res, err := f.s.Client().Do(req)
	if err != nil {
		f.t.Fatal(err)
	}
	defer res.Body.Close()
	b, err := io.ReadAll(res.Body)
	if err != nil {
		f.t.Fatal(err)
	}
	return res.StatusCode, b
}
func (f *fixture) expect(req *http.Request, want int) []byte {
	f.t.Helper()
	got, b := f.do(req)
	if got != want {
		f.t.Fatalf("%s %s status %d want %d: %s", req.Method, req.URL.Path, got, want, b)
	}
	return b
}
func (f *fixture) get(i int) []Message {
	f.t.Helper()
	body := f.expect(f.request(i, "GET", "/v1/messages", nil), 200)
	var v struct {
		Messages []Message `json:"messages"`
	}
	if err := json.Unmarshal(body, &v); err != nil {
		f.t.Fatal(err)
	}
	return v.Messages
}

func TestSignedMailboxPersistenceAndOwnership(t *testing.T) {
	f := setup(t, nil)
	m := f.message("opaque ciphertext")
	f.expect(f.request(0, "GET", "/v1/health", nil), 200)
	f.expect(f.request(0, "POST", "/v1/messages", jsonBody(m)), 202)
	if len(f.get(0)) != 0 {
		t.Fatal("sender read another mailbox")
	}
	f.expect(f.request(0, "POST", "/v1/ack", jsonBody(map[string]any{"ids": []string{m.ID}})), 200)
	f.restart()
	got := f.get(1)
	if len(got) != 1 || got[0] != m {
		t.Fatalf("message not durable: %v", got)
	}
	f.expect(f.request(1, "POST", "/v1/ack", jsonBody(map[string]any{"ids": []string{m.ID}})), 200)
	f.restart()
	f.expect(f.request(0, "POST", "/v1/messages", jsonBody(m)), 200)
	if len(f.get(1)) != 0 {
		t.Fatal("ACK tombstone lost on restart")
	}
	m.ExpiresAt++
	f.expect(f.request(0, "POST", "/v1/messages", jsonBody(m)), 200)
	m.ExpiresAt--
	f.expect(f.request(1, "POST", "/v1/messages", jsonBody(m)), 409)
}
func TestAuthenticationRejectsForgeryAndMalformedRequests(t *testing.T) {
	cases := []struct {
		name   string
		modify func(*fixture, *http.Request)
		status int
	}{
		{"unenrolled", func(f *fixture, r *http.Request) {
			r.Header.Set("X-TorX-Key", base64.StdEncoding.EncodeToString(f.keys[2].Public().(ed25519.PublicKey)))
		}, 401},
		{"forged identity", func(f *fixture, r *http.Request) { r.Header.Set("X-TorX-Key", f.cfg.PublicKeys[1]) }, 401},
		{"stale", func(f *fixture, r *http.Request) { r.Header.Set("X-TorX-Time", strconv.FormatInt(f.now.Unix()-61, 10)) }, 401},
		{"future", func(f *fixture, r *http.Request) { r.Header.Set("X-TorX-Time", strconv.FormatInt(f.now.Unix()+61, 10)) }, 401},
		{"noncanonical time", func(f *fixture, r *http.Request) { r.Header.Set("X-TorX-Time", "0"+r.Header.Get("X-TorX-Time")) }, 401},
		{"duplicate header", func(f *fixture, r *http.Request) { r.Header.Add("X-TorX-Key", f.cfg.PublicKeys[0]) }, 401},
		{"bad nonce", func(f *fixture, r *http.Request) { r.Header.Set("X-TorX-Nonce", strings.Repeat("A", 32)) }, 401},
		{"wrong server", func(f *fixture, r *http.Request) {
			r.Header.Set("X-TorX-Signature", base64.StdEncoding.EncodeToString(ed25519.Sign(f.keys[0], canonical(strings.Repeat("b", 64), r.Method, r.URL.Path, r.Header.Get("X-TorX-Time"), r.Header.Get("X-TorX-Nonce"), nil))))
		}, 401},
		{"query", func(f *fixture, r *http.Request) { r.URL.RawQuery = "recipient=" + f.mailbox(1) }, 400},
		{"empty query", func(f *fixture, r *http.Request) { r.URL.ForceQuery = true }, 400},
	}
	for _, tt := range cases {
		t.Run(tt.name, func(t *testing.T) {
			f := setup(t, nil)
			r := f.request(0, "GET", "/v1/messages", nil)
			tt.modify(f, r)
			f.expect(r, tt.status)
		})
	}
	f := setup(t, nil)
	for _, method := range []string{"GET", "POST"} {
		f.expect(f.request(2, method, "/v1/messages", nil), 401)
	}
	m := f.message("signed ciphertext")
	r := f.request(0, "POST", "/v1/messages", jsonBody(m))
	m.Payload = base64.StdEncoding.EncodeToString([]byte("changed ciphertext"))
	changed := jsonBody(m)
	r.Body = io.NopCloser(bytes.NewReader(changed))
	r.ContentLength = int64(len(changed))
	f.expect(r, 401)
}
func TestReplayPersistsAcrossRestartAndFullSkewWindow(t *testing.T) {
	f := setup(t, nil)
	f.now = f.now.Add(60 * time.Second)
	r := f.request(0, "GET", "/v1/health", nil)
	f.now = f.now.Add(-60 * time.Second)
	saved := r.Header.Clone()
	f.expect(r, 200)
	f.restart()
	f.now = f.now.Add(119 * time.Second)
	replay := f.request(0, "GET", "/v1/health", nil)
	replay.Header = saved
	f.expect(replay, 401)
	f.now = f.now.Add(2 * time.Second)
	replay = f.request(0, "GET", "/v1/health", nil)
	replay.Header = saved
	f.expect(replay, 401)
}
func TestLeasesAvoidPoisonHeadOfLineAndSurviveRestart(t *testing.T) {
	f := setup(t, nil)
	for i := 0; i < 17; i++ {
		m := f.message(strconv.Itoa(i))
		f.expect(f.request(0, "POST", "/v1/messages", jsonBody(m)), 202)
	}
	first := f.get(1)
	if len(first) != 16 {
		t.Fatalf("batch length %d", len(first))
	}
	f.restart()
	second := f.get(1)
	if len(second) != 1 {
		t.Fatalf("next batch length %d", len(second))
	}
	if len(f.get(1)) != 0 {
		t.Fatal("lease not respected")
	}
	f.now = f.now.Add(31 * time.Second)
	if len(f.get(1)) != 16 {
		t.Fatal("unacked payload not retried")
	}
}
func TestExpiryCountAndByteQuotas(t *testing.T) {
	for _, scope := range []string{"global", "mailbox", "sender"} {
		t.Run(scope+" count", func(t *testing.T) {
			f := setup(t, func(c *Config) {
				switch scope {
				case "global":
					c.GlobalMessages = 1
					c.MailboxMessages = 1
					c.SenderMessages = 1
				case "mailbox":
					c.MailboxMessages = 1
				case "sender":
					c.SenderMessages = 1
				}
			})
			m := f.message("one")
			f.expect(f.request(0, "POST", "/v1/messages", jsonBody(m)), 202)
			f.expect(f.request(1, "POST", "/v1/ack", jsonBody(map[string]any{"ids": []string{m.ID}})), 200)
			f.expect(f.request(0, "POST", "/v1/messages", jsonBody(f.message("two"))), 429)
			f.now = f.now.Add(301 * time.Second)
			f.expect(f.request(0, "POST", "/v1/messages", jsonBody(f.message("two"))), 202)
		})
		t.Run(scope+" bytes", func(t *testing.T) {
			f := setup(t, func(c *Config) {
				switch scope {
				case "global":
					c.GlobalBytes = 3
					c.MailboxBytes = 3
					c.SenderBytes = 3
				case "mailbox":
					c.MailboxBytes = 3
				case "sender":
					c.SenderBytes = 3
				}
			})
			f.expect(f.request(0, "POST", "/v1/messages", jsonBody(f.message("one"))), 202)
			f.expect(f.request(0, "POST", "/v1/messages", jsonBody(f.message("two"))), 429)
		})
	}
	f := setup(t, nil)
	m := f.message("expired")
	m.ExpiresAt = f.now.Unix()
	f.expect(f.request(0, "POST", "/v1/messages", jsonBody(m)), 400)
	m.ExpiresAt = f.now.Unix() + 86401
	f.expect(f.request(0, "POST", "/v1/messages", jsonBody(m)), 202)
	clamped := f.get(1)
	if len(clamped) != 1 || clamped[0].ExpiresAt != f.now.Unix()+86400 {
		t.Fatal("retention clamp failed")
	}
	f.expect(f.request(1, "POST", "/v1/ack", jsonBody(map[string]any{"ids": []string{m.ID}})), 200)
	m = f.message("stored")
	f.expect(f.request(0, "POST", "/v1/messages", jsonBody(m)), 202)
	f.now = f.now.Add(301 * time.Second)
	if len(f.get(1)) != 0 {
		t.Fatal("expired message returned")
	}
}
func TestPayloadValidationAndLimits(t *testing.T) {
	f := setup(t, nil)
	m := f.message(strings.Repeat("x", maxPayload))
	f.expect(f.request(0, "POST", "/v1/messages", jsonBody(m)), 202)
	m = f.message(strings.Repeat("x", maxPayload+1))
	f.expect(f.request(0, "POST", "/v1/messages", jsonBody(m)), 400)
	m = f.message("bad digest")
	m.ID = strings.Repeat("0", 64)
	f.expect(f.request(0, "POST", "/v1/messages", jsonBody(m)), 400)
	m = f.message("unknown recipient")
	m.Recipient = f.mailbox(2)
	f.expect(f.request(0, "POST", "/v1/messages", jsonBody(m)), 400)
	m = f.message("canonical b64")
	m.Payload += "\n"
	f.expect(f.request(0, "POST", "/v1/messages", jsonBody(m)), 400)
	f.expect(f.request(0, "POST", "/v1/messages", []byte(strings.Repeat("x", maxBody+1))), 413)
	f.expect(f.request(0, "POST", "/v1/ack", []byte(`{"ids":[],"recipient":"ignored"}`)), 400)
	f.expect(f.request(0, "POST", "/v1/ack", []byte(`{"ids":[]} {}`)), 400)
}
func TestConcurrentDuplicateSingleDurableRecord(t *testing.T) {
	f := setup(t, nil)
	m := f.message("same envelope")
	var wg sync.WaitGroup
	statuses := make(chan int, 8)
	for i := 0; i < 8; i++ {
		req := f.request(0, "POST", "/v1/messages", jsonBody(m))
		wg.Add(1)
		go func() { defer wg.Done(); status, _ := f.do(req); statuses <- status }()
	}
	wg.Wait()
	close(statuses)
	created := 0
	for s := range statuses {
		if s == 202 {
			created++
		} else if s != 200 {
			t.Fatalf("concurrent status %d", s)
		}
	}
	if created != 1 {
		t.Fatalf("created %d records", created)
	}
	f.restart()
	if len(f.get(1)) != 1 {
		t.Fatal("concurrent duplicate stored twice")
	}
}
func TestRateLimitsAndRevocation(t *testing.T) {
	f := setup(t, nil)
	for i := 0; i < 20; i++ {
		f.expect(f.request(0, "GET", "/v1/health", nil), 200)
	}
	f.expect(f.request(0, "GET", "/v1/health", nil), 429)
	f.now = f.now.Add(time.Second)
	f.expect(f.request(0, "GET", "/v1/health", nil), 200)
	f.cfg.PublicKeys = f.cfg.PublicKeys[1:]
	f.restart()
	f.expect(f.request(0, "GET", "/v1/health", nil), 401)
	for i := 0; i < 99; i++ {
		f.expect(f.request(2, "GET", "/v1/health", nil), 401)
	}
	f.expect(f.request(2, "GET", "/v1/health", nil), 429)
}
func TestConfigRejectsUnboundedOrAmbiguousValues(t *testing.T) {
	f := setup(t, nil)
	for _, change := range []func(*Config){func(c *Config) { c.RetentionSeconds = 86401 }, func(c *Config) { c.GlobalBytes = 1 << 40 }, func(c *Config) { c.ServerID = strings.Repeat("A", 64) }, func(c *Config) { c.PublicKeys = append(c.PublicKeys, c.PublicKeys[0]) }, func(c *Config) { c.PublicKeys = []string{"AAAA"} }} {
		c := f.cfg
		change(&c)
		if _, err := c.validate(); err == nil {
			t.Fatal("invalid config accepted")
		}
	}
}

func TestTLSVersions(t *testing.T) {
	f := setup(t, nil)
	for _, version := range []uint16{tls.VersionTLS12, tls.VersionTLS13} {
		client := f.s.Client()
		transport := client.Transport.(*http.Transport).Clone()
		transport.TLSClientConfig.MinVersion = version
		transport.TLSClientConfig.MaxVersion = version
		client = &http.Client{Transport: transport, Timeout: 5 * time.Second}
		res, err := client.Do(f.request(0, "GET", "/v1/health", nil))
		if err != nil {
			t.Fatal(err)
		}
		res.Body.Close()
		transport.CloseIdleConnections()
		if res.StatusCode != 200 || res.TLS.Version != version {
			t.Fatal("TLS version negotiation failed")
		}
	}
	transport := f.s.Client().Transport.(*http.Transport).Clone()
	transport.TLSClientConfig.MinVersion = tls.VersionTLS11
	transport.TLSClientConfig.MaxVersion = tls.VersionTLS11
	client := &http.Client{Transport: transport, Timeout: 5 * time.Second}
	res, err := client.Do(f.request(0, "GET", "/v1/health", nil))
	if err == nil {
		res.Body.Close()
		t.Fatal("obsolete TLS accepted")
	}
	transport.CloseIdleConnections()
}

func TestRetryNewExpiryPreservesOriginalDeadline(t *testing.T) {
	f := setup(t, nil)
	m := f.message("retry stable identity")
	originalExpiry := m.ExpiresAt
	f.expect(f.request(0, "POST", "/v1/messages", jsonBody(m)), 202)
	f.now = f.now.Add(10 * time.Second)
	m.ExpiresAt += 10
	f.expect(f.request(0, "POST", "/v1/messages", jsonBody(m)), 200)
	got := f.get(1)
	if len(got) != 1 || got[0].ExpiresAt != originalExpiry {
		t.Fatal("retry extended expiry")
	}
	f.expect(f.request(1, "POST", "/v1/ack", jsonBody(map[string]any{"ids": []string{m.ID}})), 200)
	f.restart()
	f.now = f.now.Add(time.Second)
	m.ExpiresAt++
	f.expect(f.request(0, "POST", "/v1/messages", jsonBody(m)), 200)
	var storedExpiry int64
	if err := f.r.db.QueryRow("SELECT expires FROM messages WHERE recipient=? AND id=?", m.Recipient, m.ID).Scan(&storedExpiry); err != nil || storedExpiry != originalExpiry {
		t.Fatal("tombstone expiry changed", err)
	}
	if len(f.get(1)) != 0 {
		t.Fatal("retry resurrected ACKed message")
	}
}

func TestIdleRetentionSweepRemovesExpiredData(t *testing.T) {
	f := setup(t, nil)
	f.expect(f.request(0, "POST", "/v1/messages", jsonBody(f.message("expire during idle"))), 202)
	f.now = f.now.Add(301 * time.Second)
	if err := f.r.prune(context.Background()); err != nil {
		t.Fatal(err)
	}
	for _, table := range []string{"messages", "nonces"} {
		var n int
		if err := f.r.db.QueryRow("SELECT COUNT(*) FROM " + table).Scan(&n); err != nil || n != 0 {
			t.Fatal("idle retention failure", table, n, err)
		}
	}
}

func TestForgedRequestsCannotDrainVictimRateBudget(t *testing.T) {
	f := setup(t, nil)
	for i := 0; i < 25; i++ {
		req := f.request(2, "GET", "/v1/health", nil)
		req.Header.Set("X-TorX-Key", f.cfg.PublicKeys[0])
		f.expect(req, 401)
	}
	// Forged traffic consumes only the global budget; victim retains its full burst.
	for i := 0; i < 20; i++ {
		f.expect(f.request(0, "GET", "/v1/health", nil), 200)
	}
	f.expect(f.request(0, "GET", "/v1/health", nil), 429)
}

func TestRetrievalByteBudgetAndUnleasedProgress(t *testing.T) {
	cases := []struct {
		name    string
		sizes   []int
		batches []int
	}{
		{"sixteen KiB", []int{16384, 16384, 16384, 16384, 16384}, []int{2, 2, 1}},
		{"maximum frames", []int{65536, 65536, 65536}, []int{1, 1, 1}},
		{"mixed sizes", []int{65536, 16384, 16384, 65536}, []int{1, 2, 1}},
	}
	for _, tt := range cases {
		t.Run(tt.name, func(t *testing.T) {
			f := setup(t, nil)
			wantIDs := []string{}
			for i, size := range tt.sizes {
				m := f.message(strings.Repeat(string(rune('a'+i)), size))
				m.ExpiresAt += int64(i)
				wantIDs = append(wantIDs, m.ID)
				f.expect(f.request(0, "POST", "/v1/messages", jsonBody(m)), 202)
			}
			seen := 0
			for _, wantCount := range tt.batches {
				batch := f.get(1)
				if len(batch) != wantCount {
					t.Fatalf("batch length %d want %d", len(batch), wantCount)
				}
				encoded := 0
				for _, m := range batch {
					if m.ID != wantIDs[seen] {
						t.Fatal("unleased record skipped or leased record repeated")
					}
					seen++
					encoded += len(m.Payload)
				}
				if encoded > 64*1024 && len(batch) != 1 {
					t.Fatal("aggregate base64 budget exceeded")
				}
				var leased int
				if err := f.r.db.QueryRow("SELECT COUNT(*) FROM messages WHERE leased_until>?", f.now.Unix()).Scan(&leased); err != nil || leased != seen {
					t.Fatal("unreturned records were leased", leased, seen, err)
				}
			}
			if seen != len(tt.sizes) || len(f.get(1)) != 0 {
				t.Fatal("retrieval did not exhaust exactly the submitted frames")
			}
		})
	}
}
