package main

import (
	"crypto/ed25519"
	"encoding/base64"
	"strings"
	"testing"
)

func TestOpenMembershipSignedOfflineDeliveryAndRestart(t *testing.T) {
	f := setup(t, func(c *Config) { c.OpenRegistration = true; c.PublicKeys = nil })
	m := f.message("opaque auto-member frame")
	// Recipient has never contacted or been registered with this server.
	f.expect(f.request(2, "POST", "/v1/messages", jsonBody(m)), 202)
	if len(f.get(0)) != 0 {
		t.Fatal("another identity read the mailbox")
	}
	req := f.request(1, "GET", "/v1/messages", nil)
	f.expect(req, 200)
	f.restart()
	req.URL.Host = strings.TrimPrefix(f.s.URL, "https://")
	f.expect(req, 401) // Nonces remain durable for newly joined identities too.
	f.now = f.now.Add(31 * 1000000000)
	if got := f.get(1); len(got) != 1 || got[0] != m {
		t.Fatalf("lost offline message: %v", got)
	}
	f.expect(f.request(1, "POST", "/v1/ack", jsonBody(map[string]any{"ids": []string{m.ID}})), 200)
	f.restart()
	if len(f.get(1)) != 0 {
		t.Fatal("ACK not durable")
	}
}
func TestOpenMembershipRejectsForgedIdentityAndInvalidRecipient(t *testing.T) {
	f := setup(t, func(c *Config) { c.OpenRegistration = true; c.PublicKeys = nil })
	req := f.request(2, "GET", "/v1/messages", nil)
	req.Header.Set("X-TorX-Key", base64.StdEncoding.EncodeToString(f.keys[0].Public().(ed25519.PublicKey)))
	f.expect(req, 401)
	req = f.request(2, "GET", "/v1/messages", nil)
	req.Header.Set("X-TorX-Key", base64.StdEncoding.EncodeToString([]byte{1}))
	f.expect(req, 401)
	m := f.message("opaque")
	m.Recipient = "unknown"
	f.expect(f.request(2, "POST", "/v1/messages", jsonBody(m)), 400)
	f.expect(f.request(2, "GET", "/v1/messages", nil), 200)
}
func TestOpenMembershipBoundsIdentityLimiter(t *testing.T) {
	f := setup(t, func(c *Config) { c.OpenRegistration = true; c.PublicKeys = nil })
	for i := 0; i < 4096; i++ {
		f.r.clients[strings.Repeat("x", i+1)] = &bucket{at: f.now, tokens: 20}
	}
	f.expect(f.request(2, "GET", "/v1/health", nil), 429)
	if len(f.r.clients) != 4096 {
		t.Fatal("limiter grew past cap")
	}
	for _, b := range f.r.clients {
		b.at = f.now.Add(-6 * 60 * 1000000000)
	}
	f.expect(f.request(2, "GET", "/v1/health", nil), 200)
}

func TestOpenMembershipHonorsRevocation(t *testing.T) {
	f := setup(t, func(c *Config) { c.OpenRegistration = true; c.BlockedPublicKeys = []string{c.PublicKeys[0]} })
	f.expect(f.request(0, "GET", "/v1/health", nil), 401)
	f.expect(f.request(2, "GET", "/v1/health", nil), 200)
}
