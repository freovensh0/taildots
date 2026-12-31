package app.taildots.stats

import android.content.Context

class StatsPrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("taildots-stats", Context.MODE_PRIVATE)

    var recording: Boolean
        get() = prefs.getBoolean("recording", false)
        set(value) = prefs.edit().putBoolean("recording", value).apply()

    var consent: Boolean
        get() = prefs.getBoolean("consent", false)
        set(value) = prefs.edit().putBoolean("consent", value).apply()

    var mlabConsent: Boolean
        get() = prefs.getBoolean("mlab_consent", false)
        set(value) = prefs.edit().putBoolean("mlab_consent", value).apply()

    var mlabDay: String
        get() = prefs.getString("mlab_day", "") ?: ""
        set(value) = prefs.edit().putString("mlab_day", value).apply()

    var mlabUsed: Int
        get() = prefs.getInt("mlab_used", 0)
        set(value) = prefs.edit().putInt("mlab_used", value).apply()

    fun takeMlabTest(today: String, count: Int = 1): Boolean {
        if (mlabDay != today) {
            mlabDay = today
            mlabUsed = 0
        }
        if (mlabUsed + count > SpeedTest.DAILY_ALLOWANCE) return false
        mlabUsed += count
        return true
    }
}
