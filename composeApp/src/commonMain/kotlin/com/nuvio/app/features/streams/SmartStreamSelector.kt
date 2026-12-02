package com.nuvio.app.features.streams

import com.nuvio.app.core.build.AppFeaturePolicy
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * WatchParty: picks a stream the way the viewer would.
 *
 * It learns from what is actually watched (per profile):
 *  - per series: which provider and which format (MP4 / HLS) was used, so the next episode
 *    is taken from the same place as soon as that provider answers;
 *  - overall: which providers get watched most, so a new film starts with a known provider.
 * Direct MP4 files are preferred over HLS (HLS starts and seeks slower on the PC). Providers whose
 * links recently failed to play lose points. Nothing waits forever: after a few seconds the best link
 * found so far is taken, and the source menu in the player still offers every other link.
 */
object SmartStreamSelector {

    enum class Format { MP4, HLS, TORRENT, UNKNOWN }

    sealed interface Decision {
        data class Select(val stream: StreamItem, val ranked: List<StreamItem>) : Decision
        data object Wait : Decision
        data object Nothing : Decision
    }

    /** Hard upper bound for any automatic search; after it the best link so far (or the list) is shown. */
    const val MAX_WAIT_MS = 40_000L

    private val mp4Path = Regex("""\.(mp4|m4v|mkv|webm|mov|avi)(\?|#|$|/)""", RegexOption.IGNORE_CASE)
    private val hlsPath = Regex("""\.m3u8(\?|#|$)|/hls[0-9]?/|/master\.txt|manifest\.m3u""", RegexOption.IGNORE_CASE)
    private val mp4Word = Regex("""\bmp4\b""", RegexOption.IGNORE_CASE)
    private val hlsWord = Regex("""\bhls\b|m3u8""", RegexOption.IGNORE_CASE)
    private val laterPart = Regex("""Teil (\d+)/(\d+)""")

    fun format(stream: StreamItem): Format {
        if (stream.isTorrentStream) return Format.TORRENT
        val type = stream.streamType?.lowercase()
        if (type == "hls" || type == "m3u8") return Format.HLS
        val url = stream.playableDirectUrl.orEmpty()
        if (hlsPath.containsMatchIn(url)) return Format.HLS
        if (mp4Path.containsMatchIn(url)) return Format.MP4
        val text = listOfNotNull(stream.name, stream.title, stream.description, stream.behaviorHints.filename)
            .joinToString(" ")
        if (hlsWord.containsMatchIn(text)) return Format.HLS
        if (mp4Word.containsMatchIn(text)) return Format.MP4
        if (stream.behaviorHints.filename?.let { mp4Path.containsMatchIn(it) } == true) return Format.MP4
        return Format.UNKNOWN
    }

    /** The provider a stream comes from: the plugin scraper (e.g. "Aniworld") or the add-on. */
    fun providerKey(stream: StreamItem): String =
        (stream.sourceName?.takeIf { it.isNotBlank() } ?: stream.addonName).trim().lowercase()

    fun providerKey(sourceName: String?, addonName: String?): String? =
        (sourceName?.takeIf { it.isNotBlank() } ?: addonName?.takeIf { it.isNotBlank() })?.trim()?.lowercase()

    // ---- scoring --------------------------------------------------------------------------------

    internal fun score(stream: StreamItem, seriesKey: String?, bingeGroup: String?, data: SourcePreferenceData): Int {
        val provider = providerKey(stream)
        val format = format(stream)
        val series = seriesKey?.let { data.series[it] }
        val global = data.providers[provider]
        var score = 0

        score += when (format) {
            Format.MP4 -> 40
            Format.UNKNOWN -> 15
            Format.HLS -> 0
            Format.TORRENT -> -25
        }
        val sourceMode = com.nuvio.app.features.settings.ThemeSettingsRepository.effectiveSourceLanguageMode()
        val preferGerman = when (sourceMode) {
            com.nuvio.app.features.settings.SourceLanguageMode.GERMAN_ONLY -> true
            com.nuvio.app.features.settings.SourceLanguageMode.ENGLISH_ONLY -> false
            com.nuvio.app.features.settings.SourceLanguageMode.BOTH ->
                com.nuvio.app.features.settings.ThemeSettingsRepository.selectedAppLanguage.value !=
                    com.nuvio.app.features.settings.AppLanguage.ENGLISH
        }
        score += when (StreamLanguageClassifier.classify(stream)) {
            StreamLanguageClassifier.Language.GERMAN -> if (preferGerman) 20 else 0
            StreamLanguageClassifier.Language.GERMAN_SUBTITLED -> if (preferGerman) 5 else 0
            StreamLanguageClassifier.Language.UNKNOWN -> 0
            StreamLanguageClassifier.Language.OTHER -> if (preferGerman) -30 else 0
        }
        if (series != null) {
            if (series.lastProvider == provider) score += 120
            score += (series.providerPlays[provider] ?: 0).coerceAtMost(6) * 8
            if (series.lastFormat == format.name) score += 15
            if (series.lastLanguage != null && series.lastLanguage == StreamLanguageClassifier.classify(stream).name) score += 20
        }
        if (global != null) {
            score += (global.plays.coerceAtMost(30) * 1.5).toInt()
            if (global.mp4Plays > 0 && format == Format.MP4) score += 5
            score -= recentFailures(global) * 20
        }
        if (!bingeGroup.isNullOrBlank() && stream.behaviorHints.bingeGroup == bingeGroup) score += 150
        // an episode split for German TV starts with part 1; later parts follow in the player ("Teil 2/2")
        laterPart.find(stream.name.orEmpty())?.let { if ((it.groupValues[1].toIntOrNull() ?: 1) > 1) score -= 500 }
        return score
    }

