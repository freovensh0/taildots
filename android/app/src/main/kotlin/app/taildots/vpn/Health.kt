package app.taildots.vpn

import app.taildots.core.TailnetStatus
import app.taildots.stats.StatsCollectorModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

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

    fun all(): Map<String, RouteHealth> = states.toMap()

    fun display(routeId: String): Pair<String, Long> {
        val h = states[routeId] ?: return "Not checked" to 0L
        val word = when (h.status) {
            HealthStatus.Unknown -> "Not checked"
            HealthStatus.Answered -> "OK"
            HealthStatus.NoAnswer -> "No answer"
        }
        return word to h.lastCheckMs
    }
}

object HealthProbe {
    const val BUDGET_MS = 8_000L
    const val HTTPS_FALLBACK_MS = 3_000L
    const val ROUND_MS = 60_000L
    const val GRACE_MS = 30_000L
    const val NETWORK_DOWN_ROUND_MS = 8 * 60_000L
    const val REUSE_MS = 60 * 60_000L
    const val JITTER_MS = 10_000L
    val retries = listOf(10_000L, 20_000L, 60_000L)

    fun nextRetryMs(failures: Int): Long = retries.getOrElse(failures - 1) { ROUND_MS }

    fun canCheck(phase: VpnPhase, speedTestRunning: Boolean, routeActive: Boolean): String? = when {
        phase != VpnPhase.On -> "VPN is not on."
        speedTestRunning -> "A speed test is running."
        !routeActive -> "This route is not active."
        else -> null
    }

    fun stunPlan(udpAvailable: Boolean): String = if (udpAvailable) "stun2+https@3s" else "https"

    fun nextRoundDelay(phoneNetworkDown: Boolean, jitterMs: Long = 0L): Long =
        (if (phoneNetworkDown) NETWORK_DOWN_ROUND_MS else ROUND_MS) + jitterMs.coerceIn(0, JITTER_MS)

    fun roundAllowed(phase: VpnPhase, asleep: Boolean, speedTestRunning: Boolean, sinceWakeMs: Long? = null): Boolean {
        if (phase != VpnPhase.On || asleep || speedTestRunning) return false
        if (sinceWakeMs != null && sinceWakeMs < GRACE_MS) return false
        return true
    }

    fun probeBudget(udpAvailable: Boolean): List<Pair<String, Long>> =
        if (udpAvailable) listOf("stun" to 0L, "https" to HTTPS_FALLBACK_MS) else listOf("https" to 0L)

    fun firstAnswerWins(results: List<Pair<String, Boolean>>, elapsedMs: Long): Boolean =
        elapsedMs <= BUDGET_MS && results.any { it.second }

    fun allProbesFailed(routeAnswered: Boolean, directHttpsAnswered: Boolean): Boolean = !routeAnswered && !directHttpsAnswered

    fun structure(route: VpnRoute): String = buildList {
        add(route.kind)
        add(route.id)
        add(route.provider.orEmpty())
        add(route.providerProtocol.orEmpty())
        add(route.providerLocation?.label.orEmpty())
        add(route.providerPin?.host.orEmpty())
        add(route.wg?.endpoint.orEmpty())
        add(route.ss?.server.orEmpty())
        add(route.ss?.port?.toString().orEmpty())
        add(route.socks5?.packageName.orEmpty())
        add(route.config?.server.orEmpty())
        add(route.config?.port?.toString().orEmpty())
        add(route.exitNodeId.orEmpty())
        add(route.via.orEmpty())
        add(route.viaNative.toString())
    }.joinToString("|")

    fun isTcpOnly(route: VpnRoute): Boolean =
        route.kind == ROUTE_KIND_SOCKS5 || route.kind == ROUTE_KIND_SHADOWSOCKS && !route.ss?.plugin.isNullOrBlank() ||
            route.providerProtocol?.contains("tcp", ignoreCase = true) == true

