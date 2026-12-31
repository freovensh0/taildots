package app.taildots.vpn

import android.content.Intent
import app.taildots.core.TailnetStatus
import app.taildots.core.TailscaleLoopback
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class InMemoryVpnKeyProvider : VpnKeyProvider {
    private var stored: SecretKey? = null
    var createCalls = 0
    var lookupCalls = 0
    var deleteCalls = 0
    var failCreate = false

    override fun key(create: Boolean): SecretKey? {
        stored?.let { return it }
        if (!create) {
            lookupCalls++
            return null
        }
        createCalls++
        if (failCreate) return null
        val generator = KeyGenerator.getInstance("AES")
        generator.init(256)
        return generator.generateKey().also { stored = it }
    }

    override fun deleteKey() {
        deleteCalls++
        stored = null
    }

    fun existingKey(): SecretKey? = stored
}

class FakeVpnEngine : VpnEngine {
    val validated = mutableListOf<String>()
    val started = mutableListOf<String>()
    val events = mutableListOf<String>()
    var closeServiceCalls = 0
    var closeCalls = 0
    var validateFailure: ((String) -> Throwable?)? = null
    var startFailure: ((String) -> Throwable?)? = null
    var onValidate: ((String) -> Unit)? = null
    var onStart: ((String) -> Unit)? = null

    override fun validate(config: String) {
        validated += config
        events += "validate:$config"
        onValidate?.invoke(config)
        validateFailure?.invoke(config)?.let { throw it }
    }

    override fun startOrReload(config: String) {
        started += config
        events += "start:$config"
        onStart?.invoke(config)
        startFailure?.invoke(config)?.let { throw it }
    }

    override fun closeService() {
        closeServiceCalls++
    }

    override fun close() {
        closeCalls++
    }
}

class FakeTunHost : VpnTunHost {
    val opened = mutableListOf<TunRequest>()
    val protected = mutableListOf<Int>()
    var openCalls = 0
    var closeCalls = 0
    var protectResult = true

    override fun openTun(request: TunRequest): Int {
        openCalls++
        opened += request
        return 40 + openCalls
    }

    override fun closeTunnel() {
        closeCalls++
    }

    override fun protectSocket(fd: Int): Boolean {
        protected += fd
        return protectResult
    }
}

class FakeVpnNotifier : VpnNotifier {
    val states = mutableListOf<VpnState>()
    val alerts = mutableListOf<String>()
    var cancelCalls = 0

    override fun publish(state: VpnState, nowMs: Long) {
        states += state
    }

    override fun alertError(message: String) {
        alerts += message
    }

    override fun cancel() {
        cancelCalls++
    }

    val lastState: VpnState? get() = states.lastOrNull()
}

class FakeVpnMarkers : VpnPauseMarkers {
    var mark: VpnPauseMark? = null
    var saveCalls = 0
    var clearCalls = 0

    override fun save(mark: VpnPauseMark) {
        saveCalls++
        this.mark = mark
    }

    override fun clear() {
        clearCalls++
        mark = null
    }

    override fun load(): VpnPauseMark? = mark
}

class FakeVpnScheduler : VpnResumeScheduler {
    var exact = true
    val scheduled = mutableListOf<Pair<Long, Long>>()
    var cancelCalls = 0

    override fun schedule(pauseId: Long, wakeElapsedMs: Long): Boolean {
        scheduled += pauseId to wakeElapsedMs
        return exact
    }

    override fun cancel() {
        cancelCalls++
    }
}

class FakeVpnClock(
    var now: Long = 1_700_000_000_000L,
    var elapsed: Long = 10_000L,
    var boot: Int = 1,
) : VpnClock {
    override fun nowMs(): Long = now
    override fun elapsedMs(): Long = elapsed
    override fun bootCount(): Int = boot
}

class FakeVpnConsentChecker(var granted: Boolean = true) : VpnConsentChecker {
    override fun hasConsent(): Boolean = granted
}

