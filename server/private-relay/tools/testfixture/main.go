// testfixture creates disposable localhost-only integration credentials, never production identities.
package main

import (
	"bytes"
	"crypto/ed25519"
	"crypto/rand"
	"crypto/rsa"
	"crypto/sha256"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/base64"
	"encoding/json"
	"encoding/pem"
	"flag"
	"fmt"
	"math/big"
	"net"
	"os"
	"path/filepath"
	"strings"
	"time"
)

func main() {
	out := flag.String("dir", "local/e2e", "new disposable output directory; must not already exist")
	flag.Parse()
	directory, err := filepath.Abs(*out)
	must(err)
	must(os.MkdirAll(filepath.Dir(directory), 0700))
	must(os.Mkdir(directory, 0700)) // Refuse to overwrite existing configuration or keys.
	key, err := rsa.GenerateKey(rand.Reader, 3072)
	must(err)
	serial, err := rand.Int(rand.Reader, new(big.Int).Lsh(big.NewInt(1), 128))
	must(err)
	certificate := &x509.Certificate{SerialNumber: serial, Subject: pkix.Name{CommonName: "TorX DISPOSABLE LOCAL TEST"},
		DNSNames: []string{"localhost"}, IPAddresses: []net.IP{net.ParseIP("127.0.0.1")},
		NotBefore: time.Now().Add(-time.Minute), NotAfter: time.Now().Add(12 * time.Hour),
		KeyUsage:    x509.KeyUsageDigitalSignature | x509.KeyUsageKeyEncipherment,
		ExtKeyUsage: []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth}, BasicConstraintsValid: true}
	der, err := x509.CreateCertificate(rand.Reader, certificate, certificate, &key.PublicKey, key)
	must(err)
	certPath, keyPath := filepath.Join(directory, "server.crt"), filepath.Join(directory, "server.key")
	must(os.WriteFile(certPath, pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: der}), 0600))
	must(os.WriteFile(keyPath, pem.EncodeToMemory(&pem.Block{Type: "RSA PRIVATE KEY", Bytes: x509.MarshalPKCS1PrivateKey(key)}), 0600))
	publicKeys := []string{}
	for _, seed := range []byte{1, 2} {
		public := ed25519.NewKeyFromSeed(bytes.Repeat([]byte{seed}, 32)).Public().(ed25519.PublicKey)
		publicKeys = append(publicKeys, base64.StdEncoding.EncodeToString(public))
	}
	configPath := filepath.Join(directory, "config.json")
	config := map[string]any{"serverId": strings.Repeat("a", 64), "listen": "127.0.0.1:18444",
		"tlsCert": certPath, "tlsKey": keyPath, "publicKeys": publicKeys, "storePath": filepath.Join(directory, "mailbox.db")}
	encoded, err := json.MarshalIndent(config, "", "  ")
	must(err)
	must(os.WriteFile(configPath, encoded, 0600))
	fingerprint := sha256.Sum256(der)
	must(json.NewEncoder(os.Stdout).Encode(map[string]string{"endpoint": "https://localhost:18444",
		"certificateSha256": fmt.Sprintf("%x", fingerprint), "configPath": configPath}))
}
func must(err error) {
	if err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(1)
	}
}
