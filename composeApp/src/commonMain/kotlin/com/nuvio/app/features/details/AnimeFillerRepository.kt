package com.nuvio.app.features.details

import co.touchlab.kermit.Logger
import com.nuvio.app.core.network.ServerConfigurationRepository
import com.nuvio.app.features.addons.httpGetText
import com.nuvio.app.features.player.skip.AnimeMalIdResolver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

enum class AnimeEpisodeKind { FILLER, RECAP }

/**
 * WatchParty point 7: filler and recap episodes of anime. The WatchParty server answers
 * `GET /v1/anime/filler?mal=<id>` with `{episodes:{"<absolute nr>":"filler"|"recap"|"canon"}}`
 * (from Jikan, cached there for 7 days). Titles without MAL id or data simply get no badges.
 */
object AnimeFillerRepository {
    private val log = Logger.withTag("AnimeFiller")
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val mutex = Mutex()
    private val requested = mutableSetOf<String>()

    /** meta id -> (season, episode) -> kind. Canon episodes are left out. */
    private val _kinds = MutableStateFlow<Map<String, Map<Pair<Int, Int>, AnimeEpisodeKind>>>(emptyMap())
    val kinds: StateFlow<Map<String, Map<Pair<Int, Int>, AnimeEpisodeKind>>> = _kinds.asStateFlow()

    fun kindOf(metaId: String, season: Int?, episode: Int?): AnimeEpisodeKind? {
        if (season == null || episode == null) return null
        return _kinds.value[metaId]?.get(season to episode)
    }

    suspend fun ensureLoaded(meta: MetaDetails) {
        if (!looksLikeAnime(meta) || meta.videos.isEmpty()) return
        mutex.withLock {
            if (!requested.add(meta.id)) return
        }
        try {
            val malId = AnimeMalIdResolver.resolveMalId(
                imdbId = meta.imdbId ?: meta.id.takeIf { it.startsWith("tt") }?.substringBefore(':'),
                tmdbId = meta.id.removePrefix("tmdb:").substringBefore(':').takeIf { meta.id.startsWith("tmdb:") },
                title = meta.name,
            ) ?: return
            val base = ServerConfigurationRepository.active.value.backendUrl.trim().trimEnd('/')
            if (base.isBlank()) return
            val body = httpGetText("$base/v1/anime/filler?mal=$malId")
            val byAbsolute = parseFillerEpisodes(body)
            if (byAbsolute.isEmpty()) return
            val mapped = mapToSeasonEpisodes(meta.videos, byAbsolute)
            if (mapped.isNotEmpty()) _kinds.update { it + (meta.id to mapped) }
        } catch (cancelled: CancellationException) {
            mutex.withLock { requested.remove(meta.id) }
            throw cancelled
        } catch (error: Throwable) {
            log.d { "filler lookup failed for ${meta.id}: ${error.message}" }
        }
    }

    internal fun looksLikeAnime(meta: MetaDetails): Boolean =
        meta.id.startsWith("kitsu:") || meta.id.startsWith("mal:") || meta.id.startsWith("anilist:") ||
            meta.genres.any { it.equals("Anime", ignoreCase = true) || it.equals("Animation", ignoreCase = true) }

    internal fun parseFillerEpisodes(body: String): Map<Int, AnimeEpisodeKind> {
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return emptyMap()
        val episodes = runCatching { root["episodes"]?.jsonObject }.getOrNull() ?: return emptyMap()
        return episodes.mapNotNull { (number, value) ->
            val kind = when (runCatching { value.jsonPrimitive.content }.getOrNull()?.lowercase()) {
                "filler" -> AnimeEpisodeKind.FILLER
                "recap" -> AnimeEpisodeKind.RECAP
                else -> null
            }
            val absolute = number.toIntOrNull()
            if (kind != null && absolute != null) absolute to kind else null
        }.toMap()
    }

    /**
     * MyAnimeList counts episodes straight through; the apps count per season. Season 0 (specials)
     * is left out; seasons are counted in order.
     */
    internal fun mapToSeasonEpisodes(
        videos: List<MetaVideo>,
        byAbsolute: Map<Int, AnimeEpisodeKind>,
    ): Map<Pair<Int, Int>, AnimeEpisodeKind> {
        val episodes = videos
            .mapNotNull { video ->
                val season = video.season ?: return@mapNotNull null
                val episode = video.episode ?: return@mapNotNull null
                if (season <= 0 || episode <= 0) null else season to episode
            }
            .distinct()
            .sortedWith(compareBy({ it.first }, { it.second }))
        val result = mutableMapOf<Pair<Int, Int>, AnimeEpisodeKind>()
        episodes.forEachIndexed { index, key ->
            byAbsolute[index + 1]?.let { result[key] = it }
        }
        return result
    }
}
