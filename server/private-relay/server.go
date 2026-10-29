package main

import (
	"bytes"
	"context"
	"crypto/ed25519"
	"database/sql"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"strconv"
	"sync"
	"time"

	_ "modernc.org/sqlite"
)

type Message struct {
	ID        string `json:"id"`
	Recipient string `json:"recipient"`
	ExpiresAt int64  `json:"expiresAt"`
	Payload   string `json:"payload"`
}
type bucket struct {
	tokens float64
	at     time.Time
}

func (b *bucket) allow(now time.Time, rate, burst float64) bool {
	if b.at.IsZero() {
		b.tokens = burst
	} else {
		b.tokens += now.Sub(b.at).Seconds() * rate
		if b.tokens > burst {
			b.tokens = burst
		}
	}
	b.at = now
	if b.tokens < 1 {
		return false
	}
	b.tokens--
	return true
}

type Relay struct {
	cfg        Config
	keys       map[string]string
	recipients map[string]bool
	db         *sql.DB
	now        func() time.Time
	sem        chan struct{}
	rateMu     sync.Mutex
	global     bucket
	clients    map[string]*bucket
}

func OpenRelay(c Config) (*Relay, error) {
	c.defaults()
	keys, err := c.validate()
	if err != nil {
		return nil, err
	}
	if err = os.MkdirAll(filepath.Dir(c.StorePath), 0700); err != nil {
		return nil, err
	}
	// Create with private mode before SQLite opens it. Production systemd also uses UMask=0077.
	f, err := os.OpenFile(c.StorePath, os.O_CREATE|os.O_RDWR, 0600)
	if err != nil {
		return nil, err
	}
	f.Close()
	db, err := sql.Open("sqlite", c.StorePath)
	if err != nil {
		return nil, err
	}
	db.SetMaxOpenConns(1)
	_, err = db.Exec(`PRAGMA journal_mode=DELETE; PRAGMA synchronous=FULL; PRAGMA busy_timeout=5000; PRAGMA max_page_count=65536;
 CREATE TABLE IF NOT EXISTS nonces (identity TEXT NOT NULL, nonce TEXT NOT NULL, expires INTEGER NOT NULL, PRIMARY KEY(identity,nonce));
 CREATE INDEX IF NOT EXISTS nonce_expiry ON nonces(expires);
 CREATE TABLE IF NOT EXISTS messages (recipient TEXT NOT NULL, id TEXT NOT NULL, sender TEXT NOT NULL, expires INTEGER NOT NULL, payload TEXT, size INTEGER NOT NULL, leased_until INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(recipient,id));
 CREATE INDEX IF NOT EXISTS message_expiry ON messages(expires);
 CREATE INDEX IF NOT EXISTS message_sender ON messages(sender);`)
	if err != nil {
		db.Close()
		return nil, err
	}
	r := &Relay{cfg: c, keys: keys, recipients: map[string]bool{}, db: db, now: time.Now, sem: make(chan struct{}, 16), clients: map[string]*bucket{}}
	for _, v := range keys {
		r.recipients[v] = true
	}
	return r, nil
}
func (r *Relay) Close() error { return r.db.Close() }
func fail(w http.ResponseWriter, status int) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	io.WriteString(w, `{"error":"request rejected"}`)
}
func respond(w http.ResponseWriter, status int, v any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(v)
}
func canonical(server, method, path, stamp, nonce string, body []byte) []byte {
	return []byte("TORX-RELAY-V1\n" + server + "\n" + method + "\n" + path + "\n" + stamp + "\n" + nonce + "\n" + digest(body))
}
func oneHeader(h http.Header, k string) string {
	v := h.Values(k)
	if len(v) != 1 {
		return ""
	}
	return v[0]
}
func (r *Relay) ServeHTTP(w http.ResponseWriter, req *http.Request) {
	w.Header().Set("Cache-Control", "no-store")
	w.Header().Set("X-Content-Type-Options", "nosniff")
	select {
	case r.sem <- struct{}{}:
		defer func() { <-r.sem }()
	default:
		fail(w, 503)
		return
	}
	now := r.now()
	r.rateMu.Lock()
	allowed := r.global.allow(now, 40, 100)
	r.rateMu.Unlock()
	if !allowed {
		fail(w, 429)
		return
	}
	if req.URL.RawQuery != "" || req.URL.ForceQuery || req.URL.RawPath != "" || req.RequestURI != req.URL.Path {
		fail(w, 400)
		return
	}
	if !(req.Method == "GET" && (req.URL.Path == "/v1/health" || req.URL.Path == "/v1/messages") || req.Method == "POST" && (req.URL.Path == "/v1/messages" || req.URL.Path == "/v1/ack")) {
		fail(w, 404)
		return
	}
	k := oneHeader(req.Header, "X-TorX-Key")
	pub, keyErr := decode64(k)
	if keyErr != nil || len(pub) != ed25519.PublicKeySize {
		fail(w, 401)
		return
	}
	for _, blocked := range r.cfg.BlockedPublicKeys {
		if k == blocked {
			fail(w, 401)
			return
		}
	}
	who, ok := r.keys[k]
	if !ok && !r.cfg.OpenRegistration {
		fail(w, 401)
		return
	}
	// Open membership proves possession every time, without a second identity or enrollment secret.
	if !ok {
		who = digest(pub)
	}
	stamp := oneHeader(req.Header, "X-TorX-Time")
	ts, err := strconv.ParseInt(stamp, 10, 64)
	nonce := oneHeader(req.Header, "X-TorX-Nonce")
	if err != nil || strconv.FormatInt(ts, 10) != stamp || ts < now.Unix()-60 || ts > now.Unix()+60 || !isHex(nonce, 32) {
		fail(w, 401)
		return
	}
	sig, err := decode64(oneHeader(req.Header, "X-TorX-Signature"))
	if err != nil || len(sig) != ed25519.SignatureSize {
		fail(w, 401)
		return
	}
	req.Body = http.MaxBytesReader(w, req.Body, maxBody)
	body, err := io.ReadAll(req.Body)
	if err != nil {
		fail(w, 413)
		return
	}
	if req.Method == "GET" && len(body) != 0 {
		fail(w, 400)
		return
	}
	if !ed25519.Verify(pub, canonical(r.cfg.ServerID, req.Method, req.URL.Path, stamp, nonce, body), sig) {
		fail(w, 401)
		return
	}
	// Charge identity quota only after proving possession of its signing key.
	r.rateMu.Lock()
	b := r.clients[k]
	if b == nil {
		// Bound memory even when attackers generate valid disposable identities.
		if len(r.clients) >= 4096 {
			for key, old := range r.clients {
				if now.Sub(old.at) > 5*time.Minute {
					delete(r.clients, key)
				}
			}
			if len(r.clients) >= 4096 {
				r.rateMu.Unlock()
				fail(w, 429)
				return
			}
		}
		b = &bucket{}
		r.clients[k] = b
	}
	allowed = b.allow(now, 4, 20)
	r.rateMu.Unlock()
	if !allowed {
		fail(w, 429)
		return
	}
	ctx, cancel := context.WithTimeout(req.Context(), 8*time.Second)
	defer cancel()
	tx, err := r.db.BeginTx(ctx, nil)
	if err != nil {
		fail(w, 503)
		return
	}
	defer tx.Rollback()
	// A future-dated request remains valid for 120 seconds after first receipt.
	// Keep its nonce until timestamp+61, not merely receipt+60.
	if _, err = tx.ExecContext(ctx, "DELETE FROM nonces WHERE expires < ?", now.Unix()); err != nil {
		fail(w, 503)
		return
	}
	if _, err = tx.ExecContext(ctx, "INSERT INTO nonces(identity,nonce,expires) VALUES(?,?,?)", who, nonce, ts+61); err != nil {
		fail(w, 401)
		return
	}
	if _, err = tx.ExecContext(ctx, "DELETE FROM messages WHERE expires <= ?", now.Unix()); err != nil {
		fail(w, 503)
		return
	}
	// Persist authentication replay protection even when the application operation is rejected.
	if err = tx.Commit(); err != nil {
		fail(w, 503)
		return
	}
	switch req.Method + " " + req.URL.Path {
	case "GET /v1/health":
		respond(w, 200, map[string]string{"status": "ok"})
	case "POST /v1/messages":
		r.submit(ctx, w, who, body, now.Unix())
	case "GET /v1/messages":
		r.retrieve(ctx, w, who, now.Unix())
	case "POST /v1/ack":
		r.ack(ctx, w, who, body)
	}
}
func parse(body []byte, v any) error {
	d := json.NewDecoder(bytes.NewReader(body))
	d.DisallowUnknownFields()
	if err := d.Decode(v); err != nil {
		return err
	}
	var rest any
	if d.Decode(&rest) != io.EOF {
		return errors.New("trailing data")
	}
	return nil
}
func (r *Relay) submit(ctx context.Context, w http.ResponseWriter, who string, body []byte, now int64) {
	var m Message
	if parse(body, &m) != nil || !isHex(m.ID, 64) || !isHex(m.Recipient, 64) || (!r.cfg.OpenRegistration && !r.recipients[m.Recipient]) {
		fail(w, 400)
		return
	}
	data, err := decode64(m.Payload)
	if err != nil || len(data) == 0 || len(data) > maxPayload || digest(data) != m.ID {
		fail(w, 400)
		return
	}
	tx, err := r.db.BeginTx(ctx, nil)
	if err != nil {
		fail(w, 503)
		return
	}
	defer tx.Rollback()
	var sender string
	var expires int64
	err = tx.QueryRowContext(ctx, "SELECT sender,expires FROM messages WHERE recipient=? AND id=?", m.Recipient, m.ID).Scan(&sender, &expires)
	if err == nil {
		if sender != who {
			fail(w, 409)
			return
		}
		respond(w, 200, map[string]string{"status": "accepted"})
		return
	}
	if !errors.Is(err, sql.ErrNoRows) {
		fail(w, 503)
		return
	}
	// Retries retain the first accepted expiry, even if a client recomputes it.
	if m.ExpiresAt <= now {
		fail(w, 400)
		return
	}
	if m.ExpiresAt > now+r.cfg.RetentionSeconds {
		m.ExpiresAt = now + r.cfg.RetentionSeconds
	}
	// Counts include ACK tombstones; byte usage includes pending payload only.
	for _, q := range []struct {
		where string
		arg   []any
		count int
		size  int64
	}{
		{"", nil, r.cfg.GlobalMessages, r.cfg.GlobalBytes}, {" WHERE recipient=?", []any{m.Recipient}, r.cfg.MailboxMessages, r.cfg.MailboxBytes}, {" WHERE sender=?", []any{who}, r.cfg.SenderMessages, r.cfg.SenderBytes},
	} {
		var count int
		var size int64
		if err = tx.QueryRowContext(ctx, "SELECT COUNT(*),COALESCE(SUM(size),0) FROM messages"+q.where, q.arg...).Scan(&count, &size); err != nil {
			fail(w, 503)
			return
		}
		if count >= q.count || size+int64(len(data)) > q.size {
			fail(w, 429)
			return
		}
	}
	_, err = tx.ExecContext(ctx, "INSERT INTO messages(recipient,id,sender,expires,payload,size) VALUES(?,?,?,?,?,?)", m.Recipient, m.ID, who, m.ExpiresAt, m.Payload, len(data))
	if err != nil {
		fail(w, 503)
		return
	}
	if err = tx.Commit(); err != nil {
		fail(w, 503)
		return
	}
	respond(w, 202, map[string]string{"status": "accepted"})
}
func (r *Relay) retrieve(ctx context.Context, w http.ResponseWriter, who string, now int64) {
	tx, err := r.db.BeginTx(ctx, nil)
	if err != nil {
		fail(w, 503)
		return
	}
	defer tx.Rollback()
	rows, err := tx.QueryContext(ctx, "SELECT id,recipient,expires,payload FROM messages WHERE recipient=? AND payload IS NOT NULL AND expires>? AND leased_until<=? ORDER BY leased_until,expires,id LIMIT 16", who, now, now)
	if err != nil {
		fail(w, 503)
		return
	}
	messages := []Message{}
	encodedBytes := 0
	for rows.Next() {
		var m Message
		if rows.Scan(&m.ID, &m.Recipient, &m.ExpiresAt, &m.Payload) != nil {
			rows.Close()
			fail(w, 503)
			return
		}
		// Keep slow-link responses small, but never strand a maximum-size frame.
		// The first record is always allowed; only returned records are leased.
		if len(messages) > 0 && encodedBytes+len(m.Payload) > 64*1024 {
			break
		}
		encodedBytes += len(m.Payload)
		messages = append(messages, m)
	}
	err = rows.Err()
	rows.Close()
	if err != nil {
		fail(w, 503)
		return
	}
	for _, m := range messages {
		if _, err = tx.ExecContext(ctx, "UPDATE messages SET leased_until=? WHERE recipient=? AND id=?", now+30, who, m.ID); err != nil {
			fail(w, 503)
			return
		}
	}
	if err = tx.Commit(); err != nil {
		fail(w, 503)
		return
	}
	respond(w, 200, map[string]any{"messages": messages})
}
func (r *Relay) ack(ctx context.Context, w http.ResponseWriter, who string, body []byte) {
	var a struct {
		IDs []string `json:"ids"`
	}
	if parse(body, &a) != nil || len(a.IDs) == 0 || len(a.IDs) > 16 {
		fail(w, 400)
		return
	}
	for _, id := range a.IDs {
		if !isHex(id, 64) {
			fail(w, 400)
			return
		}
	}
	tx, err := r.db.BeginTx(ctx, nil)
	if err != nil {
		fail(w, 503)
		return
	}
	defer tx.Rollback()
	for _, id := range a.IDs {
		if _, err = tx.ExecContext(ctx, "UPDATE messages SET payload=NULL,size=0 WHERE recipient=? AND id=?", who, id); err != nil {
			fail(w, 503)
			return
		}
	}
	if err = tx.Commit(); err != nil {
		fail(w, 503)
		return
	}
	respond(w, 200, map[string]string{"status": "accepted"})
}
func (r *Relay) prune(ctx context.Context) error {
	_, err := r.db.ExecContext(ctx, "DELETE FROM messages WHERE expires<=?; DELETE FROM nonces WHERE expires<?", r.now().Unix(), r.now().Unix())
	if err != nil {
		return fmt.Errorf("retention sweep failed")
	}
	return nil
}
