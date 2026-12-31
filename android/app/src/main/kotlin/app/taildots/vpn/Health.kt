package app.taildots.vpn

import app.taildots.core.TailnetStatus

enum class HealthStatus { Unknown, Answered, NoAnswer }

data class RouteHealth(
    val routeId: String,
    val status: HealthStatus = HealthStatus.Unknown,
    val lastCheckMs: Long = 0L,
    val generation: Long = 0L,
    val networkHandle: Long = 0L,
    val structure: String = "",
)

class HealthStore {
    private val states = LinkedHashMap<String, RouteHealth>()
    private var generation = 0L
    private var network = 0L

    fun advanceGeneration() { generation++ }
    fun setNetwork(handle: Long) { network = handle }
    fun invalidateAll() { states.clear() }

    fun invalidateRoute(routeId: String) { states.remove(routeId) }

    fun record(routeId: String, answered: Boolean, now: Long, routeStructure: String) {
        states[routeId] = RouteHealth(
            routeId = routeId,
            status = if (answered) HealthStatus.Answered else HealthStatus.NoAnswer,
            lastCheckMs = now,
            generation = generation,
            networkHandle = network,
            structure = routeStructure,
        )
    }

    fun get(routeId: String): RouteHealth = states[routeId] ?: RouteHealth(routeId)

    fun stillValid(routeId: String, routeStructure: String, now: Long, maxAgeMs: Long = 60 * 60 * 1000L, gen: Long = generation, net: Long = network): Boolean {
        val h = states[routeId] ?: return false
        if (h.generation != gen || h.networkHandle != net || h.structure != routeStructure) return false
        if (now - h.lastCheckMs > maxAgeMs) return false
        return true
    }

    fun dropExpired(now: Long, maxAgeMs: Long = 60 * 60 * 1000L) {
        states.entries.removeAll { now - it.value.lastCheckMs > maxAgeMs }
    }

    fun summary(routeIds: List<String>): Pair<String, Set<String>> {
        val known = routeIds.mapNotNull { states[it] }.filter { it.status != HealthStatus.Unknown }
        if (known.isEmpty()) return "Not checked" to emptySet()
        return "${known.count { it.status == HealthStatus.Answered }}/${known.size} OK" to known.filter { it.status == HealthStatus.NoAnswer }.map { it.routeId }.toSet()
    }
}

object HealthProbe {
    const val BUDGET_MS = 8_000L
    const val HTTPS_FALLBACK_MS = 3_000L
    const val ROUND_MS = 60_000L
    const val GRACE_MS = 30_000L
    const val NETWORK_DOWN_ROUND_MS = 8 * 60_000L
    const val REUSE_MS = 60 * 60_000L
    val retries = listOf(10_000L, 20_000L, 60_000L)

    fun nextRetryMs(failures: Int): Long = retries.getOrElse(failures - 1) { ROUND_MS }

    fun canCheck(phase: VpnPhase, speedTestRunning: Boolean, routeActive: Boolean): String? = when {
        phase != VpnPhase.On -> "VPN is not on."
        speedTestRunning -> "A speed test is running."
        !routeActive -> "This route is not active."
        else -> null
    }

    fun stunPlan(udpAvailable: Boolean): String = if (udpAvailable) "stun2+https@3s" else "https"
}
