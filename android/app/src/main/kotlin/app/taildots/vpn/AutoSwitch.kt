package app.taildots.vpn

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import app.taildots.vpn.provider.Limits
import app.taildots.vpn.provider.ProviderStore
import app.taildots.vpn.provider.Providers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Derived from Unbraid vpn AutoSwitch and Net glue, GPL-3.0-or-later.

sealed interface AutoSwitchOutcome {
    data object Success : AutoSwitchOutcome
    data object Cancelled : AutoSwitchOutcome
    data class Blocked(val reason: String) : AutoSwitchOutcome
    data class Failed(val reason: String, val blockedAll: Boolean = false) : AutoSwitchOutcome
}

object AutoSwitch {
    const val SETTLE_MS = 5_000L
    const val WIFI_NAME = WIFI_NAME_PREFIX

    fun rules(setup: VpnSetup): Map<String, String> =
        if (!setup.perWifi) setup.onNet else setup.onNet + setup.onWifi.mapKeys { (name, _) -> WIFI_NAME + name }

    fun ruleKey(kind: String?, name: String?, secure: Boolean, rules: Map<String, String>): String? =
        (WIFI_NAME + name).takeIf { kind == WIFI && name != null && secure && it in rules } ?: kind

    fun named(key: String?): Boolean = key?.startsWith(WIFI_NAME) == true

    fun raw(key: String?): String? = if (named(key)) WIFI else key

    data class Net(val kind: String?, val id: Long)

    fun keyed(net: Net?, wifi: WifiTrust.Seen?, rules: Map<String, String>): Net? = net?.let {
        val seen = wifi?.takeIf { reading -> reading.network == it.id }
        Net(ruleKey(it.kind, seen?.name, seen?.secure == true, rules), it.id)
    }

    fun published(state: State): Net? = state.here?.let { Net(raw(it.kind), it.id) }

    fun rekeyed(state: State, wifi: WifiTrust.Seen?, rules: Map<String, String>): Event.Rekeyed? {
        val here = state.here?.takeIf { state.watched } ?: return null
        val keyed = keyed(Net(raw(here.kind), here.id), wifi, rules) ?: return null
        return if (keyed.kind != here.kind) Event.Rekeyed(keyed) else null
    }

    fun route(state: State, keyed: Net?): Event {
        val here = state.here
        return if (state.watched && keyed != null && here != null && keyed.id == here.id && keyed.kind != here.kind &&
            (named(keyed.kind) || named(here.kind))
        ) {
            Event.Rekeyed(keyed)
        } else {
            Event.Seen(keyed)
        }
    }

    data class NotSwitched(
        val profileId: String,
        val profileName: String,
        val kind: String,
        val net: Long,
        val why: String,
        val left: Int = 0,
    ) {
        fun holds(setup: VpnSetup, model: State): Boolean {
            val target = setup.profiles.firstOrNull { it.id == profileId } ?: return false
            return rules(setup)[kind] == profileId &&
                setup.activeProfileId != profileId &&
                NetworkProfiles.isReady(target) &&
                model.left == left &&
                (!model.watched || model.here?.id == net) &&
                (!model.watched || model.here?.kind == kind || !(named(model.here?.kind) || named(kind)))
        }

        fun current(setup: VpnSetup, model: State, over: (VpnSetup, VpnProfile) -> Boolean): NotSwitched? {
            if (!holds(setup, model)) return null
            val step = decide(setup, profileId, over)
            val why = step.blocked ?: return null
            val name = setup.profiles.firstOrNull { it.id == profileId }?.name ?: profileName
            return if (why == this.why && name == profileName) this else copy(why = why, profileName = name)
        }

        fun freed(setup: VpnSetup, model: State, over: (VpnSetup, VpnProfile) -> Boolean): Boolean =
            holds(setup, model) && decide(setup, profileId, over).blocked == null
    }

    data class State(
        val watched: Boolean = false,
        val here: Net? = null,
        val acted: Pair<Long, Map<String, String>>? = null,
        val pending: Decision? = null,
        val made: Int = 0,
        val stay: Int = 0,
        val left: Int = 0,
        val blocked: Decision? = null,
        val held: Map<String, String>? = null,
        val hand: Boolean = false,
        val actedKey: String? = null,
    )

