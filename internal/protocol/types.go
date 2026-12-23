package protocol

import "time"

const (
	ProtocolVersion   = "taildots/1"
	PeerPort          = 47821
	MaxTextBytes      = 1 << 20
	MaxFileBytes      = 10 * 1024 * 1024 * 1024
	ChunkSize         = 4 << 20
	MaxConcurrentOut  = 2
	MaxConcurrentIn   = 2
	PairRequestTTL    = 2 * time.Minute
	DiscoveryTimeout  = 800 * time.Millisecond
	DiscoveryRefresh  = 30 * time.Second
	UploadIdleTimeout = 30 * time.Second
	HistoryTTL        = 30 * 24 * time.Hour
	OutboxTTL         = 7 * 24 * time.Hour
)

const (
	KindText  = "text"
	KindImage = "image"
	KindFile  = "file"
)

const (
	StatusPending    = "pending"
	StatusSending    = "sending"
	StatusDelivered  = "delivered"
	StatusReceived   = "received"
	StatusFailed     = "failed"
	StatusExpired    = "expired"
	StatusCancelled  = "cancelled"
	StatusDenied     = "denied"
	StatusExpiredReq = "expired_request"
)

const (
	CodeBadRequest    = "bad_request"
	CodeUnauthorized  = "unauthorized"
	CodeForbidden     = "forbidden"
	CodeNotFound      = "not_found"
	CodeConflict      = "conflict"
	CodeTooLarge      = "too_large"
	CodeBusy          = "busy"
	CodeDeviceOffline = "device_offline"
	CodeDenied        = "denied"
	CodeExpired       = "expired"
	CodeChecksum      = "checksum_mismatch"
	CodeDiskFull      = "disk_full"
	CodeAlreadyPaired = "already_paired"
	CodeInternal      = "internal"
)

const (
	CapSend      = "send"
	CapClipboard = "clipboard"
	CapShell     = "shell"
)

type Grants struct {
	Send      bool `json:"send"`
	Clipboard bool `json:"clipboard"`
	Shell     bool `json:"shell"`
}

func DefaultGrantsForPeer() Grants {
	return Grants{Send: true}
}

func (g Grants) Allows(capability string) bool {
	switch capability {
	case CapSend:
		return g.Send
	case CapClipboard:
		return g.Clipboard
	case CapShell:
		return g.Shell
	default:
		return false
	}
}

type ErrorBody struct {
	Code    string `json:"code"`
	Message string `json:"message"`
}

type ErrorResponse struct {
	Error ErrorBody `json:"error"`
}

type HelloResponse struct {
	DeviceID string `json:"device_id"`
	Name     string `json:"name"`
	Version  string `json:"version"`
	Protocol string `json:"protocol"`
}

type Device struct {
	NodeID    string    `json:"node_id"`
	Name      string    `json:"name"`
	Paired    bool      `json:"paired"`
	Online    bool      `json:"online"`
	Grants    Grants    `json:"grants"`
	LastSeen  time.Time `json:"last_seen"`
	CreatedAt time.Time `json:"created_at"`
	UpdatedAt time.Time `json:"updated_at"`
	Self      bool      `json:"self,omitempty"`
}

type PairRequestPayload struct {
	RequestID string `json:"request_id"`
	Name      string `json:"name"`
	Version   string `json:"version"`
}

type PairRequestRecord struct {
	ID        string    `json:"id"`
	Direction string    `json:"direction"`
	NodeID    string    `json:"node_id"`
	Name      string    `json:"name"`
	Grants    Grants    `json:"grants"`
	Status    string    `json:"status"`
	CreatedAt time.Time `json:"created_at"`
	ExpiresAt time.Time `json:"expires_at"`
}

type PairApprovePayload struct {
	RequestID string `json:"request_id"`
	Grants    Grants `json:"grants"`
}

type PairApproveResponse struct {
	Status     string `json:"status"`
	Grants     Grants `json:"grants"`
	DeviceName string `json:"device_name"`
	NodeID     string `json:"node_id"`
	PeerToken  string `json:"peer_token"`
	LocalToken string `json:"local_token"`
}

type PairStatusResponse struct {
	Status string `json:"status"`
	Reason string `json:"reason,omitempty"`
}

