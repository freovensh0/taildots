package app.taildots.core

import app.taildots.testing.FakeCoreBridge
import app.taildots.testing.FakeCoreBridgeFactory
import app.taildots.testing.FakeCoreFileSink
import java.io.File
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreValidatorsTest {

    @Test
    fun deviceNameValidation() {
        assertNull(Validators.validateDeviceName("phone"))
        assertNull(Validators.validateDeviceName("Pixel-8-Pro"))
        assertNull(Validators.validateDeviceName("a"))
        assertEquals("Enter a device name.", Validators.validateDeviceName(""))
        assertEquals("Use 63 characters or fewer.", Validators.validateDeviceName("a".repeat(64)))
        assertEquals("Use letters, digits and hyphens only.", Validators.validateDeviceName("bad name"))
        assertEquals("Use letters, digits and hyphens only.", Validators.validateDeviceName("phone_1"))
        assertEquals("Use letters, digits and hyphens only.", Validators.validateDeviceName("t\u00e9l\u00e9phone"))
        assertEquals("Do not start or end with a hyphen.", Validators.validateDeviceName("-phone"))
        assertEquals("Do not start or end with a hyphen.", Validators.validateDeviceName("phone-"))
    }

    @Test
    fun authKeyValidation() {
        assertEquals("Enter an auth key.", Validators.validateAuthKey("   "))
        assertNull(Validators.validateAuthKey("tskey-auth-123"))
    }

    @Test
    fun textValidation() {
        assertEquals("Enter a message.", Validators.validateText(""))
        assertEquals("Enter a message.", Validators.validateText("  \n "))
        assertNull(Validators.validateText("hello"))
        assertNull(Validators.validateText("a".repeat(CoreLimits.MaxTextBytes.toInt())))
        assertEquals(
            "Text is too large. Maximum is 1 MB.",
            Validators.validateText("a".repeat(CoreLimits.MaxTextBytes.toInt() + 1)),
        )
    }

    @Test
    fun multilineUnicodeCountsUtf8Bytes() {
        val multiByte = "\u00e9".repeat((CoreLimits.MaxTextBytes / 2).toInt() + 1)
        assertEquals("Text is too large. Maximum is 1 MB.", Validators.validateText(multiByte))
    }

    @Test
    fun fileSizeValidation() {
        assertNull(Validators.validateFileSize(CoreLimits.MaxFileBytes))
        assertEquals("File is too large. Maximum is 10 GB.", Validators.validateFileSize(CoreLimits.MaxFileBytes + 1))
    }

    @Test
    fun targetValidation() {
        assertEquals("Select at least one device.", Validators.validateTargets(emptySet(), setOf("a")))
        assertEquals("Select at least one device.", Validators.validateTargets(setOf("stale"), setOf("a")))
        assertNull(Validators.validateTargets(setOf("a"), setOf("a", "b")))
    }

    @Test
    fun defaultDeviceName() {
        assertEquals("Pixel-8-Pro", Validators.defaultDeviceName("Pixel 8 Pro"))
        assertEquals("android", Validators.defaultDeviceName(""))
        assertEquals("android", Validators.defaultDeviceName("---"))
        assertEquals("a".repeat(63), Validators.defaultDeviceName("a".repeat(80)))
    }

    @Test
    fun sendValidationChecksTargetsBeforePayload() {
        val empty = SendValidation.check("", null, emptySet(), setOf("peer"))
        assertEquals("Select at least one device.", empty.error)

        val blankText = SendValidation.check(" ", null, setOf("peer"), setOf("peer"))
        assertEquals("Enter a message.", blankText.error)

        val fileMissing = SendValidation.check(
            "",
            Attachment(path = "", name = "a.txt", mime = "text/plain", size = 1, kind = "file"),
            setOf("peer"),
            setOf("peer"),
        )
        assertEquals("Choose a file first.", fileMissing.error)

        val tooBig = SendValidation.check(
            "",
            Attachment(path = "/tmp/a", name = "a.bin", mime = "application/octet-stream", size = CoreLimits.MaxFileBytes + 1, kind = "file"),
            setOf("peer"),
            setOf("peer"),
        )
        assertEquals("File is too large. Maximum is 10 GB.", tooBig.error)

        val okText = SendValidation.check("hello", null, setOf("peer"), setOf("peer"))
        assertNull(okText.error)

        val okFile = SendValidation.check(
            "",
            Attachment(path = "/tmp/a", name = "a.png", mime = "image/png", size = 10, kind = "image"),
            setOf("peer"),
            setOf("peer"),
        )
        assertNull(okFile.error)
    }
}

