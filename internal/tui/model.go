package tui

import (
	"context"
	"errors"
	"strings"
	"time"

	tea "github.com/charmbracelet/bubbletea"

	"github.com/freovensh0/taildots/internal/daemon"
	"github.com/freovensh0/taildots/internal/protocol"
)

type Tab int

const (
	TabDevices Tab = iota
	TabInbox
	TabClipboard
	TabSettings
	TabShell
	tabCount
)

type modalKind int

const (
	modalNone modalKind = iota
	modalPair
	modalGrants
	modalSend
	modalRename
	modalHelp
	modalDetail
	modalShellApproval
)

type snapshotMsg struct {
	snap Snapshot
	err  error
}

type tickMsg time.Time

type actionMsg struct {
	notice string
	err    error
	reload bool
}

type Model struct {
	backend Backend
	version string

	width  int
	height int

	tab     Tab
	snap    Snapshot
	loading bool

	daemonDown bool
	downText   string
	errMsg     string
	notice     string

	deviceIndex    int
	inboxIndex     int
	clipboardIndex int
	settingsIndex  int
	shellIndex     int
	shellDeviceIdx int
	checked        map[string]bool

	modal modalKind

	pairReq     protocol.IncomingPairPrompt
	pairGrants  protocol.Grants
	grantDevice protocol.Device
	grantGrants protocol.Grants
	sendTargets []string
	sendInput   string
	renameInput string
	detailItem  protocol.InboxItem
	shellReq    protocol.IncomingShellApproval
}

func NewModel(backend Backend, version string) Model {
	return Model{
		backend: backend,
		version: version,
		width:   80,
		height:  24,
		loading: true,
		checked: map[string]bool{},
	}
}

func (m Model) Init() tea.Cmd {
	return tea.Batch(refreshCmd(m.backend), tickCmd())
}

func refreshCmd(b Backend) tea.Cmd {
	return func() tea.Msg {
		ctx, cancel := context.WithTimeout(context.Background(), 6*time.Second)
		defer cancel()
		snap, err := b.Snapshot(ctx)
		return snapshotMsg{snap: snap, err: err}
	}
}

func tickCmd() tea.Cmd {
	return tea.Tick(2*time.Second, func(t time.Time) tea.Msg { return tickMsg(t) })
}

func actionCmd(notice string, fn func(context.Context) error) tea.Cmd {
	return func() tea.Msg {
		ctx, cancel := context.WithTimeout(context.Background(), 2*time.Minute+15*time.Second)
		defer cancel()
		err := fn(ctx)
		return actionMsg{notice: notice, err: err, reload: true}
	}
}

func (m Model) Update(msg tea.Msg) (tea.Model, tea.Cmd) {
	switch msg := msg.(type) {
	case tea.WindowSizeMsg:
		m.width = msg.Width
		m.height = msg.Height
		return m, nil
	case snapshotMsg:
		m.loading = false
		if msg.err != nil {
			m.daemonDown = true
			m.downText = msg.err.Error()
			return m, nil
		}
		m.daemonDown = false
		m.downText = ""
		m.snap = msg.snap
		m.clampIndices()
		m.syncPairModal()
		return m, nil
	case tickMsg:
		return m, tea.Batch(refreshCmd(m.backend), tickCmd())
	case actionMsg:
		if msg.err != nil {
			m.errMsg = msg.err.Error()
			m.notice = ""
			if errors.Is(msg.err, daemon.ErrDaemonUnavailable) {
				m.daemonDown = true
				m.downText = msg.err.Error()
			}
		} else {
			m.errMsg = ""
			m.notice = msg.notice
		}
		return m, refreshCmd(m.backend)
	case tea.KeyMsg:
		return m.handleKey(msg)
	}
	return m, nil
}