type PairDenyPayload struct {
	RequestID string `json:"request_id"`
	Reason    string `json:"reason,omitempty"`
}

type PairUnpairPayload struct {
	NodeID string `json:"node_id"`
}

type SendRequest struct {
	ID       string `json:"id"`
	Kind     string `json:"kind"`
	Name     string `json:"name,omitempty"`
	Size     int64  `json:"size,omitempty"`
	MIME     string `json:"mime,omitempty"`
	SHA256   string `json:"sha256,omitempty"`
	Text     string `json:"text,omitempty"`
	Transfer bool   `json:"transfer,omitempty"`
}

type SendResponse struct {
	ItemID     string `json:"item_id"`
	TransferID string `json:"transfer_id,omitempty"`
	Status     string `json:"status"`
	Offset     int64  `json:"offset,omitempty"`
}

type TransferStatus struct {
	TransferID string `json:"transfer_id"`
	Received   int64  `json:"received"`
	Complete   bool   `json:"complete"`
	Offset     int64  `json:"offset"`
}

type ClipboardPayload struct {
	Text           string    `json:"text"`
	Hash           string    `json:"hash"`
	OriginDeviceID string    `json:"origin_device_id"`
	Seq            int64     `json:"seq"`
	SentAt         time.Time `json:"sent_at"`
}

type InboxItem struct {
	ID        string    `json:"id"`
	Direction string    `json:"direction"`
	PeerID    string    `json:"peer_id"`
	PeerName  string    `json:"peer_name"`
	Kind      string    `json:"kind"`
	Name      string    `json:"name,omitempty"`
	Text      string    `json:"text,omitempty"`
	Path      string    `json:"path,omitempty"`
	Size      int64     `json:"size,omitempty"`
	SHA256    string    `json:"sha256,omitempty"`
	Status    string    `json:"status"`
	Error     string    `json:"error,omitempty"`
	CreatedAt time.Time `json:"created_at"`
	ExpiresAt time.Time `json:"expires_at"`
}

type OutboxItem struct {
	ID         string    `json:"id"`
	TargetID   string    `json:"target_id"`
	TargetName string    `json:"target_name"`
	Kind       string    `json:"kind"`
	Name       string    `json:"name,omitempty"`
	Size       int64     `json:"size,omitempty"`
	SHA256     string    `json:"sha256,omitempty"`
	Status     string    `json:"status"`
	Progress   int64     `json:"progress"`
	Attempts   int       `json:"attempts"`
	Error      string    `json:"error,omitempty"`
	CreatedAt  time.Time `json:"created_at"`
	UpdatedAt  time.Time `json:"updated_at"`
	ExpiresAt  time.Time `json:"expires_at"`
}

type IncomingPairPrompt struct {
	RequestID string    `json:"request_id"`
	NodeID    string    `json:"node_id"`
	Name      string    `json:"name"`
	Grants    Grants    `json:"grants"`
	ExpiresAt time.Time `json:"expires_at"`
}

type ClipboardStatus struct {
	MasterEnabled bool   `json:"master_enabled"`
	Tool          string `json:"tool,omitempty"`
	ToolError     string `json:"tool_error,omitempty"`
	LastSyncUnix  int64  `json:"last_sync_unix,omitempty"`
	LastError     string `json:"last_error,omitempty"`
}

type DeviceClipboardToggle struct {
	DeviceID string `json:"device_id"`
	Enabled  bool   `json:"enabled"`
}

type StatusResponse struct {
	State       string `json:"state"`
	AuthURL     string `json:"auth_url,omitempty"`
	DeviceID    string `json:"device_id,omitempty"`
	DeviceName  string `json:"device_name,omitempty"`
	Version     string `json:"version"`
	Service     string `json:"service,omitempty"`
	PairedCount int    `json:"paired_count"`
	OnlineCount int    `json:"online_count"`
	Error       string `json:"error,omitempty"`
}

const (
	ShellKindSession = "session"
	ShellKindExec    = "exec"
)

const (
	ShellStatusPending   = "pending"
	ShellStatusApproved  = "approved"
	ShellStatusDenied    = "denied"
	ShellStatusExpired   = "expired"
	ShellStatusCancelled = "cancelled"
	ShellStatusFailed    = "failed"
)

