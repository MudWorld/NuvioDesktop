package com.nuvio.app.features.streams

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import co.touchlab.kermit.Logger
import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.AuthState
import com.nuvio.app.core.auth.currentDeviceClientMetadata
import com.nuvio.app.core.network.SupabaseProvider
import com.nuvio.app.core.ui.nuvioDesktopDragScroll
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.settings.AppLanguage
import com.nuvio.app.features.settings.ThemeSettingsRepository
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.rpc
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put

/**
 * WatchParty: cross-device source history ("Zuletzt genutzt").
 * A device reports the source it really played (after ~20 s) to the sync server, per profile; every device shows the
 * newest ones for the same title above the provider filter chips, so a source used on the Apple TV yesterday is one
 * tap away on the iPad today.
 */
@Serializable
data class SourceHistoryEntry(
    @SerialName("content_id") val contentId: String,
    val season: Int? = null,
    val episode: Int? = null,
    val provider: String,
    @SerialName("stream_name") val streamName: String,
    val quality: String = "",
    val language: String = "",
    val device: String = "",
    val platform: String = "",
    @SerialName("watched_ms") val watchedMs: Long = 0L,
)

data class SourceHistoryTarget(val contentId: String, val season: Int?, val episode: Int?)

/** Set by the screens that show a source list; [SourceHistoryRow] reads it. */
val LocalSourceHistoryTarget = compositionLocalOf<SourceHistoryTarget?> { null }

object SourceHistoryRepository {
    private val log = Logger.withTag("SourceHistory")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val _entries = MutableStateFlow<Map<String, List<SourceHistoryEntry>>>(emptyMap())
    val entries: StateFlow<Map<String, List<SourceHistoryEntry>>> = _entries.asStateFlow()

    private fun cacheKey(profileId: Int, contentId: String) = "$profileId|$contentId"

    private fun signedIn(): Boolean {
        val state = AuthRepository.state.value as? AuthState.Authenticated ?: return false
        return !state.isAnonymous
    }

    fun deviceLabel(): String {
        val meta = runCatching { currentDeviceClientMetadata() }.getOrNull() ?: return "WatchParty"
        val platform = meta.platform.lowercase()
        return when {
            platform.startsWith("ipados") -> "iPad"
            platform.startsWith("ios") -> if (meta.deviceName.contains("iPad", true)) "iPad" else "iPhone"
            platform.startsWith("windows") || platform.startsWith("mac") || platform.startsWith("linux") -> "PC"
            platform.contains("android") -> "Android"
            else -> meta.deviceName.take(30)
        }
    }

    fun key(profileId: Int, contentId: String) = cacheKey(profileId, contentId)

    /** Loads the history of one title (all episodes, newest first, this episode first). */
    fun load(target: SourceHistoryTarget) {
        if (!signedIn()) return
        val profileId = ProfileRepository.activeProfileId
        scope.launch {
            runCatching {
                val params = buildJsonObject {
                    put("p_profile_id", profileId)
                    put("p_content_id", target.contentId)
                    target.season?.let { put("p_season", it) }
                    target.episode?.let { put("p_episode", it) }
                }
                SupabaseProvider.client.postgrest.rpc("sync_pull_source_history", params)
                    .decodeList<SourceHistoryEntry>()
            }.onSuccess { list ->
                _entries.update { it + (cacheKey(profileId, target.contentId) to list) }
            }.onFailure { log.w { "pull failed: ${it.message}" } }
        }
    }

    /** Called by the player once a stream really played for a while. */
    fun record(contentId: String?, season: Int?, episode: Int?, stream: StreamItem) {
        if (contentId.isNullOrBlank() || !signedIn()) return
        val url = stream.playableDirectUrl ?: stream.url
        if (url != null && !url.startsWith("http")) return // a download on this device, not a source
        val provider = (stream.sourceName?.takeIf { it.isNotBlank() } ?: stream.addonName).trim()
        val name = streamDisplayName(stream)
        if (provider.isBlank() || name.isBlank()) return
        val entry = SourceHistoryEntry(
            contentId = contentId,
            season = season,
            episode = episode,
            provider = provider,
            streamName = name,
            quality = qualityOf(stream),
            language = when (StreamLanguageClassifier.classify(stream)) {
                StreamLanguageClassifier.Language.GERMAN -> "DE"
                StreamLanguageClassifier.Language.GERMAN_SUBTITLED -> "OmU"
                StreamLanguageClassifier.Language.OTHER -> "EN"
                StreamLanguageClassifier.Language.UNKNOWN -> ""
            },
            device = deviceLabel(),
            platform = runCatching { currentDeviceClientMetadata().platform }.getOrDefault(""),
            watchedMs = epochMs(),
        )
        val profileId = ProfileRepository.activeProfileId
        val key = cacheKey(profileId, contentId)
        _entries.update { map ->
            val old = map[key].orEmpty().filterNot {
                it.provider.equals(provider, true) && it.streamName == name && it.season == season && it.episode == episode
            }
            map + (key to (listOf(entry) + old))
        }
        scope.launch {
            runCatching {
                val params = buildJsonObject {
                    put("p_profile_id", profileId)
                    put("p_entries", json.encodeToJsonElement(listOf(entry)))
                }
                SupabaseProvider.client.postgrest.rpc("sync_push_source_history", params)
            }.onFailure { log.w { "push failed: ${it.message}" } }
        }
    }