    sealed interface Event {
        data class Seen(val net: Net?) : Event
        data class Lost(val id: Long) : Event
        data object Unwatched : Event
        data class Picked(val rules: Map<String, String>, val own: Net? = null, val unknown: Boolean = false) : Event
        data class Renamed(val old: String, val new: String) : Event
        data class RuleEdited(val kind: String) : Event
        data class Deleted(val profile: String) : Event
        data object Replaced : Event
        data class Settled(val net: Net, val rules: Map<String, String>, val stay: Int) : Event
        data class Commit(val d: Decision, val rules: Map<String, String>, val shown: Boolean, val blocked: Boolean = false) : Event
        data class Unblocked(val net: Long, val profile: String) : Event
        data class Rekeyed(val net: Net) : Event
    }

    data class Decision(
        val net: Long,
        val profile: String,
        val n: Int,
        val left: Int = 0,
        val kind: String? = null,
    )

    data class Out(val state: State, val decision: Decision? = null, val save: Boolean = false)

    private fun Map<String, String>.renamed(old: String, new: String) = mapValues { (_, v) -> if (v == old) new else v }

    fun step(s: State, e: Event): Out = when (e) {
        is Event.Seen -> {
            val n = e.net?.takeIf { it.id != 0L }
            if (s.watched && n != null && n.id == s.here?.id) {
                Out(s.copy(here = n))
            } else {
                val kept = s.acted?.takeIf { it.first == n?.id }
                val bound = if (kept == null && n != null) s.held?.let { n.id to it } else null
                Out(
                    State(
                        true, n, kept ?: bound,
                        blocked = s.blocked?.takeIf { it.net == n?.id },
                        made = s.made,
                        stay = s.stay + 1,
                        left = s.left + if (s.watched && s.here != null) 1 else 0,
                        held = s.held.takeIf { n == null },
                        hand = if (kept != null) s.hand else bound != null,
                        actedKey = s.actedKey.takeIf { kept != null },
                    ),
                )
            }
        }
        is Event.Lost -> Out(
            if (s.watched && s.here?.id == e.id) {
                State(true, made = s.made, stay = s.stay, left = s.left + 1, held = s.held)
            } else s,
        )
        Event.Unwatched -> Out(s.copy(watched = false, here = null, pending = null))
        is Event.Picked -> {
            val at = (if (s.watched) s.here else e.own)?.takeIf { it.id != 0L }
            Out(
                s.copy(
                    acted = at?.let { it.id to e.rules.toMap() },
                    pending = null,
                    blocked = null,
                    held = e.rules.toMap().takeIf { at == null && e.unknown },
                    hand = at != null,
                    actedKey = null,
                ),
            )
        }
        is Event.Renamed -> Out(s)
        is Event.RuleEdited -> Out(
            s.copy(
                acted = s.acted?.let { (n, r) -> n to (r - e.kind) },
                held = s.held?.minus(e.kind),
                pending = s.pending?.takeIf { it.kind != e.kind },
                blocked = s.blocked?.takeIf { it.kind != e.kind },
            ),
        )
        is Event.Deleted -> Out(
            s.copy(
                acted = s.acted?.let { (n, r) -> n to r.filterValues { it != e.profile } },
                held = s.held?.filterValues { it != e.profile },
                pending = s.pending?.takeIf { it.profile != e.profile },
                blocked = s.blocked?.takeIf { it.profile != e.profile },
            ),
        )
        Event.Replaced -> Out(s.copy(acted = null, pending = null, blocked = null, held = null, stay = s.stay + 1, hand = false, actedKey = null))
        is Event.Settled -> {
            val here = s.here
            val kind = here?.kind
            val rule = kind?.let { e.rules[it] }
            when {
                !s.watched || here != e.net || e.stay != s.stay || kind == null -> Out(s)
                s.acted?.let { it.first == here.id && it.second[kind] == rule && (s.hand || s.actedKey == kind || !(named(s.actedKey) || named(kind))) } == true -> Out(s)
                s.pending?.let { it.net == here.id && it.profile == rule } == true -> Out(s)
                rule == null -> Out(s.copy(acted = here.id to e.rules.toMap(), blocked = null, hand = false, actedKey = kind))
                else -> Decision(here.id, rule, s.made + 1, s.left, kind).let { Out(s.copy(pending = it, made = it.n, blocked = null), it) }
            }
        }
        is Event.Commit -> {
            val ok = s.pending == e.d && s.here?.kind?.let { e.rules[it] } == e.d.profile && !e.shown
            Out(
                if (ok) {
                    s.copy(acted = e.d.net to e.rules.toMap(), pending = null, blocked = e.d.takeIf { e.blocked }, hand = false, actedKey = s.here?.kind)
                } else if (s.pending == e.d) s.copy(pending = null) else s,
                save = ok,
            )
        }
        is Event.Unblocked -> Out(
            if (s.blocked?.let { it.net == e.net && it.profile == e.profile } == true && s.acted?.first == e.net) {
                s.copy(acted = null, blocked = null, stay = s.stay + 1, hand = false, actedKey = null)
            } else s,
        )
        is Event.Rekeyed -> {
            val here = s.here
            if (!s.watched || here == null || here.id != e.net.id || here.kind == e.net.kind) Out(s)
            else if (s.hand) Out(s.copy(here = e.net, pending = null, stay = s.stay + 1))
            else Out(s.copy(here = e.net, acted = null, pending = null, blocked = null, stay = s.stay + 1, actedKey = null))
        }
    }

