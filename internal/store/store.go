package store

import (
	"database/sql"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"time"

	_ "modernc.org/sqlite"

	"github.com/freovensh0/taildots/internal/protocol"
)

var ErrNotFound = errors.New("not found")

type Store struct {
	db *sql.DB
	mu sync.Mutex
}

func Open(path string) (*Store, error) {
	if err := os.MkdirAll(filepath.Dir(path), 0o700); err != nil {
		return nil, err
	}
	dsn := "file:" + path + "?_pragma=busy_timeout(5000)&_pragma=journal_mode(WAL)&_pragma=foreign_keys(1)"
	db, err := sql.Open("sqlite", dsn)
	if err != nil {
		return nil, err
	}
	db.SetMaxOpenConns(1)
	s := &Store{db: db}
	if err := s.migrate(); err != nil {
		_ = db.Close()
		return nil, err
	}
	if err := os.Chmod(path, 0o600); err != nil {
		_ = db.Close()
		return nil, err
	}
	return s, nil
}

func (s *Store) Close() error { return s.db.Close() }

func (s *Store) migrate() error {
	_, err := s.db.Exec(`
CREATE TABLE IF NOT EXISTS settings (
  key TEXT PRIMARY KEY,
  value TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS devices (
  node_id TEXT PRIMARY KEY,
  name TEXT NOT NULL,
  paired INTEGER NOT NULL DEFAULT 0,
  online INTEGER NOT NULL DEFAULT 0,
  grants TEXT NOT NULL DEFAULT '{}',
  incoming_token TEXT NOT NULL DEFAULT '',
  outgoing_token TEXT NOT NULL DEFAULT '',
  last_seen INTEGER NOT NULL DEFAULT 0,
  created_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS pair_requests (
  id TEXT PRIMARY KEY,
  direction TEXT NOT NULL,
  node_id TEXT NOT NULL,
  name TEXT NOT NULL,
  grants TEXT NOT NULL DEFAULT '{}',
  status TEXT NOT NULL,
  peer_token TEXT NOT NULL DEFAULT '',
  local_token TEXT NOT NULL DEFAULT '',
  created_at INTEGER NOT NULL,
  expires_at INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS inbox_items (
  id TEXT PRIMARY KEY,
  direction TEXT NOT NULL DEFAULT 'in',
  peer_id TEXT NOT NULL DEFAULT '',
  peer_name TEXT NOT NULL DEFAULT '',
  kind TEXT NOT NULL,
  name TEXT NOT NULL DEFAULT '',
  text TEXT NOT NULL DEFAULT '',
  path TEXT NOT NULL DEFAULT '',
  size INTEGER NOT NULL DEFAULT 0,
  sha256 TEXT NOT NULL DEFAULT '',
  status TEXT NOT NULL DEFAULT 'received',
  error TEXT NOT NULL DEFAULT '',
  created_at INTEGER NOT NULL,
  expires_at INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS outbox_items (
  id TEXT PRIMARY KEY,
  target_id TEXT NOT NULL,
  target_name TEXT NOT NULL DEFAULT '',
  kind TEXT NOT NULL,
  name TEXT NOT NULL DEFAULT '',
  text TEXT NOT NULL DEFAULT '',
  source_path TEXT NOT NULL DEFAULT '',
  size INTEGER NOT NULL DEFAULT 0,
  sha256 TEXT NOT NULL DEFAULT '',
  status TEXT NOT NULL DEFAULT 'pending',
  progress INTEGER NOT NULL DEFAULT 0,
  attempts INTEGER NOT NULL DEFAULT 0,
  error TEXT NOT NULL DEFAULT '',
  next_retry_at INTEGER NOT NULL DEFAULT 0,
  created_at INTEGER NOT NULL,
  expires_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_outbox_status ON outbox_items(status, next_retry_at);
CREATE INDEX IF NOT EXISTS idx_inbox_created ON inbox_items(created_at);
CREATE TABLE IF NOT EXISTS shell_approvals (
  id TEXT PRIMARY KEY,
  node_id TEXT NOT NULL,
  name TEXT NOT NULL,
  kind TEXT NOT NULL,
  cwd TEXT NOT NULL DEFAULT '',
  argv TEXT NOT NULL DEFAULT '[]',
  cols INTEGER NOT NULL DEFAULT 80,
  rows INTEGER NOT NULL DEFAULT 24,
  status TEXT NOT NULL DEFAULT 'pending',
  session_id TEXT NOT NULL DEFAULT '',
  session_token_hash TEXT NOT NULL DEFAULT '',
  created_at INTEGER NOT NULL,
  expires_at INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_shell_approvals_status ON shell_approvals(status, expires_at);
CREATE TABLE IF NOT EXISTS shell_trust (
  node_id TEXT PRIMARY KEY,
  until INTEGER NOT NULL
);
`)
	if err != nil {
		return fmt.Errorf("migrate: %w", err)
	}
	_, err = s.db.Exec(`PRAGMA user_version = 2`)
	return err
}

