package main

import (
	"context"
	"crypto/tls"
	"errors"
	"flag"
	"io"
	"log"
	"log/slog"
	"net"
	"net/http"
	"os"
	"os/signal"
	"sync"
	"syscall"
	"time"
)

type limitedListener struct {
	net.Listener
	slots chan struct{}
}
type limitedConn struct {
	net.Conn
	once    sync.Once
	release func()
}

func relayTLSConfig() *tls.Config {
	return &tls.Config{MinVersion: tls.VersionTLS12, CipherSuites: []uint16{
		tls.TLS_ECDHE_ECDSA_WITH_AES_128_GCM_SHA256, tls.TLS_ECDHE_ECDSA_WITH_AES_256_GCM_SHA384,
		tls.TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256, tls.TLS_ECDHE_RSA_WITH_AES_256_GCM_SHA384,
		tls.TLS_ECDHE_ECDSA_WITH_CHACHA20_POLY1305_SHA256, tls.TLS_ECDHE_RSA_WITH_CHACHA20_POLY1305_SHA256,
	}}
}

// Keep the original certificate during cutover so older clients can still connect.
// Go selects the matching certificate by the requested TLS SNI hostname.
func loadRelayTLSConfig(c Config) (*tls.Config, error) {
	policy := relayTLSConfig()
	original, err := tls.LoadX509KeyPair(c.TLSCert, c.TLSKey)
	if err != nil {
		return nil, err
	}
	policy.Certificates = []tls.Certificate{original}
	if c.DirectTLSCert != "" || c.DirectTLSKey != "" {
		direct, err := tls.LoadX509KeyPair(c.DirectTLSCert, c.DirectTLSKey)
		if err != nil {
			return nil, err
		}
		policy.Certificates = append(policy.Certificates, direct)
	}
	return policy, nil
}

func (c *limitedConn) Close() error { err := c.Conn.Close(); c.once.Do(c.release); return err }
func (l *limitedListener) Accept() (net.Conn, error) {
	// Bound established connections including clients that never finish headers/TLS.
	for {
		c, err := l.Listener.Accept()
		if err != nil {
			return nil, err
		}
		select {
		case l.slots <- struct{}{}:
			return &limitedConn{Conn: c, release: func() { <-l.slots }}, nil
		default:
			c.Close()
		}
	}
}
func main() {
	slog.SetDefault(slog.New(slog.NewJSONHandler(os.Stdout, nil)))
	path := flag.String("config", "/etc/torx-relay/config.json", "configuration file")
	flag.Parse()
	c, err := readConfig(*path)
	if err != nil || c.TLSCert == "" || c.TLSKey == "" {
		slog.Error("invalid configuration")
		os.Exit(1)
	}
	tlsPolicy, err := loadRelayTLSConfig(c)
	if err != nil {
		slog.Error("TLS certificate configuration failed")
		os.Exit(1)
	}
	r, err := OpenRelay(c)
	if err != nil {
		slog.Error("storage initialization failed")
		os.Exit(1)
	}
	defer r.Close()
	listener, err := net.Listen("tcp", c.Listen)
	if err != nil {
		slog.Error("listen failed")
		os.Exit(1)
	}
	srv := &http.Server{Handler: r, ErrorLog: log.New(io.Discard, "", 0), ReadHeaderTimeout: 5 * time.Second, ReadTimeout: 10 * time.Second, WriteTimeout: 15 * time.Second, IdleTimeout: 30 * time.Second, MaxHeaderBytes: 8192, TLSConfig: tlsPolicy, TLSNextProto: map[string]func(*http.Server, *tls.Conn, http.Handler){}}
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	done := make(chan struct{})
	go func() {
		defer close(done)
		ticker := time.NewTicker(time.Minute)
		defer ticker.Stop()
		for {
			select {
			case <-ctx.Done():
				return
			case <-ticker.C:
				sweep, cancel := context.WithTimeout(ctx, 8*time.Second)
				if r.prune(sweep) != nil {
					slog.Warn("retention sweep failed")
				}
				cancel()
			}
		}
	}()
	go func() {
		<-ctx.Done()
		shutdown, cancel := context.WithTimeout(context.Background(), 15*time.Second)
		defer cancel()
		_ = srv.Shutdown(shutdown)
	}()
	slog.Info("private relay starting", "listen", c.Listen)
	err = srv.ServeTLS(&limitedListener{Listener: listener, slots: make(chan struct{}, 64)}, "", "")
	if err != nil && !errors.Is(err, http.ErrServerClosed) {
		slog.Error("HTTPS service failed")
		stop()
		<-done
		os.Exit(1)
	}
	stop()
	<-done
	slog.Info("private relay stopped")
}