func (m *Model) clampIndices() {
	if m.deviceIndex >= len(m.snap.Devices) {
		m.deviceIndex = maxInt(0, len(m.snap.Devices)-1)
	}
	if m.inboxIndex >= len(m.snap.Inbox) {
		m.inboxIndex = maxInt(0, len(m.snap.Inbox)-1)
	}
	rows := 1 + len(m.snap.Clipboard.Devices)
	if m.clipboardIndex >= rows {
		m.clipboardIndex = rows - 1
	}
	if m.clipboardIndex < 0 {
		m.clipboardIndex = 0
	}
	if m.settingsIndex >= 4 {
		m.settingsIndex = 3
	}
	if m.settingsIndex < 0 {
		m.settingsIndex = 0
	}
	shellRows := len(m.snap.ShellApprovals) + len(m.snap.ShellSessions)
	if shellRows == 0 {
		shellRows = 1
	}
	if m.shellIndex >= shellRows {
		m.shellIndex = shellRows - 1
	}
	if m.shellIndex < 0 {
		m.shellIndex = 0
	}
	shellDevices := m.shellGrantedDevices()
	if len(shellDevices) == 0 {
		m.shellDeviceIdx = 0
	} else if m.shellDeviceIdx >= len(shellDevices) {
		m.shellDeviceIdx = len(shellDevices) - 1
	}
	if m.shellDeviceIdx < 0 {
		m.shellDeviceIdx = 0
	}
	for id := range m.checked {
		found := false
		for _, d := range m.snap.Devices {
			if d.NodeID == id && d.Paired && d.Grants.Send {
				found = true
				break
			}
		}
		if !found {
			delete(m.checked, id)
		}
	}
}

func (m *Model) syncPairModal() {
	if m.modal == modalPair {
		found := false
		for _, inc := range m.snap.Incoming {
			if inc.RequestID == m.pairReq.RequestID {
				found = true
				m.pairReq = inc
				break
			}
		}
		if !found {
			m.modal = modalNone
		}
	}
	if m.modal == modalNone && len(m.snap.Incoming) > 0 {
		m.modal = modalPair
		m.pairReq = m.snap.Incoming[0]
		m.pairGrants = m.pairReq.Grants
	}
	if m.modal == modalShellApproval {
		found := false
		for _, req := range m.snap.ShellApprovals {
			if req.ApprovalID == m.shellReq.ApprovalID {
				found = true
				m.shellReq = req
				break
			}
		}
		if !found {
			m.modal = modalNone
		}
	}
	if m.modal == modalNone && len(m.snap.ShellApprovals) > 0 {
		m.modal = modalShellApproval
		m.shellReq = m.snap.ShellApprovals[0]
	}
}

func (m Model) shellGrantedDevices() []protocol.Device {
	var out []protocol.Device
	for _, d := range m.snap.Devices {
		if d.Paired && d.Grants.Shell && !d.Self {
			out = append(out, d)
		}
	}
	return out
}

func (m Model) handleKey(msg tea.KeyMsg) (tea.Model, tea.Cmd) {
	if msg.Type == tea.KeyCtrlC {
		return m, tea.Quit
	}
	if m.modal != modalNone {
		return m.handleModalKey(msg)
	}
	key := msg.String()
	if msg.Type == tea.KeyRunes {
		key = string(msg.Runes)
	}
	switch key {
	case "q":
		return m, tea.Quit
	case "?":
		m.modal = modalHelp
		return m, nil
	case "1", "2", "3", "4", "5":
		idx := int(key[0] - '1')
		m.tab = Tab(idx)
		m.notice = ""
		return m, nil
	case "tab":
		m.tab = (m.tab + 1) % tabCount
		return m, nil
	case "shift+tab":
		if m.tab == 0 {
			m.tab = tabCount - 1
		} else {
			m.tab--
		}
		return m, nil
	}
	switch m.tab {
	case TabDevices:
		return m.handleDevicesKey(key)
	case TabInbox:
		return m.handleInboxKey(key)
	case TabClipboard:
		return m.handleClipboardKey(key)
	case TabSettings:
		return m.handleSettingsKey(key)
	case TabShell:
		return m.handleShellKey(key)
	}
	return m, nil
}