func boolInt(b bool) int {
	if b {
		return 1
	}
	return 0
}

func (s *Store) SetSetting(key, value string) error {
	_, err := s.db.Exec(`INSERT INTO settings(key,value) VALUES(?,?) ON CONFLICT(key) DO UPDATE SET value=excluded.value`, key, value)
	return err
}

func (s *Store) GetSetting(key string) (string, bool, error) {
	var value string
	err := s.db.QueryRow(`SELECT value FROM settings WHERE key=?`, key).Scan(&value)
	if errors.Is(err, sql.ErrNoRows) {
		return "", false, nil
	}
	if err != nil {
		return "", false, err
	}
	return value, true, nil
}

func (s *Store) GetBoolSetting(key string, def bool) bool {
	value, ok, err := s.GetSetting(key)
	if err != nil || !ok {
		return def
	}
	return value == "1" || value == "true"
}

func (s *Store) SetBoolSetting(key string, value bool) error {
	return s.SetSetting(key, strconv.FormatBool(value))
}

func (s *Store) UpsertDevice(d protocol.Device) error {
	now := time.Now().Unix()
	if d.CreatedAt.IsZero() {
		d.CreatedAt = time.Now()
	}
	grants, _ := json.Marshal(d.Grants)
	_, err := s.db.Exec(`
INSERT INTO devices(node_id,name,paired,online,grants,last_seen,created_at,updated_at)
VALUES(?,?,?,?,?,?,?,?)
ON CONFLICT(node_id) DO UPDATE SET
  name=CASE WHEN excluded.name<>'' THEN excluded.name ELSE devices.name END,
  paired=MAX(devices.paired, excluded.paired),
  online=excluded.online,
  last_seen=MAX(devices.last_seen, excluded.last_seen),
  updated_at=excluded.updated_at`,
		d.NodeID, d.Name, boolInt(d.Paired), boolInt(d.Online), string(grants), d.LastSeen.Unix(), d.CreatedAt.Unix(), now)
	return err
}

func (s *Store) GetDevice(nodeID string) (protocol.Device, error) {
	row := s.db.QueryRow(`SELECT node_id,name,paired,online,grants,last_seen,created_at,updated_at FROM devices WHERE node_id=?`, nodeID)
	return scanDevice(row)
}

func scanDevice(scanner interface{ Scan(...any) error }) (protocol.Device, error) {
	var d protocol.Device
	var paired, online int
	var grants string
	var lastSeen, created, updated int64
	err := scanner.Scan(&d.NodeID, &d.Name, &paired, &online, &grants, &lastSeen, &created, &updated)
	if errors.Is(err, sql.ErrNoRows) {
		return d, ErrNotFound
	}
	if err != nil {
		return d, err
	}
	d.Paired = paired != 0
	d.Online = online != 0
	_ = json.Unmarshal([]byte(grants), &d.Grants)
	if lastSeen > 0 {
		d.LastSeen = time.Unix(lastSeen, 0)
	}
	if created > 0 {
		d.CreatedAt = time.Unix(created, 0)
	}
	if updated > 0 {
		d.UpdatedAt = time.Unix(updated, 0)
	}
	return d, nil
}