    private fun recentFailures(stat: ProviderStat): Int {
        val now = epochMs()
        if (now - stat.lastFailureMs > 3 * 24 * 3_600_000L) return 0
        return stat.recentFailures.coerceAtMost(4)
    }

    /** Streams that can start without asking anything; sorted best first, list order breaks ties. */
    fun rank(
        streams: List<StreamItem>,
        seriesKey: String?,
        bingeGroup: String? = null,
        debridEnabled: Boolean = true,
    ): List<StreamItem> {
        val data = SourcePreferenceRepository.snapshot()
        return streams
            .withIndex()
            .filter { (_, s) -> s.isSmartPlayable(debridEnabled) }
            .sortedWith(compareByDescending<IndexedValue<StreamItem>> { score(it.value, seriesKey, bingeGroup, data) }.thenBy { it.index })
            .map { it.value }
    }

    /**
     * Decides whether to start now.
     *  - The provider used last time for this series has a link (MP4 or the same format as last time): start now.
     *  - All sources answered: start the best link.
     *  - After 4 s: start an MP4 from a provider this profile already watched.
     *  - After 8 s: start any MP4. After 12 s: start the best link of any format.
     *  - After [MAX_WAIT_MS]: give up waiting (best link if any, otherwise the list).
     */
    fun decide(
        streams: List<StreamItem>,
        stillLoading: Boolean,
        elapsedMs: Long,
        seriesKey: String?,
        bingeGroup: String? = null,
        debridEnabled: Boolean = true,
    ): Decision {
        val data = SourcePreferenceRepository.snapshot()
        val ranked = rank(streams, seriesKey, bingeGroup, debridEnabled)
        val best = ranked.firstOrNull()
        if (best == null) {
            return if (stillLoading && elapsedMs < MAX_WAIT_MS) Decision.Wait else Decision.Nothing
        }
        val bestFormat = format(best)
        val bestProvider = providerKey(best)
        val series = seriesKey?.let { data.series[it] }
        val sameAsLastTime = series != null && series.lastProvider == bestProvider &&
            (bestFormat == Format.MP4 || series.lastFormat == bestFormat.name)
        val sameBingeGroup = !bingeGroup.isNullOrBlank() && best.behaviorHints.bingeGroup == bingeGroup
        val knownProvider = (data.providers[bestProvider]?.plays ?: 0) > 0
        val sourceMode = com.nuvio.app.features.settings.ThemeSettingsRepository.effectiveSourceLanguageMode()
        val start = when {
            sameAsLastTime || sameBingeGroup -> true
            !stillLoading -> true
            elapsedMs >= 4_000L && bestFormat == Format.MP4 && knownProvider -> true
            elapsedMs >= 4_000L && bestFormat == Format.HLS &&
                sourceMode == com.nuvio.app.features.settings.SourceLanguageMode.ENGLISH_ONLY -> true
            elapsedMs >= 8_000L && bestFormat == Format.MP4 -> true
            elapsedMs >= 12_000L -> true
            elapsedMs >= MAX_WAIT_MS -> true
            else -> false
        }
        return if (start) Decision.Select(best, ranked) else Decision.Wait
    }

    private fun StreamItem.isSmartPlayable(debridEnabled: Boolean): Boolean =
        playableDirectUrl != null ||
            serverTarget != null ||
            (AppFeaturePolicy.p2pEnabled && needsLocalDebridResolve && p2pInfoHash != null) ||
            (debridEnabled && isAddonDebridCandidate && isDirectDebridStream)
}

@Serializable
data class SeriesSourcePreference(
    val lastProvider: String? = null,
    val lastFormat: String? = null,
    val lastLanguage: String? = null,
    val providerPlays: Map<String, Int> = emptyMap(),
    val updatedMs: Long = 0L,
)

@Serializable
data class ProviderStat(
    val plays: Int = 0,
    val mp4Plays: Int = 0,
    val hlsPlays: Int = 0,
    val lastPlayMs: Long = 0L,
    val recentFailures: Int = 0,
    val lastFailureMs: Long = 0L,
)

