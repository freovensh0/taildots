package app.taildots.testing

import app.taildots.data.local.DeviceDao
import app.taildots.data.local.DeviceEntity
import app.taildots.data.local.InboxDao
import app.taildots.data.local.InboxEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

class FakeDeviceDao : DeviceDao() {
    val rows = MutableStateFlow<List<DeviceEntity>>(emptyList())
    val deleted = mutableListOf<String>()

    override fun observeAll(): Flow<List<DeviceEntity>> = rows

    override suspend fun getAll(): List<DeviceEntity> = rows.value

    override suspend fun find(nodeId: String): DeviceEntity? =
        rows.value.firstOrNull { it.nodeId == nodeId }

    override suspend fun upsertAll(items: List<DeviceEntity>) {
        rows.update { existing ->
            val ids = items.map { it.nodeId }.toSet()
            existing.filterNot { it.nodeId in ids } + items
        }
    }

    override suspend fun clear() {
        rows.value = emptyList()
    }

    override suspend fun delete(nodeId: String) {
        deleted += nodeId
        rows.update { existing -> existing.filterNot { it.nodeId == nodeId } }
    }
}

class FakeInboxDao : InboxDao() {
    val rows = MutableStateFlow<List<InboxEntity>>(emptyList())
    val deleted = mutableListOf<String>()

    override fun observeAll(): Flow<List<InboxEntity>> = rows

    override suspend fun getAll(): List<InboxEntity> = rows.value

    override suspend fun upsertAll(items: List<InboxEntity>) {
        rows.update { existing ->
            val ids = items.map { it.id }.toSet()
            existing.filterNot { it.id in ids } + items
        }
    }

    override suspend fun clear() {
        rows.value = emptyList()
    }

    override suspend fun delete(id: String) {
        deleted += id
        rows.update { existing -> existing.filterNot { it.id == id } }
    }
}
