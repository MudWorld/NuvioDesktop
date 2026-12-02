package com.nuvio.app.features.tmdb

import co.touchlab.kermit.Logger
import com.nuvio.app.features.addons.httpGetText
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.streams.StreamLinkCacheStorage
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * WatchParty: titles in the TMDB language (German) everywhere a catalog row is shown — home, catalog pages, search.
 *
 * Add-on catalogs (Cinemeta, Nuvio catalog) only know English titles, while the details page already shows TMDB's
 * German texts. Each title is looked up once on TMDB (/find by IMDb id, or /movie|tv by TMDB id) and kept in a
 * per-profile cache, so after the first visit a row costs no extra request. Searching also asks TMDB's German
 * search, so "Die Eiskönigin" finds "Frozen" although the add-on only knows the English name.
 */
object LocalizedTitles {
    private val log = Logger.withTag("LocalizedTitles")
    private val json = Json { ignoreUnknownKeys = true }
    private const val CACHE_KEY = "watchparty_localized_titles_v1"
    private const val MAX_CACHE = 6000
    private val mutex = Mutex()
    private val requests = Semaphore(16)
    private var cache: MutableMap<String, String>? = null
    private var cacheLanguage: String? = null

    fun clearCache() {
        cache = null
        cacheLanguage = null
    }

    private fun settingsOrNull(): TmdbSettings? {
        val settings = TmdbSettingsRepository.snapshot()
        val language = settings.language.trim()
        if (!settings.enabled || settings.apiKey.isBlank() || language.isBlank() || language.startsWith("en", ignoreCase = true)) {
            return null
        }
        return settings
    }

    private fun lookupKey(item: MetaPreview): String? {
        val id = item.id.trim()
        val type = if (item.type.equals("movie", ignoreCase = true)) "movie" else "tv"
        return when {
            id.startsWith("tt") && id.length > 2 -> "$type:${id.substringBefore(':')}"
            id.startsWith("tmdb:", ignoreCase = true) -> id.substringAfter(':').substringBefore(':').toIntOrNull()?.let { "$type:tmdb:$it" }
            else -> null
        }
    }

    private fun loadCache(language: String): MutableMap<String, String> {
        if (cacheLanguage == language) {
            cache?.let { return it }
        }
        val raw = runCatching { StreamLinkCacheStorage.loadEntry("${CACHE_KEY}_$language") }.getOrNull()
        val map = raw?.let { runCatching { json.decodeFromString<Map<String, String>>(it) }.getOrNull() }.orEmpty().toMutableMap()
        cache = map
        cacheLanguage = language
        return map
    }

    private fun saveCache(language: String, map: Map<String, String>) {
        val trimmed = if (map.size > MAX_CACHE) map.entries.toList().takeLast(MAX_CACHE).associate { it.key to it.value } else map
        runCatching { StreamLinkCacheStorage.saveEntry("${CACHE_KEY}_$language", json.encodeToString(trimmed)) }
    }

    /** The same items with their names in the TMDB language; items TMDB does not know keep their name. */
    suspend fun localize(items: List<MetaPreview>): List<MetaPreview> {
        val settings = settingsOrNull() ?: return items
        if (items.isEmpty()) return items
        val language = normalizeTmdbLanguage(settings.language)
        val known = mutex.withLock { loadCache(language).toMap() }
        val missing = items.mapNotNull(::lookupKey).distinct().filter { it !in known }
        val fetched = if (missing.isEmpty()) emptyMap() else coroutineScope {
            missing.map { key -> async { requests.withPermit { key to fetchTitle(key, settings.apiKey, language) } } }
                .awaitAll()
                .mapNotNull { (key, title) -> title?.let { key to it } }
                .toMap()
        }
        if (fetched.isNotEmpty()) {
            mutex.withLock {
                val map = loadCache(language)
                map.putAll(fetched)
                saveCache(language, map)
            }
        }
        val all = known + fetched
        return items.map { item ->
            val title = lookupKey(item)?.let(all::get)
            if (title.isNullOrBlank() || title == item.name) item else item.copy(name = title)
        }
    }