class CoreErrorsTest {

    @Test
    fun classificationCoversProtocolFailures() {
        assertEquals(CoreErrorKind.DeviceOffline, CoreErrors.classify(Exception("device_offline")))
        assertEquals(CoreErrorKind.Denied, CoreErrors.classify(Exception("permission denied")))
        assertEquals(CoreErrorKind.Expired, CoreErrors.classify(Exception("request expired")))
        assertEquals(CoreErrorKind.AlreadyPaired, CoreErrors.classify(Exception("already_paired")))
        assertEquals(CoreErrorKind.SourceMissing, CoreErrors.classify(Exception("source_missing")))
        assertEquals(CoreErrorKind.SourceChanged, CoreErrors.classify(Exception("source_changed")))
        assertEquals(CoreErrorKind.DiskFull, CoreErrors.classify(Exception("disk_full")))
        assertEquals(CoreErrorKind.TooLarge, CoreErrors.classify(Exception("payload too large")))
        assertEquals(CoreErrorKind.Timeout, CoreErrors.classify(Exception("deadline exceeded")))
        assertEquals(CoreErrorKind.Forbidden, CoreErrors.classify(Exception("HTTP 403")))
        assertEquals(CoreErrorKind.Unauthorized, CoreErrors.classify(Exception("HTTP 401")))
        assertEquals(CoreErrorKind.NotFound, CoreErrors.classify(Exception("item not found")))
        assertEquals(CoreErrorKind.Busy, CoreErrors.classify(Exception("too many transfers")))
        assertEquals(CoreErrorKind.Conflict, CoreErrors.classify(Exception("HTTP 409")))
        assertEquals(CoreErrorKind.Unavailable, CoreErrors.classify(Exception("tailnet core is not running")))
        assertEquals(CoreErrorKind.Unknown, CoreErrors.classify(Exception("something odd")))
    }

    @Test
    fun pairingMessages() {
        assertEquals(
            "Device is offline. Pairing needs the peer online.",
            CoreErrors.pairingMessage(Exception("device is offline")),
        )
        assertEquals("Pairing request expired. Try again.", CoreErrors.pairingMessage(Exception("expired")))
        assertEquals("Device is already paired.", CoreErrors.pairingMessage(Exception("already paired")))
        assertEquals("Tailnet core is not running.", CoreErrors.pairingMessage(Exception("core is not running")))
        assertEquals("Pairing request was denied.", CoreErrors.pairingMessage(Exception("denied by peer")))
        assertEquals("Pairing failed.", CoreErrors.pairingMessage(Exception("")))
    }

    @Test
    fun loginMessages() {
        assertEquals(
            "Auth key has expired. Create a new key and try again.",
            CoreErrors.loginMessage(Exception("key expired")),
        )
        assertEquals(
            "Auth key was rejected. Check the key and try again.",
            CoreErrors.loginMessage(Exception("invalid auth key")),
        )
        assertEquals(
            "Sign-in timed out. Check the connection and try again.",
            CoreErrors.loginMessage(Exception("deadline exceeded")),
        )
        assertEquals("network down", CoreErrors.loginMessage(Exception("network down")))
        assertEquals(
            "Sign-in failed. Check the connection and try again.",
            CoreErrors.loginMessage(Exception("")),
        )
    }

    @Test
    fun actionMessages() {
        assertEquals(
            "Cancel the pending item before deleting.",
            CoreErrors.inboxActionMessage(Exception("conflict")),
        )
        assertEquals("Item is no longer in the inbox.", CoreErrors.inboxActionMessage(Exception("not_found")))
        assertEquals("Item was not found.", CoreErrors.userMessage(Exception("not_found"), "fallback"))
        assertEquals(
            "Clipboard grant is off or sync is disabled for this device.",
            CoreErrors.clipboardMessage(Exception("forbidden")),
        )
        assertEquals("Device is no longer paired.", CoreErrors.clipboardMessage(Exception("unauthorized")))
        assertEquals("Clipboard update failed.", CoreErrors.clipboardMessage(Exception("")))
        assertEquals("Device name could not be updated.", CoreErrors.renameMessage(Exception("")))
        assertEquals("name taken", CoreErrors.renameMessage(Exception("name taken")))
    }
}

class CoreJsonTest {