class FakeVpnConsentGateway(
    var intent: Intent? = null,
    var lockdownValue: Boolean = false,
) : VpnConsentGateway {
    override fun prepareIntent(): Intent? = intent
    override fun lockdown(): Boolean = lockdownValue
}

class FakeVpnFlagsProvider(
    var alwaysOn: Boolean = false,
    var lockdown: Boolean = false,
) : VpnFlagsProvider {
    override fun alwaysOn(): Boolean = alwaysOn
    override fun lockdown(): Boolean = lockdown
}

class FakeVpnServiceLauncher : VpnServiceLauncher {
    var result = true
    var handler: ((VpnCommandRequest) -> Unit)? = null
    val commands = mutableListOf<VpnCommandRequest>()

    override fun start(command: VpnCommandRequest): Boolean {
        commands += command
        if (!result) return false
        handler?.invoke(command)
        return true
    }

    fun wire(runtime: VpnRuntime) {
        handler = { request ->
            val intent = VpnIntent(
                action = request.action,
                commandId = request.commandId,
                pauseMinutes = request.pauseMinutes,
            )
            runBlocking { runtime.handle(intent) }
        }
    }
}

class FakeRouteCompiler(
    private val build: (VpnRoute) -> CompiledRoute = { route ->
        val tag = "r-${route.id}"
        CompiledRoute(
            tag = tag,
            outbounds = listOf(
                buildJsonObject {
                    put("type", "wireguard")
                    put("tag", tag)
                },
            ),
        )
    },
) : RouteCompiler {
    val compiledRoutes = mutableListOf<String>()
    var failIds: Set<String> = emptySet()

    override fun compile(route: VpnRoute): CompiledRoute {
        compiledRoutes += route.id
        if (route.id in failIds) throw VpnCompileException("Route build failed")
        return build(route)
    }
}

class FakeTailscaleRouteGateway(
    var statusResult: TailnetStatus = TailnetStatus(
        state = "running",
        signedIn = true,
        magicDnsSuffix = "example.ts.net",
        ranges = listOf("100.64.0.0/10"),
    ),
    var loopbackResult: TailscaleLoopback = TailscaleLoopback(
        address = "127.0.0.1:41000",
        username = "tsnet",
        password = "ephemeral-test-proxy",
    ),
) : TailscaleRouteGateway {
    var statusError: Throwable? = null
    var loopbackError: Throwable? = null
    var setExitHandler: ((String) -> Throwable?)? = null
    var clearExitHandler: (() -> Throwable?)? = null
    val statusCalls = mutableListOf<Long>()
    val loopbackCalls = mutableListOf<Long>()
    val setExitCalls = mutableListOf<String>()
    val clearExitCalls = mutableListOf<Long>()

    override suspend fun status(): TailnetStatus {
        statusCalls += 1
        statusError?.let { throw it }
        return statusResult
    }

    override suspend fun loopback(): TailscaleLoopback {
        loopbackCalls += 1
        loopbackError?.let { throw it }
        return loopbackResult
    }

    var dnsConfigResult: String = "{\"available\":false}"
    var dnsConfigCalls = 0

    override suspend fun dnsConfig(): String {
        dnsConfigCalls += 1
        return dnsConfigResult
    }

    override suspend fun setExitNode(nodeId: String) {
        setExitCalls += nodeId
        setExitHandler?.invoke(nodeId)?.let { throw it }
        statusResult = statusResult.copy(currentExitNodeId = nodeId)
    }

    override suspend fun clearExitNode() {
        clearExitCalls += 1
        clearExitHandler?.invoke()?.let { throw it }
        statusResult = statusResult.copy(currentExitNodeId = null)
    }
}

