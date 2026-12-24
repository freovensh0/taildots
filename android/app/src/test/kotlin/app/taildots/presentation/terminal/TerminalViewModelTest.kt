package app.taildots.presentation.terminal

import app.taildots.core.CoreFailure
import app.taildots.core.CoreErrorKind
import app.taildots.core.IncomingShellApproval
import app.taildots.core.ShellClientSession
import app.taildots.core.ShellExit
import app.taildots.core.ShellFrame
import app.taildots.core.ShellSessionInfo
import app.taildots.testing.FakeTailnetRepository
import app.taildots.testing.MainDispatcherRule
import app.taildots.testing.device
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class TerminalViewModelTest {

    @get:Rule
    val mainRule = MainDispatcherRule()

    private fun approval(id: String = "approval-1") = IncomingShellApproval(
        approvalId = id,
        nodeId = "peer-1",
        name = "laptop",
        kind = "exec",
        cwd = "/home/deploy",
        argv = listOf("ls", "-la"),
        expiresAt = 1_700_000_000_000L,
    )

    private fun shellDevice(id: String = "peer-1") = device(
        id = id,
        name = "laptop",
        paired = true,
        online = true,
        grants = app.taildots.core.Grants(send = true, clipboard = false, shell = true),
    )

    private fun createViewModel(repo: FakeTailnetRepository, pollIntervalMs: Long = 1_000_000L) =
        TerminalViewModel(repo, pollIntervalMs)

    @Test
    fun loadsDevicesApprovalsAndSessions() = runTest(mainRule.bodyDispatcher) {
        val repo = FakeTailnetRepository()
        repo.devicesFlow.value = listOf(shellDevice(), device(id = "peer-2", name = "tablet", grants = app.taildots.core.Grants(send = true)))
        repo.incomingShellApprovalsHandler = { Result.success(listOf(approval())) }
        repo.shellSessionsHandler = {
            Result.success(listOf(ShellSessionInfo("s-1", "peer-1", "laptop", "session", "/tmp", emptyList(), "attached", true, 80, 24, 0L)))
        }
        val vm = createViewModel(repo)
        mainRule.runCurrent()

        val state = vm.state.value
        assertFalse(state.loading)
        assertEquals(1, state.shellDevices.size)
        assertEquals("peer-1", state.shellDevices.first().nodeId)
        assertEquals(1, state.approvals.size)
        assertEquals("approval-1", state.dialogApproval?.approvalId)
        assertEquals(1, state.sessions.size)
    }

    @Test
    fun approveAndTrustSendCorrectRequest() = runTest(mainRule.bodyDispatcher) {
        val repo = FakeTailnetRepository()
        var remaining = listOf(approval())
        repo.incomingShellApprovalsHandler = { Result.success(remaining) }
        repo.approveShellHandler = { _, trust ->
            assertEquals(true, trust)
            remaining = emptyList()
            Result.success(Unit)
        }
        val vm = createViewModel(repo)
        mainRule.runCurrent()
        vm.approveApproval("approval-1", trust = true)
        mainRule.runCurrent()

        assertEquals(listOf("approval-1" to true), repo.shellApproved)
        val state = vm.state.value
        assertNull(state.dialogApproval)
        assertTrue(state.approvals.isEmpty())
        assertEquals("Shell request approved. This device will not ask again until shell access is revoked.", state.message)
    }

    @Test
    fun denyRemovesRequestAndShowsErrorOnFailure() = runTest(mainRule.bodyDispatcher) {
        val repo = FakeTailnetRepository()
        repo.incomingShellApprovalsHandler = { Result.success(listOf(approval())) }
        repo.denyShellHandler = { Result.failure(CoreFailure(CoreErrorKind.Forbidden, "shell grant is off")) }
        val vm = createViewModel(repo)
        mainRule.runCurrent()
        vm.denyApproval("approval-1")
        mainRule.runCurrent()
        assertEquals(listOf("approval-1"), repo.shellDenied)
        assertEquals("shell grant is off", vm.state.value.error)
        assertFalse(vm.state.value.approvalBusy)
    }

    @Test
    fun dismissDialogKeepsApprovalListed() = runTest(mainRule.bodyDispatcher) {
        val repo = FakeTailnetRepository()
        repo.incomingShellApprovalsHandler = { Result.success(listOf(approval())) }
        val vm = createViewModel(repo)
        mainRule.runCurrent()
        vm.dismissApprovalDialog()
        assertNull(vm.state.value.dialogApproval)
        assertEquals(1, vm.state.value.approvals.size)
        vm.refresh()
        mainRule.runCurrent()
        assertNull(vm.state.value.dialogApproval)
        vm.reviewApproval(approval())
        assertEquals("approval-1", vm.state.value.dialogApproval?.approvalId)
    }

    @Test
    fun openDeviceWaitsForApprovalAttachesAndReadsOutput() = runTest(mainRule.bodyDispatcher) {
        val repo = FakeTailnetRepository()
        repo.devicesFlow.value = listOf(shellDevice())
        val gate = CompletableDeferred<Result<ShellClientSession>>()
        repo.waitShellApprovalHandler = { gate.await() }
        val readGate = CompletableDeferred<Unit>()
        val frames = ArrayDeque(
            listOf(
                ShellFrame(ShellFrame.STDOUT, "hello\n".encodeToByteArray()),
                ShellFrame(ShellFrame.EXIT, """{"exit_code":0}""".encodeToByteArray()),
            ),
        )
        repo.readShellFrameHandler = { _, _ ->
            readGate.await()
            if (frames.isEmpty()) Result.success(ShellFrame(0, ByteArray(0))) else Result.success(frames.removeFirst())
        }
        val vm = createViewModel(repo)
        mainRule.runCurrent()

        vm.openDevice("peer-1", cols = 90, rows = 30)
        mainRule.runCurrent()
        assertEquals("waiting", vm.state.value.connection)
        assertEquals("local-1", vm.state.value.activeLocalId)
        assertTrue(repo.shellOpened.first().containsAll(listOf("peer-1", "session", 90, 30)))

        gate.complete(
            Result.success(
                ShellClientSession("local-1", "approval-1", "approved", "peer-1", "laptop", "session", "session-1", "", 0L),
            ),
        )
        mainRule.runCurrent()
        assertEquals("attached", vm.state.value.connection)
        assertTrue(repo.shellAttached.contains("local-1"))
        assertEquals(listOf(90 to 30), repo.shellResized)

        readGate.complete(Unit)
        mainRule.runCurrent()
        mainRule.runCurrent()
        assertEquals("hello", vm.state.value.terminalLines.joinToString("\n") { it.text }.trim())
        assertEquals("exited", vm.state.value.connection)
        assertEquals(0, vm.state.value.exitCode)
    }

    @Test
    fun openWithoutGrantShowsError() = runTest(mainRule.bodyDispatcher) {
        val repo = FakeTailnetRepository()
        repo.devicesFlow.value = listOf(device(id = "peer-2", name = "tablet", grants = app.taildots.core.Grants(send = true)))
        val vm = createViewModel(repo)
        mainRule.runCurrent()
        vm.openDevice("peer-2")
        assertEquals("Shell access is not granted for this device.", vm.state.value.error)
        assertTrue(repo.shellOpened.isEmpty())
    }

    @Test
    fun approvalDeniedShowsErrorAndCancels() = runTest(mainRule.bodyDispatcher) {
        val repo = FakeTailnetRepository()
        repo.devicesFlow.value = listOf(shellDevice())
        repo.waitShellApprovalHandler = { Result.failure(CoreFailure(CoreErrorKind.Denied, "shell request denied")) }
        val vm = createViewModel(repo)
        mainRule.runCurrent()
        vm.openDevice("peer-1")
        mainRule.runCurrent()
        assertEquals("error", vm.state.value.connection)
        assertTrue(vm.state.value.error?.contains("denied") == true)
        assertTrue(repo.shellCancelled.contains("local-1"))
    }

    @Test
    fun detachReconnectResizeInputAndClose() = runTest(mainRule.bodyDispatcher) {
        val repo = FakeTailnetRepository()
        repo.devicesFlow.value = listOf(shellDevice())
        repo.readShellFrameHandler = { _, _ -> Result.success(ShellFrame(0, ByteArray(0))) }
        val vm = createViewModel(repo)
        mainRule.runCurrent()
        vm.openDevice("peer-1", cols = 80, rows = 24)
        mainRule.runCurrent()
        assertEquals("attached", vm.state.value.connection)

        vm.sendInput("ls\n")
        vm.sendInput("", TerminalKey.Escape)
        vm.sendInput("", TerminalKey.ArrowUp)
        vm.sendCtrl('c')
        vm.resize(120, 40)
        mainRule.runCurrent()
        assertTrue(repo.shellWritten.any { it.first == ShellFrame.STDIN && it.second.contentEquals("ls\n".encodeToByteArray()) })
        assertTrue(repo.shellWritten.any { it.first == ShellFrame.STDIN && it.second.contentEquals("\u001b".encodeToByteArray()) })
        assertTrue(repo.shellWritten.any { it.first == ShellFrame.STDIN && it.second.contentEquals("\u001b[A".encodeToByteArray()) })
        assertTrue(repo.shellWritten.any { it.first == ShellFrame.STDIN && it.second.contentEquals("\u0003".encodeToByteArray()) })
        assertTrue(repo.shellResized.contains(120 to 40))

        vm.disconnect()
        mainRule.runCurrent()
        assertEquals("detached", vm.state.value.connection)
        assertTrue(repo.shellDetached.contains("local-1"))

        repo.attachShellExistingHandler = { target, sessionId, cols, rows ->
            Result.success(
                ShellClientSession("local-2", "approval-2", "approved", target, "laptop", "session", sessionId, "", 0L),
            )
        }
        vm.reconnect(cols = 100, rows = 30)
        mainRule.runCurrent()
        assertTrue(repo.shellOpened.any { it.size == 4 && it[0] == "peer-1" && it[1] == "session-1" })
        assertEquals("attached", vm.state.value.connection)

        vm.closeActive()
        mainRule.runCurrent()
        assertEquals("idle", vm.state.value.connection)
        assertNull(vm.state.value.activeLocalId)
        assertTrue(repo.shellCancelled.isNotEmpty())
    }

    @Test
    fun readFailureMarksDetachedAndReconnectReattaches() = runTest(mainRule.bodyDispatcher) {
        val repo = FakeTailnetRepository()
        repo.devicesFlow.value = listOf(shellDevice())
        repo.readShellFrameHandler = { _, _ ->
            Result.failure(CoreFailure(CoreErrorKind.DeviceOffline, "shell connection closed"))
        }
        val vm = createViewModel(repo)
        mainRule.runCurrent()
        vm.openDevice("peer-1", cols = 90, rows = 30)
        mainRule.runCurrent()
        mainRule.runCurrent()
        assertEquals("detached", vm.state.value.connection)
        assertEquals("Connection lost. Reconnect to continue.", vm.state.value.message)

        repo.attachShellExistingHandler = { target, sessionId, cols, rows ->
            Result.success(
                ShellClientSession("local-2", "approval-2", "approved", target, "laptop", "session", sessionId, "", 0L),
            )
        }
        repo.readShellFrameHandler = { _, _ -> Result.success(ShellFrame(0, ByteArray(0))) }
        vm.reconnect(cols = 100, rows = 30)
        mainRule.runCurrent()
        assertEquals("attached", vm.state.value.connection)
        assertTrue(repo.shellOpened.any { it.size == 4 && it[0] == "peer-1" && it[1] == "session-1" })
    }

    @Test
    fun parserErrorFrameShowsError() = runTest(mainRule.bodyDispatcher) {
        val repo = FakeTailnetRepository()
        repo.devicesFlow.value = listOf(shellDevice())
        val frames = ArrayDeque(
            listOf(ShellFrame(ShellFrame.ERROR, """{"code":"internal","message":"pty failed"}""".encodeToByteArray())),
        )
        repo.readShellFrameHandler = { _, _ ->
            if (frames.isEmpty()) Result.success(ShellFrame(0, ByteArray(0))) else Result.success(frames.removeFirst())
        }
        val vm = createViewModel(repo)
        mainRule.runCurrent()
        vm.openDevice("peer-1")
        mainRule.runCurrent()
        assertEquals("error", vm.state.value.connection)
        assertEquals("pty failed", vm.state.value.error)
        assertNotNull(vm.state.value.error)
    }

    @Test
    fun closeSessionUpdatesList() = runTest(mainRule.bodyDispatcher) {
        val repo = FakeTailnetRepository()
        repo.shellSessionsHandler = {
            Result.success(listOf(ShellSessionInfo("s-1", "peer-1", "laptop", "exec", "/tmp", listOf("ls"), "attached", true, 80, 24, 0L)))
        }
        val vm = createViewModel(repo)
        mainRule.runCurrent()
        assertEquals(1, vm.state.value.sessions.size)
        vm.closeSession("s-1")
        mainRule.runCurrent()
        assertEquals(listOf("s-1"), repo.shellClosed)
        assertTrue(vm.state.value.sessions.isEmpty())
    }

    @Test
    fun parserHandlesAnsiColorsCursorAndBounds() {
        val parser = AnsiParser(maxLines = 3, maxColumns = 8)
        parser.feed("""\u001b[31mred\u001b[0m plain\r\nsecond\n\u001b[2Jclear""".encodeToByteArray())
        val text = parser.plainText()
        assertTrue(text.contains("clear"))
        assertFalse(text.contains("red"))
        parser.feed("""0123456789""".encodeToByteArray())
        assertTrue(parser.lines().size <= 3)
        val styled = parser.styledLines()
        assertTrue(styled.isNotEmpty())

        val parser2 = AnsiParser(maxLines = 10, maxColumns = 20)
        parser2.feed("ab\u001b[1;2HX".encodeToByteArray())
        assertEquals("aX", parser2.plainText().lines().first())
        parser2.feed("\u001b[31mZ\u001b[0m".encodeToByteArray())
        val colored = parser2.styledLines().first { it.first == 'Z' }
        assertEquals(1, colored.second.foreground)
        parser2.feed("\u001b[38;5;196mQ".encodeToByteArray())
        val ext = parser2.styledLines().first { it.first == 'Q' }
        assertEquals(196, ext.second.foreground)
    }

    @Test
    fun parserTruncatesLongLinesAndKeepsBoundedLines() {
        val parser = AnsiParser(maxLines = 2, maxColumns = 4)
        parser.feed("""abcdefghij""".encodeToByteArray())
        assertTrue(parser.plainText().lines().all { it.length <= 4 })
        parser.feed("""\n1\n2\n3\n4""".encodeToByteArray())
        assertTrue(parser.lines().size <= 2)
    }

    @Test
    fun parserHandlesBackspaceTabAndErase() {
        val parser = AnsiParser(maxLines = 5, maxColumns = 20)
        parser.feed("abc\bX\tY".encodeToByteArray())
        assertTrue(parser.plainText().startsWith("abX"))
        parser.feed("\u001b[K".encodeToByteArray())
        assertTrue(parser.plainText().isNotBlank())
    }

    @Test
    fun shellExitParsing() {
        val exit = app.taildots.core.CoreJson.parseShellExit("""{"exit_code":7,"error":"boom"}""".encodeToByteArray())
        assertEquals(ShellExit(7, "boom"), exit)
    }
}