    fun streamDisplayName(stream: StreamItem): String =
        (stream.name?.takeIf { it.isNotBlank() } ?: stream.title.orEmpty())
            .lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" · ").take(160)

    private val qualityRegex = Regex("""\b(2160p|4k|1440p|1080p|720p|480p|360p)\b""", RegexOption.IGNORE_CASE)

    private fun qualityOf(stream: StreamItem): String =
        listOfNotNull(stream.name, stream.title, stream.description).firstNotNullOfOrNull {
            qualityRegex.find(it)?.value?.lowercase()?.let { q -> if (q == "4k") "2160p" else q }
        }.orEmpty()

    /** The stream in the current list that matches a history entry: same provider and name, else same provider+language. */
    fun match(entry: SourceHistoryEntry, streams: List<StreamItem>): StreamItem? {
        val provider = entry.provider.trim().lowercase()
        val sameProvider = streams.filter { SmartStreamSelector.providerKey(it) == provider }
        sameProvider.firstOrNull { streamDisplayName(it) == entry.streamName }?.let { return it }
        if (entry.language.isNotBlank()) {
            sameProvider.firstOrNull {
                val lang = when (StreamLanguageClassifier.classify(it)) {
                    StreamLanguageClassifier.Language.GERMAN -> "DE"
                    StreamLanguageClassifier.Language.GERMAN_SUBTITLED -> "OmU"
                    StreamLanguageClassifier.Language.OTHER -> "EN"
                    StreamLanguageClassifier.Language.UNKNOWN -> ""
                }
                lang == entry.language
            }?.let { return it }
        }
        return null
    }
}

private fun english(): Boolean = ThemeSettingsRepository.selectedAppLanguage.value == AppLanguage.ENGLISH

private fun relativeTime(ms: Long): String {
    val days = ((epochMs() - ms).coerceAtLeast(0L) / 86_400_000L).toInt()
    val en = english()
    return when {
        days == 0 -> if (en) "today" else "heute"
        days == 1 -> if (en) "yesterday" else "gestern"
        days < 30 -> if (en) "$days days ago" else "vor $days Tagen"
        else -> if (en) "${days / 30} mo ago" else "vor ${days / 30} Mon."
    }
}

@Composable
fun ProvideSourceHistoryTarget(target: SourceHistoryTarget?, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalSourceHistoryTarget provides target, content = content)
}

/**
 * "Zuletzt genutzt": up to three sources this profile played for this title on any device. A tap plays the matching
 * stream of the current search; entries without a match in the list are shown dimmed until it appears.
 */
@Composable
internal fun SourceHistoryRow(
    groups: List<AddonStreamGroup>,
    onSelect: (StreamItem) -> Unit,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
) {
    val target = LocalSourceHistoryTarget.current ?: return
    LaunchedEffect(target) { SourceHistoryRepository.load(target) }
    val all by SourceHistoryRepository.entries.collectAsState()
    val list = all[SourceHistoryRepository.key(ProfileRepository.activeProfileId, target.contentId)].orEmpty()
    if (list.isEmpty()) return
    val streams = groups.flatMap { it.streams }
    // one chip per provider+stream, this episode first (server order), at most three
    val shown = list.distinctBy { it.provider.lowercase() + "|" + it.streamName }.take(3)
    val en = english()
    val scroll = rememberScrollState()
    Column(modifier = modifier.fillMaxWidth().padding(contentPadding)) {
        Text(
            text = if (en) "Recently used" else "Zuletzt genutzt",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 6.dp),
        )
        Row(
            modifier = Modifier.fillMaxWidth().nuvioDesktopDragScroll(scroll).horizontalScroll(scroll),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            shown.forEach { entry ->
                val match = SourceHistoryRepository.match(entry, streams)
                val sameEpisode = entry.season == target.season && entry.episode == target.episode
                val where = buildString {
                    if (!sameEpisode && entry.episode != null) {
                        append(if (entry.season != null) "S${entry.season} E${entry.episode}" else "E${entry.episode}")
                        append(" · ")
                    }
                    append(relativeTime(entry.watchedMs))
                    if (entry.device.isNotBlank()) append(if (en) " on " else " auf ").append(entry.device)
                }
                val title = listOf(entry.provider, entry.streamName.take(40), entry.language, entry.quality)
                    .filter { it.isNotBlank() }.distinct().joinToString(" · ")
                Column(
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .alpha(if (match != null) 1f else 0.45f)
                        .clickable(enabled = match != null) { match?.let(onSelect) }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = if (match == null && streams.isNotEmpty() && groups.none { it.isLoading }) {
                            where + if (en) " · not in this search" else " · diesmal nicht gefunden"
                        } else where,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
