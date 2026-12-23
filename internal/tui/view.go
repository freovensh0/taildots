package tui

import (
	"fmt"
	"strings"
	"time"

	"github.com/charmbracelet/lipgloss"

	"github.com/freovensh0/taildots/internal/daemon"
	"github.com/freovensh0/taildots/internal/protocol"
)

var (
	styleBold     = lipgloss.NewStyle().Bold(true)
	styleDim      = lipgloss.NewStyle().Faint(true)
	styleActive   = lipgloss.NewStyle().Reverse(true).Bold(true)
	styleSelected = lipgloss.NewStyle().Reverse(true)
)

var tabNames = []string{"DEVICES", "INBOX", "CLIPBOARD", "SETTINGS", "SHELL"}

func (m Model) View() string {
	if m.width < 80 || m.height < 24 {
		msg := fmt.Sprintf("Terminal too small: need 80x24, have %dx%d", m.width, m.height)
		return lipgloss.Place(maxInt(m.width, 1), maxInt(m.height, 1), lipgloss.Center, lipgloss.Center, msg)
	}
	if m.daemonDown {
		lines := []string{
			styleBold.Render("taildots daemon unavailable"),
			"",
			"Start the service with: taildots up",
			"Or run in the foreground: taildots daemon --foreground",
			"",
			styleDim.Render(m.downText),
			"",
			"Press q to quit, r to retry.",
		}
		return lipgloss.Place(m.width, m.height, lipgloss.Center, lipgloss.Center, strings.Join(lines, "\n"))
	}
	var out []string
	out = append(out, m.renderTabs())
	out = append(out, m.renderDotHeader())
	out = append(out, styleDim.Render(strings.Repeat("-", m.width-1)))

	bodyHeight := m.height - 6
	var body []string
	if m.modal != modalNone {
		body = m.renderModal()
	} else {
		switch m.tab {
		case TabDevices:
			body = m.renderDevices()
		case TabInbox:
			body = m.renderInbox()
		case TabClipboard:
			body = m.renderClipboard()
		case TabSettings:
			body = m.renderSettings()
		case TabShell:
			body = m.renderShell()
		}
	}
	if len(body) > bodyHeight {
		body = body[:bodyHeight]
	}
	out = append(out, body...)
	for len(out) < m.height-3 {
		out = append(out, "")
	}
	out = append(out, styleDim.Render(strings.Repeat("-", m.width-1)))
	out = append(out, m.renderStatusLine())
	out = append(out, m.renderFooterLine())
	return strings.Join(out, "\n")
}

func (m Model) renderTabs() string {
	var parts []string
	for i, name := range tabNames {
		label := " " + name + " "
		if Tab(i) == m.tab && m.modal == modalNone {
			parts = append(parts, styleActive.Render(label))
		} else {
			parts = append(parts, styleDim.Render(label))
		}
	}
	return " " + strings.Join(parts, " ")
}

func (m Model) renderDotHeader() string {
	state := m.snap.Status.State
	if state == "" {
		state = "starting"
	}
	name := m.snap.Status.DeviceName
	if name == "" {
		name = "unconfigured"
	}
	pattern := ".::."
	return " " + styleBold.Render(pattern) + "  taildots  " + styleBold.Render(pattern) + "   state: " + state + "   device: " + name
}

func (m Model) renderStatusLine() string {
	st := m.snap.Status
	line := fmt.Sprintf(" tailnet: %s | device: %s | paired: %d online: %d | version: %s", orDefault(st.State, "starting"), orDefault(st.DeviceName, "-"), st.PairedCount, st.OnlineCount, m.version)
	return fitLine(line, m.width-1)
}

func (m Model) renderFooterLine() string {
	if m.errMsg != "" {
		return fitLine(" error: "+m.errMsg, m.width-1)
	}
	if m.notice != "" {
		return fitLine(" "+m.notice, m.width-1)
	}
	return styleDim.Render(fitLine(" 1-4 tabs  j/k move  Enter act  s send  p pair  g grants  ? help  q quit", m.width-1))
}