    class Run(
        private val publish: (State) -> Unit = {},
        private val latest: (() -> WifiTrust.Seen?)? = null,
    ) {
        var state = State()
            private set

        @Synchronized fun on(e: Event): Out = step(state, e).also { state = it.state; publish(it.state) }

        fun seen(n: Net?) = on(Event.Seen(n))
        fun lost(id: Long) = on(Event.Lost(id))
        fun unwatched() = on(Event.Unwatched)
        fun pick(rules: Map<String, String>, own: Net? = null, unknown: Boolean = false) = on(Event.Picked(rules, own, unknown))
        fun renamed(old: String, new: String) = on(Event.Renamed(old, new))
        fun deleted(profile: String) = on(Event.Deleted(profile))
        fun ruleEdited(kind: String) = on(Event.RuleEdited(kind))
        fun replaced() = on(Event.Replaced)
        fun settle(n: Net, rules: Map<String, String>, stay: Int = state.stay) = synchronized(this) {
            rekey(rules)
            on(Event.Settled(n, rules, stay)).decision
        }
        fun commit(d: Decision, rules: Map<String, String>, shown: Boolean, blocked: Boolean = false) = synchronized(this) {
            rekey(rules)
            on(Event.Commit(d, rules, shown, blocked)).save
        }
        fun rekey(rules: Map<String, String>) {
            val l = latest ?: return
            synchronized(this) { rekeyed(state, l(), rules)?.let(::on) }
        }
        fun unblocked(net: Long, profile: String) = on(Event.Unblocked(net, profile))
    }

    data class Step(val to: String? = null, val blocked: String? = null)

    fun shouldSettle(connected: Boolean, shown: Boolean, net: Net?, rules: Map<String, String>): Boolean =
        connected && !shown && net != null && net.id != 0L && net.kind != null && rules.isNotEmpty() &&
            (net.kind in rules || rules.keys.any { !named(it) })

    fun decide(setup: VpnSetup, profileId: String?, over: (VpnSetup, VpnProfile) -> Boolean): Step {
        if (profileId == null || profileId == setup.activeProfileId) return Step()
        val target = setup.profiles.firstOrNull { it.id == profileId }
            ?: return Step(blocked = "Not switched: the profile is gone.")
        val name = target.name
        if (!NetworkProfiles.isReady(target)) {
            return Step(blocked = "Not switched to $name: this profile needs a default route first.")
        }
        if (over(setup, target)) {
            return Step(blocked = "Not switched to $name: it needs more connections than a provider allows. Choose it yourself to decide what to do.")
        }
        return Step(to = profileId)
    }

    private val _net = MutableStateFlow<Net?>(null)
    val net: StateFlow<Net?> = _net.asStateFlow()
    private val _model = MutableStateFlow(State())
    val model: StateFlow<State> = _model.asStateFlow()
    private val _notSwitched = MutableStateFlow<NotSwitched?>(null)
    val notSwitched: StateFlow<NotSwitched?> = _notSwitched.asStateFlow()
    private val _foreground = MutableStateFlow(false)
    val foreground: StateFlow<Boolean> = _foreground.asStateFlow()

    @Volatile private var latestWifi: (() -> WifiTrust.Seen?)? = null
    @Volatile private var ownNetwork: (() -> Pair<Net?, Boolean>)? = null
    @Volatile private var setupProvider: (() -> VpnSetup?)? = null
    private val run = Run({ _model.value = it; _net.value = published(it) }, { wifiNow() })

    internal val runInstance: Run get() = run

