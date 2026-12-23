package app.taildots.presentation.send

import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import app.taildots.core.Attachment
import app.taildots.core.CoreErrorKind
import app.taildots.core.CoreFailure
import app.taildots.core.CoreLimits
import app.taildots.core.Grants
import app.taildots.data.repository.AppSettings
import app.taildots.platform.SharedPayload
import app.taildots.platform.SharePayloadStore
import app.taildots.testing.FakeFileImporter
import app.taildots.testing.FakeSettingsRepository
import app.taildots.testing.FakeTailnetRepository
import app.taildots.testing.MainDispatcherRule
import app.taildots.testing.device
import app.taildots.testing.outboxItem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class SendViewModelTest {

    @get:Rule
    val mainRule = MainDispatcherRule()

    private fun sendableDevices() = listOf(
        device(
            id = "laptop-1",
            name = "laptop",
            paired = true,
            online = true,
            grants = Grants(send = true, clipboard = true, shell = false),
        ),
        device(
            id = "watch-1",
            name = "watch",
            paired = true,
            online = true,
            grants = Grants(send = false, clipboard = true, shell = false),
        ),
        device(id = "tablet-1", name = "tablet", paired = false, online = true),
        device(id = "self-1", name = "phone", paired = false, online = true, self = true),
    )

    private fun createVm(
        repository: FakeTailnetRepository,
        settingsRepository: FakeSettingsRepository = FakeSettingsRepository(),
        fileImporter: FakeFileImporter = FakeFileImporter(),
        sharePayloadStore: SharePayloadStore = SharePayloadStore(),
        pollIntervalMs: Long = 1_000_000L,
    ) = SendViewModel(
        repository = repository,
        settingsRepository = settingsRepository,
        fileImporter = fileImporter,
        sharePayloadStore = sharePayloadStore,
        pollIntervalMs = pollIntervalMs,
    )

    @Test
    fun initLoadsDraftDevicesTargetsAndOutbox() = runTest(mainRule.bodyDispatcher) {
        val repository = FakeTailnetRepository()
        repository.devicesHandler = { Result.success(sendableDevices()) }
        repository.outboxHandler = { Result.success(listOf(outboxItem(id = "out-1"))) }
        val settings = FakeSettingsRepository(AppSettings(sendDraft = "draft text"))
        val vm = createVm(repository, settings)
        assertTrue(vm.state.value.loading)
        mainRule.runCurrent()

        val state = vm.state.value
        assertEquals("draft text", state.text)
        assertTrue(state.draftLoaded)
        assertEquals(listOf("laptop-1"), state.targets.map { it.nodeId })
        assertEquals(listOf("out-1"), state.outbox.map { it.id })
        assertFalse(state.loading)
        assertTrue(repository.calls.contains("devices:false"))
        assertTrue(repository.calls.contains("outbox"))
    }

    @Test
    fun targetSelectionAndSendValidation() = runTest(mainRule.bodyDispatcher) {
        val repository = FakeTailnetRepository()
        repository.devicesHandler = { Result.success(sendableDevices()) }
        val settings = FakeSettingsRepository()
        val vm = createVm(repository, settings)
        mainRule.runCurrent()

        vm.send()
        mainRule.runCurrent()
        assertEquals("Select at least one device.", vm.state.value.error)
        assertTrue(repository.sentTexts.isEmpty())

        vm.toggleTarget("watch-1")
        vm.toggleTarget("missing")
        assertTrue(vm.state.value.selectedIds.isEmpty())
        assertFalse(vm.state.value.canSend)

        vm.toggleTarget("laptop-1")
        assertEquals(setOf("laptop-1"), vm.state.value.selectedIds)
        assertTrue(vm.state.value.canSend)
        assertNull(vm.state.value.error)

        vm.send()
        mainRule.runCurrent()
        assertEquals("Enter a message.", vm.state.value.error)
        assertTrue(repository.sentTexts.isEmpty())

        vm.onTextChange("hello")
        mainRule.runCurrent()
        assertTrue(settings.calls.contains("setSendDraft:hello"))

        vm.send()
        mainRule.runCurrent()
        assertEquals(listOf(listOf("laptop-1") to "hello"), repository.sentTexts)
        assertEquals("Queued for 1 device.", vm.state.value.message)
        assertEquals("", vm.state.value.text)
        assertTrue(vm.state.value.selectedIds.isEmpty())
        assertFalse(vm.state.value.sending)
        assertTrue(settings.calls.contains("setSendDraft:"))
    }

    @Test
    fun selectAllAndDeselectTargets() = runTest(mainRule.bodyDispatcher) {
        val repository = FakeTailnetRepository()
        repository.devicesHandler = { Result.success(sendableDevices()) }
        val vm = createVm(repository)
        mainRule.runCurrent()
        vm.selectAllTargets()
        assertEquals(setOf("laptop-1"), vm.state.value.selectedIds)
        vm.toggleTarget("laptop-1")
        assertTrue(vm.state.value.selectedIds.isEmpty())
    }

    @Test
    fun textOverLimitFailsClientValidation() = runTest(mainRule.bodyDispatcher) {
        val repository = FakeTailnetRepository()
        repository.devicesHandler = { Result.success(sendableDevices()) }
        val vm = createVm(repository)
        mainRule.runCurrent()
        vm.toggleTarget("laptop-1")
        vm.onTextChange("a".repeat(CoreLimits.MaxTextBytes.toInt() + 1))
        mainRule.runCurrent()
        vm.send()
        mainRule.runCurrent()
        assertEquals("Text is too large. Maximum is 1 MB.", vm.state.value.error)
        assertTrue(repository.sentTexts.isEmpty())
    }

    @Test
    fun sendFailureKeepsPayloadForRetry() = runTest(mainRule.bodyDispatcher) {
        val repository = FakeTailnetRepository()
        repository.devicesHandler = { Result.success(sendableDevices()) }
        repository.sendTextHandler = { _, _ ->
            Result.failure(CoreFailure(CoreErrorKind.Forbidden, "forbidden"))
        }
        val vm = createVm(repository)
        mainRule.runCurrent()
        vm.toggleTarget("laptop-1")
        vm.onTextChange("keep me")
        mainRule.runCurrent()
        vm.send()
        mainRule.runCurrent()

        assertEquals("Permission is no longer granted.", vm.state.value.error)
        assertEquals("keep me", vm.state.value.text)
        assertEquals(setOf("laptop-1"), vm.state.value.selectedIds)
        assertFalse(vm.state.value.sending)
        assertNull(vm.state.value.message)
    }

    @Test
    fun doubleTapSendIsBlockedWhileSubmitting() = runTest(mainRule.bodyDispatcher) {
        val repository = FakeTailnetRepository()
        repository.devicesHandler = { Result.success(sendableDevices()) }
        val pending = CompletableDeferred<Result<List<app.taildots.core.OutboxItem>>>()
        repository.sendTextHandler = { _, _ -> pending.await() }
        val vm = createVm(repository)
        mainRule.runCurrent()
        vm.toggleTarget("laptop-1")
        vm.onTextChange("once")
        mainRule.runCurrent()

        vm.send()
        mainRule.runCurrent()
        assertTrue(vm.state.value.sending)
        vm.send()
        mainRule.runCurrent()
        assertEquals(1, repository.sentTexts.size)

        pending.complete(Result.success(listOf(outboxItem(id = "out-1", targetId = "laptop-1"))))
        mainRule.runCurrent()
        assertFalse(vm.state.value.sending)
        assertEquals(1, repository.sentTexts.size)
        assertEquals("Queued for 1 device.", vm.state.value.message)
    }

    @Test
    fun fileImportAndSendFileKeepsTextAndClearsAttachment() = runTest(mainRule.bodyDispatcher) {
        val repository = FakeTailnetRepository()
        repository.devicesHandler = { Result.success(sendableDevices()) }
        val importer = FakeFileImporter()
        val attachment = Attachment(
            path = "/cache/outgoing/pic.png",
            name = "pic.png",
            mime = "image/png",
            size = 2048,
            kind = "image",
        )
        importer.result = Result.success(attachment)
        val vm = createVm(repository, fileImporter = importer)
        mainRule.runCurrent()
        vm.toggleTarget("laptop-1")
        vm.onTextChange("caption")
        mainRule.runCurrent()

        val uri = Uri.parse("content://taildots.test/image/1")
        vm.importFile(uri)
        mainRule.runCurrent()
        assertEquals(listOf(uri), importer.imported)
        assertEquals(attachment, vm.state.value.attachment)
        assertFalse(vm.state.value.importing)
        assertEquals("Send file", vm.state.value.sendingLabel)

        vm.send()
        mainRule.runCurrent()
        assertEquals(listOf(Triple(listOf("laptop-1"), "/cache/outgoing/pic.png", "pic.png")), repository.sentFiles)
        assertTrue(repository.sentTexts.isEmpty())
        assertNull(vm.state.value.attachment)
        assertEquals("caption", vm.state.value.text)
        assertTrue(vm.state.value.selectedIds.isEmpty())
        assertFalse(vm.state.value.sending)
    }

    @Test
    fun importFailureAndClearAttachment() = runTest(mainRule.bodyDispatcher) {
        val repository = FakeTailnetRepository()
        repository.devicesHandler = { Result.success(sendableDevices()) }
        val importer = FakeFileImporter()
        importer.result = Result.failure(java.io.IOException("File access was denied. Choose the file again."))
        val vm = createVm(repository, fileImporter = importer)
        mainRule.runCurrent()

        vm.importFile(Uri.parse("content://taildots.test/file/1"))
        mainRule.runCurrent()
        assertEquals("File access was denied. Choose the file again.", vm.state.value.error)
        assertNull(vm.state.value.attachment)
        assertFalse(vm.state.value.importing)

        importer.result = Result.success(
            Attachment(path = "/cache/a.txt", name = "a.txt", mime = "text/plain", size = 10, kind = "file"),
        )
        vm.importFile(Uri.parse("content://taildots.test/file/2"))
        mainRule.runCurrent()
        assertNotNull(vm.state.value.attachment)
        assertNull(vm.state.value.error)
        vm.clearAttachment()
        assertNull(vm.state.value.attachment)
    }

    @Test
    fun oversizedFileIsRejectedBeforeSend() = runTest(mainRule.bodyDispatcher) {
        val repository = FakeTailnetRepository()
        repository.devicesHandler = { Result.success(sendableDevices()) }
        val importer = FakeFileImporter()
        importer.result = Result.success(
            Attachment(
                path = "/cache/huge.bin",
                name = "huge.bin",
                mime = "application/octet-stream",
                size = CoreLimits.MaxFileBytes + 1,
                kind = "file",
            ),
        )
        val vm = createVm(repository, fileImporter = importer)
        mainRule.runCurrent()
        vm.toggleTarget("laptop-1")
        vm.importFile(Uri.parse("content://taildots.test/file/huge"))
        mainRule.runCurrent()
        vm.send()
        mainRule.runCurrent()
        assertEquals("File is too large. Maximum is 10 GB.", vm.state.value.error)
        assertTrue(repository.sentFiles.isEmpty())
        assertNotNull(vm.state.value.attachment)
    }

    @Test
    fun sharePayloadsPrefillAndAreConsumed() = runTest(mainRule.bodyDispatcher) {
        val repository = FakeTailnetRepository()
        repository.devicesHandler = { Result.success(sendableDevices()) }
        val settings = FakeSettingsRepository()
        val store = SharePayloadStore()
        val vm = createVm(repository, settings, sharePayloadStore = store)
        mainRule.runCurrent()

        store.offer(SharedPayload(text = "shared text"))
        mainRule.runCurrent()
        assertEquals("shared text", vm.state.value.text)
        assertNull(store.payload.value)
        assertTrue(settings.calls.contains("setSendDraft:shared text"))

        val sharedFile = Attachment(path = "/cache/shared/a.pdf", name = "a.pdf", mime = "application/pdf", size = 99, kind = "file")
        store.offer(SharedPayload(attachment = sharedFile))
        mainRule.runCurrent()
        assertEquals(sharedFile, vm.state.value.attachment)
        assertNull(store.payload.value)

        store.offer(SharedPayload(error = "The shared file could not be read."))
        mainRule.runCurrent()
        assertEquals("The shared file could not be read.", vm.state.value.error)
        assertNull(store.payload.value)
        vm.clearError()
        assertNull(vm.state.value.error)
    }

    @Test
    fun outboxCancelRetryAndFailures() = runTest(mainRule.bodyDispatcher) {
        val repository = FakeTailnetRepository()
        repository.devicesHandler = { Result.success(sendableDevices()) }
        repository.outboxHandler = {
            Result.success(
                listOf(
                    outboxItem(id = "out-pending", status = "pending", progress = 10),
                    outboxItem(id = "out-failed", status = "failed", error = "device offline"),
                ),
            )
        }
        val vm = createVm(repository)
        mainRule.runCurrent()
        assertEquals(2, vm.state.value.outbox.size)

        vm.cancelOutbox("out-pending")
        mainRule.runCurrent()
        assertEquals(listOf("out-pending"), repository.canceledOutbox)
        assertEquals("Transfer cancelled.", vm.state.value.message)
        assertTrue(vm.state.value.busyOutboxIds.isEmpty())

        vm.retryOutbox("out-failed")
        mainRule.runCurrent()
        assertEquals(listOf("out-failed"), repository.retriedOutbox)
        assertEquals("Transfer queued again.", vm.state.value.message)
        assertTrue(vm.state.value.busyOutboxIds.isEmpty())

        repository.cancelOutboxHandler = {
            Result.failure(CoreFailure(CoreErrorKind.NotFound, "not found"))
        }
        vm.cancelOutbox("out-pending")
        mainRule.runCurrent()
        assertEquals("Item was not found.", vm.state.value.error)
        assertTrue(vm.state.value.busyOutboxIds.isEmpty())
        vm.dismissMessage()
        assertNull(vm.state.value.message)
    }

    @Test
    fun refreshRetriesLoadDevices() = runTest(mainRule.bodyDispatcher) {
        val repository = FakeTailnetRepository()
        repository.devicesHandler = {
            Result.failure(CoreFailure(CoreErrorKind.DeviceOffline, "device is offline"))
        }
        val vm = createVm(repository)
        mainRule.runCurrent()
        assertFalse(vm.state.value.loading)

        repository.devicesHandler = { Result.success(sendableDevices()) }
        vm.refresh()
        mainRule.runCurrent()
        assertEquals(listOf("laptop-1"), vm.state.value.targets.map { it.nodeId })
    }
}