const (
	ShellSessionPending  = "pending"
	ShellSessionStarting = "starting"
	ShellSessionAttached = "attached"
	ShellSessionDetached = "detached"
	ShellSessionExited   = "exited"
	ShellSessionClosed   = "closed"
	ShellSessionFailed   = "failed"
)

const (
	ShellApprovalTTL   = 2 * time.Minute
	ShellTrustDuration = 15 * time.Minute
	ShellIdleTimeout   = 30 * time.Minute
	MaxShellSessions   = 2
	MaxShellApprovals  = 8
	MaxExecOutputBytes = 10 << 20
	ShellClampColsMin  = 1
	ShellClampColsMax  = 500
	ShellClampRowsMin  = 1
	ShellClampRowsMax  = 500
	ShellDefaultCols   = 80
	ShellDefaultRows   = 24
)

const (
	ShellFrameStdin  byte = 1
	ShellFrameStdout byte = 2
	ShellFrameStderr byte = 3
	ShellFrameResize byte = 4
	ShellFrameExit   byte = 5
	ShellFrameError  byte = 6
)

type ShellRequestPayload struct {
	Kind string   `json:"kind"`
	Cwd  string   `json:"cwd,omitempty"`
	Cols int      `json:"cols,omitempty"`
	Rows int      `json:"rows,omitempty"`
	Argv []string `json:"argv,omitempty"`
}

type ShellApprovalResponse struct {
	ApprovalID   string    `json:"approval_id,omitempty"`
	Status       string    `json:"status"`
	ExpiresAt    time.Time `json:"expires_at,omitempty"`
	SessionID    string    `json:"session_id,omitempty"`
	SessionToken string    `json:"session_token,omitempty"`
	Error        string    `json:"error,omitempty"`
}

type ShellApprovalRecord struct {
	ID        string    `json:"approval_id"`
	NodeID    string    `json:"node_id"`
	Name      string    `json:"name"`
	Kind      string    `json:"kind"`
	Status    string    `json:"status"`
	CreatedAt time.Time `json:"created_at"`
	ExpiresAt time.Time `json:"expires_at"`
}

type IncomingShellApproval struct {
	ApprovalID string    `json:"approval_id"`
	NodeID     string    `json:"node_id"`
	Name       string    `json:"name"`
	Kind       string    `json:"kind"`
	Cwd        string    `json:"cwd,omitempty"`
	Argv       []string  `json:"argv,omitempty"`
	Cols       int       `json:"cols,omitempty"`
	Rows       int       `json:"rows,omitempty"`
	ExpiresAt  time.Time `json:"expires_at"`
}

type ShellSessionInfo struct {
	SessionID  string    `json:"session_id"`
	PeerID     string    `json:"peer_id,omitempty"`
	PeerName   string    `json:"peer_name,omitempty"`
	Kind       string    `json:"kind"`
	Cwd        string    `json:"cwd,omitempty"`
	Argv       []string  `json:"argv,omitempty"`
	Cols       int       `json:"cols,omitempty"`
	Rows       int       `json:"rows,omitempty"`
	Status     string    `json:"status"`
	Attached   bool      `json:"attached"`
	CreatedAt  time.Time `json:"created_at,omitempty"`
	DetachedAt time.Time `json:"detached_at,omitempty"`
}

type ShellClientSession struct {
	LocalID    string    `json:"local_id"`
	ApprovalID string    `json:"approval_id,omitempty"`
	Status     string    `json:"status"`
	PeerID     string    `json:"peer_id,omitempty"`
	PeerName   string    `json:"peer_name,omitempty"`
	Kind       string    `json:"kind,omitempty"`
	SessionID  string    `json:"session_id,omitempty"`
	Error      string    `json:"error,omitempty"`
	ExpiresAt  time.Time `json:"expires_at,omitempty"`
}

type ShellExitFrame struct {
	ExitCode int    `json:"exit_code"`
	Error    string `json:"error,omitempty"`
}

type ShellResizeFrame struct {
	Cols int `json:"cols"`
	Rows int `json:"rows"`
}

type ShellErrorFrame struct {
	Code    string `json:"code"`
	Message string `json:"message"`
}

type ShellFrame struct {
	Type byte   `json:"type"`
	Data string `json:"data,omitempty"`
}