    fun setLatestWifi(provider: (() -> WifiTrust.Seen?)?) {
        latestWifi = provider
    }

    fun setOwnNetworkProvider(provider: (() -> Pair<Net?, Boolean>)?) {
        ownNetwork = provider
    }

    fun setSetupProvider(provider: (() -> VpnSetup?)?) {
        setupProvider = provider
    }

    fun setForeground(shown: Boolean) {
        _foreground.value = shown
    }

    private fun currentRules(): Map<String, String> {
        val setup = setupProvider?.invoke() ?: return emptyMap()
        return rules(setup)
    }

    private fun wifiNow(): WifiTrust.Seen? = latestWifi?.invoke() ?: WifiNamesRuntime.current()

    fun resetMemory() {
        _notSwitched.value = null
        run.on(Event.Replaced)
        run.on(Event.Unwatched)
        _model.value = State()
        _net.value = null
    }

    fun clearNotSwitched() {
        _notSwitched.value = null
    }

    fun setNotSwitched(value: NotSwitched?) {
        _notSwitched.value = value
    }

    fun seen(n: Net?) = synchronized(run) {
        val current = currentRules()
        run.on(route(run.state, keyed(n, wifiNow(), current)))
    }

    fun rekey() {
        run.rekey(currentRules())
    }

    fun lost(id: Long) = run.lost(id)
    fun unwatched() = run.unwatched()
    fun unblocked(net: Long, profile: String) = run.unblocked(net, profile)

    fun testWifi(seen: WifiTrust.Seen?) {
        latestWifi = { seen }
    }

    fun testOwnNetwork(own: Net?, unknown: Boolean) {
        ownNetwork = { own to unknown }
    }

    fun pickedByHand(setup: VpnSetup) {
        _notSwitched.value = null
        val own = if (run.state.watched) null else ownNetwork?.invoke()
        run.pick(rules(setup), own?.first, own?.second == true)
    }

    fun renamed(old: String, new: String) = run.renamed(old, new)

    fun profileRenamed(profileId: String, newName: String) {
        val card = _notSwitched.value
        if (card != null && card.profileId == profileId) _notSwitched.value = card.copy(profileName = newName)
    }

    fun deleted(profileId: String) {
        val card = _notSwitched.value
        if (card != null && card.profileId == profileId) _notSwitched.value = null
        run.deleted(profileId)
    }

    fun ruleEdited(kind: String) = run.ruleEdited(kind)

    fun wifiRuleEdited(name: String) {
        run.ruleEdited(WIFI_NAME + name)
        rekey()
    }

    fun perWifiTurned(names: Collection<String>) {
        names.forEach { run.ruleEdited(WIFI_NAME + it) }
        rekey()
    }

    private val _restored = MutableStateFlow(0L)
    val restored: StateFlow<Long> = _restored.asStateFlow()

    fun markRestored() {
        _restored.value = _restored.value + 1L
    }

    fun replaced() {
        _notSwitched.value = null
        run.replaced()
    }

    fun ownNetworkFallback(context: Context): () -> Pair<Net?, Boolean> = {
        readOwnNetworkFrom(context)
    }

    fun readOwnNetworkFrom(context: Context): Pair<Net?, Boolean> {
        val manager = context.applicationContext.getSystemService(ConnectivityManager::class.java) ?: return null to false
        val active = runCatching { manager.activeNetwork }.getOrNull() ?: return null to false
        val caps = runCatching { manager.getNetworkCapabilities(active) }.getOrNull()
        if (caps == null) return null to true
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
            val underlying = runCatching { manager.allNetworks }.getOrDefault(emptyArray()).firstNotNullOfOrNull { network ->
                val c = runCatching { manager.getNetworkCapabilities(network) }.getOrNull() ?: return@firstNotNullOfOrNull null
                if (c.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
                    !c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ||
                    !c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                ) null else network to c
            }
            if (underlying != null) {
                val (network, c) = underlying
                return AutoSwitch.Net(kindForCaps(c), network.networkHandle) to false
            }
            return null to true
        }
        return AutoSwitch.Net(kindForCaps(caps), active.networkHandle) to false
    }

    internal fun kindForCaps(caps: NetworkCapabilities): String? = when {
        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> MOBILE
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> WIFI
        else -> null
    }

    fun decisionGuard(decision: Decision, setup: VpnSetup, rules: Map<String, String>): Boolean {
        val state = run.state
        val here = state.here ?: return false
        return state.watched && here.id == decision.net && here.kind != null &&
            rules[here.kind] == decision.profile &&
            setup.activeProfileId != decision.profile &&
            !_foreground.value
    }

    fun providerOverTarget(setup: VpnSetup, target: VpnProfile): Boolean {
        val routes = setup.activeRouteIds(target)
            .mapNotNull { setup.route(it) }
            .filter { it.kind == ROUTE_KIND_PROVIDER }
        return routes.mapNotNull { it.provider }.distinct().any { providerId ->
            val account = setup.providerAccounts[providerId] ?: return@any false
            val provider = Providers.get(providerId) ?: return@any false
            val level = runCatching { provider.limit(account) }.getOrNull()?.takeIf { it.perTunnel } ?: return@any false
            val limit = Limits.effective(level, ProviderStore.option(setup, providerId, "limit")) ?: return@any false
            val own = routes.filter { it.provider == providerId }
                .map { r -> r.providerPin?.let { "${it.host}|${it.name}|${r.providerProtocol.orEmpty()}" } ?: r.id }
                .distinct().size
            own + ProviderStore.others(providerId, account) > limit
        }
    }
}

