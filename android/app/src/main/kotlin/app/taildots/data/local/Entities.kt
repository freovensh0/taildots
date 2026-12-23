package app.taildots.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey
import app.taildots.core.Device
import app.taildots.core.Grants
import app.taildots.core.InboxItem

@Entity(tableName = "settings")
data class SettingEntity(
    @PrimaryKey val key: String,
    val value: String,
)

@Entity(tableName = "devices")
data class DeviceEntity(
    @PrimaryKey val nodeId: String,
    val name: String,
    val paired: Boolean,
    val online: Boolean,
    val sendGrant: Boolean,
    val clipboardGrant: Boolean,
    val shellGrant: Boolean,
    val self: Boolean,
    val lastSeenAt: Long,
    val createdAt: Long,
    val updatedAt: Long,
)

@Entity(tableName = "inbox")
data class InboxEntity(
    @PrimaryKey val id: String,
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
)

fun DeviceEntity.toDomain(): Device = Device(
    nodeId = nodeId,
    name = name,
    paired = paired,
    online = online,
    grants = Grants(send = sendGrant, clipboard = clipboardGrant, shell = shellGrant),
    self = self,
    lastSeenAt = lastSeenAt,
    createdAt = createdAt,
    updatedAt = updatedAt,
)

fun Device.toEntity(): DeviceEntity = DeviceEntity(
    nodeId = nodeId,
    name = name,
    paired = paired,
    online = online,
    sendGrant = grants.send,
    clipboardGrant = grants.clipboard,
    shellGrant = grants.shell,
    self = self,
    lastSeenAt = lastSeenAt,
    createdAt = createdAt,
    updatedAt = updatedAt,
)

fun InboxEntity.toDomain(): InboxItem = InboxItem(
    id = id,
    direction = direction,
    peerId = peerId,
    peerName = peerName,
    kind = kind,
    name = name,
    text = text,
    path = path,
    size = size,
    sha256 = sha256,
    status = status,
    error = error,
    createdAt = createdAt,
    expiresAt = expiresAt,
)

fun InboxItem.toEntity(): InboxEntity = InboxEntity(
    id = id,
    direction = direction,
    peerId = peerId,
    peerName = peerName,
    kind = kind,
    name = name,
    text = text,
    path = path,
    size = size,
    sha256 = sha256,
    status = status,
    error = error,
    createdAt = createdAt,
    expiresAt = expiresAt,
)
