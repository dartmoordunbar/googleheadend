package io.github.tvhtv.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient

fun nowSec(): Long = System.currentTimeMillis() / 1000

/** (current, next) programme from a start-sorted list. */
fun nowNext(events: List<EpgEvent>?, t: Long = nowSec()): Pair<EpgEvent?, EpgEvent?> {
    if (events.isNullOrEmpty()) return null to null
    val i = events.indexOfFirst { it.stop > t }
    if (i < 0) return null to null
    val first = events[i]
    return if (first.start <= t) first to events.getOrNull(i + 1) else null to first
}

class TvhRepository(private val settings: SettingsStore, scope: CoroutineScope, private val dir: java.io.File) {

    private val plainClient by lazy { OkHttpClient() }
    private var cachedApi: TvhApi? = null

    private val _api = MutableStateFlow<TvhApi?>(null)
    val api: StateFlow<TvhApi?> = _api.asStateFlow()

    private val _channels = MutableStateFlow<List<Channel>>(emptyList())
    val channels: StateFlow<List<Channel>> = _channels.asStateFlow()

    private val _epg = MutableStateFlow<Map<String, List<EpgEvent>>>(emptyMap())
    val epg: StateFlow<Map<String, List<EpgEvent>>> = _epg.asStateFlow()
    private var epgLoadedAt = 0L
    private val epgMutex = Mutex()
    private val channelMutex = Mutex()

    private var store: OfflineStore? = null
    private var services = emptyMap<String, SatelliteService>()
    private val syncMutex = Mutex()
    private val _backupStatus = MutableStateFlow("Waiting for channel sync")
    val backupStatus = _backupStatus.asStateFlow()
    private val _offline = MutableStateFlow(false)
    val offline = _offline.asStateFlow()

    fun service(uuid: String): SatelliteService? = services[uuid]

    init {
        scope.launch {
            settings.config.collect { c ->
                val previous = _api.value?.config
                if (c == null || !c.sameServer(previous)) {
                    _api.value = null
                    clearCaches()
                    services = emptyMap()
                    _offline.value = false
                    _backupStatus.value = "Waiting for channel sync"
                    val disk = c?.let { OfflineStore(dir, it) }
                    store = disk
                    if (disk != null) {
                        val saved = disk.read<Lineup>(disk.lineup)
                        _channels.value = saved?.channels.orEmpty()
                        services = saved?.services.orEmpty()
                        if (services.isNotEmpty()) _backupStatus.value = "${services.size} cached satellite channels"
                        scope.launch {
                            epgMutex.withLock {
                                if (epgLoadedAt != 0L) return@withLock
                                val events = disk.read<List<EpgEvent>>(disk.guide) ?: return@withLock
                                val grouped = withContext(Dispatchers.Default) {
                                    val now = nowSec()
                                    events.filter { it.stop > now }.groupBy { it.channelUuid }
                                }
                                if (disk === store) _epg.value = grouped
                            }
                        }
                    }
                }
                if (c?.satellite.isNullOrBlank()) _offline.value = false
                _api.value = c?.takeIf { it.isValid }?.let(::apiFor)
            }
        }
    }

    @Synchronized
    private fun apiFor(c: ServerConfig): TvhApi =
        cachedApi?.takeIf { it.config == c } ?: TvhApi(c).also { cachedApi = it }

    suspend fun requireApi(): TvhApi =
        _api.value ?: settings.current()?.takeIf { it.isValid }?.let(::apiFor)
        ?: throw IllegalStateException("No tvheadend server configured")

    fun currentClient(): OkHttpClient = _api.value?.client ?: plainClient

    private fun clearCaches() {
        _channels.value = emptyList()
        _epg.value = emptyMap()
        epgLoadedAt = 0
    }

    private suspend fun loadChannels(api: TvhApi, force: Boolean) = channelMutex.withLock {
        if (!force && _channels.value.isNotEmpty()) return@withLock _channels.value
        val disk = store
        val fresh = api.channels()
        check(api.config.sameServer(_api.value?.config)) { "Server changed" }
        _channels.value = fresh
        val ids = fresh.mapTo(hashSetOf()) { it.uuid }
        services = services.filterKeys { it in ids }
        disk?.write(disk.lineup, Lineup(fresh, services))
        fresh
    }

    suspend fun ensureChannels(): List<Channel> {
        val api = _api.filterNotNull().first()
        return _channels.value.ifEmpty { loadChannels(api, false) }
    }

    suspend fun sync(api: TvhApi) = syncMutex.withLock {
        val disk = store ?: return@withLock
        val list = loadChannels(api, true)
        if (api.config.satellite.isEmpty()) return@withLock
        try {
            val mapped = api.satelliteServices(list)
            if (disk !== store) return@withLock
            services = mapped
            _backupStatus.value = if (mapped.isEmpty()) "No free satellite services mapped. Check DVB-S service data."
                else "${mapped.size} of ${list.size} channels mapped"
            disk.write(disk.lineup, Lineup(list, mapped))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (disk === store) _backupStatus.value = "Service sync failed (${services.size} cached). ${e.message}"
        }
    }

    /** Only called while the activity is started. Never interrupt a working direct stream. */
    suspend fun monitor(api: TvhApi): Unit = coroutineScope {
        var refresh: Job? = null
        var nextSync = 0L
        while (true) {
            val wasOffline = offline.value
            _offline.value = !api.reachable()
            if (!offline.value && refresh?.isActive != true && (wasOffline || nowSec() >= nextSync)) {
                refresh = launch {
                    try {
                        sync(api)
                        ensureEpg()
                        nextSync = nowSec() + 1800
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        _backupStatus.value = "Refresh failed (${services.size} cached). ${e.message}"
                    }
                }
            }
            delay(30_000)
        }
    }

    /** Loads up to seven days of guide data for all channels; cached for 30 minutes. */
    suspend fun ensureEpg(force: Boolean = false) = epgMutex.withLock {
        val now = nowSec()
        if (offline.value && !force) return@withLock
        if (!force && _epg.value.isNotEmpty() && now - epgLoadedAt < 30 * 60) return@withLock
        val disk = store
        val api = requireApi()
        val hours = if (api.config.satellite.isBlank()) 36 else 7 * 24
        val events = api.epg(now, now + hours * 3600)
        if (disk !== store) return@withLock
        val grouped = withContext(Dispatchers.Default) {
            events.groupBy { it.channelUuid }.mapValues { (_, v) -> v.sortedBy { it.start } }
        }
        if (disk !== store) return@withLock
        _epg.value = grouped
        epgLoadedAt = now
        disk?.write(disk.guide, events)
    }

    /** Replace one event in the cache (e.g. after scheduling a recording). */
    fun updateEvent(event: EpgEvent) {
        _epg.update { map ->
            val list = map[event.channelUuid] ?: return@update map
            map + (event.channelUuid to list.map { if (it.eventId == event.eventId) event else it })
        }
    }
}
