package io.github.tvhtv.data

import kotlinx.coroutines.CoroutineScope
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

class TvhRepository(private val settings: SettingsStore, scope: CoroutineScope) {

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

    init {
        scope.launch {
            settings.config.collect { c ->
                val previous = _api.value?.config
                _api.value = c?.takeIf { it.isValid }?.let(::apiFor)
                if (c == null || !c.sameServer(previous)) clearCaches()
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

    suspend fun refreshChannels(): List<Channel> = channelMutex.withLock {
        requireApi().channels().also { _channels.value = it }
    }

    suspend fun ensureChannels(): List<Channel> =
        _channels.value.ifEmpty { refreshChannels() }

    /** Loads ~36h of guide data for all channels; cached for 30 minutes. */
    suspend fun ensureEpg(force: Boolean = false) = epgMutex.withLock {
        val now = nowSec()
        if (!force && _epg.value.isNotEmpty() && now - epgLoadedAt < 30 * 60) return@withLock
        val events = requireApi().epg(now, now + 36 * 3600)
        _epg.value = events.groupBy { it.channelUuid }.mapValues { (_, v) -> v.sortedBy { it.start } }
        epgLoadedAt = now
    }

    /** Replace one event in the cache (e.g. after scheduling a recording). */
    fun updateEvent(event: EpgEvent) {
        _epg.update { map ->
            val list = map[event.channelUuid] ?: return@update map
            map + (event.channelUuid to list.map { if (it.eventId == event.eventId) event else it })
        }
    }
}
