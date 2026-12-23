package app.taildots.data.repository

import app.taildots.data.local.SettingEntity
import app.taildots.data.local.SettingsDao
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

class DefaultSettingsRepository(
    private val dao: SettingsDao,
    private val ioDispatcher: CoroutineDispatcher,
) : SettingsRepository {

    override val settings: Flow<AppSettings> = dao.observeAll().map { rows ->
        val values = rows.associate { it.key to it.value }
        AppSettings(
            serviceEnabled = values[KEY_SERVICE_ENABLED]?.toBooleanStrictOrNull() ?: true,
            notificationsEnabled = values[KEY_NOTIFICATIONS_ENABLED]?.toBooleanStrictOrNull() ?: true,
            loggedIn = values[KEY_LOGGED_IN]?.toBooleanStrictOrNull() ?: false,
            deviceName = values[KEY_DEVICE_NAME].orEmpty(),
            sendDraft = values[KEY_SEND_DRAFT].orEmpty(),
        )
    }

    override suspend fun current(): AppSettings = withContext(ioDispatcher) {
        val values = dao.observeAll().first().associate { it.key to it.value }
        AppSettings(
            serviceEnabled = values[KEY_SERVICE_ENABLED]?.toBooleanStrictOrNull() ?: true,
            notificationsEnabled = values[KEY_NOTIFICATIONS_ENABLED]?.toBooleanStrictOrNull() ?: true,
            loggedIn = values[KEY_LOGGED_IN]?.toBooleanStrictOrNull() ?: false,
            deviceName = values[KEY_DEVICE_NAME].orEmpty(),
            sendDraft = values[KEY_SEND_DRAFT].orEmpty(),
        )
    }

    override suspend fun ensureDefaults(defaultDeviceName: String) = withContext(ioDispatcher) {
        putIfAbsent(KEY_SERVICE_ENABLED, "true")
        putIfAbsent(KEY_NOTIFICATIONS_ENABLED, "true")
        putIfAbsent(KEY_LOGGED_IN, "false")
        if (defaultDeviceName.isNotBlank()) {
            putIfAbsent(KEY_DEVICE_NAME, defaultDeviceName)
        }
    }

    override suspend fun setServiceEnabled(enabled: Boolean) = put(KEY_SERVICE_ENABLED, enabled.toString())

    override suspend fun setNotificationsEnabled(enabled: Boolean) =
        put(KEY_NOTIFICATIONS_ENABLED, enabled.toString())

    override suspend fun setLoggedIn(value: Boolean) = put(KEY_LOGGED_IN, value.toString())

    override suspend fun setDeviceName(name: String) = put(KEY_DEVICE_NAME, name)

    override suspend fun setSendDraft(text: String) = put(KEY_SEND_DRAFT, text)

    private suspend fun putIfAbsent(key: String, value: String) {
        if (dao.get(key) == null) dao.upsert(SettingEntity(key, value))
    }

    private suspend fun put(key: String, value: String) {
        withContext(ioDispatcher) { dao.upsert(SettingEntity(key, value)) }
    }

    companion object {
        const val KEY_SERVICE_ENABLED = "service_enabled"
        const val KEY_NOTIFICATIONS_ENABLED = "notifications_enabled"
        const val KEY_LOGGED_IN = "logged_in"
        const val KEY_DEVICE_NAME = "device_name"
        const val KEY_SEND_DRAFT = "send_draft"
    }
}