    @Test
    fun parsesStatus() {
        val status = CoreJson.parseStatus(
            """
            {
              "state": "running",
              "auth_url": " ",
              "device_id": "self-1",
              "device_name": "phone",
              "version": "0.1.0",
              "service": "active",
              "paired_count": 2,
              "online_count": 1,
              "error": ""
            }
            """.trimIndent(),
        )
        assertEquals(ConnectionState.Running, status.connectionState)
        assertNull(status.authUrl)
        assertEquals("self-1", status.deviceId)
        assertEquals("phone", status.deviceName)
        assertEquals("0.1.0", status.version)
        assertEquals("active", status.service)
        assertEquals(2, status.pairedCount)
        assertEquals(1, status.onlineCount)
        assertNull(status.error)
        assertTrue(status.hasDevice)
        assertTrue(status.isOnline)
    }

    @Test
    fun statusDefaultsAndUnknownState() {
        val status = CoreJson.parseStatus("{}")
        assertEquals("unknown", status.state)
        assertEquals(ConnectionState.Unknown, status.connectionState)
        assertNull(status.deviceId)
        assertEquals(false, status.hasDevice)
        assertEquals(false, status.isOffline)
        assertEquals(true, CoreJson.parseStatus("""{"state":"offline_error"}""").isOffline)
    }

    @Test
    fun parsesDevicesWithGrantsAndTimes() {
        val raw = """
            [
              {
                "node_id": "peer-1",
                "name": "laptop",
                "paired": true,
                "online": true,
                "grants": {"send": true, "clipboard": true, "shell": false},
                "last_seen": "2026-01-02T03:04:05Z",
                "created_at": "2026-01-01T00:00:00Z",
                "updated_at": "bad-date",
                "self": false
              },
              {"node_id": "self-1", "name": "phone", "paired": false, "online": true, "self": true}
            ]
        """.trimIndent()
        val devices = CoreJson.parseDevices(raw)
        assertEquals(2, devices.size)
        val laptop = devices[0]
        assertEquals("peer-1", laptop.nodeId)
        assertEquals("laptop", laptop.name)
        assertTrue(laptop.paired)
        assertTrue(laptop.online)
        assertEquals(Grants(send = true, clipboard = true, shell = false), laptop.grants)
        assertEquals(1767323045000L, laptop.lastSeenAt)
        assertEquals(1767225600000L, laptop.createdAt)
        assertEquals(0L, laptop.updatedAt)
        val self = devices[1]
        assertTrue(self.self)
        assertEquals(Grants.None, self.grants)
    }

    @Test
    fun parsesGrantsAndSingleDevice() {
        assertEquals(Grants(true, false, true), CoreJson.parseGrants("""{"send":true,"shell":true}"""))
        val device = CoreJson.parseDevice("""{"node_id":"peer-2","name":"tablet","paired":true,"grants":{"send":true}}""")
        assertEquals("tablet", device.name)
        assertEquals(true, device.grants.send)
        assertEquals(false, device.grants.clipboard)
    }

    @Test
    fun parsesOutboxAndInbox() {
        val outbox = CoreJson.parseOutbox(
            """
            [
              {
                "id": "out-1",
                "target_id": "peer-1",
                "target_name": "laptop",
                "kind": "file",
                "name": " ",
                "size": 123,
                "status": "failed",
                "progress": 12,
                "attempts": 2,
                "error": " device offline ",
                "created_at": "2026-01-02T03:04:05Z",
                "updated_at": "2026-01-02T03:04:06Z",
                "expires_at": "2026-01-09T03:04:05Z"
              }
            ]
            """.trimIndent(),
        )
        assertEquals(1, outbox.size)
        val item = outbox.single()
        assertEquals("out-1", item.id)
        assertEquals("peer-1", item.targetId)
        assertEquals("laptop", item.targetName)
        assertNull(item.name)
        assertEquals(" device offline ", item.error)
        assertEquals(2, item.attempts)
        assertEquals(12L, item.progress)
        assertEquals(1767323045000L, item.createdAt)

        val inbox = CoreJson.parseInbox(
            """
            [
              {
                "id": "in-1",
                "direction": "in",
                "peer_id": "peer-1",
                "peer_name": "laptop",
                "kind": "text",
                "text": "hello",
                "status": "received",
                "created_at": "2026-01-02T03:04:05Z"
              },
              {
                "id": "out-in",
                "direction": "out",
                "peer_name": "tablet",
                "kind": "image",
                "name": "pic.png",
                "path": "/tmp/pic.png",
                "size": 55,
                "status": "done"
              }
            ]
            """.trimIndent(),
        )
        assertEquals(2, inbox.size)
        assertTrue(inbox[0].isReceived)
        assertTrue(inbox[0].isText)
        assertNull(inbox[0].path)
        assertEquals("hello", inbox[0].text)
        assertTrue(!inbox[1].isReceived)
        assertTrue(inbox[1].isImage)
        assertEquals("pic.png", inbox[1].name)

        val single = CoreJson.parseInboxItem("""{"id":"in-2","kind":"text","text":"hi"}""")
        assertEquals("in-2", single.id)
    }