func (m Model) renderDevices() []string {
	lines := []string{styleBold.Render(" DEVICES") + "  paired and tailnet peers"}
	if len(m.snap.Devices) == 0 {
		lines = append(lines, "", "  No devices discovered yet.")
		lines = append(lines, styleDim.Render("  Run `taildots devices` or wait for the 30s discovery refresh."))
		return lines
	}
	for i, d := range m.snap.Devices {
		cursor := "  "
		prefix := "  "
		if i == m.deviceIndex {
			cursor = "> "
		}
		if d.Paired {
			if m.checked[d.NodeID] {
				prefix = "  [x] "
			} else {
				prefix = "  [ ] "
			}
		} else {
			prefix = "  [-] "
		}
		state := "unpaired offline"
		if d.Paired {
			if d.Online {
				state = "online"
			} else {
				state = "offline"
			}
		} else if d.Online {
			state = "unpaired online"
		}
		grants := "send:" + onOffLabel(d.Grants.Send) + " clipboard:" + onOffLabel(d.Grants.Clipboard) + " shell:" + onOffLabel(d.Grants.Shell)
		row := fmt.Sprintf("%s%s%-20s %-16s %s", cursor, prefix, fitName(d.Name, 20), state, grants)
		row = fitLine(row, m.width-1)
		if i == m.deviceIndex {
			lines = append(lines, styleSelected.Render(row))
		} else {
			lines = append(lines, row)
		}
	}
	lines = append(lines, "")
	lines = append(lines, styleDim.Render(" Enter/space check  s send text  p pair  u unpair  g grants"))
	return lines
}

func (m Model) renderInbox() []string {
	lines := []string{styleBold.Render(" INBOX") + "  received and sent history (30 day expiry)"}
	if len(m.snap.Inbox) == 0 {
		lines = append(lines, "", "  Inbox is empty.")
		return lines
	}
	for i, item := range m.snap.Inbox {
		cursor := "  "
		if i == m.inboxIndex {
			cursor = "> "
		}
		dir := "IN "
		if item.Direction == "sent" {
			dir = "OUT"
		}
		label := item.Name
		if label == "" && item.Kind == protocol.KindText {
			label = snippetText(item.Text, 26)
		}
		if label == "" {
			label = "-"
		}
		row := fmt.Sprintf("%s%s %-8s %-16s %-24s %s", cursor, dir, item.Kind, fitName(item.PeerName, 16), label, item.Status)
		row = fitLine(row, m.width-1)
		if i == m.inboxIndex {
			lines = append(lines, styleSelected.Render(row))
		} else {
			lines = append(lines, row)
		}
	}
	lines = append(lines, "")
	lines = append(lines, styleDim.Render(" Enter details  c copy received text  d delete"))
	return lines
}

func (m Model) renderClipboard() []string {
	info := m.snap.Clipboard
	lines := []string{styleBold.Render(" CLIPBOARD") + "  optional text auto-sync, no history kept"}
	masterRow := fmt.Sprintf("  [%s] Master auto-sync", checkbox(info.Status.MasterEnabled))
	if m.clipboardIndex == 0 {
		lines = append(lines, styleSelected.Render(fitLine("> "+masterRow, m.width-1)))
	} else {
		lines = append(lines, fitLine("  "+masterRow, m.width-1))
	}
	lines = append(lines, fmt.Sprintf("  Tool: %s", orDefault(info.Status.Tool, "unknown")))
	if info.Status.ToolError != "" {
		lines = append(lines, "  Tool error: "+info.Status.ToolError)
	}
	if info.Status.LastSyncUnix > 0 {
		lines = append(lines, fmt.Sprintf("  Last sync: %s", formatUnix(info.Status.LastSyncUnix)))
	}
	if info.Status.LastError != "" {
		lines = append(lines, "  Last error: "+info.Status.LastError)
	}
	lines = append(lines, "")
	lines = append(lines, styleBold.Render(" Devices"))
	if len(info.Devices) == 0 {
		lines = append(lines, "  No paired devices.")
		return lines
	}
	for i, d := range info.Devices {
		idx := i + 1
		row := fmt.Sprintf("  [%s] %-20s grant:%s", checkbox(d.Enabled), fitName(d.Name, 20), onOffLabel(d.Grant))
		if idx == m.clipboardIndex {
			lines = append(lines, styleSelected.Render(fitLine("> "+row, m.width-1)))
		} else {
			lines = append(lines, fitLine("  "+row, m.width-1))
		}
	}
	lines = append(lines, "")
	lines = append(lines, styleDim.Render(" Enter/space toggle  both devices must allow sync"))
	return lines
}

