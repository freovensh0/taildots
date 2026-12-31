package app.taildots.vpn

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json

// Derived from Unbraid Store and KeyProvider, GPL-3.0-or-later.

private const val KEY_ALIAS = "taildots-vpn-setup-v1"
private const val SETUP_FILE = "setup.bin"
private const val TRANSFORMATION = "AES/GCM/NoPadding"
private const val GCM_TAG_BITS = 128
private const val IV_LENGTH = 12
private const val ENVELOPE_VERSION = 1
private val MAGIC = byteArrayOf(0x54, 0x44, 0x56, 0x50)
private const val SAVE_FAILED_MESSAGE = "Couldn't save VPN settings. Try again."

interface VpnKeyProvider {
    fun key(create: Boolean): SecretKey?
    fun deleteKey()
}

class AndroidKeystoreVpnKeyProvider : VpnKeyProvider {
    override fun key(create: Boolean): SecretKey? {
        val keyStore = KeyStore.getInstance("AndroidKeyStore")
        keyStore.load(null)
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing
        if (!create) return null
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    override fun deleteKey() {
        val keyStore = KeyStore.getInstance("AndroidKeyStore")
        keyStore.load(null)
        if (keyStore.containsAlias(KEY_ALIAS)) keyStore.deleteEntry(KEY_ALIAS)
    }
}

enum class VpnUnreadableReason {
    NewerFormat,
    Corrupt,
    MissingKey,
    Storage,
}

sealed interface VpnStoreState {
    data object Loading : VpnStoreState
    data class Ready(val setup: VpnSetup) : VpnStoreState
    data class Unreadable(
        val reason: VpnUnreadableReason,
        val message: String,
    ) : VpnStoreState
}

sealed interface VpnStoreResult {
    data class Success(val setup: VpnSetup) : VpnStoreResult
    data class SaveFailed(val message: String) : VpnStoreResult
    data class Unreadable(val reason: VpnUnreadableReason, val message: String) : VpnStoreResult
}

fun unreadableMessage(reason: VpnUnreadableReason): String = when (reason) {
    VpnUnreadableReason.NewerFormat -> "VPN settings were saved by a newer version of taildots."
    VpnUnreadableReason.Corrupt -> "VPN settings are damaged and can't be read."
    VpnUnreadableReason.MissingKey -> "VPN settings can't be unlocked because the encryption key is missing."
    VpnUnreadableReason.Storage -> "VPN settings can't be read from storage."
}

internal fun atomicWriteFile(target: File, bytes: ByteArray) {
    val parent = target.parentFile
    if (parent != null && !parent.exists()) parent.mkdirs()
    val temp = File(parent, "${target.name}.tmp")
    try {
        FileOutputStream(temp).use { stream ->
            stream.write(bytes)
            stream.fd.sync()
        }
        Files.move(
            temp.toPath(),
            target.toPath(),
            StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING,
        )
    } finally {
        if (temp.exists()) temp.delete()
    }
}

class VpnStore(
    private val dir: File,
    private val keyProvider: VpnKeyProvider,
    private val writer: (File, ByteArray) -> Unit = ::atomicWriteFile,
    private val keyDeleter: () -> Unit = keyProvider::deleteKey,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val file = File(dir, SETUP_FILE)
    private val lock = Any()
    private var cachedKey: SecretKey? = null
    private var pending: VpnSetup? = null

    private val _state = MutableStateFlow<VpnStoreState>(VpnStoreState.Loading)
    val state: StateFlow<VpnStoreState> = _state.asStateFlow()

    private val _saveError = MutableStateFlow<String?>(null)
    val saveError: StateFlow<String?> = _saveError.asStateFlow()

    fun readySetup(): VpnSetup? = (_state.value as? VpnStoreState.Ready)?.setup

    fun load(): VpnStoreState = synchronized(lock) {
        when (val current = _state.value) {
            is VpnStoreState.Ready -> current
            is VpnStoreState.Unreadable -> current
            VpnStoreState.Loading -> read(allowSeed = true)
        }
    }

    fun reload(): Boolean = synchronized(lock) {
        read(allowSeed = _state.value is VpnStoreState.Loading) is VpnStoreState.Ready
    }

    fun update(transform: (VpnSetup) -> VpnSetup): VpnStoreResult = synchronized(lock) {
        val current = _state.value as? VpnStoreState.Ready
            ?: return unreadableResult(_state.value as? VpnStoreState.Unreadable)
        val next = transform(current.setup)
        if (next == current.setup) return VpnStoreResult.Success(next)
        val key = cachedKey ?: keyProvider.key(false)?.also { cachedKey = it }
            ?: return markUnreadable(VpnUnreadableReason.MissingKey)
        val sealed = runCatching { seal(next, key) }
            .getOrElse { return saveFailed(next) }
        runCatching { writer(file, sealed) }
            .onFailure { return saveFailed(next) }
        pending = null
        _saveError.value = null
        _state.value = VpnStoreState.Ready(next)
        VpnStoreResult.Success(next)
    }

    fun retrySave(): Boolean = synchronized(lock) {
        val next = pending ?: return false
        val current = _state.value as? VpnStoreState.Ready ?: return false
        val key = cachedKey ?: keyProvider.key(false)?.also { cachedKey = it } ?: run {
            markUnreadable(VpnUnreadableReason.MissingKey)
            return false
        }
        val sealed = runCatching { seal(next, key) }.getOrElse {
            _saveError.value = SAVE_FAILED_MESSAGE
            return false
        }
        runCatching { writer(file, sealed) }.onFailure {
            _saveError.value = SAVE_FAILED_MESSAGE
            return false
        }
        pending = null
        _saveError.value = null
        _state.value = VpnStoreState.Ready(next)
        true
    }

    fun reset(): VpnStoreResult = synchronized(lock) {
        runCatching {
            val files = dir.listFiles()
            if (files != null) {
                files.filter { it.isFile }.forEach { it.delete() }
            }
            keyDeleter()
        }.onFailure {
            return VpnStoreResult.SaveFailed("Couldn't reset VPN settings. Try again.")
        }
        cachedKey = null
        pending = null
        _saveError.value = null
        val fresh = VpnSetup.fresh()
        val key = runCatching { keyProvider.key(true) }.getOrNull()
        if (key == null) {
            val state = VpnStoreState.Unreadable(
                VpnUnreadableReason.MissingKey,
                unreadableMessage(VpnUnreadableReason.MissingKey),
            )
            _state.value = state
            return VpnStoreResult.Unreadable(state.reason, state.message)
        }
        cachedKey = key
        val sealed = runCatching { seal(fresh, key) }.getOrElse {
            return VpnStoreResult.SaveFailed("Couldn't reset VPN settings. Try again.")
        }
        runCatching { writer(file, sealed) }.onFailure {
            return VpnStoreResult.SaveFailed("Couldn't reset VPN settings. Try again.")
        }
        _state.value = VpnStoreState.Ready(fresh)
        VpnStoreResult.Success(fresh)
    }

    private fun read(allowSeed: Boolean): VpnStoreState {
        if (!file.exists()) {
            if (!allowSeed) {
                return setUnreadable(VpnUnreadableReason.Corrupt)
            }
            val fresh = VpnSetup.fresh()
            val key = runCatching { keyProvider.key(true) }.getOrNull()
                ?: return setUnreadable(VpnUnreadableReason.MissingKey)
            cachedKey = key
            val sealed = runCatching { seal(fresh, key) }
                .getOrElse { return setUnreadable(VpnUnreadableReason.Storage) }
            runCatching { writer(file, sealed) }
                .onFailure { return setUnreadable(VpnUnreadableReason.Storage) }
            pending = null
            _saveError.value = null
            _state.value = VpnStoreState.Ready(fresh)
            return _state.value
        }
        val bytes = runCatching { file.readBytes() }.getOrNull()
            ?: return setUnreadable(VpnUnreadableReason.Storage)
        val header = parseHeader(bytes)
        if (header is HeaderResult.Error) return setUnreadable(header.reason)
        val parsed = header as HeaderResult.Ok
        val key = cachedKey ?: runCatching { keyProvider.key(false) }.getOrNull()?.also { cachedKey = it }
            ?: return setUnreadable(VpnUnreadableReason.MissingKey)
        val plain = runCatching { open(bytes, parsed, key) }
            .getOrElse { return setUnreadable(VpnUnreadableReason.Corrupt) }
        val setup = runCatching { json.decodeFromString(VpnSetup.serializer(), plain.decodeToString()) }
            .getOrElse { return setUnreadable(VpnUnreadableReason.Corrupt) }
        if (setup.version > VpnSetup.FORMAT_VERSION) {
            return setUnreadable(VpnUnreadableReason.NewerFormat)
        }
        if (setup.profiles.isEmpty() || setup.profiles.size > MAX_PROFILES ||
            setup.profiles.none { it.id == setup.activeProfileId }
        ) {
            return setUnreadable(VpnUnreadableReason.Corrupt)
        }
        if ((setup.perWifi || setup.onWifi.isNotEmpty()) && setup.version < 12) {
            return setUnreadable(VpnUnreadableReason.Corrupt)
        }
        if (setup.onNet.keys.any { it !in NET_KINDS } || setup.onWifi.size > MAX_WIFI_RULES ||
            setup.onWifi.keys.any { !NetworkProfiles.validWifiName(it) }
        ) {
            return setUnreadable(VpnUnreadableReason.Corrupt)
        }
        pending = null
        _saveError.value = null
        _state.value = VpnStoreState.Ready(setup)
        return _state.value
    }

    private fun seal(setup: VpnSetup, key: SecretKey): ByteArray {
        val plain = json.encodeToString(VpnSetup.serializer(), setup).toByteArray()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plain)
        return ByteBuffer.allocate(MAGIC.size + 4 + 1 + iv.size + ciphertext.size)
            .put(MAGIC)
            .putInt(ENVELOPE_VERSION)
            .put(iv.size.toByte())
            .put(iv)
            .put(ciphertext)
            .array()
    }