    private suspend fun fetchTitle(key: String, apiKey: String, language: String): String? {
        val type = key.substringBefore(':')
        val id = key.substringAfter(':')
        return runCatching {
            if (id.startsWith("tmdb:")) {
                val tmdbId = id.removePrefix("tmdb:")
                val body = json.decodeFromString<TitleResult>(
                    httpGetText(buildTmdbUrl("$type/$tmdbId", apiKey, mapOf("language" to language))),
                )
                body.title ?: body.name
            } else {
                val body = json.decodeFromString<FindResult>(
                    httpGetText(buildTmdbUrl("find/$id", apiKey, mapOf("external_source" to "imdb_id", "language" to language))),
                )
                val hit = if (type == "movie") body.movies.firstOrNull() ?: body.tv.firstOrNull()
                else body.tv.firstOrNull() ?: body.movies.firstOrNull()
                hit?.title ?: hit?.name
            }
        }.onFailure { log.d { "no localized title for $key: ${it.message}" } }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
    }

    /**
     * Results of TMDB's search in the TMDB language for an add-on search request ("movie" or "series"), as previews
     * with IMDb ids where TMDB has one, so they open the same details page and streams as add-on results.
     */
    suspend fun search(query: String, type: String): List<MetaPreview> {
        val settings = settingsOrNull() ?: return emptyList()
        val q = query.trim().takeIf { it.length >= 2 } ?: return emptyList()
        val language = normalizeTmdbLanguage(settings.language)
        val tmdbType = when (type.lowercase()) { "movie" -> "movie"; "series", "tv" -> "tv"; else -> return emptyList() }
        val results = runCatching {
            json.decodeFromString<SearchResult>(
                httpGetText(buildTmdbUrl("search/$tmdbType", settings.apiKey, mapOf("query" to q, "language" to language, "include_adult" to "false"))),
            ).results
        }.onFailure { log.d { "search failed: ${it.message}" } }.getOrNull().orEmpty().take(12)
        val previews = coroutineScope {
            results.map { r ->
                async {
                    requests.withPermit {
                        val imdb = runCatching {
                            json.decodeFromString<ExternalIds>(
                                httpGetText(buildTmdbUrl("$tmdbType/${r.id}/external_ids", settings.apiKey)),
                            ).imdbId
                        }.getOrNull()?.takeIf { it.startsWith("tt") }
                        val title = (r.title ?: r.name)?.trim().orEmpty()
                        if (title.isEmpty()) null else MetaPreview(
                            id = imdb ?: "tmdb:${r.id}",
                            type = if (tmdbType == "movie") "movie" else "series",
                            name = title,
                            poster = r.posterPath?.let { "https://image.tmdb.org/t/p/w500$it" },
                            banner = r.backdropPath?.let { "https://image.tmdb.org/t/p/w1280$it" },
                            description = r.overview?.takeIf { it.isNotBlank() },
                            releaseInfo = (r.releaseDate ?: r.firstAirDate)?.take(4)?.takeIf { it.length == 4 },
                            popularity = r.popularity,
                        )
                    }
                }
            }.awaitAll().filterNotNull()
        }
        // remember these names too, so the add-on's own (English) hits for the same titles show in German
        mutex.withLock {
            val map = loadCache(language)
            previews.forEach { p -> lookupKey(p)?.let { map[it] = p.name } }
            saveCache(language, map)
        }
        return previews
    }

    @Serializable
    private data class TitleResult(val title: String? = null, val name: String? = null)

    @Serializable
    private data class FindResult(
        @SerialName("movie_results") val movies: List<TitleResult> = emptyList(),
        @SerialName("tv_results") val tv: List<TitleResult> = emptyList(),
    )

    @Serializable
    private data class SearchItem(
        val id: Int,
        val title: String? = null,
        val name: String? = null,
        val overview: String? = null,
        @SerialName("poster_path") val posterPath: String? = null,
        @SerialName("backdrop_path") val backdropPath: String? = null,
        @SerialName("release_date") val releaseDate: String? = null,
        @SerialName("first_air_date") val firstAirDate: String? = null,
        val popularity: Double? = null,
    )

    @Serializable
    private data class SearchResult(val results: List<SearchItem> = emptyList())

    @Serializable
    private data class ExternalIds(@SerialName("imdb_id") val imdbId: String? = null)
}