func (m Model) renderSettings() []string {
	st := m.snap.Status
	rows := []struct {
		label string
		value string
	}{
		{"Device name", orDefault(st.DeviceName, "-")},
		{"Connection", orDefault(st.State, "starting")},
		{"Notifications", "notify-send when available"},
		{"Version", m.version},
	}
	lines := []string{styleBold.Render(" SETTINGS")}
	for i, r := range rows {
		cursor := "  "
		if i == m.settingsIndex {
			cursor = "> "
		}
		row := fmt.Sprintf("%s%-16s %s", cursor, r.label, r.value)
		row = fitLine(row, m.width-1)
		if i == m.settingsIndex {
			lines = append(lines, styleSelected.Render(row))
		} else {
			lines = append(lines, row)
		}
	}
	lines = append(lines, "")
	lines = append(lines, styleDim.Render(" Enter edit device name on row 1"))
	lines = append(lines, styleDim.Render(" Paired device management lives in the Devices tab (u unpair, g grants)."))
	return lines
}

func (m Model) renderShell() []string {
	lines := []string{styleBold.Render(" SHELL") + "  remote shell approvals and active sessions"}
	rows := len(m.snap.ShellApprovals) + len(m.snap.ShellSessions)
	idx := 0
	if len(m.snap.ShellApprovals) > 0 {
		lines = append(lines, styleBold.Render(" Pending approvals"))
		for _, a := range m.snap.ShellApprovals {
			row := "  " + fitName(a.Name, 16) + "  " + a.Kind + "  " + shellRequestDetail(a)
			row = fitLine(row, m.width-1)
			if idx == m.shellIndex {
				lines = append(lines, styleSelected.Render(row))
			} else {
				lines = append(lines, row)
			}
			idx++
		}
	}
	if len(m.snap.ShellSessions) > 0 {
		lines = append(lines, styleBold.Render(" Active sessions"))
		for _, s := range m.snap.ShellSessions {
			row := "  " + shortSessionID(s.SessionID) + "  " + fitName(s.PeerName, 16) + "  " + s.Kind + "  " + s.Status
			if len(s.Argv) > 0 {
				row += "  " + strings.Join(s.Argv, " ")
			}
			row = fitLine(row, m.width-1)
			if idx == m.shellIndex {
				lines = append(lines, styleSelected.Render(row))
			} else {
				lines = append(lines, row)
			}
			idx++
		}
	}
	if rows == 0 {
		lines = append(lines, "", "  No pending shell approvals or active sessions.")
	}
	lines = append(lines, "")
	devices := m.shellGrantedDevices()
	if len(devices) == 0 {
		lines = append(lines, "  No paired device with the shell grant.")
	} else {
		target := devices[m.shellDeviceIdx]
		lines = append(lines, fmt.Sprintf("  Shell target: < %s >  (%d/%d)", target.Name, m.shellDeviceIdx+1, len(devices)))
	}
	lines = append(lines, styleDim.Render(" Enter approve/open  t trust 15m  n deny  x close session  [/] target"))
	return lines
}

func shellRequestDetail(a protocol.IncomingShellApproval) string {
	if len(a.Argv) > 0 {
		return strings.Join(a.Argv, " ")
	}
	if a.Cwd != "" {
		return a.Cwd
	}
	return "interactive"
}

func shortSessionID(id string) string {
	if len(id) > 8 {
		return id[:8]
	}
	return id
}