    fun activeRouteIds(setup: VpnSetup, profile: VpnProfile?): List<String> {
        if (profile == null) return emptyList()
        return setup.activeRouteIds(profile).filter { id ->
            val route = setup.route(id) ?: return@filter false
            !route.isTailscale || route.kind == ROUTE_KIND_TAILSCALE_EXIT || route.kind == ROUTE_KIND_TAILNET
        }
    }
}

data class HealthSchedulerState(
    val failures: Map<String, Int> = emptyMap(),
    val phoneNetworkDown: Boolean = false,
)

class HealthCoordinator(
    private val store: HealthStore,
    private val clock: () -> Long,
    private val setupProvider: () -> VpnSetup?,
    private val phaseProvider: () -> VpnPhase,
    private val speedTestRunning: () -> Boolean = { false },
    private val asleep: () -> Boolean = { false },
    private val networkHandle: () -> Long = { 0L },
    private val probe: (VpnRoute) -> Boolean,
    private val onUpdate: () -> Unit = {},
) {
    var scheduler = HealthSchedulerState()
        private set

    private fun currentRoutes(): List<VpnRoute> {
        val setup = setupProvider() ?: return emptyList()
        val profile = setup.activeProfile ?: return emptyList()
        return HealthProbe.activeRouteIds(setup, profile).mapNotNull { setup.route(it) }
    }

    fun onEngineChanged() {
        store.advanceGeneration()
        store.invalidateAll()
        onUpdate()
    }

    fun onNetworkChanged(handle: Long) {
        store.setNetwork(handle)
        store.invalidateAll()
        onUpdate()
    }

    fun onDisconnected() {
        store.invalidateAll()
        onUpdate()
    }

    fun runRound(now: Long = clock()): Boolean {
        if (!HealthProbe.roundAllowed(phaseProvider(), asleep(), speedTestRunning())) return false
        store.dropExpired(now)
        val setup = setupProvider() ?: return false
        val profile = setup.activeProfile ?: return false
        val routes = HealthProbe.activeRouteIds(setup, profile).mapNotNull { setup.route(it) }
        if (routes.isEmpty()) return false
        val directOk = probe(app.taildots.vpn.VpnRoute("direct", "Direct", DIRECT))
        val results = routes.map { route -> route to probe(route) }
        val allDown = results.all { !it.second } && !directOk
        scheduler = scheduler.copy(phoneNetworkDown = allDown)
        if (allDown) {
            onUpdate()
            return false
        }
        val failures = scheduler.failures.toMutableMap()
        for ((route, answered) in results) {
            val structure = HealthProbe.structure(route)
            if (answered) {
                store.record(route.id, true, now, structure)
                failures.remove(route.id)
            } else {
                store.record(route.id, false, now, structure)
                failures[route.id] = (failures[route.id] ?: 0) + 1
            }
        }
        scheduler = scheduler.copy(failures = failures)
        onUpdate()
        return true
    }

    fun nextRoundDelay(jitterMs: Long = 0L): Long = HealthProbe.nextRoundDelay(scheduler.phoneNetworkDown, jitterMs)

    fun nextRetryFor(routeId: String): Long? = scheduler.failures[routeId]?.let(HealthProbe::nextRetryMs)

    fun manualCheckNow(routeId: String, now: Long = clock()): String? {
        val setup = setupProvider() ?: return "VPN settings can't be read."
        val profile = setup.activeProfile ?: return "No VPN profile is selected."
        val route = setup.route(routeId) ?: return "Route not found."
        val active = HealthProbe.activeRouteIds(setup, profile).contains(routeId)
        HealthProbe.canCheck(phaseProvider(), speedTestRunning(), active)?.let { return it }
        val answered = probe(route)
        store.record(route.id, answered, now, HealthProbe.structure(route))
        onUpdate()
        return null
    }

    fun updateWidget() = onUpdate()
}
