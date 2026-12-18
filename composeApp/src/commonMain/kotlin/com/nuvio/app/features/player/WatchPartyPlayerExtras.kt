package com.nuvio.app.features.player

import com.nuvio.app.features.streams.StreamLinkCacheStorage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * WatchParty player switches that only live on this device (never synced, so every platform keeps
 * its own choice). Stored as one small JSON blob next to the stream-link cache.
 */
internal const val CURRENT_SCRUB_PREVIEW_DEFAULT_VERSION = 2

@Serializable
data class WatchPartyPlayerExtrasState(
    /** Point 20: preview image above the timeline while hovering or scrubbing. On by default from v0.2.30. */
    val scrubPreviewEnabled: Boolean = true,
    /** Tracks one-time migration so existing PC installs flip scrub preview on once while honoring later manual disables. */
    val scrubPreviewDefaultVersion: Int = CURRENT_SCRUB_PREVIEW_DEFAULT_VERSION,
    /** Point 16: night mode (dynamic range compression, quiet parts louder, loud parts softer). */
    val nightModeEnabled: Boolean = false,
    /** Point 16: allow the volume to go up to 200 % on iPad/iPhone (PC always allows it). */
    val volumeBoostEnabled: Boolean = false,
    /** Point 5: subtitles follow the language of the source when no subtitle was chosen by hand. */
    val subtitlesFollowSourceLanguage: Boolean = true,
    /** Point 3: quietly switch to the next good source when a stream does not start. */
    val silentSourceFallbackEnabled: Boolean = true,
    /** Point 7: skip anime filler episodes when the next episode starts automatically. */
    val skipFillerEpisodes: Boolean = false,
)

object WatchPartyPlayerExtras {
    private const val STORAGE_KEY = "watchparty_player_extras_v1"
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val _state = MutableStateFlow(WatchPartyPlayerExtrasState())
    private var loaded = false

    val state: StateFlow<WatchPartyPlayerExtrasState>
        get() {
            ensureLoaded()
            return _state.asStateFlow()
        }

    fun current(): WatchPartyPlayerExtrasState {
        ensureLoaded()
        return _state.value
    }

    fun update(transform: (WatchPartyPlayerExtrasState) -> WatchPartyPlayerExtrasState) {
        ensureLoaded()
        _state.update { transform(it).copy(scrubPreviewDefaultVersion = CURRENT_SCRUB_PREVIEW_DEFAULT_VERSION) }
        persist(_state.value)
    }

    internal fun decodeAndMigrate(raw: String?): Pair<WatchPartyPlayerExtrasState, Boolean> {
        if (raw.isNullOrBlank()) return WatchPartyPlayerExtrasState() to false
        val parsed = runCatching { json.decodeFromString(WatchPartyPlayerExtrasState.serializer(), raw) }
            .getOrNull() ?: return WatchPartyPlayerExtrasState() to false
        val hasVersionField = raw.contains("\"scrubPreviewDefaultVersion\"")
        if (!hasVersionField || parsed.scrubPreviewDefaultVersion < CURRENT_SCRUB_PREVIEW_DEFAULT_VERSION) {
            return parsed.copy(
                scrubPreviewEnabled = true,
                scrubPreviewDefaultVersion = CURRENT_SCRUB_PREVIEW_DEFAULT_VERSION,
            ) to true
        }
        return parsed to false
    }

    private fun persist(value: WatchPartyPlayerExtrasState) {
        runCatching {
            StreamLinkCacheStorage.saveEntry(
                STORAGE_KEY,
                json.encodeToString(WatchPartyPlayerExtrasState.serializer(), value),
            )
        }
    }

    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        val raw = runCatching { StreamLinkCacheStorage.loadEntry(STORAGE_KEY) }.getOrNull() ?: return
        val (migratedState, didMigrate) = decodeAndMigrate(raw)
        _state.value = migratedState
        if (didMigrate) {
            persist(migratedState)
        }
    }
}

/** mpv audio filter for night mode: compress the dynamic range, then keep peaks from clipping. */
const val NIGHT_MODE_AUDIO_FILTER =
    "lavfi=[acompressor=threshold=0.089:ratio=4:attack=10:release=250:makeup=2,alimiter=limit=0.95]"

/** Sleep timer (point 10). */
sealed interface SleepTimerMode {
    data object Off : SleepTimerMode
    data object EndOfEpisode : SleepTimerMode
    data class Minutes(val minutes: Int, val deadlineEpochMs: Long) : SleepTimerMode

    companion object {
        /** Choices shown in the menu; value sent by the PC controls: 0 off, 1 end of episode, else minutes. */
        val MENU_VALUES = listOf(0, 1, 30, 60, 90)

        fun fromMenuValue(value: Int, nowEpochMs: Long): SleepTimerMode = when (value) {
            0 -> Off
            1 -> EndOfEpisode
            else -> Minutes(value, nowEpochMs + value * 60_000L)
        }
    }
}

fun SleepTimerMode.menuValue(): Int = when (this) {
    SleepTimerMode.Off -> 0
    SleepTimerMode.EndOfEpisode -> 1
    is SleepTimerMode.Minutes -> minutes
}

/** True when a minutes timer ran out at [nowEpochMs]. */
fun SleepTimerMode.minutesExpired(nowEpochMs: Long): Boolean =
    this is SleepTimerMode.Minutes && nowEpochMs >= deadlineEpochMs

/** Remaining whole minutes of a minutes timer (rounded up), or null. */
fun SleepTimerMode.remainingMinutes(nowEpochMs: Long): Int? =
    (this as? SleepTimerMode.Minutes)?.let { ((it.deadlineEpochMs - nowEpochMs).coerceAtLeast(0L) + 59_999L) / 60_000L }?.toInt()

/**
 * Point 17: the wall-clock time the title ends at, as minutes since local midnight (0..1439), or
 * null when the length is unknown. Takes the playback speed into account.
 */
fun endsAtMinuteOfDay(
    positionMs: Long,
    durationMs: Long,
    speed: Float,
    nowMinuteOfDay: Int,
    nowSecondOfMinute: Int = 0,
): Int? {
    if (durationMs <= 0L || positionMs < 0L) return null
    val remainingMs = (durationMs - positionMs).coerceAtLeast(0L)
    val effectiveSpeed = speed.takeIf { it.isFinite() && it > 0.05f } ?: 1f
    val remainingSeconds = (remainingMs / 1000.0 / effectiveSpeed).toLong()
    val totalSeconds = nowMinuteOfDay * 60L + nowSecondOfMinute + remainingSeconds
    return ((totalSeconds / 60L) % (24 * 60)).toInt()
}

fun formatMinuteOfDay24h(minuteOfDay: Int): String {
    val hours = (minuteOfDay / 60) % 24
    val minutes = minuteOfDay % 60
    return "${hours.toString().padStart(2, '0')}:${minutes.toString().padStart(2, '0')}"
}