class FakeAppGateway(
    var installedPackages: Map<String, Int>? = mapOf(
        "com.example.alpha" to 10101,
        "com.example.beta" to 10102,
    ),
    var identities: Map<String, AppIdentity?> = installedPackages.orEmpty().keys.associateWith {
        AppIdentity("a".repeat(64), emptySet())
    },
    var labels: Map<String, String> = installedPackages.orEmpty().keys.associateWith { pkg ->
        pkg.substringAfterLast('.').replaceFirstChar { it.uppercase() }
    },
    var uidOwners: Map<Int, List<String>> = emptyMap(),
    var appLabels: Map<String, String> = emptyMap(),
) : VpnCompanionGateway {
    var failInstalledList = false
    val identityRequests = mutableListOf<String>()

    override fun isInstalled(packageName: String): Boolean {
        val map = installedPackages
        return if (map != null) packageName in map else packageName in identities
    }

    override fun identity(packageName: String): AppIdentity? {
        identityRequests += packageName
        return identities[packageName]
    }

    override fun uid(packageName: String): Int? = installedPackages?.get(packageName)

    override fun packagesForUid(uid: Int): List<String> {
        uidOwners[uid]?.let { return it }
        val owner = installedPackages?.entries?.firstOrNull { it.value == uid }?.key
        return listOfNotNull(owner)
    }

    override fun isListening(port: Int): Boolean = false

    override fun socketOwnerUid(
        protocol: Int,
        local: java.net.InetSocketAddress,
        remote: java.net.InetSocketAddress,
    ): Int? = null

    override fun installedPackages(): Map<String, Int>? {
        if (failInstalledList) throw IllegalStateException("package manager unavailable")
        return installedPackages
    }

    override fun label(packageName: String): String? = appLabels[packageName] ?: labels[packageName]

    fun install(packageName: String, uid: Int, label: String = packageName.substringAfterLast('.')) {
        val map = installedPackages.orEmpty().toMutableMap()
        map[packageName] = uid
        installedPackages = map
        labels = labels + (packageName to label)
        if (identities[packageName] == null) {
            identities = identities + (packageName to AppIdentity("a".repeat(64), emptySet()))
        }
    }

    fun uninstall(packageName: String) {
        installedPackages = installedPackages.orEmpty() - packageName
    }
}

class FakeVpnAppSource(
    var apps: List<VpnInstalledApp>? = listOf(
        VpnInstalledApp("com.example.alpha", "Alpha", null, system = false),
        VpnInstalledApp("com.example.beta", "Beta", null, system = false),
        VpnInstalledApp("com.android.settings", "Settings", null, system = true),
    ),
) : VpnAppSource {
    var loads = 0
    override suspend fun load(): List<VpnInstalledApp> {
        loads++
        return apps ?: error("load failed")
    }
}

class RuntimeHarness(
    val store: VpnStore,
    val compiler: Compiler,
    val engine: FakeVpnEngine,
    val host: FakeTunHost,
    val stateStore: VpnStateStore,
    val notifier: FakeVpnNotifier,
    val markers: FakeVpnMarkers,
    val scheduler: FakeVpnScheduler,
    val clock: FakeVpnClock,
    val consent: FakeVpnConsentChecker,
    val flags: FakeVpnFlagsProvider,
    val tailscale: FakeTailscaleRouteGateway? = null,
    val apps: FakeAppGateway? = null,
) {
    var stopRequests = 0
    val runtime = VpnRuntime(
        store = store,
        compiler = compiler,
        engineFactory = VpnEngineFactory { engine },
        host = host,
        stateStore = stateStore,
        notifier = notifier,
        markers = markers,
        scheduler = scheduler,
        clock = clock,
        consent = consent,
        flags = flags,
        selfPackage = "app.taildots",
        cacheFile = "",
        onStopRequested = { stopRequests++ },
        tailscale = tailscale,
        companion = apps,
    )

    suspend fun handle(
        action: VpnAction,
        commandId: Long? = null,
        pauseMinutes: Int? = null,
        pauseId: Long? = null,
        wakeElapsedMs: Long? = null,
    ) {
        runtime.handle(
            VpnIntent(
                action = action,
                commandId = commandId,
                pauseMinutes = pauseMinutes,
                pauseId = pauseId,
                wakeElapsedMs = wakeElapsedMs,
            ),
        )
    }
}