@Serializable
data class SourcePreferenceData(
    val series: Map<String, SeriesSourcePreference> = emptyMap(),
    val providers: Map<String, ProviderStat> = emptyMap(),
)

/** Per-profile memory of watched providers (stored with the stream link cache, so it follows the profile). */
object SourcePreferenceRepository {
    private const val KEY = "watchparty_source_preferences_v1"
    private const val MAX_SERIES = 400
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    private var cache: Pair<String?, SourcePreferenceData>? = null

    fun snapshot(): SourcePreferenceData {
        val raw = runCatching { StreamLinkCacheStorage.loadEntry(KEY) }.getOrNull()
        cache?.let { (cachedRaw, data) -> if (cachedRaw == raw) return data }
        val data = raw?.let { runCatching { json.decodeFromString(SourcePreferenceData.serializer(), it) }.getOrNull() }
            ?: SourcePreferenceData()
        cache = raw to data
        return data
    }

    private fun save(data: SourcePreferenceData) {
        val raw = json.encodeToString(SourcePreferenceData.serializer(), data)
        runCatching { StreamLinkCacheStorage.saveEntry(KEY, raw) }
        cache = raw to data
    }

    /** Called once a stream has really played for a while. */
    fun recordPlayback(seriesKey: String?, stream: StreamItem) =
        recordPlayback(
            seriesKey = seriesKey,
            provider = SmartStreamSelector.providerKey(stream),
            format = SmartStreamSelector.format(stream),
            language = StreamLanguageClassifier.classify(stream),
        )

    fun recordPlayback(
        seriesKey: String?,
        provider: String?,
        format: SmartStreamSelector.Format,
        language: StreamLanguageClassifier.Language? = null,
    ) {
        if (provider.isNullOrBlank()) return
        val now = epochMs()
        val data = snapshot()
        val stat = data.providers[provider] ?: ProviderStat()
        val providers = data.providers + (provider to stat.copy(
            plays = stat.plays + 1,
            mp4Plays = stat.mp4Plays + if (format == SmartStreamSelector.Format.MP4) 1 else 0,
            hlsPlays = stat.hlsPlays + if (format == SmartStreamSelector.Format.HLS) 1 else 0,
            lastPlayMs = now,
            recentFailures = 0,
        ))
        var series = data.series
        if (!seriesKey.isNullOrBlank()) {
            val old = series[seriesKey] ?: SeriesSourcePreference()
            series = series + (seriesKey to old.copy(
                lastProvider = provider,
                lastFormat = format.name,
                lastLanguage = language?.takeIf { it != StreamLanguageClassifier.Language.UNKNOWN }?.name ?: old.lastLanguage,
                providerPlays = old.providerPlays + (provider to (old.providerPlays[provider] ?: 0) + 1),
                updatedMs = now,
            ))
            if (series.size > MAX_SERIES) {
                series = series.entries.sortedByDescending { it.value.updatedMs }.take(MAX_SERIES).associate { it.key to it.value }
            }
        }
        save(SourcePreferenceData(series = series, providers = providers))
    }

    /**
     * Start order for provider searches (the plugin runtime runs 10 at a time): the provider used last for
     * this series first, then the ones this profile watches most. Higher = earlier.
     */
    fun providerPriority(providerName: String?, seriesKey: String?): Int {
        val provider = providerName?.trim()?.lowercase()?.takeIf { it.isNotBlank() } ?: return 0
        val data = snapshot()
        var priority = 0
        val series = seriesKey?.let { data.series[it] }
        if (series != null) {
            if (series.lastProvider == provider) priority += 1_000
            priority += (series.providerPlays[provider] ?: 0).coerceAtMost(10) * 10
        }
        val stat = data.providers[provider]
        if (stat != null) {
            priority += stat.plays.coerceAtMost(30)
            if (epochMs() - stat.lastFailureMs < 3 * 24 * 3_600_000L) priority -= stat.recentFailures.coerceAtMost(4) * 5
        }
        return priority
    }

    /** Series key from an episode id like "tt0131179:1:5" or "kitsu:123:5" (drops season and episode). */
    fun seriesKeyFromVideoId(videoId: String, season: Int?, episode: Int?): String? {
        if (season == null && episode == null) return null
        val parts = videoId.split(':')
        return if (parts.size >= 3) parts.dropLast(2).joinToString(":") else null
    }

    /** A link of this provider did not play (player error); it loses points for a few days. */
    fun recordFailure(provider: String?) {
        if (provider.isNullOrBlank()) return
        val data = snapshot()
        val stat = data.providers[provider] ?: ProviderStat()
        save(data.copy(providers = data.providers + (provider to stat.copy(
            recentFailures = stat.recentFailures + 1,
            lastFailureMs = epochMs(),
        ))))
    }
}
