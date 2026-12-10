package config

import (
	"crypto/rand"
	"encoding/hex"
	"errors"
	"os"
	"path/filepath"
	"strings"
)

// TokenFile is where the server keeps the token it made, in the data folder.
const TokenFile = "server-token"

// KeptToken is the server token when SERVER_TOKEN is unset: the one in
// <data>/server-token, made on first start (32 random bytes, hex, mode 600).
// made reports that it was just written.
func KeptToken(data string) (token string, made bool, err error) {
	path := filepath.Join(data, TokenFile)
	if b, err := os.ReadFile(path); err == nil {
		if t := strings.TrimSpace(string(b)); t != "" {
			return t, false, nil
		}
	} else if !errors.Is(err, os.ErrNotExist) {
		return "", false, err
	}
	raw := make([]byte, 32)
	if _, err := rand.Read(raw); err != nil {
		return "", false, err
	}
	t := hex.EncodeToString(raw)
	if err := os.WriteFile(path, []byte(t+"\n"), 0o600); err != nil {
		return "", false, err
	}
	return t, true, nil
}
