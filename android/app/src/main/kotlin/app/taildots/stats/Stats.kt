package app.taildots.stats

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.io.File
import java.security.MessageDigest
import java.util.Calendar
import java.util.Locale
import app.taildots.vpn.VpnRoute

enum class StatsPeriod { Day, Week, Month }

data class StatsTotal(val upload: Long = 0L, val download: Long = 0L) {
    operator fun plus(other: StatsTotal) = StatsTotal(upload + other.upload, download + other.download)
}

data class StatsRow(val label: String, val upload: Long, val download: Long)

data class SpeedTestResult(
    val at: Long,
    val exit: String,
    val via: String = "",
    val server: String = "",
    val city: String = "",
    val country: String = "",
    val ip: String = "",
    val downloadMbps: Double,
    val uploadMbps: Double,
    val idleMs: Double,
    val busyDownMs: Double = 0.0,
    val busyUpMs: Double = 0.0,
    val group: String = "",
    val legs: Int = 1,
)

class StatsStore(context: Context, private val clock: () -> Long = { System.currentTimeMillis() }) {
    private val dbFile = File(context.applicationContext.filesDir, "stats.db")
    private val helper = object : SQLiteOpenHelper(context.applicationContext, dbFile.path, null, 1) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE hourly(h INTEGER NOT NULL, exit TEXT NOT NULL, up INTEGER NOT NULL, down INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE daily(d INTEGER NOT NULL, app TEXT NOT NULL, exit TEXT NOT NULL, up INTEGER NOT NULL, down INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE server(d INTEGER NOT NULL, exit TEXT NOT NULL, name TEXT NOT NULL, bytes INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE span(start INTEGER NOT NULL, end INTEGER NOT NULL, paused INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE exit(id TEXT PRIMARY KEY, code TEXT NOT NULL, name TEXT NOT NULL, via TEXT NOT NULL)")
            db.execSQL("CREATE TABLE appname(pkg TEXT PRIMARY KEY, name TEXT NOT NULL, shared INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE test(at INTEGER NOT NULL, exit TEXT NOT NULL, via TEXT NOT NULL, server TEXT NOT NULL, city TEXT NOT NULL, country TEXT NOT NULL, ip TEXT NOT NULL, down REAL NOT NULL, up REAL NOT NULL, idle REAL NOT NULL, busy_down REAL NOT NULL, busy_up REAL NOT NULL, grp TEXT NOT NULL, n INTEGER NOT NULL)")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }

    @Synchronized
    fun recordHour(hour: Int, exitId: String, upload: Long, download: Long, now: Long = clock()) {
        helper.writableDatabase.execSQL(
            "INSERT INTO hourly(h, exit, up, down) VALUES(?,?,?,?)",
            arrayOf<Any>(hour, exitId, upload, download),
        )
        prune(now)
    }

    @Synchronized
    fun recordDaily(day: Int, app: String, exitId: String, upload: Long, download: Long, now: Long = clock()) {
        helper.writableDatabase.execSQL(
            "INSERT INTO daily(d, app, exit, up, down) VALUES(?,?,?,?,?)",
            arrayOf<Any>(day, app, exitId, upload, download),
        )
        prune(now)
    }

    @Synchronized
    fun recordTest(result: SpeedTestResult, now: Long = clock()) {
        helper.writableDatabase.execSQL(
            "INSERT INTO test(at, exit, via, server, city, country, ip, down, up, idle, busy_down, busy_up, grp, n) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
            arrayOf<Any>(result.at, result.exit, result.via, result.server, result.city, result.country, result.ip,
                result.downloadMbps, result.uploadMbps, result.idleMs, result.busyDownMs, result.busyUpMs,
                result.group.ifBlank { result.at.toString() }, result.legs),
        )
        prune(now)
    }

    @Synchronized
    fun totals(period: StatsPeriod, now: Long = clock()): StatsTotal {
        val start = periodStart(period, now)
        val db = helper.readableDatabase
        var up = 0L
        var down = 0L
        if (period == StatsPeriod.Day) {
            val h = hourIndex(now)
            db.rawQuery("SELECT COALESCE(SUM(up),0), COALESCE(SUM(down),0) FROM hourly WHERE h >= ?", arrayOf(h.toString())).use { c ->
                if (c.moveToFirst()) { up = c.getLong(0); down = c.getLong(1) }
            }
        } else {
            val d = dayIndex(start)
            db.rawQuery("SELECT COALESCE(SUM(up),0), COALESCE(SUM(down),0) FROM daily WHERE d >= ?", arrayOf(d.toString())).use { c ->
                if (c.moveToFirst()) { up = c.getLong(0); down = c.getLong(1) }
            }
        }
        return StatsTotal(up, down)
    }

    @Synchronized
    fun perExit(period: StatsPeriod, now: Long = clock()): List<StatsRow> {
        val db = helper.readableDatabase
        val out = mutableListOf<StatsRow>()
        if (period == StatsPeriod.Day) {
            val h = hourIndex(now)
            db.rawQuery("SELECT e.name, SUM(x.up), SUM(x.down) FROM hourly x LEFT JOIN exit e ON e.id = x.exit WHERE x.h >= ? GROUP BY x.exit ORDER BY SUM(x.up)+SUM(x.down) DESC", arrayOf(h.toString())).use { c ->
                while (c.moveToNext()) out += StatsRow(c.getString(0) ?: c.getString(1), c.getLong(1), c.getLong(2))
            }
        } else {
            val d = dayIndex(periodStart(period, now))
            db.rawQuery("SELECT e.name, SUM(x.up), SUM(x.down) FROM daily x LEFT JOIN exit e ON e.id = x.exit WHERE x.d >= ? GROUP BY x.exit ORDER BY SUM(x.up)+SUM(x.down) DESC", arrayOf(d.toString())).use { c ->
                while (c.moveToNext()) out += StatsRow(c.getString(0) ?: c.getString(1), c.getLong(1), c.getLong(2))
            }
        }
        return out
    }

    @Synchronized
    fun history(limit: Int = 100): List<SpeedTestResult> {
        val out = mutableListOf<SpeedTestResult>()
        helper.readableDatabase.rawQuery(
            "SELECT at, exit, via, server, city, country, ip, down, up, idle, busy_down, busy_up, grp, n FROM test ORDER BY at DESC LIMIT ?",
            arrayOf(limit.toString()),
        ).use { c ->
            while (c.moveToNext()) {
                out += SpeedTestResult(
                    c.getLong(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4), c.getString(5), c.getString(6),
                    c.getDouble(7), c.getDouble(8), c.getDouble(9), c.getDouble(10), c.getDouble(11), c.getString(12), c.getInt(13),
                )
            }
        }
        return out
    }

    @Synchronized
    fun deleteAll() {
        helper.close()
        File(dbFile.path + "-journal").delete()
        dbFile.delete()
    }

    @Synchronized
    fun sizeBytes(): Long = if (dbFile.exists()) dbFile.length() else 0L

    @Synchronized
    fun prune(now: Long = clock()) {
        val db = helper.writableDatabase
        db.execSQL("DELETE FROM hourly WHERE h < ?", arrayOf(hourIndex(now - 9L * 24 * 60 * 60 * 1000).toString()))
        val oldDay = dayIndex(now - 400L * 24 * 60 * 60 * 1000)
        db.execSQL("DELETE FROM daily WHERE d < ?", arrayOf(oldDay.toString()))
        db.execSQL("DELETE FROM server WHERE d < ?", arrayOf(oldDay.toString()))
        db.execSQL("DELETE FROM span WHERE start < ?", arrayOf((now - 400L * 24 * 60 * 60 * 1000).toString()))
        db.execSQL("DELETE FROM test WHERE at < ?", arrayOf((now - 400L * 24 * 60 * 60 * 1000).toString()))
        val keepFrom = db.rawQuery("SELECT at FROM test GROUP BY grp ORDER BY MAX(at) DESC LIMIT 1 OFFSET 99", null).use { c ->
            if (c.moveToFirst()) c.getLong(0) else null
        }
        if (keepFrom != null) db.execSQL("DELETE FROM test WHERE at < ?", arrayOf(keepFrom.toString()))
    }

    @Synchronized
    fun close() {
        helper.close()
    }

    companion object {
        fun hourIndex(now: Long): Int {
            val cal = Calendar.getInstance().apply { timeInMillis = now }
            return ((cal.get(Calendar.YEAR) * 12 + cal.get(Calendar.MONTH)) * 31 + cal.get(Calendar.DAY_OF_MONTH)) * 24 + cal.get(Calendar.HOUR_OF_DAY)
        }

        fun dayIndex(now: Long): Int {
            val cal = Calendar.getInstance().apply { timeInMillis = now }
            return (cal.get(Calendar.YEAR) * 12 + cal.get(Calendar.MONTH)) * 31 + cal.get(Calendar.DAY_OF_MONTH)
        }

        fun periodStart(period: StatsPeriod, now: Long): Long {
            val cal = Calendar.getInstance().apply {
                timeInMillis = now
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            when (period) {
                StatsPeriod.Day -> Unit
                StatsPeriod.Week -> {
                    val day = cal.get(Calendar.DAY_OF_WEEK)
                    val diff = (if (day == Calendar.SUNDAY) 7 else day - 1)
                    cal.add(Calendar.DAY_OF_MONTH, -(diff - 1))
                }
                StatsPeriod.Month -> cal.set(Calendar.DAY_OF_MONTH, 1)
            }
            return cal.timeInMillis
        }

        fun routeKey(route: VpnRoute): String {
            val identity = buildString {
                append(route.kind).append('|')
                append(route.provider.orEmpty()).append('|').append(route.providerProtocol.orEmpty()).append('|')
                append(route.providerPin?.host.orEmpty()).append('|').append(route.providerLocation?.label.orEmpty()).append('|')
                append(route.wg?.endpoint.orEmpty()).append('|').append(route.wg?.publicKey.orEmpty()).append('|')
                append(route.ovpn?.let { app.taildots.vpn.Manual.ovpnHosts(it).joinToString(",") }.orEmpty()).append('|')
                append(route.ss?.server.orEmpty()).append(':').append(route.ss?.port ?: 0).append('|')
                append(route.socks5?.packageName.orEmpty()).append(':').append(route.socks5?.port ?: 0).append('|')
                append(route.config?.protocol.orEmpty()).append(':').append(route.config?.server.orEmpty()).append(':').append(route.config?.port ?: 0).append('|')
                append(route.exitNodeId.orEmpty()).append('|')
                append(route.via.orEmpty()).append(':').append(route.viaNative)
            }
            val digest = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray()).joinToString("") { "%02x".format(it) }.take(12)
            return "${route.id}@$digest"
        }
    }
}