func (m Model) handleDevicesKey(key string) (tea.Model, tea.Cmd) {
	switch key {
	case "up", "k":
		if m.deviceIndex > 0 {
			m.deviceIndex--
		}
		return m, nil
	case "down", "j":
		if m.deviceIndex < len(m.snap.Devices)-1 {
			m.deviceIndex++
		}
		return m, nil
	}
	if len(m.snap.Devices) == 0 {
		return m, nil
	}
	dev := m.snap.Devices[m.deviceIndex]
	switch key {
	case "enter", " ":
		if dev.Paired {
			if dev.Grants.Send {
				if m.checked[dev.NodeID] {
					delete(m.checked, dev.NodeID)
				} else {
					m.checked[dev.NodeID] = true
				}
			} else {
				m.notice = "Send permission is off for " + dev.Name
			}
			return m, nil
		}
		m.notice = "Sending pair request to " + dev.Name + "..."
		m.errMsg = ""
		target := dev.NodeID
		return m, actionCmd("Pair request sent to "+dev.Name, func(ctx context.Context) error {
			return m.backend.Pair(ctx, target)
		})
	case "p":
		if dev.Paired {
			m.notice = dev.Name + " is already paired"
			return m, nil
		}
		m.notice = "Sending pair request to " + dev.Name + "..."
		m.errMsg = ""
		target := dev.NodeID
		return m, actionCmd("Pair request sent to "+dev.Name, func(ctx context.Context) error {
			return m.backend.Pair(ctx, target)
		})
	case "s":
		targets := m.checkedSendTargets(dev)
		if len(targets) == 0 {
			m.notice = "Select a paired device with send permission first"
			return m, nil
		}
		m.modal = modalSend
		m.sendTargets = targets
		m.sendInput = ""
		m.notice = ""
		return m, nil
	case "u":
		if !dev.Paired {
			m.notice = "Device is not paired"
			return m, nil
		}
		name := dev.Name
		target := dev.NodeID
		m.notice = "Unpairing " + name + "..."
		return m, actionCmd("Unpaired "+name, func(ctx context.Context) error {
			return m.backend.Unpair(ctx, target)
		})
	case "g":
		if !dev.Paired {
			m.notice = "Device is not paired"
			return m, nil
		}
		m.modal = modalGrants
		m.grantDevice = dev
		m.grantGrants = dev.Grants
		return m, nil
	}
	return m, nil
}

func (m Model) checkedSendTargets(selected protocol.Device) []string {
	var targets []string
	for _, d := range m.snap.Devices {
		if d.Paired && d.Grants.Send && m.checked[d.NodeID] {
			targets = append(targets, d.NodeID)
		}
	}
	if len(targets) == 0 && selected.Paired && selected.Grants.Send {
		targets = append(targets, selected.NodeID)
	}
	return targets
}

func (m Model) handleInboxKey(key string) (tea.Model, tea.Cmd) {
	switch key {
	case "up", "k":
		if m.inboxIndex > 0 {
			m.inboxIndex--
		}
		return m, nil
	case "down", "j":
		if m.inboxIndex < len(m.snap.Inbox)-1 {
			m.inboxIndex++
		}
		return m, nil
	}
	if len(m.snap.Inbox) == 0 {
		return m, nil
	}
	item := m.snap.Inbox[m.inboxIndex]
	switch key {
	case "enter":
		m.modal = modalDetail
		m.detailItem = item
		return m, nil
	case "c":
		if item.Direction != "in" || item.Kind != protocol.KindText {
			m.notice = "Only received text items can be copied"
			return m, nil
		}
		id := item.ID
		return m, actionCmd("Copied text to clipboard", func(ctx context.Context) error {
			return m.backend.CopyInbox(ctx, id)
		})
	case "d":
		id := item.ID
		return m, actionCmd("Deleted inbox item", func(ctx context.Context) error {
			return m.backend.DeleteInbox(ctx, id)
		})
	}
	return m, nil
}