object WifiNamesRuntime {
    private val _now = MutableStateFlow<WifiTrust.Seen?>(null)
    val now: StateFlow<WifiTrust.Seen?> = _now.asStateFlow()

    fun publish(seen: WifiTrust.Seen?) {
        _now.value = seen
    }

    fun current(): WifiTrust.Seen? = _now.value
}

class AutoSwitchCoordinator(
    context: Context,
    private val store: VpnStore,
    private val stateStore: VpnStateStore,
    private val scope: CoroutineScope,
    private val settleMs: Long = AutoSwitch.SETTLE_MS,
    private val ioDispatcher: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.IO,
    private val switchProfile: suspend (String, () -> Boolean) -> AutoSwitchOutcome,
) {
    private val appContext = context.applicationContext
    private val cm: ConnectivityManager? = appContext.getSystemService(ConnectivityManager::class.java)
    private val wifiReader = WifiNamesReader(appContext, cm, scope)
    private var monitor: AutoSwitchNetworkMonitor? = null
    private var started = false
    private val jobs = mutableListOf<Job>()
    private var settleJob: Job? = null
    private var lastSetup: VpnSetup? = null
    private val knownProfileIds = mutableSetOf<String>()
    private var recomputeJob: Job? = null
    private var seenRestoreCounter = 0L

    init {
        AutoSwitch.setSetupProvider { setupNow() }
        AutoSwitch.setLatestWifi { wifiReader.now.value }
        AutoSwitch.setOwnNetworkProvider { readOwnNetwork() }
    }

    fun start() {
        if (started) return
        started = true
        AutoSwitch.resetMemory()
        lastSetup = setupNow()
        knownProfileIds.clear()
        lastSetup?.profiles?.forEach { knownProfileIds += it.id }
        wifiReader.start(store.state.map { state -> (state as? VpnStoreState.Ready)?.setup ?: VpnSetup.fresh() })
        jobs += scope.launch {
            wifiReader.now.collect {
                AutoSwitch.rekey()
            }
        }
        jobs += scope.launch {
            store.state.collect { state ->
                when (state) {
                    VpnStoreState.Loading -> Unit
                    is VpnStoreState.Unreadable -> {
                        AutoSwitch.unwatched()
                        AutoSwitch.clearNotSwitched()
                    }
                    is VpnStoreState.Ready -> onSetup(state.setup)
                }
            }
        }
        jobs += scope.launch {
            AutoSwitch.model.map { it.watched }.distinctUntilChanged().collect { watched ->
                if (watched) {
                    if (monitor == null) {
                        monitor = AutoSwitchNetworkMonitor(appContext, cm, scope) { event -> onNetworkEvent(event) }
                            .also { it.start() }
                    }
                } else {
                    monitor?.stop()
                    monitor = null
                }
            }
        }
        jobs += scope.launch {
            val onFlow = stateStore.state.map { it.phase == VpnPhase.On }.distinctUntilChanged()
            val visitFlow = AutoSwitch.model.map { model -> Pair(model.here, model.stay) }.distinctUntilChanged()
            val shownFlow = AutoSwitch.foreground
            val rulesFlow = store.state.map { state ->
                val setup = (state as? VpnStoreState.Ready)?.setup
                if (setup != null) AutoSwitch.rules(setup) else emptyMap<String, String>()
            }.distinctUntilChanged()
            combine(onFlow, visitFlow, shownFlow, rulesFlow) { on, visit, shown, rules ->
                val net = visit.first
                val stay = visit.second
                if (!AutoSwitch.shouldSettle(on, shown, net, rules)) {
                    null
                } else {
                    Triple(net!!, stay, rules)
                }
            }.collectLatest { visit ->
                if (visit == null) {
                    if (stateStore.state.value.phase == VpnPhase.On && !AutoSwitch.model.value.watched) {
                        AutoSwitch.seen(readOwnNetwork().first)
                    } else if (stateStore.state.value.phase != VpnPhase.On && AutoSwitch.model.value.watched) {
                        AutoSwitch.unwatched()
                    }
                    return@collectLatest
                }
                val (net, stay, rules) = visit
                delay(settleMs)
                val latest = setupNow() ?: return@collectLatest
                val latestRules = AutoSwitch.rules(latest)
                if (stateStore.state.value.phase != VpnPhase.On || AutoSwitch.foreground.value) return@collectLatest
                val model = AutoSwitch.model.value
                if (!model.watched || model.here?.id != net.id || model.stay != stay) return@collectLatest
                val decision = AutoSwitch.runInstance.settle(net, latestRules, stay) ?: return@collectLatest
                executeDecision(latest, decision, latestRules, stay)
            }
        }
        jobs += scope.launch {
            AutoSwitch.restored.drop(1).collect {
                wifiReader.clearCache()
                AutoSwitch.replaced()
            }
        }
        jobs += scope.launch {
            AutoSwitch.notSwitched.collect { card ->
                val setup = setupNow() ?: return@collect
                if (card != null) reconsiderCard(setup)
            }
        }
        jobs += scope.launch {
            AutoSwitch.model.collect { model ->
                val card = AutoSwitch.notSwitched.value ?: return@collect
                val setup = setupNow() ?: return@collect
                if (!card.holds(setup, model)) {
                    AutoSwitch.setNotSwitched(null)
                } else {
                    reconsiderCard(setup)
                }
            }
        }
        jobs += scope.launch {
            AutoSwitch.foreground.collect { shown ->
                if (!shown) {
                    val setup = setupNow() ?: return@collect
                    if (AutoSwitch.notSwitched.value != null) reconsiderCard(setup)
                }
            }
        }
    }

    fun stop() {
        jobs.forEach { it.cancel() }
        jobs.clear()
        settleJob?.cancel()
        settleJob = null
        recomputeJob?.cancel()
        recomputeJob = null
        monitor?.stop()
        monitor = null
        wifiReader.stop()
        AutoSwitch.setLatestWifi(null)
        AutoSwitch.unwatched()
        started = false
    }

    fun testWifiReader(): WifiNamesReader = wifiReader

    fun testSettleNow() {
        val setup = setupNow() ?: return
        val net = AutoSwitch.model.value.here ?: return
        val stay = AutoSwitch.model.value.stay
        val rules = AutoSwitch.rules(setup)
        val decision = AutoSwitch.runInstance.settle(net, rules, stay) ?: return
        executeDecision(setup, decision, rules, stay)
    }

    fun testOnNetworkEvent(event: AutoSwitchNetworkEvent) = onNetworkEvent(event)

    fun testOnSetupForNow() {
        setupNow()?.let(::onSetup)
    }

    fun testReadOwnNetwork(): Pair<AutoSwitch.Net?, Boolean> = readOwnNetwork()

    fun onResume() {
        wifiReader.refresh()
        val setup = setupNow() ?: return
        if (AutoSwitch.notSwitched.value != null) reconsiderCard(setup)
    }

    private fun setupNow(): VpnSetup? = (store.state.value as? VpnStoreState.Ready)?.setup

    private fun onNetworkEvent(event: AutoSwitchNetworkEvent) {
        when (event) {
            is AutoSwitchNetworkEvent.Joined -> {
                AutoSwitch.seen(event.net)
            }
            is AutoSwitchNetworkEvent.Capabilities -> {
                AutoSwitch.seen(event.net)
            }
            is AutoSwitchNetworkEvent.Lost -> {
                AutoSwitch.lost(event.id)
                val here = AutoSwitch.model.value.here
                if (here == null || here.id == event.id) AutoSwitch.seen(null)
            }
        }
    }

    private fun onSetup(setup: VpnSetup) {
        val previous = lastSetup
        lastSetup = setup
        val oldRules = previous?.let { AutoSwitch.rules(it) }.orEmpty()
        val newRules = AutoSwitch.rules(setup)
        val oldIds = knownProfileIds.toSet()
        val newIds = setup.profiles.map { it.id }.toSet()
        (oldIds - newIds).forEach { removed -> AutoSwitch.deleted(removed) }
        knownProfileIds.clear()
        knownProfileIds += newIds
        if (previous != null) {
            val changedKinds = (oldRules.keys + newRules.keys).filter { oldRules[it] != newRules[it] }
            changedKinds.forEach { kind -> AutoSwitch.ruleEdited(kind) }
            if (changedKinds.isNotEmpty()) AutoSwitch.rekey()
        }
        if (stateStore.state.value.phase == VpnPhase.On && AutoSwitch.notSwitched.value != null) reconsiderCard(setup)
    }

    private fun readOwnNetwork(): Pair<AutoSwitch.Net?, Boolean> {
        val manager = cm ?: return null to false
        val active = runCatching { manager.activeNetwork }.getOrNull() ?: return null to false
        val caps = runCatching { manager.getNetworkCapabilities(active) }.getOrNull()
        if (caps == null) return null to true
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
            val underlying = runCatching { manager.allNetworks }.getOrDefault(emptyArray()).firstNotNullOfOrNull { network ->
                val c = runCatching { manager.getNetworkCapabilities(network) }.getOrNull() ?: return@firstNotNullOfOrNull null
                if (c.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
                    !c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ||
                    !c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                ) null else network to c
            }
            if (underlying != null) {
                val (network, c) = underlying
                return AutoSwitch.Net(kindFor(c), network.networkHandle) to false
            }
            return null to true
        }
        return AutoSwitch.Net(kindFor(caps), active.networkHandle) to false
    }

    private fun kindFor(caps: NetworkCapabilities): String? = when {
        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> MOBILE
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> WIFI
        else -> null
    }

    private fun executeDecision(setup: VpnSetup, decision: AutoSwitch.Decision, rules: Map<String, String>, stay: Int) {
        scope.launch {
            val step = AutoSwitch.decide(setup, decision.profile, { s, t -> AutoSwitch.providerOverTarget(s, t) })
            val targetName = setup.profiles.firstOrNull { it.id == decision.profile }?.name ?: "Profile"
            if (step.to == null) {
                val blocked = step.blocked
                if (blocked != null) {
                    if (AutoSwitch.runInstance.commit(decision, rules, AutoSwitch.foreground.value, blocked = true)) {
                        AutoSwitch.setNotSwitched(
                            AutoSwitch.NotSwitched(
                                profileId = decision.profile,
                                profileName = targetName,
                                kind = decision.kind ?: AutoSwitch.model.value.here?.kind.orEmpty(),
                                net = decision.net,
                                why = blocked,
                                left = decision.left,
                            ),
                        )
                    }
                } else {
                    AutoSwitch.runInstance.commit(decision, rules, AutoSwitch.foreground.value)
                }
                return@launch
            }
            withContext(NonCancellable + ioDispatcher) {
                val guard = {
                    AutoSwitch.model.value.stay == stay &&
                        AutoSwitch.decisionGuard(decision, setupNow() ?: setup, AutoSwitch.rules(setupNow() ?: setup))
                }
                val outcome = runCatching { switchProfile(decision.profile, guard) }.getOrElse {
                    AutoSwitchOutcome.Failed("The VPN couldn't apply it. Your current profile is still in use.")
                }
                when (outcome) {
                    AutoSwitchOutcome.Success -> {
                        if (AutoSwitch.runInstance.commit(decision, rules, AutoSwitch.foreground.value)) {
                            AutoSwitch.clearNotSwitched()
                        }
                    }
                    AutoSwitchOutcome.Cancelled -> {
                        AutoSwitch.runInstance.commit(decision, rules, shown = true)
                    }
                    is AutoSwitchOutcome.Blocked -> {
                        if (AutoSwitch.runInstance.commit(decision, rules, AutoSwitch.foreground.value, blocked = true)) {
                            AutoSwitch.setNotSwitched(
                                AutoSwitch.NotSwitched(
                                    profileId = decision.profile,
                                    profileName = targetName,
                                    kind = decision.kind ?: AutoSwitch.model.value.here?.kind.orEmpty(),
                                    net = decision.net,
                                    why = "Not switched to $targetName: ${outcome.reason}",
                                    left = decision.left,
                                ),
                            )
                        }
                    }
                    is AutoSwitchOutcome.Failed -> {
                        if (AutoSwitch.runInstance.commit(decision, rules, AutoSwitch.foreground.value, blocked = true)) {
                            AutoSwitch.setNotSwitched(
                                AutoSwitch.NotSwitched(
                                    profileId = decision.profile,
                                    profileName = targetName,
                                    kind = decision.kind ?: AutoSwitch.model.value.here?.kind.orEmpty(),
                                    net = decision.net,
                                    why = "Not switched to $targetName: ${outcome.reason}",
                                    left = decision.left,
                                ),
                            )
                        }
                    }
                }
            }
        }
    }

    private fun reconsiderCard(setup: VpnSetup) {
        recomputeJob?.cancel()
        recomputeJob = scope.launch {
            val card = AutoSwitch.notSwitched.value ?: return@launch
            val model = AutoSwitch.model.value
            val over = { s: VpnSetup, t: VpnProfile -> AutoSwitch.providerOverTarget(s, t) }
            val current = card.current(setup, model, over)
            if (current == null) {
                if (!card.holds(setup, model)) AutoSwitch.setNotSwitched(null)
                return@launch
            }
            if (current != card) {
                AutoSwitch.setNotSwitched(current)
                return@launch
            }
            if (card.freed(setup, model, over)) {
                AutoSwitch.unblocked(card.net, card.profileId)
                AutoSwitch.setNotSwitched(null)
            }
        }
    }
}

