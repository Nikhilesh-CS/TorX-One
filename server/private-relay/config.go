package main

import (
	"crypto/ed25519"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"io"
	"os"
)

const maxPayload = 64 * 1024
const maxBody = 90 * 1024

type Config struct {
	ServerID          string   `json:"serverId"`
	Listen            string   `json:"listen"`
	TLSCert           string   `json:"tlsCert"`
	TLSKey            string   `json:"tlsKey"`
	DirectTLSCert     string   `json:"directTlsCert,omitempty"`
	DirectTLSKey      string   `json:"directTlsKey,omitempty"`
	PublicKeys        []string `json:"publicKeys"`
	OpenRegistration  bool     `json:"openRegistration"`
	BlockedPublicKeys []string `json:"blockedPublicKeys"`
	StorePath         string   `json:"storePath"`
	RetentionSeconds  int64    `json:"retentionSeconds"`
	GlobalBytes       int64    `json:"globalBytes"`
	MailboxBytes      int64    `json:"mailboxBytes"`
	SenderBytes       int64    `json:"senderBytes"`
	GlobalMessages    int      `json:"globalMessages"`
	MailboxMessages   int      `json:"mailboxMessages"`
	SenderMessages    int      `json:"senderMessages"`
}

func (c *Config) defaults() {
	if c.Listen == "" {
		c.Listen = "127.0.0.1:8443"
	}
	if c.RetentionSeconds == 0 {
		c.RetentionSeconds = 86400
	}
	if c.GlobalBytes == 0 {
		c.GlobalBytes = 64 << 20
	}
	if c.MailboxBytes == 0 {
		c.MailboxBytes = 8 << 20
	}
	if c.SenderBytes == 0 {
		c.SenderBytes = 8 << 20
	}
	if c.GlobalMessages == 0 {
		c.GlobalMessages = 4096
	}
	if c.MailboxMessages == 0 {
		c.MailboxMessages = 256
	}
	if c.SenderMessages == 0 {
		c.SenderMessages = 256
	}
}

func isHex(s string, n int) bool {
	if len(s) != n {
		return false
	}
	for _, c := range s {
		if !(c >= '0' && c <= '9' || c >= 'a' && c <= 'f') {
			return false
		}
	}
	return true
}
func digest(b []byte) string { v := sha256.Sum256(b); return hex.EncodeToString(v[:]) }
func decode64(s string) ([]byte, error) {
	b, err := base64.StdEncoding.Strict().DecodeString(s)
	if err != nil || base64.StdEncoding.EncodeToString(b) != s {
		return nil, errors.New("invalid base64")
	}
	return b, nil
}
func (c Config) validate() (map[string]string, error) {
	if (c.DirectTLSCert == "") != (c.DirectTLSKey == "") {
		return nil, errors.New("direct TLS certificate and key must be supplied together")
	}
	if !isHex(c.ServerID, 64) || c.StorePath == "" || c.RetentionSeconds < 1 || c.RetentionSeconds > 86400 ||
		c.GlobalBytes < 1 || c.GlobalBytes > 64<<20 || c.MailboxBytes < 1 || c.MailboxBytes > c.GlobalBytes || c.SenderBytes < 1 || c.SenderBytes > c.GlobalBytes ||
		c.GlobalMessages < 1 || c.GlobalMessages > 4096 || c.MailboxMessages < 1 || c.MailboxMessages > c.GlobalMessages || c.SenderMessages < 1 || c.SenderMessages > c.GlobalMessages || (!c.OpenRegistration && len(c.PublicKeys) < 1) || len(c.PublicKeys) > 256 {
		return nil, errors.New("invalid relay configuration")
	}
	if len(c.BlockedPublicKeys) > 256 {
		return nil, errors.New("too many blocked keys")
	}
	for _, k := range c.BlockedPublicKeys {
		b, err := decode64(k)
		if err != nil || len(b) != ed25519.PublicKeySize {
			return nil, errors.New("invalid blocked key")
		}
	}
	keys := make(map[string]string)
	for _, k := range c.PublicKeys {
		b, err := decode64(k)
		if err != nil || len(b) != ed25519.PublicKeySize {
			return nil, errors.New("invalid enrolled key")
		}
		if _, ok := keys[k]; ok {
			return nil, errors.New("duplicate enrolled key")
		}
		keys[k] = digest(b)
	}
	return keys, nil
}
func readConfig(path string) (Config, error) {
	f, err := os.Open(path)
	if err != nil {
		return Config{}, err
	}
	defer f.Close()
	var c Config
	d := json.NewDecoder(io.LimitReader(f, 64<<10))
	d.DisallowUnknownFields()
	if err = d.Decode(&c); err != nil {
		return c, err
	}
	var extra any
	if d.Decode(&extra) != io.EOF {
		return c, errors.New("trailing config data")
	}
	c.defaults()
	_, err = c.validate()
	return c, err
}
