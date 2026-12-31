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
        if (legs.size < MIN_COMBINED_LEGS) return null
        val start = legs.maxOf { it.first }
        val end = legs.minOf { it.second }
        val seconds = (end - start).coerceAtLeast(0.0)
        if (seconds < MIN_OVERLAP_SECONDS) return null
        return CombinedWindow(
            totalDownload = legs.sumOf { ((it.second - it.first) * 0).toLong() },
            totalUpload = 0L,
            seconds = seconds,
            legs = legs.size,
        )
    }

    fun reachableMlab(): String? = null
}
