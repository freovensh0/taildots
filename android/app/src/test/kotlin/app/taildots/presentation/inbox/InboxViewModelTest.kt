package app.taildots.presentation.inbox

import app.taildots.core.CoreErrorKind
import app.taildots.core.CoreFailure
import app.taildots.testing.FakeItemLauncher
import app.taildots.testing.FakeTailnetRepository
import app.taildots.testing.MainDispatcherRule
import app.taildots.testing.inboxItem
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class InboxViewModelTest {

    @get:Rule
    val mainRule = MainDispatcherRule()

    private fun createVm(
        repository: FakeTailnetRepository,
        launcher: FakeItemLauncher = FakeItemLauncher(),
        pollIntervalMs: Long = 1_000_000L,
    ) = InboxViewModel(repository, launcher, pollIntervalMs)

    @Test
    fun loadsItemsAndSegmentsReceivedAndSent() = runTest(mainRule.bodyDispatcher) {
        val repository = FakeTailnetRepository()
        repository.inboxHandler = {
            Result.success(
                listOf(
                    inboxItem(id = "in-1", direction = "in", kind = "text", text = "hello", peerName = "laptop"),
                    inboxItem(id = "out-1", direction = "out", kind = "image", name = "pic.png", path = "/tmp/pic.png", peerName = "tablet"),
                ),
            )
        }
        val vm = createVm(repository)
        assertTrue(vm.state.value.loading)
        mainRule.runCurrent()

        val state = vm.state.value
        assertFalse(state.loading)
        assertEquals(InboxSegment.Received, state.segment)
        assertEquals(1, state.receivedCount)
        assertEquals(1, state.sentCount)
        assertEquals(listOf("in-1"), state.visibleItems.map { it.id })

        vm.selectSegment(InboxSegment.Sent)
        assertEquals(listOf("out-1"), vm.state.value.visibleItems.map { it.id })
        vm.selectSegment(InboxSegment.Received)
        assertEquals(listOf("in-1"), vm.state.value.visibleItems.map { it.id })
    }

    @Test
    fun copyTextActionAndFailure() = runTest(mainRule.bodyDispatcher) {
        val repository = FakeTailnetRepository()
        val textItem = inboxItem(id = "in-1", direction = "in", kind = "text", text = "copy me")
        val fileItem = inboxItem(id = "in-2", direction = "in", kind = "file", name = "a.pdf", path = "/tmp/a.pdf")
        repository.inboxHandler = { Result.success(listOf(textItem, fileItem)) }
        val vm = createVm(repository)
        mainRule.runCurrent()

        vm.copyText(fileItem)
        mainRule.runCurrent()
        assertTrue(repository.copied.isEmpty())

        vm.copyText(textItem)
        mainRule.runCurrent()
        assertEquals(listOf("in-1"), repository.copied)
        assertEquals("Text copied to clipboard.", vm.state.value.message)
        assertTrue(vm.state.value.busyIds.isEmpty())
        vm.dismissMessage()
        assertNull(vm.state.value.message)

        repository.inboxCopyHandler = {
            Result.failure(CoreFailure(CoreErrorKind.NotFound, "not found"))
        }
        vm.copyText(textItem)
        mainRule.runCurrent()
        assertEquals("Item is no longer in the inbox.", vm.state.value.error)
        assertTrue(vm.state.value.busyIds.isEmpty())
    }

    @Test
    fun fileOpenAndShareActionsWithFailures() = runTest(mainRule.bodyDispatcher) {
        val repository = FakeTailnetRepository()
        val textItem = inboxItem(id = "in-1", direction = "in", kind = "text", text = "hello")
        val fileItem = inboxItem(id = "in-2", direction = "in", kind = "file", name = "a.pdf", path = "/tmp/a.pdf")
        repository.inboxHandler = { Result.success(listOf(textItem, fileItem)) }
        val launcher = FakeItemLauncher()
        val vm = createVm(repository, launcher)
        mainRule.runCurrent()

        vm.openItem(textItem)
        assertTrue(launcher.opened.isEmpty())

        vm.openItem(fileItem)
        vm.shareItem(fileItem)
        assertEquals(listOf(fileItem), launcher.opened)
        assertEquals(listOf(fileItem), launcher.shared)
        assertNull(vm.state.value.error)

        launcher.openResult = Result.failure(IllegalStateException("File is no longer available."))
        vm.openItem(fileItem)
        assertEquals("File is no longer available.", vm.state.value.error)
        vm.clearError()
        assertNull(vm.state.value.error)

        launcher.shareResult = Result.failure(IllegalStateException("No app can handle this file."))
        vm.shareItem(fileItem)
        assertEquals("No app can handle this file.", vm.state.value.error)
    }

    @Test
    fun deleteItemSuccessAndFailure() = runTest(mainRule.bodyDispatcher) {
        val repository = FakeTailnetRepository()
        val fileItem = inboxItem(id = "in-2", direction = "in", kind = "file", name = "a.pdf", path = "/tmp/a.pdf")
        repository.inboxHandler = { Result.success(listOf(fileItem)) }
        val vm = createVm(repository)
        mainRule.runCurrent()

        vm.deleteItem(fileItem)
        mainRule.runCurrent()
        assertEquals(listOf("in-2"), repository.deleted)
        assertEquals("Item deleted.", vm.state.value.message)
        assertTrue(vm.state.value.busyIds.isEmpty())

        repository.inboxDeleteHandler = {
            Result.failure(CoreFailure(CoreErrorKind.Conflict, "conflict"))
        }
        vm.deleteItem(fileItem)
        mainRule.runCurrent()
        assertEquals("Cancel the pending item before deleting.", vm.state.value.error)
        assertTrue(vm.state.value.busyIds.isEmpty())
    }

    @Test
    fun refreshLoadsItemsAndClearsErrors() = runTest(mainRule.bodyDispatcher) {
        val repository = FakeTailnetRepository()
        repository.inboxHandler = {
            Result.failure(CoreFailure(CoreErrorKind.Unavailable, "tailnet core is not running"))
        }
        val vm = createVm(repository)
        mainRule.runCurrent()
        assertFalse(vm.state.value.loading)
        assertTrue(vm.state.value.items.isEmpty())
        assertEquals("Tailnet core is not running.", vm.state.value.error)

        repository.inboxHandler = {
            Result.success(listOf(inboxItem(id = "in-1", direction = "in", kind = "text", text = "hi")))
        }
        vm.refresh()
        mainRule.runCurrent()
        assertFalse(vm.state.value.refreshing)
        assertNull(vm.state.value.error)
        assertEquals(listOf("in-1"), vm.state.value.items.map { it.id })
        assertTrue(vm.state.value.visibleItems.isNotEmpty())
    }
}
