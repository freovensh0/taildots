package app.taildots.vpn

import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VpnStoreTest {
    private val tempDirs = mutableListOf<File>()

    @After
    fun cleanup() {
        tempDirs.forEach { it.deleteRecursively() }
    }

    private fun tempDir(): File =
        Files.createTempDirectory("taildots-vpn-store").toFile().also { tempDirs += it }

    private fun newStore(
        dir: File,
        keyProvider: VpnKeyProvider = InMemoryVpnKeyProvider(),
        writer: ((File, ByteArray) -> Unit)? = null,
    ): VpnStore = if (writer == null) {
        VpnStore(dir, keyProvider)
    } else {
        VpnStore(dir, keyProvider, writer = writer)
    }

    @Test
    fun freshStoreSeedsDefaultProfileAndRoundTrips() {
        val dir = tempDir()
        val keys = InMemoryVpnKeyProvider()
        val store = newStore(dir, keys)
        val loaded = store.load()
        val ready = loaded as VpnStoreState.Ready
        assertEquals(VpnSetup.FORMAT_VERSION, ready.setup.version)
        assertEquals(1, ready.setup.profiles.size)
        assertEquals(DEFAULT_PROFILE_NAME, ready.setup.profiles.single().name)
        assertEquals(INITIAL_PROFILE_ID, ready.setup.activeProfileId)
        assertNull(ready.setup.activeProfile?.defaultRouteId)
        assertTrue(File(dir, "setup.bin").isFile)
        assertEquals(1, keys.createCalls)

        val updated = store.update { setup ->
            VpnProfiles.newProfile(setup, "Work", "p-work")
        }
        assertTrue(updated is VpnStoreResult.Success)
        val reopened = newStore(dir, keys)
        val reopenedReady = reopened.load() as VpnStoreState.Ready
        assertEquals(2, reopenedReady.setup.profiles.size)
        assertEquals("Work", reopenedReady.setup.activeProfile?.name)
        assertEquals(setOf("Default", "Work"), reopenedReady.setup.profiles.map { it.name }.toSet())
    }

    @Test
    fun sealedFileIsAtomicAndNotPlaintext() {
        val dir = tempDir()
        val keys = InMemoryVpnKeyProvider()
        val store = newStore(dir, keys)
        store.load()
        val result = store.update { setup ->
            VpnProfiles.rename(setup, INITIAL_PROFILE_ID, "Secret-profile-name")
        }
        assertTrue(result is VpnStoreResult.Success)
        val file = File(dir, "setup.bin")
        assertTrue(file.isFile)
        assertFalse(File(dir, "setup.bin.tmp").exists())
        val bytes = file.readBytes()
        val header = ByteBuffer.wrap(bytes)
        assertEquals(0x54, header.get().toInt() and 0xFF)
        assertEquals(0x44, header.get().toInt() and 0xFF)
        assertEquals(0x56, header.get().toInt() and 0xFF)
        assertEquals(0x50, header.get().toInt() and 0xFF)
        assertEquals(1, header.int)
        val text = bytes.decodeToString()
        assertFalse(text.contains("Secret-profile-name"))
    }

    @Test
    fun atomicWriteReplacesFileWithoutLeftoverTemp() {
        val dir = tempDir()
        val target = File(dir, "setup.bin")
        atomicWriteFile(target, byteArrayOf(1, 2, 3))
        assertArrayEquals(byteArrayOf(1, 2, 3), target.readBytes())
        atomicWriteFile(target, byteArrayOf(4, 5, 6, 7))
        assertArrayEquals(byteArrayOf(4, 5, 6, 7), target.readBytes())
        assertFalse(File(dir, "setup.bin.tmp").exists())
    }

    @Test
    fun corruptAndNewerFormatStayUnreadableWithoutOverwrite() {
        val dir = tempDir()
        val keys = InMemoryVpnKeyProvider()
        val store = newStore(dir, keys)
        store.load()
        val file = File(dir, "setup.bin")
        val original = "not a sealed setup file".toByteArray()
        file.writeBytes(original)
        assertFalse(store.reload())
        val corrupt = store.state.value as VpnStoreState.Unreadable
        assertEquals(VpnUnreadableReason.Corrupt, corrupt.reason)
        assertArrayEquals(original, file.readBytes())

        val newer = ByteArray(4 + 4 + 1 + 12 + 16)
        System.arraycopy(file.readBytes().copyOfRange(0, 0), 0, newer, 0, 0)
        val magic = byteArrayOf(0x54, 0x44, 0x56, 0x50)
        System.arraycopy(magic, 0, newer, 0, magic.size)
        ByteBuffer.wrap(newer, 4, 4).putInt(99)
        newer[8] = 12
        file.writeBytes(newer)
        val stale = newStore(dir, keys)
        assertFalse(stale.reload())
        val staleState = stale.state.value as VpnStoreState.Unreadable
        assertEquals(VpnUnreadableReason.NewerFormat, staleState.reason)
        assertArrayEquals(newer, file.readBytes())
    }

    @Test
    fun invalidJsonInsideValidEnvelopeIsUnreadableAndUntouched() {
        val dir = tempDir()
        val keys = InMemoryVpnKeyProvider()
        val store = newStore(dir, keys)
        store.load()
        val key = keys.existingKey()
        assertNotNull(key)
        val file = File(dir, "setup.bin")
        val original = file.readBytes()
        val badPlain = "{\"version\":1,\"profiles\":not-json".toByteArray()
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        val sealed = cipher.doFinal(badPlain)
        val envelope = ByteBuffer.allocate(4 + 4 + 1 + iv.size + sealed.size)
            .put(original, 0, 4)
            .putInt(1)
            .put(iv.size.toByte())
            .put(iv)
            .put(sealed)
            .array()
        file.writeBytes(envelope)
        assertFalse(store.reload())
        val state = store.state.value as VpnStoreState.Unreadable
        assertEquals(VpnUnreadableReason.Corrupt, state.reason)
        assertArrayEquals(envelope, file.readBytes())
    }

    @Test
    fun newerSchemaVersionInsideSealedDataIsUnreadable() {
        val dir = tempDir()
        val keys = InMemoryVpnKeyProvider()
        val store = newStore(dir, keys)
        store.load()
        val key = keys.existingKey()!!
        val file = File(dir, "setup.bin")
        val magic = file.readBytes().copyOfRange(0, 4)
        val json = Json { encodeDefaults = true }
        val plain = json.encodeToString(
            VpnSetup.serializer(),
            VpnSetup(fresh().version + 5, emptyList(), VpnSetup.fresh().profiles, INITIAL_PROFILE_ID),
        ).toByteArray()
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        val sealed = cipher.doFinal(plain)
        val envelope = ByteBuffer.allocate(4 + 4 + 1 + iv.size + sealed.size)
            .put(magic)
            .putInt(1)
            .put(iv.size.toByte())
            .put(iv)
            .put(sealed)
            .array()
        file.writeBytes(envelope)
        assertFalse(store.reload())
        val state = store.state.value as VpnStoreState.Unreadable
        assertEquals(VpnUnreadableReason.NewerFormat, state.reason)
    }

    @Test
    fun missingKeystoreKeyBesideExistingFileIsUnreadableAndNeverCreatesKey() {
        val dir = tempDir()
        val firstKeys = InMemoryVpnKeyProvider()
        val first = newStore(dir, firstKeys)
        first.load()
        assertTrue(first.update { VpnProfiles.rename(it, INITIAL_PROFILE_ID, "Kept") } is VpnStoreResult.Success)
        val file = File(dir, "setup.bin")
        val originalHash = sha256(file.readBytes())

        val missingKeys = InMemoryVpnKeyProvider()
        val missing = newStore(dir, missingKeys)
        val state = missing.load()
        assertTrue(state is VpnStoreState.Unreadable)
        assertEquals(VpnUnreadableReason.MissingKey, (state as VpnStoreState.Unreadable).reason)
        assertEquals(0, missingKeys.createCalls)
        assertNull(missingKeys.existingKey())
        assertEquals(originalHash, sha256(file.readBytes()))
        assertTrue(missing.update { VpnProfiles.rename(it, INITIAL_PROFILE_ID, "Overwrite") } is VpnStoreResult.Unreadable)
        assertEquals(originalHash, sha256(file.readBytes()))
    }

    @Test
    fun failedWriteKeepsPreviousStateAndRetrySucceeds() {
        val dir = tempDir()
        val keys = InMemoryVpnKeyProvider()
        var failWrites = false
        var writes = 0
        val store = VpnStore(
            dir,
            keys,
            writer = { target, bytes ->
                writes++
                if (failWrites) throw java.io.IOException("disk full")
                atomicWriteFile(target, bytes)
            },
        )
        store.load()
        failWrites = true
        val before = (store.state.value as VpnStoreState.Ready).setup
        val failed = store.update { VpnProfiles.rename(it, INITIAL_PROFILE_ID, "Unsaved") }
        assertTrue(failed is VpnStoreResult.SaveFailed)
        assertEquals("Couldn't save VPN settings. Try again.", (failed as VpnStoreResult.SaveFailed).message)
        assertEquals(before, (store.state.value as VpnStoreState.Ready).setup)
        assertEquals("Couldn't save VPN settings. Try again.", store.saveError.value)
        val fileBeforeRetry = File(dir, "setup.bin")
        assertTrue(fileBeforeRetry.isFile)
        val oldBytes = fileBeforeRetry.readBytes()

        failWrites = false
        assertTrue(store.retrySave())
        assertNull(store.saveError.value)
        assertEquals("Unsaved", (store.state.value as VpnStoreState.Ready).setup.activeProfile?.name)
        val reloaded = newStore(dir, keys).load() as VpnStoreState.Ready
        assertEquals("Unsaved", reloaded.setup.activeProfile?.name)
        assertTrue(writes >= 2)
        assertFalse(java.util.Arrays.equals(oldBytes, fileBeforeRetry.readBytes()))
    }

    @Test
    fun confirmedResetDeletesFilesAndKeyAndSeedsFreshDefault() {
        val dir = tempDir()
        val keys = InMemoryVpnKeyProvider()
        val store = newStore(dir, keys)
        store.load()
        store.update { VpnProfiles.newProfile(it, "Old", "p-old") }
        val file = File(dir, "setup.bin")
        file.writeBytes("corrupt".toByteArray())
        assertFalse(store.reload())
        assertTrue(store.state.value is VpnStoreState.Unreadable)

        val result = store.reset()
        assertTrue(result is VpnStoreResult.Success)
        val fresh = (store.state.value as VpnStoreState.Ready).setup
        assertEquals(1, fresh.profiles.size)
        assertEquals(DEFAULT_PROFILE_NAME, fresh.profiles.single().name)
        assertEquals(INITIAL_PROFILE_ID, fresh.activeProfileId)
        assertNull(fresh.activeProfile?.defaultRouteId)
        assertEquals(1, keys.deleteCalls)
        assertNotNull(keys.existingKey())
        assertFalse(file.readBytes().decodeToString().contains("corrupt"))
        val reopened = newStore(dir, keys).load() as VpnStoreState.Ready
        assertEquals(DEFAULT_PROFILE_NAME, reopened.setup.activeProfile?.name)
    }

    @Test
    fun tailscaleRoutesRoundTripSealedWithoutProxySecretsOrAuthKeys() {
        val dir = tempDir()
        val keys = InMemoryVpnKeyProvider()
        val store = newStore(dir, keys)
        store.load()
        val added = store.update { setup ->
            val withTailnet = VpnRoutes.addTailnet(setup, "Tailnet", "r-tailnet")
            VpnRoutes.addExit(withTailnet, "Office", "r-exit", "exit-node-1", "exit-one")
        }
        assertTrue(added is VpnStoreResult.Success)
        val reopened = newStore(dir, keys).load() as VpnStoreState.Ready
        val tailnet = reopened.setup.routes.first { it.id == "r-tailnet" }
        assertEquals(ROUTE_KIND_TAILNET, tailnet.kind)
        assertNull(tailnet.exitNodeId)
        assertNull(tailnet.exitNodeName)
        val exit = reopened.setup.routes.first { it.id == "r-exit" }
        assertEquals(ROUTE_KIND_TAILSCALE_EXIT, exit.kind)
        assertEquals("exit-node-1", exit.exitNodeId)
        assertEquals("exit-one", exit.exitNodeName)

        val plain = Json.encodeToString(VpnSetup.serializer(), reopened.setup)
        assertTrue(plain.contains("tailscale_exit"))
        for (forbidden in listOf("password", "tsnet", "127.0.0.1", "tskey-auth", "ephemeral-proxy-secret", "magic_dns_suffix")) {
            assertFalse("saved setup leaked $forbidden", plain.contains(forbidden))
        }
        val bytes = File(dir, "setup.bin").readBytes()
        val sealedText = bytes.decodeToString()
        for (forbidden in listOf("ephemeral-proxy-secret", "tskey-auth", "127.0.0.1", "tsnet", "Tailnet", "Office", "exit-node-1", "exit-one")) {
            assertFalse("sealed file leaked $forbidden", sealedText.contains(forbidden))
        }
        assertTrue(bytes.isNotEmpty())
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun fresh(): VpnSetup = VpnSetup.fresh()
}