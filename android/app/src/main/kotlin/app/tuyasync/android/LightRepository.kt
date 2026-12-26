package app.tuyasync.android

import app.tuyasync.core.ConnectionState
import app.tuyasync.core.DiscoveredDevice
import app.tuyasync.core.Dp
import app.tuyasync.core.LightProfile
import app.tuyasync.core.ProtocolVersion
import app.tuyasync.core.TuyaClient
import app.tuyasync.core.TuyaProtocol
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * Owns the saved light and its connection. While started, it keeps one connection open, rediscovers the light's IP
 * on the Wi-Fi when the connection drops, and backs off between attempts.
 */
class LightRepository(private val store: ProfileStore, private val discovery: LanDiscovery, private val prefs: Prefs) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _profile = MutableStateFlow(store.load())
    val profile: StateFlow<LightProfile?> = _profile.asStateFlow()

    private val _connection = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
    val connection: StateFlow<ConnectionState> = _connection.asStateFlow()

    private val _dps = MutableStateFlow<Map<String, JsonPrimitive>>(emptyMap())
    val dps: StateFlow<Map<String, JsonPrimitive>> = _dps.asStateFlow()

    private val _power = MutableStateFlow(prefs.lastPower)
    val power = _power.asStateFlow()

    private var client: TuyaClient? = null
    private var session: Job? = null

    /** Writes made while not connected (from the quick tile or a shortcut); sent in order once connected. */
    private val pending = ArrayDeque<Map<String, JsonElement>>()
    private var holders = 0
    private var linger: Job? = null

    init {
        scope.launch {
            connection.collect { state -> if (state is ConnectionState.Connected) flush() }
        }
    }

    /** Keep the connection open while something (the app on screen, a tile tap) needs it. */
    @Synchronized
    fun acquire() {
        holders++
        linger?.cancel()
        start()
    }

    /** Release a hold; the connection closes a little later if nothing else holds it. */
    @Synchronized
    fun release(afterMs: Long = 15_000) {
        holders = (holders - 1).coerceAtLeast(0)
        if (holders == 0) {
            linger?.cancel()
            linger = scope.launch {
                delay(afterMs)
                if (holders == 0) stop()
            }
        }
    }

    /** Sends now when connected; otherwise queues and connects, briefly, to deliver. */
    fun send(vararg writes: Map<String, JsonElement>) {
        scope.launch {
            if (_connection.value is ConnectionState.Connected && client != null) {
                writes.forEach { set(it); delay(60) }
            } else {
                synchronized(pending) { pending.addAll(writes) }
                acquire()
                release()
            }
        }
    }

    private suspend fun flush() {
        while (true) {
            val next = synchronized(pending) { pending.removeFirstOrNull() } ?: return
            set(next)
            delay(60)
        }
    }

    @Synchronized
    fun save(profile: LightProfile) {
        stop()
        if (profile.deviceId != _profile.value?.deviceId) clearSnapshot()
        store.save(profile)
        _profile.value = profile
        _dps.value = emptyMap()
        start()
    }

    fun rename(name: String) {
        val trimmed = name.trim()
        if (trimmed.isNotEmpty()) updateProfile { it.copy(name = trimmed) }
    }

    @Synchronized
    private fun updateProfile(change: (LightProfile) -> LightProfile): LightProfile? {
        val current = _profile.value ?: return null
        val updated = change(current)
        if (updated != current) {
            store.save(updated)
            _profile.value = updated
        }
        return updated
    }

    @Synchronized
    fun forget() {
        stop()
        clearSnapshot()
        store.clear()
        _profile.value = null
        _dps.value = emptyMap()
    }

    fun start() {
        if (session?.isActive == true || _profile.value == null) return
        session = scope.launch { runSession() }
    }

    fun stop() {
        session?.cancel()
        session = null
        client?.close()
        client = null
        _connection.value = ConnectionState.Disconnected
    }

    fun retry() {
        stop()
        start()
    }

    private fun clearSnapshot() {
        _power.value = null
        prefs.lastPower = null
        prefs.lastLight = null
    }

    @Synchronized
    private fun rememberPower(source: TuyaClient, value: JsonElement?) {
        val on = (value as? JsonPrimitive)?.booleanOrNull ?: return
        if (source !== client || on == _power.value) return
        _power.value = on
        prefs.lastPower = on
    }

    suspend fun set(dps: Map<String, JsonElement>): Boolean {
        val source = client ?: return false
        if (runCatching { source.set(dps) }.isFailure) return false
        rememberPower(source, dps[Dp.SWITCH])
        return true
    }

    suspend fun refresh() {
        runCatching { client?.refresh() }
    }

    fun nearby(): Flow<DiscoveredDevice> = discovery.devices()

    private suspend fun runSession() {
        var backoff = 1_000L
        while (currentCoroutineContext().isActive) {
            var profile = _profile.value ?: return
            if (profile.ipAddress.isBlank()) {
                _connection.value = ConnectionState.Connecting
                profile = rediscover(profile) ?: run {
                    _connection.value = ConnectionState.Failed("Can't find the light on this Wi-Fi")
                    delay(backoff)
                    backoff = (backoff * 2).coerceAtMost(30_000)
                    null
                } ?: continue
            }
            val client = TuyaClient(profile.ipAddress, TuyaProtocol(profile.deviceId, profile.localKey, profile.version), scope)
            this.client = client
            val mirror = scope.launch {
                launch {
                    client.dps.collect { status ->
                        _dps.value = status
                        rememberPower(client, status[Dp.SWITCH])
                    }
                }
                client.state.collect { _connection.value = it }
            }
            try {
                client.connect()
                backoff = 1_000L
                client.state.first { it is ConnectionState.Failed }
            } catch (error: CancellationException) {
                mirror.cancel()
                client.close()
                throw error
            } catch (_: Exception) {
                // The failure is reported through client.state.
            }
            mirror.cancel()
            val failure = client.state.value
            client.close()
            _connection.value = failure
            if (failure is ConnectionState.Failed && failure.keyRejected) return
            // The router may have given the light a new address; look for it before retrying.
            val moved = rediscover(profile)
            if (moved == null || moved.ipAddress == profile.ipAddress) {
                delay(backoff)
                backoff = (backoff * 2).coerceAtMost(30_000)
            }
        }
    }

    /** Finds the light's current IP and protocol from its broadcasts and saves them if they changed. */
    private suspend fun rediscover(profile: LightProfile): LightProfile? {
        val found = withTimeoutOrNull(10_000) {
            runCatching { discovery.devices().first { it.deviceId == profile.deviceId } }.getOrNull()
        } ?: return null
        val version = runCatching { ProtocolVersion.parse(found.version).label }.getOrDefault(profile.protocol)
        return updateProfile { current ->
            if (current.deviceId != profile.deviceId) current else current.copy(ipAddress = found.ip, protocol = version)
        }
    }
}
