package app.taildots.stats

data class SpeedTestSelection(val routeIds: List<String>, val combined: Boolean = false, val tailscaleExitIds: List<String> = emptyList())

data class SpeedTestProgress(
    val phase: String = "locating",
    val downloadMbps: Double = 0.0,
    val uploadMbps: Double = 0.0,
    val idleMs: Double = 0.0,
    val done: Boolean = false,
    val error: String? = null,
    val saved: Boolean = false,
)

data class CombinedWindow(val totalDownload: Long, val totalUpload: Long, val seconds: Double, val legs: Int)

object SpeedTest {
    const val DAILY_ALLOWANCE = 40
    const val MIN_COMBINED_LEGS = 2
    const val MAX_COMBINED_LEGS = 10
    const val MIN_OVERLAP_SECONDS = 3.0

    fun validateSelection(selection: SpeedTestSelection, readyRoutes: Set<String>, providerOverLimit: String? = null): String? {
        if (selection.routeIds.isEmpty() && selection.tailscaleExitIds.isEmpty()) return "Choose a route to test."
        if (selection.routeIds.size + selection.tailscaleExitIds.size < MIN_COMBINED_LEGS && selection.combined) {
            return "Combined speed tests need 2 to 10 exits."
        }
        if (selection.routeIds.size + selection.tailscaleExitIds.size > MAX_COMBINED_LEGS && selection.combined) return "Combined speed tests can use at most 10 exits."
        if (selection.tailscaleExitIds.size > 1) return "Only one Tailscale exit node can be tested at a time."
        if (selection.routeIds.any { it !in readyRoutes }) return "One of the chosen routes isn't ready."
        if (providerOverLimit != null) return providerOverLimit
        return null
    }

    fun combinedWindow(legs: List<Triple<Double, Double, Double>>): CombinedWindow? {
        val usable = legs.filter { it.second > it.first }
        if (usable.size < MIN_COMBINED_LEGS) return null
        val start = usable.maxOf { it.first }
        val end = usable.minOf { it.second }
        val seconds = (end - start).coerceAtLeast(0.0)
        if (seconds < MIN_OVERLAP_SECONDS) return null
        val total = usable.sumOf { leg ->
            val overlap = (minOf(leg.second, end) - maxOf(leg.first, start)).coerceAtLeast(0.0)
            val rate = if (leg.second > leg.first) leg.third else 0.0
            (rate * overlap).toLong()
        }
        return CombinedWindow(
            totalDownload = total,
            totalUpload = 0L,
            seconds = seconds,
            legs = usable.size,
        )
    }

    fun combinedTotal(legs: List<CombinedLeg>): CombinedWindow? {
        if (legs.size < MIN_COMBINED_LEGS) return null
        val usable = legs.filter { it.ok && it.endSeconds > it.startSeconds }
        if (usable.size < MIN_COMBINED_LEGS) return null
        val start = usable.maxOf { it.startSeconds }
        val end = usable.minOf { it.endSeconds }
        val seconds = (end - start).coerceAtLeast(0.0)
        if (seconds < MIN_OVERLAP_SECONDS) return null
        fun overlap(leg: CombinedLeg) = (minOf(leg.endSeconds, end) - maxOf(leg.startSeconds, start)).coerceAtLeast(0.0)
        return CombinedWindow(
            totalDownload = usable.sumOf { (it.downloadBytesPerSec * overlap(it)).toLong() },
            totalUpload = usable.sumOf { (it.uploadBytesPerSec * overlap(it)).toLong() },
            seconds = seconds,
            legs = usable.size,
        )
    }

    fun allowanceNeeded(selection: SpeedTestSelection): Int =
        (selection.routeIds.size + selection.tailscaleExitIds.size).coerceAtLeast(1)

    fun validateAllowance(selection: SpeedTestSelection, used: Int, day: String, today: String): String? {
        val effective = if (day == today) used else 0
        val needed = allowanceNeeded(selection)
        return if (effective + needed > DAILY_ALLOWANCE) "Today's speed-test allowance is used up. Try again tomorrow." else null
    }

    fun pingMedian(samples: List<Double>): Double? {
        if (samples.isEmpty()) return null
        val sorted = samples.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2.0
    }

    fun reachableMlab(): String? = null
}

data class CombinedLeg(
    val routeId: String,
    val startSeconds: Double,
    val endSeconds: Double,
    val downloadBytesPerSec: Double,
    val uploadBytesPerSec: Double,
    val ok: Boolean = true,
    val changed: Boolean = false,
)

data class Ndt7Server(val url: String, val city: String, val country: String, val countryCode: String = "")

data class Ndt7Result(
    val downloadMbps: Double,
    val uploadMbps: Double,
    val idleMs: Double,
    val busyDownMs: Double = 0.0,
    val busyUpMs: Double = 0.0,
    val server: Ndt7Server,
)

data class SpeedTestConsentState(
    val mlabConsent: Boolean = false,
    val metered: Boolean = false,
    val missingCountryRoutes: List<String> = emptyList(),
    val nearestServerAccepted: Boolean = false,
)

object Ndt7 {
    const val LOCATE_URL = "https://locate.measurementlab.net/v2/neighbors"
    const val DOWNLOAD_SECONDS = 10.0
    const val UPLOAD_SECONDS = 10.0
    const val PROGRESS_MS = 250L
    const val SAMPLE_MS = 20L
    const val PING_HANDSHAKES = 5
    const val USER_AGENT = "taildots"

    fun locateUrl(protocol: String = "ndt7"): String = "$LOCATE_URL?org=taildots&protocol=$protocol"

    fun clientVersion(version: String): String = "taildots-$version"

    fun locateFailure(status: Int): String? = when (status) {
        204, 429 -> "M-Lab is limiting this route's address. Try again later."
        else -> null
    }

    fun missingCountry(country: String?, server: Ndt7Server?): Boolean =
        country != null && country.isNotBlank() && server != null && server.countryCode.isNotBlank() &&
            !server.countryCode.equals(country, ignoreCase = true)

    fun selectServer(candidates: List<Ndt7Server>, countryCode: String?): Ndt7Server? {
        if (candidates.isEmpty()) return null
        if (!countryCode.isNullOrBlank()) {
            candidates.firstOrNull { it.countryCode.equals(countryCode, ignoreCase = true) }?.let { return it }
        }
        return candidates.first()
    }

    fun combineWindow(downloads: List<CombinedLeg>): CombinedWindow? = SpeedTest.combinedTotal(downloads)
}

class MlabAllowance(private val prefs: StatsPrefs) {
    fun usedToday(today: String): Int = if (prefs.mlabDay == today) prefs.mlabUsed else 0

    fun canTake(today: String, count: Int): Boolean = usedToday(today) + count <= SpeedTest.DAILY_ALLOWANCE

    fun reserve(today: String, count: Int): Boolean {
        if (prefs.mlabDay != today) {
            prefs.mlabDay = today
            prefs.mlabUsed = 0
        }
        if (prefs.mlabUsed + count > SpeedTest.DAILY_ALLOWANCE) return false
        prefs.mlabUsed += count
        return true
    }

    fun remaining(today: String): Int = (SpeedTest.DAILY_ALLOWANCE - usedToday(today)).coerceAtLeast(0)
}
