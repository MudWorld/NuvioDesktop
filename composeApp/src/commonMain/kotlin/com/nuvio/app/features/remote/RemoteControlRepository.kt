package com.nuvio.app.features.remote

import co.touchlab.kermit.Logger
import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.AuthState
import com.nuvio.app.core.network.SupabaseProvider
import com.nuvio.app.core.sync.SyncClientIdentity
import com.nuvio.app.isDesktop
import io.github.jan.supabase.realtime.Presence
import io.github.jan.supabase.realtime.RealtimeChannel
import io.github.jan.supabase.realtime.broadcastFlow
import io.github.jan.supabase.realtime.channel
import io.github.jan.supabase.realtime.realtime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.yield
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject

@Serializable
data class RemotePlaying(
    val title: String = "",
    @SerialName("position_ms") val positionMs: Long = 0L,
    @SerialName("duration_ms") val durationMs: Long = 0L,
    val paused: Boolean = false,
)

@Serializable
data class RemoteDevice(
    @SerialName("device_id") val deviceId: String = "",
    val name: String = "",
    val platform: String = "",
    val playing: RemotePlaying? = null,
)

@Serializable
data class RemoteMedia(
    val type: String,
    val id: String,
    val season: Int? = null,
    val episode: Int? = null,
    val title: String = "",
    val poster: String? = null,
)

@Serializable
data class RemoteCommand(
    val to: String,
    val action: String,
    val value: Long = 0L,
    val media: RemoteMedia? = null,
) {
    companion object {
        const val PLAY_PAUSE = "play_pause"
        const val SEEK_BY = "seek_by"
        const val SEEK_TO = "seek_to"
        const val STOP = "stop"
        const val OPEN = "open"
    }
}

/**
 * WatchParty point 21: remote control between the devices of one account. iPad / iPhone send
 * commands, the PC receives them. Realtime channel "remote:<user id>" (the server only lets that
 * account in), event "cmd"; the PC announces itself (and what is playing) via presence.
 */
object RemoteControlRepository {
    private val log = Logger.withTag("RemoteControl")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mutex = Mutex()
    private var channel: RealtimeChannel? = null
    private var channelUserId: String? = null
    private var jobs: List<Job> = emptyList()
    private var started = false
    private var lastPlaying: RemotePlaying? = null

    /** Receivers announce themselves; today that is the PC. */
    val isReceiver: Boolean get() = isDesktop

    private val _devices = MutableStateFlow<Map<String, RemoteDevice>>(emptyMap())
    /** Other devices of this account that can be controlled. */
    val devices: StateFlow<Map<String, RemoteDevice>> = _devices.asStateFlow()

    private val _commands = MutableSharedFlow<RemoteCommand>(extraBufferCapacity = 16)
    /** Commands sent to this device. */
    val commands: SharedFlow<RemoteCommand> = _commands.asSharedFlow()

    fun deviceId(): String = SyncClientIdentity.currentClientId()

    fun start() {
        if (started) return
        started = true
        scope.launch {
            AuthRepository.state
                .map { auth -> (auth as? AuthState.Authenticated)?.takeIf { !it.isAnonymous }?.userId }
                .distinctUntilChanged()
                .collect { userId ->
                    mutex.withLock {
                        close()
                        if (userId != null) runCatching { open(userId) }.onFailure { log.d { "open failed: ${it.message}" } }
                    }
                }
        }
    }

    private suspend fun open(userId: String) {
        val created = SupabaseProvider.client.channel("remote:$userId") {
            isPrivate = true
            broadcast {
                receiveOwnBroadcasts = false
                acknowledgeBroadcasts = false
            }
            presence { key = deviceId() }
        }
        channel = created
        channelUserId = userId
        jobs = listOf(
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                created.broadcastFlow<JsonObject>("cmd").collect { payload ->
                    val command = runCatching { json.decodeFromJsonElement<RemoteCommand>(payload) }.getOrNull() ?: return@collect
                    if (command.to == deviceId()) _commands.tryEmit(command)
                }
            },
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                created.presenceChangeFlow().collect { action -> onPresence(action.joins, action.leaves) }
            },
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                created.status.collect { status ->
                    if (status == RealtimeChannel.Status.SUBSCRIBED && isReceiver) trackSelf()
                }
            },
        )
        yield()
        created.subscribe(blockUntilSubscribed = false)
    }

    private suspend fun close() {
        jobs.forEach { it.cancel() }
        jobs = emptyList()
        _devices.value = emptyMap()
        val current = channel ?: return
        channel = null
        channelUserId = null
        runCatching { SupabaseProvider.client.realtime.removeChannel(current) }
    }

    private fun onPresence(joins: Map<String, Presence>, leaves: Map<String, Presence>) {
        val me = deviceId()
        val next = _devices.value.toMutableMap()
        leaves.keys.filter { it !in joins }.forEach { next.remove(it) }
        joins.forEach { (key, presence) ->
            if (key == me) return@forEach
            val device = runCatching { json.decodeFromJsonElement<RemoteDevice>(presence.state) }.getOrNull()
                ?: RemoteDevice(deviceId = key)
            next[key] = device.copy(deviceId = key)
        }
        _devices.value = next
    }

    private suspend fun trackSelf() {
        val current = channel ?: return
        if (current.status.value != RealtimeChannel.Status.SUBSCRIBED) return
        val self = RemoteDevice(
            deviceId = deviceId(),
            name = if (isDesktop) "PC" else "WatchParty",
            platform = if (isDesktop) "pc" else "mobile",
            playing = lastPlaying,
        )
        runCatching { current.track(json.encodeToJsonElement(self).jsonObject) }
    }

    /** Called by the receiving player every few seconds, and with null when playback stops. */
    fun updatePlaying(playing: RemotePlaying?) {
        if (!isReceiver || playing == lastPlaying) return
        lastPlaying = playing
        scope.launch { trackSelf() }
    }

    fun send(command: RemoteCommand) {
        scope.launch {
            val current = channel ?: return@launch
            if (current.status.value != RealtimeChannel.Status.SUBSCRIBED) return@launch
            runCatching { current.broadcast("cmd", json.encodeToJsonElement(command).jsonObject) }
                .onFailure { log.d { "send failed: ${it.message}" } }
        }
    }
}

/** Video id the apps use for playback: "<meta id>:<season>:<episode>" for episodes. */
internal fun RemoteMedia.playbackVideoId(): String =
    if (season != null && episode != null) "$id:$season:$episode" else id