func (m Model) handleClipboardKey(key string) (tea.Model, tea.Cmd) {
	rows := 1 + len(m.snap.Clipboard.Devices)
	switch key {
	case "up", "k":
		if m.clipboardIndex > 0 {
			m.clipboardIndex--
		}
		return m, nil
	case "down", "j":
		if m.clipboardIndex < rows-1 {
			m.clipboardIndex++
		}
		return m, nil
	case "enter", " ":
		if m.clipboardIndex == 0 {
			want := !m.snap.Clipboard.Status.MasterEnabled
			return m, actionCmd("Clipboard auto-sync "+onOffLabel(want), func(ctx context.Context) error {
				return m.backend.SetClipboardMaster(ctx, want)
			})
		}
		idx := m.clipboardIndex - 1
		if idx < 0 || idx >= len(m.snap.Clipboard.Devices) {
			return m, nil
		}
		dev := m.snap.Clipboard.Devices[idx]
		want := !dev.Enabled
		return m, actionCmd("Auto-sync for "+dev.Name+" "+onOffLabel(want), func(ctx context.Context) error {
			return m.backend.SetClipboardDevice(ctx, dev.NodeID, want)
		})
	}
	return m, nil
}

func (m Model) handleSettingsKey(key string) (tea.Model, tea.Cmd) {
	switch key {
	case "up", "k":
		if m.settingsIndex > 0 {
			m.settingsIndex--
		}
		return m, nil
	case "down", "j":
		if m.settingsIndex < 3 {
			m.settingsIndex++
		}
		return m, nil
	case "enter":
		if m.settingsIndex == 0 {
			m.modal = modalRename
			m.renameInput = m.snap.Status.DeviceName
		} else if m.settingsIndex == 1 {
			m.notice = "Connection state: " + m.snap.Status.State
		} else if m.settingsIndex == 2 {
			m.notice = "Notifications use notify-send when available"
		} else {
			m.notice = "taildots " + m.version
		}
		return m, nil
	}
	return m, nil
}

func (m Model) handleShellKey(key string) (tea.Model, tea.Cmd) {
	rows := len(m.snap.ShellApprovals) + len(m.snap.ShellSessions)
	devices := m.shellGrantedDevices()
	switch key {
	case "up", "k":
		if m.shellIndex > 0 {
			m.shellIndex--
		}
		return m, nil
	case "down", "j":
		if rows > 0 && m.shellIndex < rows-1 {
			m.shellIndex++
		}
		return m, nil
	case "[":
		if m.shellDeviceIdx > 0 {
			m.shellDeviceIdx--
		}
		return m, nil
	case "]":
		if m.shellDeviceIdx < len(devices)-1 {
			m.shellDeviceIdx++
		}
		return m, nil
	}
	if len(m.snap.ShellApprovals) > 0 && m.shellIndex < len(m.snap.ShellApprovals) {
		req := m.snap.ShellApprovals[m.shellIndex]
		switch key {
		case "enter":
			m.shellReq = req
			m.modal = modalShellApproval
		}
		return m, nil
	}
	sessIdx := m.shellIndex - len(m.snap.ShellApprovals)
	if sessIdx >= 0 && sessIdx < len(m.snap.ShellSessions) {
		sess := m.snap.ShellSessions[sessIdx]
		if key == "x" {
			id := sess.SessionID
			return m, actionCmd("Closed shell session "+id, func(ctx context.Context) error {
				return m.backend.CloseShellSession(ctx, id)
			})
		}
		return m, nil
	}
	if key == "enter" && len(devices) > 0 {
		target := devices[m.shellDeviceIdx]
		return m, launchShell(target)
	}
	return m, nil
}