func (m Model) renderModal() []string {
	switch m.modal {
	case modalHelp:
		return []string{
			styleBold.Render(" KEY HELP"),
			"",
			"  1-5        switch tabs (Devices, Inbox, Clipboard, Settings, Shell)",
			"  j/k arrows move selection",
			"  Enter      act on selected row",
			"  s          send text to checked/selected paired device",
			"  p          pair selected unpaired device",
			"  u          unpair selected paired device",
			"  g          edit grants for selected paired device",
			"  c          copy received text in Inbox",
			"  d          delete item in Inbox",
			"  5          Shell tab: y approve, t trust 15m, n deny, x close, Enter open",
			"  ?          toggle this help",
			"  q          quit",
			"",
			styleDim.Render(" Esc closes this panel."),
		}
	case modalShellApproval:
		req := m.shellReq
		return []string{
			styleBold.Render(" SHELL REQUEST"),
			"",
			fmt.Sprintf("  From: %s (%s)", req.Name, req.NodeID),
			fmt.Sprintf("  Kind: %s", req.Kind),
			fmt.Sprintf("  Cwd:  %s", orDefault(req.Cwd, "home")),
			fmt.Sprintf("  Command: %s", orDefault(shellRequestDetail(req), "interactive shell")),
			fmt.Sprintf("  Expires: %s", req.ExpiresAt.Format("15:04:05")),
			"",
			styleDim.Render("  y approve once   t trust 15m   n deny   Esc deny"),
		}
	case modalPair:
		lines := []string{
			styleBold.Render(" PAIR REQUEST"),
			"",
			fmt.Sprintf("  From: %s (%s)", m.pairReq.Name, m.pairReq.NodeID),
			fmt.Sprintf("  Expires: %s", m.pairReq.ExpiresAt.Format("15:04:05")),
			"",
			"  Grants to allow this device:",
			fmt.Sprintf("  [1] send:      %s", onOffLabel(m.pairGrants.Send)),
			fmt.Sprintf("  [2] clipboard: %s", onOffLabel(m.pairGrants.Clipboard)),
			fmt.Sprintf("  [3] shell:     %s", onOffLabel(m.pairGrants.Shell)),
			"",
			styleDim.Render("  y approve   n deny   Esc deny   1-3 toggle grants"),
		}
		return lines
	case modalGrants:
		return []string{
			styleBold.Render(" EDIT GRANTS") + "  " + m.grantDevice.Name,
			"",
			fmt.Sprintf("  [1] send:      %s", onOffLabel(m.grantGrants.Send)),
			fmt.Sprintf("  [2] clipboard: %s", onOffLabel(m.grantGrants.Clipboard)),
			fmt.Sprintf("  [3] shell:     %s", onOffLabel(m.grantGrants.Shell)),
			"",
			styleDim.Render("  y save   n/Esc cancel   1-3 toggle"),
		}
	case modalSend:
		lines := []string{
			styleBold.Render(" SEND TEXT"),
			"",
			"  Targets: " + strings.Join(m.sendTargets, ", "),
			"",
			"  " + m.sendInput + "_",
			"",
			styleDim.Render("  Enter queue   Esc cancel"),
		}
		return lines
	case modalRename:
		return []string{
			styleBold.Render(" RENAME DEVICE"),
			"",
			"  " + m.renameInput + "_",
			"",
			styleDim.Render("  Enter save   Esc cancel   letters, digits and hyphens only"),
		}
	case modalDetail:
		item := m.detailItem
		peerLabel := "from"
		if item.Direction == "sent" {
			peerLabel = "to"
		}
		lines := []string{
			styleBold.Render(" ITEM DETAIL"),
			"",
			"  ID: " + item.ID,
			"  Direction: " + item.Direction + " (" + peerLabel + " " + item.PeerName + ")",
			"  Kind: " + item.Kind + "   Status: " + item.Status,
			fmt.Sprintf("  Size: %d bytes", item.Size),
			"  Created: " + item.CreatedAt.Format("2006-01-02 15:04:05"),
			"  Expires: " + item.ExpiresAt.Format("2006-01-02 15:04:05"),
		}
		if item.Error != "" {
			lines = append(lines, "  Error: "+item.Error)
		}
		if item.Kind == protocol.KindText {
			lines = append(lines, "", "  Text:", "  "+strings.ReplaceAll(item.Text, "\n", "\n  "))
		} else {
			if item.Name != "" {
				lines = append(lines, "  Name: "+item.Name)
			}
			if item.Path != "" {
				lines = append(lines, "  Path: "+item.Path)
			}
		}
		lines = append(lines, "", styleDim.Render("  Press Enter or Esc to close."))
		return lines
	}
	return nil
}

func checkbox(on bool) string {
	if on {
		return "x"
	}
	return " "
}

func orDefault(v, def string) string {
	if strings.TrimSpace(v) == "" {
		return def
	}
	return v
}

func fitName(s string, max int) string {
	r := []rune(s)
	if len(r) <= max {
		return s
	}
	if max <= 1 {
		return string(r[:max])
	}
	return string(r[:max-1]) + "~"
}

func fitLine(s string, max int) string {
	if max <= 0 {
		return ""
	}
	if lipgloss.Width(s) <= max {
		return s
	}
	r := []rune(s)
	if len(r) > max-1 {
		return string(r[:max-1]) + "~"
	}
	return s
}

func snippetText(s string, max int) string {
	s = strings.ReplaceAll(s, "\r", " ")
	s = strings.ReplaceAll(s, "\n", " ")
	s = strings.ReplaceAll(s, "\t", " ")
	return fitName(strings.TrimSpace(s), max)
}

func formatUnix(sec int64) string {
	return time.Unix(sec, 0).Format("2006-01-02 15:04:05")
}

var _ = daemon.ClipboardInfo{}
