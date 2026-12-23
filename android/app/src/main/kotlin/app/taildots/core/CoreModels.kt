package app.taildots.core

import java.time.Instant
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

enum class ConnectionState(val wire: String, val label: String) {
    Starting("starting", "Starting"),
    NeedsLogin("needs_login", "Sign in required"),
    Connecting("connecting", "Connecting"),
    Running("running", "Connected"),
    OfflineError("offline_error", "Offline, reconnecting"),
    Stopped("stopped", "Stopped"),
    Unknown("unknown", "Unknown"),
    ;

    companion object {
        fun fromWire(value: String): ConnectionState =
            entries.firstOrNull { it.wire == value } ?: Unknown
    }
}

data class CoreStatus(
    val state: String,
    val authUrl: String?,
    val deviceId: String?,
    val deviceName: String?,
    val version: String,
    val service: String?,
    val pairedCount: Int,
    val onlineCount: Int,
    val error: String?,
) {
    val connectionState: ConnectionState get() = ConnectionState.fromWire(state)
    val hasDevice: Boolean get() = !deviceId.isNullOrBlank()
    val isOnline: Boolean get() = connectionState == ConnectionState.Running
    val isOffline: Boolean
        get() = connectionState == ConnectionState.OfflineError || connectionState == ConnectionState.Connecting
}

data class Grants(
    val send: Boolean = false,
    val clipboard: Boolean = false,
    val shell: Boolean = false,
) {
    companion object {
        val DefaultForPeer = Grants(send = true, clipboard = false, shell = false)
        val None = Grants(send = false, clipboard = false, shell = false)
    }
}

data class Device(
    val nodeId: String,
    val name: String,
    val paired: Boolean,
    val online: Boolean,
    val grants: Grants = Grants.None,
    val self: Boolean = false,
    val lastSeenAt: Long = 0L,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
)

data class OutboxItem(
    val id: String,
    val targetId: String,
    val targetName: String,
    val kind: String,
    val name: String?,
    val size: Long,
    val sha256: String?,
    val status: String,
    val progress: Long,
    val attempts: Int,
    val error: String?,
    val createdAt: Long,
    val updatedAt: Long,
    val expiresAt: Long,
)

data class InboxItem(
    val id: String,
    val direction: String,
    val peerId: String,
    val peerName: String,
    val kind: String,
    val name: String?,
    val text: String?,
    val path: String?,
    val size: Long,
    val sha256: String?,
    val status: String,
    val error: String?,
    val createdAt: Long,
    val expiresAt: Long,
) {
    val isReceived: Boolean get() = direction == "in"
    val isText: Boolean get() = kind == "text"
    val isImage: Boolean get() = kind == "image"
}

data class ClipboardStatus(
    val masterEnabled: Boolean = false,
    val tool: String? = null,
    val toolError: String? = null,
    val lastSyncUnix: Long = 0L,
    val lastError: String? = null,
)

data class ClipboardDevice(
    val nodeId: String,
    val name: String,
    val paired: Boolean,
    val enabled: Boolean,
    val grant: Boolean,
)

data class ClipboardInfo(
    val status: ClipboardStatus = ClipboardStatus(),
    val devices: List<ClipboardDevice> = emptyList(),
)

data class IncomingPairRequest(
    val requestId: String,
    val nodeId: String,
    val name: String,
    val grants: Grants = Grants.DefaultForPeer,
    val expiresAt: Long = 0L,
)

data class PendingClipboard(
    val text: String = "",
    val sender: String = "",
) {
    val isEmpty: Boolean get() = text.isEmpty()
}

@Serializable
internal data class GrantsDto(
    val send: Boolean = false,
    val clipboard: Boolean = false,
    val shell: Boolean = false,
)

@Serializable
internal data class StatusDto(
    val state: String = "unknown",
    @SerialName("auth_url") val authUrl: String? = null,
    @SerialName("device_id") val deviceId: String? = null,
    @SerialName("device_name") val deviceName: String? = null,
    val version: String = "",
    val service: String? = null,
    @SerialName("paired_count") val pairedCount: Int = 0,
    @SerialName("online_count") val onlineCount: Int = 0,
    val error: String? = null,
)

@Serializable
internal data class DeviceDto(
    @SerialName("node_id") val nodeId: String = "",
    val name: String = "",
    val paired: Boolean = false,
    val online: Boolean = false,
    val grants: GrantsDto = GrantsDto(),
    @SerialName("last_seen") val lastSeen: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
    val self: Boolean = false,
)

@Serializable
internal data class OutboxItemDto(
    val id: String = "",
    @SerialName("target_id") val targetId: String = "",
    @SerialName("target_name") val targetName: String = "",
    val kind: String = "",
    val name: String? = null,
    val size: Long = 0L,
    val sha256: String? = null,
    val status: String = "",
    val progress: Long = 0L,
    val attempts: Int = 0,
    val error: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
    @SerialName("expires_at") val expiresAt: String? = null,
)

@Serializable
internal data class InboxItemDto(
    val id: String = "",
    val direction: String = "in",
    @SerialName("peer_id") val peerId: String = "",
    @SerialName("peer_name") val peerName: String = "",
    val kind: String = "",
    val name: String? = null,
    val text: String? = null,
    val path: String? = null,
    val size: Long = 0L,
    val sha256: String? = null,
    val status: String = "",
    val error: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("expires_at") val expiresAt: String? = null,
)

@Serializable
internal data class ClipboardStatusDto(
    @SerialName("master_enabled") val masterEnabled: Boolean = false,
    val tool: String? = null,
    @SerialName("tool_error") val toolError: String? = null,
    @SerialName("last_sync_unix") val lastSyncUnix: Long = 0L,
    @SerialName("last_error") val lastError: String? = null,
)

