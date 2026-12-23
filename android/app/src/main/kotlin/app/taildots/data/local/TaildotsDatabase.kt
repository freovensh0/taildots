package app.taildots.data.local

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [SettingEntity::class, DeviceEntity::class, InboxEntity::class],
    version = 1,
    exportSchema = true,
)
abstract class TaildotsDatabase : RoomDatabase() {
    abstract fun settingsDao(): SettingsDao
    abstract fun deviceDao(): DeviceDao
    abstract fun inboxDao(): InboxDao

    companion object {
        const val NAME = "taildots-android.db"
    }
}