    private fun open(bytes: ByteArray, header: HeaderResult.Ok, key: SecretKey): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        val spec = GCMParameterSpec(GCM_TAG_BITS, header.iv)
        cipher.init(Cipher.DECRYPT_MODE, key, spec)
        return cipher.doFinal(bytes, header.cipherOffset, bytes.size - header.cipherOffset)
    }

    private fun parseHeader(bytes: ByteArray): HeaderResult {
        val fixed = MAGIC.size + 4 + 1
        if (bytes.size < fixed) return HeaderResult.Error(VpnUnreadableReason.Corrupt)
        if (!bytes.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) {
            return HeaderResult.Error(VpnUnreadableReason.Corrupt)
        }
        val version = ByteBuffer.wrap(bytes, MAGIC.size, 4).int
        if (version > ENVELOPE_VERSION) return HeaderResult.Error(VpnUnreadableReason.NewerFormat)
        if (version < ENVELOPE_VERSION) return HeaderResult.Error(VpnUnreadableReason.Corrupt)
        val ivLength = bytes[MAGIC.size + 4].toInt() and 0xFF
        if (ivLength != IV_LENGTH) return HeaderResult.Error(VpnUnreadableReason.Corrupt)
        val ivStart = fixed
        val cipherStart = ivStart + ivLength
        if (bytes.size <= cipherStart) return HeaderResult.Error(VpnUnreadableReason.Corrupt)
        return HeaderResult.Ok(bytes.copyOfRange(ivStart, cipherStart), cipherStart)
    }

    private sealed interface HeaderResult {
        data class Ok(val iv: ByteArray, val cipherOffset: Int) : HeaderResult
        data class Error(val reason: VpnUnreadableReason) : HeaderResult
    }

    private fun unreadableResult(state: VpnStoreState.Unreadable?): VpnStoreResult.Unreadable =
        if (state == null) {
            VpnStoreResult.Unreadable(VpnUnreadableReason.Storage, unreadableMessage(VpnUnreadableReason.Storage))
        } else {
            VpnStoreResult.Unreadable(state.reason, state.message)
        }

    private fun markUnreadable(reason: VpnUnreadableReason): VpnStoreResult.Unreadable {
        val state = setUnreadable(reason)
        return VpnStoreResult.Unreadable(state.reason, state.message)
    }

    private fun setUnreadable(reason: VpnUnreadableReason): VpnStoreState.Unreadable {
        val state = VpnStoreState.Unreadable(reason, unreadableMessage(reason))
        _state.value = state
        return state
    }

    private fun saveFailed(next: VpnSetup): VpnStoreResult.SaveFailed {
        pending = next
        _saveError.value = SAVE_FAILED_MESSAGE
        return VpnStoreResult.SaveFailed(SAVE_FAILED_MESSAGE)
    }
}