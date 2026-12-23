package app.taildots.data.repository

import app.taildots.core.CoreErrorKind
import app.taildots.core.CoreFailure
import app.taildots.core.Grants
import app.taildots.testing.FakeCoreBridge
import app.taildots.testing.FakeDeviceDao
import app.taildots.testing.FakeInboxDao
import app.taildots.testing.MutableCoreBridgeProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DefaultTailnetRepositoryTest {

    private class Fixture {
        val bridge = FakeCoreBridge()
        val provider = MutableCoreBridgeProvider(bridge)
        val deviceDao = FakeDeviceDao()
        val inboxDao = FakeInboxDao()
    }

    private fun fixtureTest(block: suspend (Fixture, DefaultTailnetRepository) -> Unit) = runTest {
        val fixture = Fixture()
        val repository = DefaultTailnetRepository(
            provider = fixture.provider,
            deviceDao = fixture.deviceDao,
            inboxDao = fixture.inboxDao,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
        )
        block(fixture, repository)
    }

    @Test
    fun bridgeMissingReturnsUnavailableAndSafeClipboardNoOps() = runTest {
        val fixture = Fixture()
        fixture.provider.bridge = null
        val repository = DefaultTailnetRepository(
            fixture.provider,
            fixture.deviceDao,
            fixture.inboxDao,
            UnconfinedTestDispatcher(testScheduler),
        )
        val result = repository.status()
        assertTrue(result.isFailure)
        val failure = result.exceptionOrNull() as CoreFailure
        assertEquals(CoreErrorKind.Unavailable, failure.kind)
        assertEquals("tailnet core is not running", failure.detail)
        assertEquals("", repository.takeClipboardWrite())
        repository.clearPendingClipboard()
        repository.setClipboardForeground(true)
        assertTrue(fixture.bridge.calls.isEmpty())
    }

    @Test
    fun statusLoginAndRenameParseBridgeJson() = fixtureTest { fixture, repository ->
        fixture.bridge.statusJson =
            """{"state":"running","device_id":"self-1","device_name":"phone","version":"0.1.0","paired_count":1,"online_count":1}"""
        val status = repository.status().getOrThrow()
        assertEquals("running", status.state)
        assertEquals("phone", status.deviceName)
        assertEquals(1, status.pairedCount)

        fixture.bridge.loginJson =
            """{"state":"running","device_id":"self-1","device_name":"phone","version":"0.1.0"}"""
        val loggedIn = repository.login("tskey-auth-123").getOrThrow()
        assertTrue(loggedIn.hasDevice)
        assertTrue(fixture.bridge.calls.contains("login:tskey-auth-123"))

        fixture.bridge.renameJson =
            """{"state":"running","device_id":"self-1","device_name":"new-phone","version":"0.1.0"}"""
        val renamed = repository.rename("new-phone").getOrThrow()
        assertEquals("new-phone", renamed.deviceName)
        assertTrue(fixture.bridge.calls.contains("rename:new-phone"))
    }

    @Test
    fun invalidJsonAndBridgeFailuresBecomeCoreFailures() = fixtureTest { fixture, repository ->
        fixture.bridge.statusJson = "{not json"
        val parseFailure = repository.status().exceptionOrNull() as CoreFailure
        assertEquals(CoreErrorKind.Unknown, parseFailure.kind)
        assertTrue(parseFailure.detail.isNotBlank())

        fixture.bridge.statusJson = "{}"
        val fallback = repository.status().getOrThrow()
        assertEquals("unknown", fallback.state)

        fixture.provider.bridge = object : app.taildots.core.CoreBridge by fixture.bridge {
            override fun statusJSON(): String = throw IllegalStateException("device_offline")
        }
        val offline = repository.status().exceptionOrNull() as CoreFailure
        assertEquals(CoreErrorKind.DeviceOffline, offline.kind)
        assertEquals("device_offline", offline.detail)

        fixture.provider.bridge = object : app.taildots.core.CoreBridge by fixture.bridge {
            override fun statusJSON(): String = throw CoreFailure(CoreErrorKind.Denied, "peer denied")
        }
        val explicit = repository.status().exceptionOrNull() as CoreFailure
        assertEquals(CoreErrorKind.Denied, explicit.kind)
        assertEquals("peer denied", explicit.detail)
    }

    @Test
    fun devicesAndInboxAreCachedAndDeletesEvictRows() = fixtureTest { fixture, repository ->
        fixture.bridge.devicesJson =
            """[{"node_id":"peer-1","name":"laptop","paired":true,"online":true,"grants":{"send":true}}]"""
        val devices = repository.devices(refresh = true).getOrThrow()
        assertEquals(1, devices.size)
        assertEquals("peer-1", devices.single().nodeId)
        assertTrue(fixture.bridge.calls.contains("devices:true"))
        val cached = fixture.deviceDao.rows.first().single()
        assertEquals("laptop", cached.name)
        assertEquals(true, cached.sendGrant)
        val cachedFlow = repository.devices.first()
        assertEquals("peer-1", cachedFlow.single().nodeId)

        repository.unpair("peer-1").getOrThrow()
        assertTrue(fixture.bridge.unpaired.contains("peer-1"))
        assertTrue(fixture.deviceDao.deleted.contains("peer-1"))
        assertTrue(fixture.deviceDao.rows.first().isEmpty())

        fixture.bridge.inboxJson =
            """[{"id":"item-1","direction":"in","peer_id":"peer-1","peer_name":"laptop","kind":"text","text":"hello","status":"received","created_at":"2026-01-02T03:04:05Z"}]"""
        val inbox = repository.inbox().getOrThrow()
        assertEquals("item-1", inbox.single().id)
        assertEquals("item-1", fixture.inboxDao.rows.first().single().id)
        assertEquals("hello", repository.inbox.first().single().text)

        repository.inboxDelete("item-1").getOrThrow()
        assertTrue(fixture.inboxDao.deleted.contains("item-1"))
        assertTrue(fixture.inboxDao.rows.first().isEmpty())
    }

    @Test
    fun pairingAndGrantCallsCacheDevicesAndPassFlags() = fixtureTest { fixture, repository ->
        fixture.bridge.pairJson =
            """{"node_id":"peer-1","name":"laptop","paired":true,"online":true,"grants":{"send":true}}"""
        val paired = repository.pair("peer-1").getOrThrow()
        assertTrue(paired.paired)
        assertTrue(fixture.bridge.calls.contains("pair:peer-1"))
        assertEquals("peer-1", fixture.deviceDao.rows.first().single().nodeId)

        fixture.bridge.grantsJson = """{"send":true,"clipboard":true,"shell":false}"""
        val grants = repository.grants("peer-1").getOrThrow()
        assertEquals(Grants(true, true, false), grants)
        assertTrue(fixture.bridge.calls.contains("grants:peer-1"))

        fixture.bridge.setGrantsJson =
            """{"node_id":"peer-1","name":"laptop","paired":true,"online":true,"grants":{"send":true,"clipboard":true,"shell":true}}"""
        val updated = repository.setGrants("peer-1", true, true, true).getOrThrow()
        assertTrue(updated.grants.shell)
        assertTrue(fixture.bridge.grantsUpdates.contains(listOf("peer-1", true, true, true)))
        assertTrue(fixture.deviceDao.rows.first().single().shellGrant)

        fixture.bridge.incomingPairsJson =
            """[{"request_id":"req-1","node_id":"peer-9","name":"tablet","grants":{"send":true},"expires_at":"2026-01-02T03:04:05Z"}]"""
        val incoming = repository.incomingPairs().getOrThrow()
        assertEquals("req-1", incoming.single().requestId)
        assertEquals("tablet", incoming.single().name)

        fixture.bridge.approvePairJson =
            """{"node_id":"peer-9","name":"tablet","paired":true,"online":true,"grants":{"send":false,"clipboard":true,"shell":false}}"""
        val approved = repository.approvePair("req-1", false, true, false).getOrThrow()
        assertEquals("peer-9", approved.nodeId)
        assertTrue(fixture.bridge.approved.contains(listOf("req-1", false, true, false)))
        assertEquals("peer-9", fixture.deviceDao.rows.value.first { it.nodeId == "peer-9" }.nodeId)

        repository.denyPair("req-2").getOrThrow()
        assertTrue(fixture.bridge.denied.contains("req-2"))
    }

    @Test
    fun sendAndOutboxDelegationEncodesTargets() = fixtureTest { fixture, repository ->
        fixture.bridge.sendTextJson =
            """[{"id":"out-1","target_id":"peer-1","target_name":"laptop","kind":"text","status":"pending"}]"""
        val queuedText = repository.sendText(listOf("peer-1", "peer-2"), "hello").getOrThrow()
        assertEquals("out-1", queuedText.single().id)
        assertEquals("""["peer-1","peer-2"]""" to "hello", fixture.bridge.sentTexts.single())

        fixture.bridge.sendFileJson =
            """[{"id":"out-2","target_id":"peer-1","target_name":"laptop","kind":"image","name":"pic.png","status":"pending"}]"""
        val queuedFile = repository.sendFile(listOf("peer-1"), "/tmp/pic.png", "pic.png", "image/png").getOrThrow()
        assertEquals("pic.png", queuedFile.single().name)
        assertEquals(
            listOf("""["peer-1"]""", "/tmp/pic.png", "pic.png", "image/png"),
            fixture.bridge.sentFiles.single(),
        )

        fixture.bridge.outboxJson =
            """[{"id":"out-1","target_id":"peer-1","target_name":"laptop","kind":"text","status":"failed","attempts":3}]"""
        val outbox = repository.outbox().getOrThrow()
        assertEquals(3, outbox.single().attempts)

        repository.cancelOutbox("out-1").getOrThrow()
        repository.retryOutbox("out-1").getOrThrow()
        assertTrue(fixture.bridge.canceled.contains("out-1"))
        assertTrue(fixture.bridge.retried.contains("out-1"))

        fixture.bridge.inboxShowJson =
            """{"id":"item-9","direction":"in","peer_id":"peer-1","peer_name":"laptop","kind":"file","name":"a.txt","path":"/tmp/a.txt","status":"received"}"""
        val shown = repository.inboxShow("item-9").getOrThrow()
        assertEquals("a.txt", shown.name)
        repository.inboxCopy("item-9").getOrThrow()
        assertTrue(fixture.bridge.copied.contains("item-9"))
    }

    @Test
    fun clipboardDelegation() = fixtureTest { fixture, repository ->
        fixture.bridge.clipboardJson =
            """{"status":{"master_enabled":true,"tool":"wl-paste"},"devices":[{"node_id":"peer-1","name":"laptop","paired":true,"enabled":true,"grant":true}]}"""
        val info = repository.clipboardInfo().getOrThrow()
        assertTrue(info.status.masterEnabled)
        assertEquals("wl-paste", info.status.tool)
        assertTrue(info.devices.single().enabled)

        fixture.bridge.setClipboardMasterJson = """{"status":{"master_enabled":false},"devices":[]}"""
        assertTrue(!repository.setClipboardMaster(false).getOrThrow().status.masterEnabled)
        assertTrue(fixture.bridge.calls.contains("setClipboardMaster:false"))

        fixture.bridge.setClipboardDeviceJson =
            """{"status":{"master_enabled":true},"devices":[{"node_id":"peer-1","name":"laptop","paired":true,"enabled":true,"grant":true}]}"""
        assertTrue(repository.setClipboardDevice("peer-1", true).getOrThrow().devices.single().enabled)
        assertTrue(fixture.bridge.calls.contains("setClipboardDevice:peer-1:true"))

        repository.localClipboardChanged("copied text").getOrThrow()
        assertEquals("copied text", fixture.bridge.localClipboards.single())

        fixture.bridge.pendingClipboardJson = """{"text":"incoming","sender":"laptop"}"""
        val pending = repository.pendingClipboard().getOrThrow()
        assertEquals("incoming", pending.text)
        assertEquals("laptop", pending.sender)

        repository.clearPendingClipboard()
        assertEquals(1, fixture.bridge.clearedPending)

        repository.setClipboardForeground(true)
        assertEquals(true, fixture.bridge.foregroundCalls.single())

        fixture.bridge.clipboardWrite = "from-phone"
        assertEquals("from-phone", repository.takeClipboardWrite())
        assertEquals("", repository.takeClipboardWrite())
    }

    @Test
    fun clipboardAndPendingParsingDefaults() = fixtureTest { fixture, repository ->
        fixture.bridge.clipboardJson = "{}"
        val info = repository.clipboardInfo().getOrThrow()
        assertTrue(info.status.tool == null)
        assertTrue(!info.status.masterEnabled)
        assertTrue(info.devices.isEmpty())

        fixture.bridge.pendingClipboardJson = "{}"
        val pending = repository.pendingClipboard().getOrThrow()
        assertEquals("", pending.text)
        assertEquals("", pending.sender)
    }
}