@Serializable
internal data class ClipboardDeviceDto(
    @SerialName("node_id") val nodeId: String = "",
    val name: String = "",
    val paired: Boolean = false,
    val enabled: Boolean = false,
    val grant: Boolean = false,
)

@Serializable
internal data class ClipboardInfoDto(
    val status: ClipboardStatusDto = ClipboardStatusDto(),
    val devices: List<ClipboardDeviceDto> = emptyList(),
)

@Serializable
internal data class IncomingPairDto(
    @SerialName("request_id") val requestId: String = "",
    @SerialName("node_id") val nodeId: String = "",
    val name: String = "",
    val grants: GrantsDto = GrantsDto(true, false, false),
    @SerialName("expires_at") val expiresAt: String? = null,
)

@Serializable
internal data class PendingClipboardDto(
    val text: String = "",
    val sender: String = "",
)

object CoreJson {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    fun parseStatus(raw: String): CoreStatus {
        val dto = json.decodeFromString(StatusDto.serializer(), raw)
        return CoreStatus(
            state = dto.state,
            authUrl = dto.authUrl?.takeIf { it.isNotBlank() },
            deviceId = dto.deviceId?.takeIf { it.isNotBlank() },
            deviceName = dto.deviceName?.takeIf { it.isNotBlank() },
            version = dto.version,
            service = dto.service,
            pairedCount = dto.pairedCount,
            onlineCount = dto.onlineCount,
            error = dto.error?.takeIf { it.isNotBlank() },
        )
    }

    fun parseGrants(raw: String): Grants =
        json.decodeFromString(GrantsDto.serializer(), raw).toDomain()

    fun parseDevices(raw: String): List<Device> =
        json.decodeFromString(ListSerializer(DeviceDto.serializer()), raw)
            .map { it.toDomain() }

    fun parseDevice(raw: String): Device =
        json.decodeFromString(DeviceDto.serializer(), raw).toDomain()

    fun parseOutbox(raw: String): List<OutboxItem> =
        json.decodeFromString(ListSerializer(OutboxItemDto.serializer()), raw)
            .map { it.toDomain() }

    fun parseInbox(raw: String): List<InboxItem> =
        json.decodeFromString(ListSerializer(InboxItemDto.serializer()), raw)
            .map { it.toDomain() }

    fun parseInboxItem(raw: String): InboxItem =
        json.decodeFromString(InboxItemDto.serializer(), raw).toDomain()

    fun parseClipboardInfo(raw: String): ClipboardInfo {
        val dto = json.decodeFromString(ClipboardInfoDto.serializer(), raw)
        return ClipboardInfo(
            status = ClipboardStatus(
                masterEnabled = dto.status.masterEnabled,
                tool = dto.status.tool,
                toolError = dto.status.toolError,
                lastSyncUnix = dto.status.lastSyncUnix,
                lastError = dto.status.lastError,
            ),
            devices = dto.devices.map {
                ClipboardDevice(
                    nodeId = it.nodeId,
                    name = it.name,
                    paired = it.paired,
                    enabled = it.enabled,
                    grant = it.grant,
                )
            },
        )
    }

    fun parseIncomingPairs(raw: String): List<IncomingPairRequest> =
        json.decodeFromString(ListSerializer(IncomingPairDto.serializer()), raw)
            .map {
                IncomingPairRequest(
                    requestId = it.requestId,
                    nodeId = it.nodeId,
                    name = it.name,
                    grants = it.grants.toDomain(),
                    expiresAt = parseTime(it.expiresAt),
                )
            }

    fun parsePendingClipboard(raw: String): PendingClipboard {
        val dto = json.decodeFromString(PendingClipboardDto.serializer(), raw)
        return PendingClipboard(text = dto.text, sender = dto.sender)
    }

    fun encodeTargets(targets: List<String>): String =
        json.encodeToString(ListSerializer(String.serializer()), targets)

    private fun GrantsDto.toDomain(): Grants = Grants(send = send, clipboard = clipboard, shell = shell)

    private fun DeviceDto.toDomain(): Device = Device(
        nodeId = nodeId,
        name = name,
        paired = paired,
        online = online,
        grants = grants.toDomain(),
        self = self,
        lastSeenAt = parseTime(lastSeen),
        createdAt = parseTime(createdAt),
        updatedAt = parseTime(updatedAt),
    )

    private fun OutboxItemDto.toDomain(): OutboxItem = OutboxItem(
        id = id,
        targetId = targetId,
        targetName = targetName,
        kind = kind,
        name = name?.takeIf { it.isNotBlank() },
        size = size,
        sha256 = sha256,
        status = status,
        progress = progress,
        attempts = attempts,
        error = error?.takeIf { it.isNotBlank() },
        createdAt = parseTime(createdAt),
        updatedAt = parseTime(updatedAt),
        expiresAt = parseTime(expiresAt),
    )

    private fun InboxItemDto.toDomain(): InboxItem = InboxItem(
        id = id,
        direction = direction,
        peerId = peerId,
        peerName = peerName,
        kind = kind,
        name = name?.takeIf { it.isNotBlank() },
        text = text,
        path = path?.takeIf { it.isNotBlank() },
        size = size,
        sha256 = sha256,
        status = status,
        error = error?.takeIf { it.isNotBlank() },
        createdAt = parseTime(createdAt),
        expiresAt = parseTime(expiresAt),
    )

    private fun parseTime(value: String?): Long {
        if (value.isNullOrBlank()) return 0L
        return runCatching { Instant.parse(value).toEpochMilli() }.getOrDefault(0L)
    }
}
