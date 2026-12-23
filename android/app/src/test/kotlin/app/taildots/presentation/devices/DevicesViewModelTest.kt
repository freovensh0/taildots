package app.taildots.presentation.devices

import app.taildots.core.CoreErrorKind
import app.taildots.core.CoreFailure
import app.taildots.core.Grants
import app.taildots.testing.FakeTailnetRepository
import app.taildots.testing.MainDispatcherRule
import app.taildots.testing.device
import app.taildots.testing.incomingPair
import app.taildots.testing.status
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class DevicesViewModelTest {

    @get:Rule
    val mainRule = MainDispatcherRule()

    private val now = 1_000_000L

    private fun createVm(repository: FakeTailnetRepository, pollIntervalMs: Long = 1_000_000L) =
        DevicesViewModel(repository, now = { now }, pollIntervalMs = pollIntervalMs)

    private fun sampleDevices() = listOf(
        device(id = "self-1", name = "phone", paired = false, online = true, self = true),
        device(
            id = "peer-1",
            name = "laptop",
            paired = true,
            online = true,
            grants = Grants(send = true, clipboard = true, shell = false),
        ),
        device(id = "peer-2", name = "tablet", paired = false, online = true),
        device(id = "peer-3", name = "offline-phone", paired = false, online = false),
    )

    @Test
    fun loadsDevicesPeersAndActiveRequests() = runTest(mainRule.bodyDispatcher) {
        val repository = FakeTailnetRepository()
        repository.statusHandler = { Result.success(status(deviceName = "phone", pairedCount = 1, onlineCount = 2)) }
        repository.devicesHandler = { Result.success(sampleDevices()) }
        repository.incomingPairsHandler = {
            Result.success(
                listOf(
                    incomingPair(requestId = "active", name = "tablet", expiresAt = now + 10_000L),
                    incomingPair(requestId = "expired", name = "old-phone", expiresAt = now - 1L),
                ),
            )
        }

        val vm = createVm(repository)
        assertTrue(vm.state.value.loading)
        mainRule.runCurrent()

        val state = vm.state.value
        assertFalse(state.loading)
        assertEquals("phone", state.status?.deviceName)
        assertEquals(listOf("peer-1"), state.pairedDevices.map { it.nodeId })
        assertEquals(listOf("peer-2"), state.unpairedPeers.map { it.nodeId })
        assertEquals(listOf("active"), state.incomingPairs.map { it.requestId })
        assertEquals("active", state.dialogRequest?.requestId)
        assertTrue(state.dismissedActiveRequests.isEmpty())
        assertTrue(repository.calls.contains("devices:false"))
    }

    @Test
    fun manualRefreshUsesRefreshFlagAndPreservesErrorClear() = runTest(mainRule.bodyDispatcher) {
        val repository = FakeTailnetRepository()
        repository.statusHandler = {
            Result.failure(CoreFailure(CoreErrorKind.Unavailable, "tailnet core is not running"))
        }
        repository.devicesHandler = { Result.success(emptyList()) }
        val vm = createVm(repository)
        mainRule.runCurrent()
        assertEquals("Tailnet core is not running.", vm.state.value.error)

        repository.statusHandler = { Result.success(status()) }
        vm.refresh()
        mainRule.runCurrent()
        assertFalse(vm.state.value.refreshing)
        assertNull(vm.state.value.error)
        assertTrue(repository.calls.contains("devices:true"))

        repository.devicesHandler = {
            Result.failure(CoreFailure(CoreErrorKind.DeviceOffline, "device is offline"))
        }
        vm.refresh()
        mainRule.runCurrent()
        assertEquals("Device is offline.", vm.state.value.error)
        vm.clearError()
        assertNull(vm.state.value.error)
    }

    @Test
    fun pairSuccessAndFailureWithRetry() = runTest(mainRule.bodyDispatcher) {
        val repository = FakeTailnetRepository()
        repository.devicesHandler = {
            Result.success(listOf(device(id = "peer-2", name = "tablet", paired = false, online = true)))
        }
        repository.pairHandler = {
            Result.failure(CoreFailure(CoreErrorKind.DeviceOffline, "device is offline"))
        }
        val vm = createVm(repository)
        mainRule.runCurrent()

        vm.pair("missing")
        mainRule.runCurrent()
        assertTrue(repository.paired.isEmpty())

        vm.pair("peer-2")
        mainRule.runCurrent()
        assertEquals("Device is offline. Pairing needs the peer online.", vm.state.value.pairError)
        assertEquals("peer-2", vm.state.value.pairErrorTargetId)
        assertEquals("tablet", vm.state.value.pairErrorTargetName)
        assertNull(vm.state.value.pairingTargetId)
        assertEquals(listOf("peer-2"), repository.paired)

        repository.pairHandler = { id ->
            Result.success(device(id = id, name = "tablet", paired = true, online = true))
        }
        vm.retryPair()
        mainRule.runCurrent()
        assertNull(vm.state.value.pairError)
        assertNull(vm.state.value.pairErrorTargetId)
        assertNull(vm.state.value.pairingTargetName)
        assertEquals("Paired with tablet.", vm.state.value.message)
        assertEquals(listOf("peer-2", "peer-2"), repository.paired)

        vm.dismissMessage()
        assertNull(vm.state.value.message)
    }

    @Test
    fun pairErrorDismissalClearsState() = runTest(mainRule.bodyDispatcher) {
        val repository = FakeTailnetRepository()
        repository.devicesHandler = {
            Result.success(listOf(device(id = "peer-2", name = "tablet", paired = false, online = true)))
        }
        repository.pairHandler = {
            Result.failure(CoreFailure(CoreErrorKind.Denied, "denied"))
        }
        val vm = createVm(repository)
        mainRule.runCurrent()
        vm.pair("peer-2")
        mainRule.runCurrent()
        assertEquals("Pairing request was denied.", vm.state.value.pairError)
        vm.dismissPairError()
        assertNull(vm.state.value.pairError)
        assertNull(vm.state.value.pairErrorTargetId)
        assertNull(vm.state.value.pairErrorTargetName)
    }

    @Test
    fun incomingApprovePassesGrantToggles() = runTest(mainRule.bodyDispatcher) {
        val repository = FakeTailnetRepository()
        var requests = listOf(
            incomingPair(
                requestId = "req-1",
                nodeId = "peer-9",
                name = "tablet",
                grants = Grants(send = true, clipboard = false, shell = false),
                expiresAt = now + 60_000L,
            ),
        )
        repository.incomingPairsHandler = { Result.success(requests) }
        repository.approvePairHandler = { requestId, send, clipboard, shell ->
            requests = emptyList()
            Result.success(
                device(
                    id = "peer-9",
                    name = "tablet",
                    paired = true,
                    online = true,
                    grants = Grants(send = send, clipboard = clipboard, shell = shell),
                ),
            )
        }
        val vm = createVm(repository)
        mainRule.runCurrent()
        assertEquals("req-1", vm.state.value.dialogRequest?.requestId)

        vm.approveIncoming(send = false, clipboard = true, shell = false)
        mainRule.runCurrent()

        assertTrue(repository.calls.contains("approvePair:req-1:false:true:false"))
        assertEquals("Paired with tablet.", vm.state.value.message)
        assertNull(vm.state.value.dialogRequest)
        assertTrue(vm.state.value.incomingPairs.isEmpty())
        assertFalse(vm.state.value.incomingBusy)
        assertNull(vm.state.value.error)
    }

    @Test
    fun incomingApproveFailureShowsErrorAndClearsRequest() = runTest(mainRule.bodyDispatcher) {
        val repository = FakeTailnetRepository()
        var requests = listOf(incomingPair(requestId = "req-1", name = "tablet", expiresAt = now + 60_000L))
        repository.incomingPairsHandler = { Result.success(requests) }
        repository.approvePairHandler = { _, _, _, _ ->
            requests = emptyList()
            Result.failure(CoreFailure(CoreErrorKind.Expired, "expired"))
        }
        val vm = createVm(repository)
        mainRule.runCurrent()
        vm.approveIncoming(true, false, false)
        mainRule.runCurrent()
        assertEquals("Pairing request expired. Try again.", vm.state.value.error)
        assertNull(vm.state.value.dialogRequest)
        assertTrue(vm.state.value.incomingPairs.isEmpty())
        assertFalse(vm.state.value.incomingBusy)
    }

    @Test
    fun incomingDenyDismissAndReview() = runTest(mainRule.bodyDispatcher) {
        val repository = FakeTailnetRepository()
        var requests = listOf(
            incomingPair(requestId = "req-1", name = "tablet", expiresAt = now + 60_000L),
        )
        repository.incomingPairsHandler = { Result.success(requests) }
        repository.denyPairHandler = { requestId ->
            requests = emptyList()
            Result.success(Unit)
        }
        val vm = createVm(repository)
        mainRule.runCurrent()

        vm.dismissIncomingDialog()
        assertNull(vm.state.value.dialogRequest)
        assertEquals(setOf("req-1"), vm.state.value.dismissedPairIds)
        assertEquals(listOf("req-1"), vm.state.value.dismissedActiveRequests.map { it.requestId })

        vm.refresh()
        mainRule.runCurrent()
        assertNull(vm.state.value.dialogRequest)

        vm.reviewIncoming("req-1")
        assertEquals("req-1", vm.state.value.dialogRequest?.requestId)
        assertTrue(vm.state.value.dismissedPairIds.isEmpty())

        vm.denyIncoming()
        mainRule.runCurrent()
        assertEquals(listOf("req-1"), repository.denied)
        assertEquals("Pairing request denied.", vm.state.value.message)
        assertNull(vm.state.value.dialogRequest)
        assertTrue(vm.state.value.incomingPairs.isEmpty())
    }

    @Test
    fun incomingDenyFailureShowsError() = runTest(mainRule.bodyDispatcher) {
        val repository = FakeTailnetRepository()
        var requests = listOf(incomingPair(requestId = "req-1", name = "tablet", expiresAt = now + 60_000L))
        repository.incomingPairsHandler = { Result.success(requests) }
        repository.denyPairHandler = {
            requests = emptyList()
            Result.failure(CoreFailure(CoreErrorKind.Unavailable, "tailnet core is not running"))
        }
        val vm = createVm(repository)
        mainRule.runCurrent()
        vm.denyIncoming()
        mainRule.runCurrent()
        assertEquals("Tailnet core is not running.", vm.state.value.error)
        assertNull(vm.state.value.dialogRequest)
    }

    @Test
    fun renameDialogValidationAndSuccess() = runTest(mainRule.bodyDispatcher) {
        val repository = FakeTailnetRepository()
        repository.statusHandler = { Result.success(status(deviceName = "phone")) }
        repository.devicesHandler = {
            Result.success(listOf(device(id = "self-1", name = "phone", paired = false, self = true)))
        }
        repository.renameHandler = { name ->
            Result.success(status(deviceName = name))
        }
        val vm = createVm(repository)
        mainRule.runCurrent()

        vm.openRenameDialog()
        assertTrue(vm.state.value.renameVisible)
        assertEquals("phone", vm.state.value.renameText)

        vm.onRenameChange("bad name")
        vm.confirmRename()
        mainRule.runCurrent()
        assertEquals("Use letters, digits and hyphens only.", vm.state.value.renameError)
        assertTrue(repository.renamed.isEmpty())

        vm.onRenameChange("new-phone")
        vm.confirmRename()
        mainRule.runCurrent()
        assertEquals(listOf("new-phone"), repository.renamed)
        assertFalse(vm.state.value.renameVisible)
        assertFalse(vm.state.value.renaming)
        assertNull(vm.state.value.renameError)
        assertEquals("Device renamed to new-phone.", vm.state.value.message)
        assertEquals("new-phone", vm.state.value.status?.deviceName)
    }

    @Test
    fun renameFailureAndDismissDialog() = runTest(mainRule.bodyDispatcher) {
        val repository = FakeTailnetRepository()
        repository.statusHandler = { Result.success(status(deviceName = "phone")) }
        repository.renameHandler = { Result.failure(CoreFailure(CoreErrorKind.Unknown, "name taken")) }
        val vm = createVm(repository)
        mainRule.runCurrent()
        vm.openRenameDialog()
        vm.onRenameChange("other")
        vm.confirmRename()
        mainRule.runCurrent()
        assertFalse(vm.state.value.renaming)
        assertEquals("name taken", vm.state.value.renameError)
        assertTrue(vm.state.value.renameVisible)

        vm.dismissRenameDialog()
        assertFalse(vm.state.value.renameVisible)
        assertNull(vm.state.value.renameError)
    }

    @Test
    fun detailGrantsToggleUpdatesRepository() = runTest(mainRule.bodyDispatcher) {
        val repository = FakeTailnetRepository()
        val laptop = device(
            id = "peer-1",
            name = "laptop",
            paired = true,
            online = true,
            grants = Grants(send = true, clipboard = false, shell = false),
        )
        repository.devicesHandler = { Result.success(listOf(laptop)) }
        repository.setGrantsHandler = { id, send, clipboard, shell ->
            Result.success(
                device(
                    id = id,
                    name = "laptop",
                    paired = true,
                    online = true,
                    grants = Grants(send = send, clipboard = clipboard, shell = shell),
                ),
            )
        }
        val vm = createVm(repository)
        mainRule.runCurrent()
        vm.attachDetail("peer-1")
        mainRule.runCurrent()
        assertEquals("peer-1", vm.state.value.detailDevice?.nodeId)

        vm.toggleDetailGrant(GrantKind.Clipboard, true)
        mainRule.runCurrent()
        assertEquals(listOf(Triple("peer-1", Grants(true, true, false), true)), repository.grantsUpdates)
        assertEquals("Grants updated.", vm.state.value.detailMessage)
        assertFalse(vm.state.value.detailGrantsBusy)
    }

    @Test
    fun detailGrantsFailureShowsError() = runTest(mainRule.bodyDispatcher) {
        val repository = FakeTailnetRepository()
        repository.devicesHandler = {
            Result.success(listOf(device(id = "peer-1", name = "laptop", paired = true, online = true)))
        }
        repository.setGrantsHandler = { _, _, _, _ ->
            Result.failure(CoreFailure(CoreErrorKind.Forbidden, "forbidden"))
        }
        val vm = createVm(repository)
        mainRule.runCurrent()
        vm.attachDetail("peer-1")
        mainRule.runCurrent()
        vm.toggleDetailGrant(GrantKind.Shell, true)
        mainRule.runCurrent()
        assertEquals("Permission is no longer granted.", vm.state.value.detailError)
        assertFalse(vm.state.value.detailGrantsBusy)
        assertNull(vm.state.value.detailMessage)
    }

    @Test
    fun detailUnpairConfirmSuccessAndFailure() = runTest(mainRule.bodyDispatcher) {
        val repository = FakeTailnetRepository()
        repository.devicesHandler = {
            Result.success(listOf(device(id = "peer-1", name = "laptop", paired = true, online = true)))
        }
        val vm = createVm(repository)
        mainRule.runCurrent()
        vm.attachDetail("peer-1")
        mainRule.runCurrent()

        vm.requestUnpair()
        assertTrue(vm.state.value.showUnpairConfirm)
        vm.dismissUnpairConfirm()
        assertFalse(vm.state.value.showUnpairConfirm)

        vm.requestUnpair()
        vm.confirmUnpair()
        mainRule.runCurrent()
        assertEquals(listOf("peer-1"), repository.unpaired)
        assertTrue(vm.state.value.detailUnpaired)
        assertFalse(vm.state.value.showUnpairConfirm)
        assertEquals("Unpaired laptop.", vm.state.value.message)
        assertFalse(vm.state.value.detailBusy)
        vm.clearDetailUnpaired()
        assertFalse(vm.state.value.detailUnpaired)

        repository.unpairHandler = { Result.failure(CoreFailure(CoreErrorKind.Unknown, "Unpair rejected.")) }
        vm.requestUnpair()
        vm.confirmUnpair()
        mainRule.runCurrent()
        assertEquals("Unpair rejected.", vm.state.value.detailError)
        assertFalse(vm.state.value.showUnpairConfirm)
        assertFalse(vm.state.value.detailBusy)
    }
}
