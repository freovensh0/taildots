package app.taildots.core

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

interface CoreBridgeProvider {
    fun current(): CoreBridge?
}

class CoreController(
    private val factory: CoreBridgeFactory,
    private val sink: CoreFileSink,
    private val environment: CoreEnvironment,
    private val ioDispatcher: CoroutineDispatcher,
) : CoreBridgeProvider {

    enum class Owner {
        Service,
        ServiceKeepAlive,
        App,
        Login,
        Vpn,
    }

    private val mutex = Mutex()
    private val owners = mutableSetOf<Owner>()

    @Volatile
    private var bridge: CoreBridge? = null

    @Volatile
    private var started = false

    private val _startError = MutableStateFlow<String?>(null)
    val startError: StateFlow<String?> = _startError.asStateFlow()

    override fun current(): CoreBridge? = if (started) bridge else null

    suspend fun acquire(owner: Owner): Result<Unit> = withContext(ioDispatcher) {
        mutex.withLock {
            owners += owner
            if (started) {
                Result.success(Unit)
            } else {
                startLocked()
            }
        }
    }

    suspend fun release(owner: Owner): Result<Unit> = withContext(ioDispatcher) {
        mutex.withLock {
            owners -= owner
            if (owners.isEmpty() && started) {
                stopLocked()
            }
            Result.success(Unit)
        }
    }

    suspend fun stopAll(): Result<Unit> = withContext(ioDispatcher) {
        mutex.withLock {
            owners.clear()
            if (started) stopLocked()
            Result.success(Unit)
        }
    }

    private fun startLocked(): Result<Unit> {
        return runCatching {
            environment.configDir.mkdirs()
            environment.dataDir.mkdirs()
            val active = bridge ?: factory.create(environment, sink).also { bridge = it }
            active.start()
            started = true
            _startError.value = null
        }.onFailure { error ->
            started = false
            _startError.value = error.message ?: "Tailnet core failed to start."
        }
    }

    private fun stopLocked() {
        started = false
        val active = bridge
        if (active != null) {
            runCatching { active.stop() }
        }
    }
}