func (m Model) handleModalKey(msg tea.KeyMsg) (tea.Model, tea.Cmd) {
	key := msg.String()
	if msg.Type == tea.KeyRunes {
		key = string(msg.Runes)
	}
	switch m.modal {
	case modalHelp, modalDetail:
		if key == "esc" || key == "enter" || key == "q" || key == "?" {
			m.modal = modalNone
		}
		return m, nil
	case modalShellApproval:
		req := m.shellReq
		switch key {
		case "y", "enter":
			m.modal = modalNone
			return m, actionCmd("Approved shell request", func(ctx context.Context) error {
				return m.backend.ApproveShell(ctx, req.ApprovalID, false)
			})
		case "t":
			m.modal = modalNone
			return m, actionCmd("Approved shell request for 15m", func(ctx context.Context) error {
				return m.backend.ApproveShell(ctx, req.ApprovalID, true)
			})
		case "n", "esc":
			m.modal = modalNone
			return m, actionCmd("Denied shell request", func(ctx context.Context) error {
				return m.backend.DenyShell(ctx, req.ApprovalID)
			})
		}
		return m, nil
	case modalPair:
		switch {
		case key == "1":
			m.pairGrants.Send = !m.pairGrants.Send
		case key == "2":
			m.pairGrants.Clipboard = !m.pairGrants.Clipboard
		case key == "3":
			m.pairGrants.Shell = !m.pairGrants.Shell
		case key == "y":
			req := m.pairReq
			grants := m.pairGrants
			m.modal = modalNone
			return m, actionCmd("Paired with "+req.Name, func(ctx context.Context) error {
				return m.backend.ApprovePair(ctx, req.RequestID, grants)
			})
		case key == "n", key == "esc":
			req := m.pairReq
			m.modal = modalNone
			return m, actionCmd("Pair request denied", func(ctx context.Context) error {
				return m.backend.DenyPair(ctx, req.RequestID)
			})
		}
		return m, nil
	case modalGrants:
		switch {
		case key == "1":
			m.grantGrants.Send = !m.grantGrants.Send
		case key == "2":
			m.grantGrants.Clipboard = !m.grantGrants.Clipboard
		case key == "3":
			m.grantGrants.Shell = !m.grantGrants.Shell
		case key == "y", key == "enter":
			dev := m.grantDevice
			grants := m.grantGrants
			m.modal = modalNone
			return m, actionCmd("Grants updated for "+dev.Name, func(ctx context.Context) error {
				return m.backend.SetGrants(ctx, dev.NodeID, grants)
			})
		case key == "n", key == "esc":
			m.modal = modalNone
		}
		return m, nil
	case modalSend:
		switch msg.Type {
		case tea.KeyEnter:
			text := m.sendInput
			if strings.TrimSpace(text) == "" {
				m.notice = "Text must not be empty"
				m.modal = modalNone
				return m, nil
			}
			targets := append([]string(nil), m.sendTargets...)
			m.modal = modalNone
			m.sendInput = ""
			return m, actionCmd("Queued text for delivery", func(ctx context.Context) error {
				return m.backend.SendText(ctx, targets, text)
			})
		case tea.KeyEsc:
			m.modal = modalNone
			m.sendInput = ""
		case tea.KeyBackspace:
			if len(m.sendInput) > 0 {
				r := []rune(m.sendInput)
				m.sendInput = string(r[:len(r)-1])
			}
		case tea.KeySpace:
			m.sendInput += " "
		case tea.KeyRunes:
			m.sendInput += string(msg.Runes)
		}
		return m, nil
	case modalRename:
		switch msg.Type {
		case tea.KeyEnter:
			name := strings.TrimSpace(m.renameInput)
			if name == "" {
				m.notice = "Device name must not be empty"
				m.modal = modalNone
				return m, nil
			}
			m.modal = modalNone
			return m, actionCmd("Device renamed to "+name, func(ctx context.Context) error {
				return m.backend.Rename(ctx, name)
			})
		case tea.KeyEsc:
			m.modal = modalNone
		case tea.KeyBackspace:
			if len(m.renameInput) > 0 {
				r := []rune(m.renameInput)
				m.renameInput = string(r[:len(r)-1])
			}
		case tea.KeySpace:
			m.renameInput += " "
		case tea.KeyRunes:
			m.renameInput += string(msg.Runes)
		}
		return m, nil
	}
	return m, nil
}

func onOffLabel(b bool) string {
	if b {
		return "on"
	}
	return "off"
}

func maxInt(a, b int) int {
	if a > b {
		return a
	}
	return b
}