    @Test
    fun parsesClipboardIncomingPairsAndPending() {
        val clipboardRaw = """
            {
              "status": {
                "master_enabled": true,
                "tool": "wl-paste",
                "tool_error": "missing",
                "last_sync_unix": 1767323045,
                "last_error": "denied"
              },
              "devices": [
                {"node_id": "peer-1", "name": "laptop", "paired": true, "enabled": true, "grant": true}
              ]
            }
        """.trimIndent()
        val info = CoreJson.parseClipboardInfo(clipboardRaw)
        assertTrue(info.status.masterEnabled)
        assertEquals("wl-paste", info.status.tool)
        assertEquals("missing", info.status.toolError)
        assertEquals(1767323045L, info.status.lastSyncUnix)
        assertEquals("denied", info.status.lastError)
        assertEquals(1, info.devices.size)
        val device = info.devices.single()
        assertEquals("peer-1", device.nodeId)
        assertTrue(device.paired)
        assertTrue(device.enabled)
        assertTrue(device.grant)

        val incoming = CoreJson.parseIncomingPairs(
            """
            [
              {
                "request_id": "req-1",
                "node_id": "peer-9",
                "name": "tablet",
                "grants": {"send": true, "clipboard": true, "shell": false},
                "expires_at": "2026-01-02T03:04:05Z"
              }
            ]
            """.trimIndent(),
        )
        val request = incoming.single()
        assertEquals("req-1", request.requestId)
        assertEquals("peer-9", request.nodeId)
        assertEquals("tablet", request.name)
        assertEquals(true, request.grants.clipboard)
        assertEquals(1767323045000L, request.expiresAt)

        val pending = CoreJson.parsePendingClipboard("""{"text":"clip","sender":"laptop"}""")
        assertEquals("clip", pending.text)
        assertEquals("laptop", pending.sender)
        assertTrue(CoreJson.parsePendingClipboard("{}").isEmpty)
    }

    @Test
    fun parsesTailnetStatusPeersAndRedactsLoopbackSecrets() {
        val status = CoreJson.parseTailnetStatus(
            """
            {
              "state": "running",
              "signed_in": true,
              "device_name": "phone",
              "magic_dns_suffix": " example.ts.net. ",
              "ranges": ["100.64.0.0/10", "192.168.1.0/24"],
              "peers": [
                {
                  "node_id": "exit-1",
                  "name": "exit-one",
                  "ips": ["100.64.0.9"],
                  "online": true,
                  "exit_node_option": true,
                  "exit_node": true
                }
              ],
              "current_exit_node_id": "exit-1",
              "error": " "
            }
            """.trimIndent(),
        )
        assertTrue(status.isRunning)
        assertEquals("example.ts.net", status.magicDnsSuffix)
        assertEquals(listOf("100.64.0.0/10", "192.168.1.0/24"), status.ranges)
        val peer = status.peers.single()
        assertEquals("exit-1", peer.nodeId)
        assertEquals("exit-one", peer.name)
        assertEquals(listOf("100.64.0.9"), peer.ips)
        assertTrue(peer.online)
        assertTrue(peer.exitNodeOption)
        assertTrue(peer.exitNode)
        assertEquals("exit-1", status.currentExitNodeId)
        assertNull(status.error)

        val empty = CoreJson.parseTailnetStatus("{}")
        assertFalse(empty.isRunning)
        assertTrue(empty.peers.isEmpty())
        assertNull(empty.currentExitNodeId)

        val loopback = CoreJson.parseTailscaleLoopback(
            """{"address":" 127.0.0.1:41000 ","username":" tsnet ","password":"ephemeral-proxy-secret"}""",
        )
        assertEquals("127.0.0.1:41000", loopback.address)
        assertEquals("tsnet", loopback.username)
        assertEquals("ephemeral-proxy-secret", loopback.password)
        assertFalse(loopback.toString().contains("ephemeral-proxy-secret"))
    }

