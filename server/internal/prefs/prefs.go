// Package prefs keeps the TVs' preferences in one SQLite database,
// <data>/marquee.db: Live TV favourite and recent channels, and settings.
//
// One row per key, so a change writes one row and never rewrites the rest.
// A key's name says what it is (live_fav/<channel>, live_recent/<channel>,
// setting/<name>); a new kind of preference is a new key name, with no new
// table or code. Profile "" holds what the whole household shares.
//
// Reads are built as JSON by SQLite itself (json_group_array), and handed to
// the TV as they come.
package prefs

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"
	"path/filepath"
	"time"

	_ "modernc.org/sqlite" // pure Go, no cgo
)

const (
	maxKey   = 256
	maxValue = 16 << 10
)

// ErrOlder is returned by Put when the server already holds a newer change.
var ErrOlder = errors.New("older than the server's")

// ErrBad is returned by Put for a key or value it will not keep.
var ErrBad = errors.New("bad key or value")

// Store is the open database.
type Store struct{ db *sql.DB }

// Open opens (or makes) <dir>/marquee.db.
func Open(dir string) (*Store, error) {
	dsn := "file:" + filepath.Join(dir, "marquee.db") +
		"?_pragma=journal_mode(WAL)&_pragma=busy_timeout(5000)&_pragma=synchronous(NORMAL)"
	db, err := sql.Open("sqlite", dsn)
	if err != nil {
		return nil, err
	}
	db.SetMaxOpenConns(1) // one writer; the reads are small
	_, err = db.Exec(`CREATE TABLE IF NOT EXISTS prefs (
		profile TEXT    NOT NULL,
		key     TEXT    NOT NULL,
		value   TEXT    NOT NULL DEFAULT 'null',
		at      INTEGER NOT NULL,
		deleted INTEGER NOT NULL DEFAULT 0,
		PRIMARY KEY (profile, key)
	) WITHOUT ROWID`)
	if err != nil {
		_ = db.Close()
		return nil, err
	}
	return &Store{db: db}, nil
}

// Close closes the database.
func (s *Store) Close() error { return s.db.Close() }

// readSQL builds the whole answer in SQLite: {"prefs":[{profile,key,value,at},...]},
// the profile's keys and the household's, deleted ones left out.
const readSQL = `SELECT json_object('prefs', coalesce(json_group_array(json_object(
	'profile', profile, 'key', key, 'value', json(value), 'at', at)), json('[]')))
FROM (SELECT profile, key, value, at FROM prefs
	WHERE deleted = 0 AND (profile = ?1 OR profile = '') ORDER BY profile, key)`

// JSON returns the profile's preferences and the household's, as JSON built by SQLite.
func (s *Store) JSON(ctx context.Context, profile string) ([]byte, error) {
	var out []byte
	err := s.db.QueryRowContext(ctx, readSQL, profile).Scan(&out)
	return out, err
}

// Put keeps one key's change for a profile ("" for the household). A change
// older than the one held is refused with ErrOlder; deleted marks the key gone.
func (s *Store) Put(ctx context.Context, profile, key string, value json.RawMessage, at int64, deleted bool) error {
	if key == "" || len(key) > maxKey || len(profile) > maxKey || len(value) > maxValue {
		return ErrBad
	}
	if len(value) == 0 {
		value = json.RawMessage("null")
	}
	if !json.Valid(value) {
		return ErrBad
	}
	if at <= 0 {
		at = time.Now().UnixMilli()
	}
	del := 0
	if deleted {
		del = 1
	}
	res, err := s.db.ExecContext(ctx, `INSERT INTO prefs (profile, key, value, at, deleted)
		VALUES (?1, ?2, json(?3), ?4, ?5)
		ON CONFLICT (profile, key) DO UPDATE SET value = excluded.value, at = excluded.at, deleted = excluded.deleted
		WHERE excluded.at >= prefs.at`, profile, key, string(value), at, del)
	if err != nil {
		return err
	}
	if n, _ := res.RowsAffected(); n == 0 {
		return ErrOlder
	}
	return nil
}
