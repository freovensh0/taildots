package app.taildots.data.local

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
abstract class SettingsDao {
    @Query("SELECT value FROM settings WHERE `key` = :key LIMIT 1")
    abstract fun observe(key: String): Flow<String?>

    @Query("SELECT value FROM settings WHERE `key` = :key LIMIT 1")
    abstract suspend fun get(key: String): String?

    @Query("SELECT * FROM settings")
    abstract fun observeAll(): Flow<List<SettingEntity>>

    @Upsert
    abstract suspend fun upsert(entity: SettingEntity)

    @Upsert
    abstract suspend fun upsertAll(entities: List<SettingEntity>)
}

@Dao
abstract class DeviceDao {
    @Query("SELECT * FROM devices ORDER BY paired DESC, online DESC, name COLLATE NOCASE ASC")
    abstract fun observeAll(): Flow<List<DeviceEntity>>

    @Query("SELECT * FROM devices")
    abstract suspend fun getAll(): List<DeviceEntity>

    @Query("SELECT * FROM devices WHERE nodeId = :nodeId LIMIT 1")
    abstract suspend fun find(nodeId: String): DeviceEntity?

    @Upsert
    abstract suspend fun upsertAll(items: List<DeviceEntity>)

    @Query("DELETE FROM devices")
    abstract suspend fun clear()

    @Query("DELETE FROM devices WHERE nodeId = :nodeId")
    abstract suspend fun delete(nodeId: String)

    @Transaction
    open suspend fun replaceAll(items: List<DeviceEntity>) {
        clear()
        if (items.isNotEmpty()) upsertAll(items)
    }
}

@Dao
abstract class InboxDao {
    @Query("SELECT * FROM inbox ORDER BY createdAt DESC")
    abstract fun observeAll(): Flow<List<InboxEntity>>

    @Query("SELECT * FROM inbox")
    abstract suspend fun getAll(): List<InboxEntity>

    @Upsert
    abstract suspend fun upsertAll(items: List<InboxEntity>)

    @Query("DELETE FROM inbox")
    abstract suspend fun clear()

    @Query("DELETE FROM inbox WHERE id = :id")
    abstract suspend fun delete(id: String)

    @Transaction
    open suspend fun replaceAll(items: List<InboxEntity>) {
        clear()
        if (items.isNotEmpty()) upsertAll(items)
    }
}