    @Test
    fun encodesTargets() {
        assertEquals("""["peer-1","peer-2"]""", CoreJson.encodeTargets(listOf("peer-1", "peer-2")))
        assertEquals("[]", CoreJson.encodeTargets(emptyList()))
    }
}

class CoreControllerTest {

    private fun environment(): CoreEnvironment {
        val root = File(System.getProperty("java.io.tmpdir"), "taildots-core-test-${System.nanoTime()}")
        return CoreEnvironment(
            configDir = File(root, "config"),
            dataDir = File(root, "data"),
            version = "0.1.0",
            defaultHostname = "android",
        )
    }

    @Test
    fun acquireStartsBridgeOnceAndReleasesAfterLastOwner() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val factory = FakeCoreBridgeFactory()
        val controller = CoreController(factory, FakeCoreFileSink(), environment(), dispatcher)
        assertNull(controller.current())
        assertNull(controller.startError.value)

        assertTrue(controller.acquire(CoreController.Owner.Service).isSuccess)
        assertTrue(controller.acquire(CoreController.Owner.App).isSuccess)
        assertEquals(1, factory.created)
        assertEquals(1, factory.bridge.started)
        assertNotNull(controller.current())

        assertTrue(controller.release(CoreController.Owner.Service).isSuccess)
        assertEquals(0, factory.bridge.stopped)
        assertNotNull(controller.current())

        assertTrue(controller.release(CoreController.Owner.App).isSuccess)
        assertEquals(1, factory.bridge.stopped)
        assertNull(controller.current())

        assertTrue(controller.release(CoreController.Owner.Service).isSuccess)
        assertEquals(1, factory.bridge.stopped)
    }

    @Test
    fun loginOwnerKeepsCoreRunningUntilReleased() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val factory = FakeCoreBridgeFactory()
        val controller = CoreController(factory, FakeCoreFileSink(), environment(), dispatcher)

        assertTrue(controller.acquire(CoreController.Owner.App).isSuccess)
        assertTrue(controller.acquire(CoreController.Owner.Login).isSuccess)
        assertTrue(controller.acquire(CoreController.Owner.ServiceKeepAlive).isSuccess)
        assertTrue(controller.release(CoreController.Owner.App).isSuccess)
        assertEquals(0, factory.bridge.stopped)
        assertNotNull(controller.current())

        assertTrue(controller.release(CoreController.Owner.Login).isSuccess)
        assertEquals(0, factory.bridge.stopped)
        assertNotNull(controller.current())

        assertTrue(controller.release(CoreController.Owner.ServiceKeepAlive).isSuccess)
        assertEquals(1, factory.bridge.stopped)
        assertNull(controller.current())
    }

    @Test
    fun startFailureSetsStartErrorAndCanRetry() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val bridge = FakeCoreBridge().apply { startError = IllegalStateException("socket denied") }
        val factory = FakeCoreBridgeFactory(bridge)
        val controller = CoreController(factory, FakeCoreFileSink(), environment(), dispatcher)

        val failed = controller.acquire(CoreController.Owner.App)
        assertTrue(failed.isFailure)
        assertNull(controller.current())
        assertEquals("socket denied", controller.startError.value)

        bridge.startError = null
        val retried = controller.acquire(CoreController.Owner.App)
        assertTrue(retried.isSuccess)
        assertNull(controller.startError.value)
        assertEquals(1, factory.created)
        assertEquals(1, bridge.started)
        assertNotNull(controller.current())
    }

    @Test
    fun stopAllStopsActiveBridgeAndClearsOwners() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val factory = FakeCoreBridgeFactory()
        val controller = CoreController(factory, FakeCoreFileSink(), environment(), dispatcher)
        controller.acquire(CoreController.Owner.App)
        controller.acquire(CoreController.Owner.Service)
        assertTrue(controller.stopAll().isSuccess)
        assertEquals(1, factory.bridge.stopped)
        assertNull(controller.current())
        controller.release(CoreController.Owner.App)
        assertEquals(1, factory.bridge.stopped)
    }

    @Test
    fun factorySeesEnvironmentAndSink() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val factory = FakeCoreBridgeFactory()
        val sink = FakeCoreFileSink()
        val env = environment()
        val controller = CoreController(factory, sink, env, dispatcher)
        controller.acquire(CoreController.Owner.App)
        assertEquals(env, factory.lastEnvironment)
        assertEquals(sink, factory.lastSink)
        assertTrue(env.configDir.isDirectory)
        assertTrue(env.dataDir.isDirectory)
    }
}
