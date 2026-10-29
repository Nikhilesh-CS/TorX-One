package main

import (
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/pem"
	"math/big"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"testing"
	"time"
)

func certificateForHost(t *testing.T, host string) (string, string, []byte) {
	t.Helper()
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	template := &x509.Certificate{SerialNumber: big.NewInt(time.Now().UnixNano()), Subject: pkix.Name{CommonName: host}, DNSNames: []string{host}, NotBefore: time.Now().Add(-time.Minute), NotAfter: time.Now().Add(time.Hour), KeyUsage: x509.KeyUsageDigitalSignature, ExtKeyUsage: []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth}}
	der, err := x509.CreateCertificate(rand.Reader, template, template, &key.PublicKey, key)
	if err != nil {
		t.Fatal(err)
	}
	keyBytes, err := x509.MarshalECPrivateKey(key)
	if err != nil {
		t.Fatal(err)
	}
	dir := t.TempDir()
	certPath := filepath.Join(dir, "server.crt")
	keyPath := filepath.Join(dir, "server.key")
	if err := os.WriteFile(certPath, pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: der}), 0600); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(keyPath, pem.EncodeToMemory(&pem.Block{Type: "EC PRIVATE KEY", Bytes: keyBytes}), 0600); err != nil {
		t.Fatal(err)
	}
	return certPath, keyPath, der
}

func TestDirectTLSKeepsOriginalPinnedCertificateDuringCutover(t *testing.T) {
	oldHost := "old-relay.example.onion"
	newHost := "laptop.example.ts.net"
	oldCert, oldKey, oldDER := certificateForHost(t, oldHost)
	directCert, directKey, directDER := certificateForHost(t, newHost)
	cfg := Config{TLSCert: oldCert, TLSKey: oldKey, DirectTLSCert: directCert, DirectTLSKey: directKey}
	policy, err := loadRelayTLSConfig(cfg)
	if err != nil {
		t.Fatal(err)
	}
	listener, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	srv := &http.Server{TLSConfig: policy, Handler: http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { w.WriteHeader(401) })}
	done := make(chan error, 1)
	go func() { done <- srv.ServeTLS(listener, "", "") }()
	t.Cleanup(func() { srv.Close(); <-done })
	roots := x509.NewCertPool()
	for _, der := range [][]byte{oldDER, directDER} {
		cert, err := x509.ParseCertificate(der)
		if err != nil {
			t.Fatal(err)
		}
		roots.AddCert(cert)
	}
	for _, tc := range []struct {
		host string
		der  []byte
	}{{oldHost, oldDER}, {newHost, directDER}} {
		client, err := tls.DialWithDialer(&net.Dialer{Timeout: time.Second * 5}, "tcp", listener.Addr().String(), &tls.Config{RootCAs: roots, ServerName: tc.host, MinVersion: tls.VersionTLS12})
		if err != nil {
			t.Fatal(tc.host, err)
		}
		if digest(client.ConnectionState().PeerCertificates[0].Raw) != digest(tc.der) {
			t.Fatal("wrong certificate selected")
		}
		client.Close()
	}
	client, err := tls.DialWithDialer(&net.Dialer{Timeout: time.Second * 5}, "tcp", listener.Addr().String(), &tls.Config{RootCAs: roots, ServerName: "wrong.example", MinVersion: tls.VersionTLS12})
	if err == nil {
		client.Close()
		t.Fatal("hostname verification was bypassed")
	}
	cfg.DirectTLSKey = ""
	if _, err := loadRelayTLSConfig(cfg); err == nil {
		t.Fatal("partial direct TLS configuration accepted")
	}
}