func (s *Store) ListDevices() ([]protocol.Device, error) {
	rows, err := s.db.Query(`SELECT node_id,name,paired,online,grants,last_seen,created_at,updated_at FROM devices ORDER BY name COLLATE NOCASE`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []protocol.Device
	for rows.Next() {
		d, err := scanDevice(rows)
		if err != nil {
			return nil, err
		}
		out = append(out, d)
	}
	return out, rows.Err()
}

func (s *Store) FindDeviceByName(name string) (protocol.Device, error) {
	devices, err := s.ListDevices()
	if err != nil {
		return protocol.Device{}, err
	}
	for _, d := range devices {
		if strings.EqualFold(d.Name, name) || d.NodeID == name {
			return d, nil
		}
	}
	return protocol.Device{}, ErrNotFound
}

func (s *Store) DeleteDevice(nodeID string) error {
	_, err := s.db.Exec(`DELETE FROM devices WHERE node_id=?`, nodeID)
	return err
}

func (s *Store) SetDeviceGrants(nodeID string, grants protocol.Grants) error {
	raw, _ := json.Marshal(grants)
	res, err := s.db.Exec(`UPDATE devices SET grants=?, updated_at=? WHERE node_id=?`, string(raw), time.Now().Unix(), nodeID)
	if err != nil {
		return err
	}
	n, _ := res.RowsAffected()
	if n == 0 {
		return ErrNotFound
	}
	return nil
}

func (s *Store) SetDeviceTokens(nodeID, incoming, outgoing string) error {
	res, err := s.db.Exec(`UPDATE devices SET incoming_token=?, outgoing_token=?, updated_at=? WHERE node_id=?`, incoming, outgoing, time.Now().Unix(), nodeID)
	if err != nil {
		return err
	}
	n, _ := res.RowsAffected()
	if n == 0 {
		return ErrNotFound
	}
	return nil
}

func (s *Store) SetDevicePaired(nodeID, name string, grants protocol.Grants, incomingHash, outgoingToken string) error {
	raw, _ := json.Marshal(grants)
	now := time.Now().Unix()
	res, err := s.db.Exec(`UPDATE devices SET name=?, paired=1, grants=?, incoming_token=?, outgoing_token=?, updated_at=? WHERE node_id=?`,
		name, string(raw), incomingHash, outgoingToken, now, nodeID)
	if err != nil {
		return err
	}
	if n, _ := res.RowsAffected(); n > 0 {
		return nil
	}
	_, err = s.db.Exec(`INSERT INTO devices(node_id,name,paired,online,grants,incoming_token,outgoing_token,last_seen,created_at,updated_at)
VALUES(?,?,1,1,?,?,?,?,?,?)`, nodeID, name, string(raw), incomingHash, outgoingToken, now, now, now)
	return err
}

func (s *Store) SetDeviceUnpaired(nodeID string) error {
	raw, _ := json.Marshal(protocol.Grants{})
	_, err := s.db.Exec(`UPDATE devices SET paired=0, grants=?, incoming_token='', outgoing_token='', updated_at=? WHERE node_id=?`,
		string(raw), time.Now().Unix(), nodeID)
	return err
}

func (s *Store) GetDeviceByIncomingHash(nodeID string) (protocol.Device, string, error) {
	var incoming string
	d, err := s.GetDevice(nodeID)
	if err != nil {
		return d, "", err
	}
	err = s.db.QueryRow(`SELECT incoming_token FROM devices WHERE node_id=?`, nodeID).Scan(&incoming)
	return d, incoming, err
}

func (s *Store) GetDeviceTokens(nodeID string) (incoming, outgoing string, err error) {
	err = s.db.QueryRow(`SELECT incoming_token,outgoing_token FROM devices WHERE node_id=?`, nodeID).Scan(&incoming, &outgoing)
	if errors.Is(err, sql.ErrNoRows) {
		return "", "", ErrNotFound
	}
	return incoming, outgoing, err
}

func (s *Store) CreatePairRequest(r protocol.PairRequestRecord) error {
	grants, _ := json.Marshal(r.Grants)
	_, err := s.db.Exec(`INSERT OR REPLACE INTO pair_requests(id,direction,node_id,name,grants,status,created_at,expires_at) VALUES(?,?,?,?,?,?,?,?)`,
		r.ID, r.Direction, r.NodeID, r.Name, string(grants), r.Status, r.CreatedAt.Unix(), r.ExpiresAt.Unix())
	return err
}

func (s *Store) GetPairRequest(id string) (protocol.PairRequestRecord, error) {
	var r protocol.PairRequestRecord
	var grants string
	var created, expires int64
	err := s.db.QueryRow(`SELECT id,direction,node_id,name,grants,status,created_at,expires_at FROM pair_requests WHERE id=?`, id).
		Scan(&r.ID, &r.Direction, &r.NodeID, &r.Name, &grants, &r.Status, &created, &expires)
	if errors.Is(err, sql.ErrNoRows) {
		return r, ErrNotFound
	}
	if err != nil {
		return r, err
	}
	_ = json.Unmarshal([]byte(grants), &r.Grants)
	r.CreatedAt = time.Unix(created, 0)
	r.ExpiresAt = time.Unix(expires, 0)
	return r, nil
}

func (s *Store) ListPairRequests(direction, status string) ([]protocol.PairRequestRecord, error) {
	rows, err := s.db.Query(`SELECT id,direction,node_id,name,grants,status,created_at,expires_at FROM pair_requests WHERE direction=? AND status=? ORDER BY created_at DESC`, direction, status)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []protocol.PairRequestRecord
	for rows.Next() {
		var r protocol.PairRequestRecord
		var grants string
		var created, expires int64
		if err := rows.Scan(&r.ID, &r.Direction, &r.NodeID, &r.Name, &grants, &r.Status, &created, &expires); err != nil {
			return nil, err
		}
		_ = json.Unmarshal([]byte(grants), &r.Grants)
		r.CreatedAt = time.Unix(created, 0)
		r.ExpiresAt = time.Unix(expires, 0)
		out = append(out, r)
	}
	return out, rows.Err()
}

func (s *Store) UpdatePairRequestStatus(id, status string) error {
	res, err := s.db.Exec(`UPDATE pair_requests SET status=? WHERE id=?`, status, id)
	if err != nil {
		return err
	}
	n, _ := res.RowsAffected()
	if n == 0 {
		return ErrNotFound
	}
	return nil
}

func (s *Store) SetPairRequestTokens(id, peerToken, localToken string) error {
	_, err := s.db.Exec(`UPDATE pair_requests SET peer_token=?, local_token=? WHERE id=?`, peerToken, localToken, id)
	return err
}

func (s *Store) GetPairRequestTokens(id string) (peerToken, localToken string, err error) {
	err = s.db.QueryRow(`SELECT peer_token, local_token FROM pair_requests WHERE id=?`, id).Scan(&peerToken, &localToken)
	if errors.Is(err, sql.ErrNoRows) {
		return "", "", ErrNotFound
	}
	return peerToken, localToken, err
}

func (s *Store) DeletePairRequest(id string) error {
	_, err := s.db.Exec(`DELETE FROM pair_requests WHERE id=?`, id)
	return err
}

func (s *Store) ExpirePairRequests(now time.Time) error {
	_, err := s.db.Exec(`UPDATE pair_requests SET status=? WHERE status=? AND expires_at<=?`, protocol.StatusExpiredReq, protocol.StatusPending, now.Unix())
	return err
}

func (s *Store) SaveInboxItem(item protocol.InboxItem) error {
	_, err := s.db.Exec(`
INSERT INTO inbox_items(id,direction,peer_id,peer_name,kind,name,text,path,size,sha256,status,error,created_at,expires_at)
VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)
ON CONFLICT(id) DO UPDATE SET status=excluded.status, error=excluded.error, path=excluded.path`,
		item.ID, item.Direction, item.PeerID, item.PeerName, item.Kind, item.Name, item.Text, item.Path, item.Size, item.SHA256, item.Status, item.Error, item.CreatedAt.Unix(), item.ExpiresAt.Unix())
	return err
}

func (s *Store) GetInboxItem(id string) (protocol.InboxItem, error) {
	var item protocol.InboxItem
	var created, expires int64
	err := s.db.QueryRow(`SELECT id,direction,peer_id,peer_name,kind,name,text,path,size,sha256,status,error,created_at,expires_at FROM inbox_items WHERE id=?`, id).
		Scan(&item.ID, &item.Direction, &item.PeerID, &item.PeerName, &item.Kind, &item.Name, &item.Text, &item.Path, &item.Size, &item.SHA256, &item.Status, &item.Error, &created, &expires)
	if errors.Is(err, sql.ErrNoRows) {
		return item, ErrNotFound
	}
	if err != nil {
		return item, err
	}
	item.CreatedAt = time.Unix(created, 0)
	item.ExpiresAt = time.Unix(expires, 0)
	return item, nil
}

func (s *Store) ListInboxItems() ([]protocol.InboxItem, error) {
	rows, err := s.db.Query(`SELECT id,direction,peer_id,peer_name,kind,name,text,path,size,sha256,status,error,created_at,expires_at FROM inbox_items ORDER BY created_at DESC`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []protocol.InboxItem
	for rows.Next() {
		var item protocol.InboxItem
		var created, expires int64
		if err := rows.Scan(&item.ID, &item.Direction, &item.PeerID, &item.PeerName, &item.Kind, &item.Name, &item.Text, &item.Path, &item.Size, &item.SHA256, &item.Status, &item.Error, &created, &expires); err != nil {
			return nil, err
		}
		item.CreatedAt = time.Unix(created, 0)
		item.ExpiresAt = time.Unix(expires, 0)
		out = append(out, item)
	}
	return out, rows.Err()
}

func (s *Store) DeleteInboxItem(id string) error {
	_, err := s.db.Exec(`DELETE FROM inbox_items WHERE id=?`, id)
	return err
}

func (s *Store) ExpireInbox(now time.Time) (int64, error) {
	res, err := s.db.Exec(`DELETE FROM inbox_items WHERE expires_at<=?`, now.Unix())
	if err != nil {
		return 0, err
	}
	return res.RowsAffected()
}

func (s *Store) UpsertOutboxItem(item protocol.OutboxItem, text, sourcePath string) error {
	_, err := s.db.Exec(`
INSERT INTO outbox_items(id,target_id,target_name,kind,name,text,source_path,size,sha256,status,progress,attempts,error,next_retry_at,created_at,expires_at,updated_at)
VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
ON CONFLICT(id) DO UPDATE SET
  target_id=excluded.target_id,target_name=excluded.target_name,kind=excluded.kind,name=excluded.name,
  text=excluded.text,source_path=excluded.source_path,size=excluded.size,sha256=excluded.sha256,
  status=excluded.status,progress=excluded.progress,attempts=excluded.attempts,error=excluded.error,
  next_retry_at=excluded.next_retry_at,updated_at=excluded.updated_at`,
		item.ID, item.TargetID, item.TargetName, item.Kind, item.Name, text, sourcePath, item.Size, item.SHA256,
		item.Status, item.Progress, item.Attempts, item.Error, 0, item.CreatedAt.Unix(), item.ExpiresAt.Unix(), item.UpdatedAt.Unix())
	return err
}

func scanOutbox(scanner interface{ Scan(...any) error }) (protocol.OutboxItem, string, string, int64, error) {
	var item protocol.OutboxItem
	var text, sourcePath string
	var nextRetry int64
	var created, updated, expires int64
	err := scanner.Scan(&item.ID, &item.TargetID, &item.TargetName, &item.Kind, &item.Name, &text, &sourcePath, &item.Size, &item.SHA256,
		&item.Status, &item.Progress, &item.Attempts, &item.Error, &nextRetry, &created, &expires, &updated)
	if errors.Is(err, sql.ErrNoRows) {
		return item, "", "", 0, ErrNotFound
	}
	if err != nil {
		return item, "", "", 0, err
	}
	item.CreatedAt = time.Unix(created, 0)
	item.UpdatedAt = time.Unix(updated, 0)
	item.ExpiresAt = time.Unix(expires, 0)
	return item, text, sourcePath, nextRetry, nil
}

func (s *Store) GetOutboxItem(id string) (protocol.OutboxItem, string, string, error) {
	item, text, sourcePath, _, err := scanOutbox(s.db.QueryRow(`SELECT id,target_id,target_name,kind,name,text,source_path,size,sha256,status,progress,attempts,error,next_retry_at,created_at,expires_at,updated_at FROM outbox_items WHERE id=?`, id))
	return item, text, sourcePath, err
}

func (s *Store) ListOutboxItems() ([]protocol.OutboxItem, error) {
	rows, err := s.db.Query(`SELECT id,target_id,target_name,kind,name,text,source_path,size,sha256,status,progress,attempts,error,next_retry_at,created_at,expires_at,updated_at FROM outbox_items ORDER BY created_at DESC`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []protocol.OutboxItem
	for rows.Next() {
		item, _, _, _, err := scanOutbox(rows)
		if err != nil {
			return nil, err
		}
		out = append(out, item)
	}
	return out, rows.Err()
}

func (s *Store) DueOutbox(now time.Time) ([]protocol.OutboxItem, error) {
	rows, err := s.db.Query(`SELECT id,target_id,target_name,kind,name,text,source_path,size,sha256,status,progress,attempts,error,next_retry_at,created_at,expires_at,updated_at FROM outbox_items WHERE status=? AND next_retry_at<=? AND expires_at>? ORDER BY created_at`, protocol.StatusPending, now.Unix(), now.Unix())
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []protocol.OutboxItem
	for rows.Next() {
		item, _, _, _, err := scanOutbox(rows)
		if err != nil {
			return nil, err
		}
		out = append(out, item)
	}
	return out, rows.Err()
}

func (s *Store) UpdateOutboxState(id, status string, progress int64, attempts int, errText string, nextRetry time.Time) error {
	var next int64
	if !nextRetry.IsZero() {
		next = nextRetry.Unix()
	}
	_, err := s.db.Exec(`UPDATE outbox_items SET status=?, progress=?, attempts=?, error=?, next_retry_at=?, updated_at=? WHERE id=? AND status IN (?,?)`,
		status, progress, attempts, errText, next, time.Now().Unix(), id, protocol.StatusPending, protocol.StatusSending)
	return err
}

func (s *Store) SetOutboxStatus(id, status string) error {
	_, err := s.db.Exec(`UPDATE outbox_items SET status=?, updated_at=? WHERE id=?`, status, time.Now().Unix(), id)
	return err
}

func (s *Store) ResetSendingOutbox() error {
	_, err := s.db.Exec(`UPDATE outbox_items SET status=?, next_retry_at=0, updated_at=? WHERE status=?`, protocol.StatusPending, time.Now().Unix(), protocol.StatusSending)
	return err
}

func (s *Store) UpdateOutboxRetry(id string, attempts int, errText string, nextRetry time.Time, expiresAt time.Time) error {
	_, err := s.db.Exec(`UPDATE outbox_items SET status=?, attempts=?, error=?, next_retry_at=?, expires_at=?, updated_at=? WHERE id=? AND status IN (?,?)`,
		protocol.StatusPending, attempts, errText, nextRetry.Unix(), expiresAt.Unix(), time.Now().Unix(), id, protocol.StatusPending, protocol.StatusSending)
	return err
}

func (s *Store) RequeueOutbox(id string, nextRetry, expiresAt time.Time) error {
	_, err := s.db.Exec(`UPDATE outbox_items SET status=?, attempts=0, error='', next_retry_at=?, expires_at=?, updated_at=? WHERE id=?`,
		protocol.StatusPending, nextRetry.Unix(), expiresAt.Unix(), time.Now().Unix(), id)
	return err
}

func (s *Store) DeleteOutboxItem(id string) error {
	_, err := s.db.Exec(`DELETE FROM outbox_items WHERE id=?`, id)
	return err
}

func (s *Store) OutboxByTarget(id string) (protocol.OutboxItem, string, string, error) {
	return s.GetOutboxItem(id)
}

func (s *Store) UpdateOutboxTerminal(id, status, errText string, expiresAt time.Time) error {
	_, err := s.db.Exec(`UPDATE outbox_items SET status=?, error=?, expires_at=?, updated_at=? WHERE id=? AND status IN (?,?)`,
		status, errText, expiresAt.Unix(), time.Now().Unix(), id, protocol.StatusPending, protocol.StatusSending)
	return err
}

func (s *Store) ExpireOutbox(now time.Time) (int64, error) {
	var total int64
	res, err := s.db.Exec(`UPDATE outbox_items SET status=?, expires_at=?, updated_at=? WHERE status=? AND expires_at<=?`,
		protocol.StatusExpired, now.Add(protocol.HistoryTTL).Unix(), now.Unix(), protocol.StatusPending, now.Unix())
	if err != nil {
		return 0, err
	}
	n, _ := res.RowsAffected()
	total += n
	res, err = s.db.Exec(`DELETE FROM outbox_items WHERE status IN (?,?,?,?,?) AND expires_at<=?`,
		protocol.StatusDelivered, protocol.StatusFailed, protocol.StatusCancelled, protocol.StatusDenied, protocol.StatusExpired, now.Unix())
	if err != nil {
		return total, err
	}
	n, _ = res.RowsAffected()
	return total + n, nil
}

func (s *Store) CloseExpired(now time.Time) error {
	if _, err := s.ExpireInbox(now); err != nil {
		return err
	}
	if _, err := s.ExpireOutbox(now); err != nil {
		return err
	}
	return s.ExpirePairRequests(now)
}

func (s *Store) CreateShellApproval(r protocol.ShellApprovalRecord, cwd string, argv []string, cols, rows int) error {
	rawArgv, _ := json.Marshal(argv)
	_, err := s.db.Exec(`INSERT INTO shell_approvals(id,node_id,name,kind,cwd,argv,cols,rows,status,created_at,expires_at) VALUES(?,?,?,?,?,?,?,?,?,?,?)`,
		r.ID, r.NodeID, r.Name, r.Kind, cwd, string(rawArgv), cols, rows, r.Status, r.CreatedAt.Unix(), r.ExpiresAt.Unix())
	return err
}

func (s *Store) GetShellApproval(id string) (protocol.ShellApprovalRecord, error) {
	var r protocol.ShellApprovalRecord
	var created, expires int64
	err := s.db.QueryRow(`SELECT id,node_id,name,kind,status,created_at,expires_at FROM shell_approvals WHERE id=?`, id).
		Scan(&r.ID, &r.NodeID, &r.Name, &r.Kind, &r.Status, &created, &expires)
	if errors.Is(err, sql.ErrNoRows) {
		return r, ErrNotFound
	}
	if err != nil {
		return r, err
	}
	r.CreatedAt = time.Unix(created, 0)
	r.ExpiresAt = time.Unix(expires, 0)
	return r, nil
}

func (s *Store) GetShellApprovalRequest(id string) (protocol.ShellApprovalRecord, string, []string, int, int, error) {
	var r protocol.ShellApprovalRecord
	var cwd, rawArgv string
	var cols, rows int
	var created, expires int64
	err := s.db.QueryRow(`SELECT id,node_id,name,kind,status,cwd,argv,cols,rows,created_at,expires_at FROM shell_approvals WHERE id=?`, id).
		Scan(&r.ID, &r.NodeID, &r.Name, &r.Kind, &r.Status, &cwd, &rawArgv, &cols, &rows, &created, &expires)
	if errors.Is(err, sql.ErrNoRows) {
		return r, "", nil, 0, 0, ErrNotFound
	}
	if err != nil {
		return r, "", nil, 0, 0, err
	}
	var argv []string
	_ = json.Unmarshal([]byte(rawArgv), &argv)
	r.CreatedAt = time.Unix(created, 0)
	r.ExpiresAt = time.Unix(expires, 0)
	return r, cwd, argv, cols, rows, nil
}

func (s *Store) ListShellApprovals(status string) ([]protocol.IncomingShellApproval, error) {
	rows, err := s.db.Query(`SELECT id,node_id,name,kind,cwd,argv,cols,rows,expires_at FROM shell_approvals WHERE status=? ORDER BY created_at DESC`, status)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []protocol.IncomingShellApproval
	for rows.Next() {
		var a protocol.IncomingShellApproval
		var cwd, rawArgv string
		var expires int64
		if err := rows.Scan(&a.ApprovalID, &a.NodeID, &a.Name, &a.Kind, &cwd, &rawArgv, &a.Cols, &a.Rows, &expires); err != nil {
			return nil, err
		}
		a.Cwd = cwd
		_ = json.Unmarshal([]byte(rawArgv), &a.Argv)
		a.ExpiresAt = time.Unix(expires, 0)
		out = append(out, a)
	}
	return out, rows.Err()
}

func (s *Store) SetShellApprovalStatus(id, status string) error {
	res, err := s.db.Exec(`UPDATE shell_approvals SET status=? WHERE id=?`, status, id)
	if err != nil {
		return err
	}
	if n, _ := res.RowsAffected(); n == 0 {
		return ErrNotFound
	}
	return nil
}

func (s *Store) BridgeShellApproval(id, status, sessionID, tokenHash string) error {
	res, err := s.db.Exec(`UPDATE shell_approvals SET status=?, session_id=?, session_token_hash=? WHERE id=?`, status, sessionID, tokenHash, id)
	if err != nil {
		return err
	}
	if n, _ := res.RowsAffected(); n == 0 {
		return ErrNotFound
	}
	return nil
}

func (s *Store) GetShellApprovalSession(id string) (sessionID, tokenHash string, err error) {
	err = s.db.QueryRow(`SELECT session_id, session_token_hash FROM shell_approvals WHERE id=?`, id).Scan(&sessionID, &tokenHash)
	if errors.Is(err, sql.ErrNoRows) {
		return "", "", ErrNotFound
	}
	return sessionID, tokenHash, err
}

func (s *Store) ExpireShellApprovals(now time.Time) error {
	_, err := s.db.Exec(`UPDATE shell_approvals SET status=? WHERE status=? AND expires_at<=?`, protocol.ShellStatusExpired, protocol.ShellStatusPending, now.Unix())
	return err
}

func (s *Store) SetShellTrust(nodeID string, until time.Time) error {
	_, err := s.db.Exec(`INSERT INTO shell_trust(node_id,until) VALUES(?,?) ON CONFLICT(node_id) DO UPDATE SET until=excluded.until`, nodeID, until.Unix())
	return err
}

func (s *Store) GetShellTrust(nodeID string, now time.Time) (time.Time, bool, error) {
	var until int64
	err := s.db.QueryRow(`SELECT until FROM shell_trust WHERE node_id=?`, nodeID).Scan(&until)
	if errors.Is(err, sql.ErrNoRows) {
		return time.Time{}, false, nil
	}
	if err != nil {
		return time.Time{}, false, err
	}
	if until <= now.Unix() {
		_, _ = s.db.Exec(`DELETE FROM shell_trust WHERE node_id=?`, nodeID)
		return time.Time{}, false, nil
	}
	return time.Unix(until, 0), true, nil
}

func (s *Store) ClearShellTrust(nodeID string) error {
	_, err := s.db.Exec(`DELETE FROM shell_trust WHERE node_id=?`, nodeID)
	return err
}