sealed interface AutoSwitchNetworkEvent {
    data class Joined(val net: AutoSwitch.Net) : AutoSwitchNetworkEvent
    data class Capabilities(val net: AutoSwitch.Net) : AutoSwitchNetworkEvent
    data class Lost(val id: Long) : AutoSwitchNetworkEvent
}

class AutoSwitchNetworkMonitor(
    context: Context,
    private val cm: ConnectivityManager?,
    private val scope: CoroutineScope,
    private val onEvent: (AutoSwitchNetworkEvent) -> Unit,
) {
    private var registered = false
    private var current: Network? = null
    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            current = network
            onEvent(AutoSwitchNetworkEvent.Joined(AutoSwitch.Net(null, network.networkHandle)))
            val caps = runCatching { cm?.getNetworkCapabilities(network) }.getOrNull()
            if (caps != null) onCapabilities(network, caps)
        }

        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            if (network != current) return
            onCapabilities(network, caps)
        }

        private fun onCapabilities(network: Network, caps: NetworkCapabilities) {
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return
            onEvent(AutoSwitchNetworkEvent.Capabilities(AutoSwitch.Net(kindOf(caps), network.networkHandle)))
        }

        override fun onLost(network: Network) {
            val handle = network.networkHandle
            if (network == current) current = null
            onEvent(AutoSwitchNetworkEvent.Lost(handle))
        }
    }

    fun start() {
        val manager = cm ?: return
        if (registered) return
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        registered = runCatching { manager.registerBestMatchingNetworkCallback(request, callback, android.os.Handler(android.os.Looper.getMainLooper())) }.isSuccess
        if (!registered) return
        val active = runCatching { manager.activeNetwork }.getOrNull()
        val caps = active?.let { runCatching { manager.getNetworkCapabilities(it) }.getOrNull() }
        if (active != null && caps != null && !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        ) {
            current = active
            scope.launch { onEvent(AutoSwitchNetworkEvent.Capabilities(AutoSwitch.Net(kindOf(caps), active.networkHandle))) }
        } else {
            val underlying = runCatching { manager.allNetworks }.getOrDefault(emptyArray()).firstNotNullOfOrNull { network ->
                val c = runCatching { manager.getNetworkCapabilities(network) }.getOrNull() ?: return@firstNotNullOfOrNull null
                if (c.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
                    !c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ||
                    !c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                ) null else network to c
            }
            if (underlying != null) {
                current = underlying.first
                scope.launch { onEvent(AutoSwitchNetworkEvent.Capabilities(AutoSwitch.Net(kindOf(underlying.second), underlying.first.networkHandle))) }
            }
        }
    }

    fun stop() {
        val manager = cm ?: return
        if (!registered) return
        registered = false
        current = null
        runCatching { manager.unregisterNetworkCallback(callback) }
    }

    private fun kindOf(caps: NetworkCapabilities): String? = when {
        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> MOBILE
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> WIFI
        else -> null
    }
}
