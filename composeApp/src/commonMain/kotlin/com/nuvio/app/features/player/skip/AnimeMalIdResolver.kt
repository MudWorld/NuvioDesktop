package com.nuvio.app.features.player.skip

import com.nuvio.app.features.addons.httpGetText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

internal data class ResolvedAnimeIds(
    val malId: String?,
    val anilistId: String?,
)

internal object AnimeMalIdResolver {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val cacheMutex = Mutex()
    private val cache = HashMap<String, ResolvedAnimeIds?>()

    suspend fun resolveMalId(
        imdbId: String?,
        tmdbId: String? = null,
        title: String? = null,
        season: Int? = null,
    ): String? = resolveIds(
        imdbId = imdbId,
        tmdbId = tmdbId,
        title = title,
        season = season,
    )?.malId

    suspend fun resolveIds(
        imdbId: String?,
        tmdbId: String? = null,
        title: String? = null,
        season: Int? = null,
    ): ResolvedAnimeIds? {
        val cleanImdb = imdbId?.trim()?.takeIf { it.startsWith("tt", ignoreCase = true) }
        val cleanTmdb = tmdbId?.trim()?.takeIf { it.all(Char::isDigit) && it.isNotEmpty() }
        val cleanTitle = title?.trim()?.takeIf { it.isNotEmpty() }
        val cacheKey = "${cleanImdb.orEmpty()}|${cleanTmdb.orEmpty()}|${season ?: -1}|${cleanTitle?.lowercase().orEmpty()}"
        if (cleanImdb == null && cleanTmdb == null && cleanTitle == null) return null

        cacheMutex.withLock {
            if (cache.containsKey(cacheKey)) return cache[cacheKey]
        }

        val resolved = resolveUncached(
            imdbId = cleanImdb,
            tmdbId = cleanTmdb,
            title = cleanTitle,
            season = season,
        )

        cacheMutex.withLock {
            if (cache.size >= 512) cache.clear()
            cache[cacheKey] = resolved
        }
        return resolved
    }

    private suspend fun resolveUncached(
        imdbId: String?,
        tmdbId: String?,
        title: String?,
        season: Int?,
    ): ResolvedAnimeIds? {
        val armResult = (if (imdbId != null) {
            fetchArm("https://arm.haglund.dev/api/v2/imdb?id=$imdbId", season)
        } else {
            null
        }) ?: (if (tmdbId != null) {
            fetchArm("https://arm.haglund.dev/api/v2/themoviedb?id=$tmdbId", season)
        } else {
            null
        })
        if (armResult != null) {
            if (armResult.malId != null || title == null) return armResult
            return armResult.copy(malId = fetchJikan(title, season))
        }
        if (title != null) {
            fetchJikan(title, season)?.let { return ResolvedAnimeIds(malId = it, anilistId = null) }
        }
        return null
    }

    private suspend fun fetchArm(url: String, season: Int?): ResolvedAnimeIds? {
        return try {
            val body = httpGetText(url)
            parseArmIds(body, season)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun fetchJikan(title: String, season: Int?): String? {
        val encoded = percentEncodeQuery(title)
        val url = "https://api.jikan.moe/v4/anime?q=$encoded&type=tv&limit=5"
        return try {
            val body = httpGetText(url)
            parseJikanMalId(body, title, season)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    internal fun parseArmMalId(jsonText: String, season: Int?): String? =
        parseArmIds(jsonText, season)?.malId

    internal fun parseArmIds(jsonText: String, season: Int?): ResolvedAnimeIds? {
        val array = runCatching { json.parseToJsonElement(jsonText).jsonArray }.getOrNull() ?: return null
        data class Entry(
            val malId: Int?,
            val anilistId: Int?,
            val media: String,
            val tmdbSeason: Int?,
            val tvdbSeason: Int?,
        )
        val entries = array.mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val mal = obj["myanimelist"]?.jsonPrimitive?.intOrNull
            val anilist = obj["anilist"]?.jsonPrimitive?.intOrNull
            if (mal == null && anilist == null) return@mapNotNull null
            Entry(
                malId = mal,
                anilistId = anilist,
                media = obj["media"]?.jsonPrimitive?.content.orEmpty(),
                tmdbSeason = obj["themoviedb-season"]?.jsonPrimitive?.intOrNull,
                tvdbSeason = obj["thetvdb-season"]?.jsonPrimitive?.intOrNull,
            )
        }
        if (entries.isEmpty()) return null
        val targetSeason = season ?: 1
        val best = entries.firstOrNull {
            it.media.equals("TV", ignoreCase = true) &&
                (it.tmdbSeason == targetSeason || it.tvdbSeason == targetSeason)
        }
            ?: entries.firstOrNull { it.tmdbSeason == targetSeason || it.tvdbSeason == targetSeason }
            ?: entries.firstOrNull {
                it.media.equals("TV", ignoreCase = true) &&
                    (it.tmdbSeason == 1 || it.tvdbSeason == 1)
            }
            ?: entries.firstOrNull { it.media.equals("TV", ignoreCase = true) }
            ?: entries.first()
        return ResolvedAnimeIds(
            malId = best.malId?.toString(),
            anilistId = best.anilistId?.toString(),
        )
    }

    internal fun parseJikanMalId(jsonText: String, title: String?, season: Int?): String? {
        val root = runCatching { json.parseToJsonElement(jsonText).jsonObject }.getOrNull() ?: return null
        val data = root["data"]?.jsonArray ?: return null
        if (data.isEmpty()) return null

        val normTarget = normalizeTitle(title.orEmpty())
        val seasonNeedles = if (season != null && season > 1) {
            listOf("season $season", "staffel $season", "${season}nd season", "${season}rd season", "${season}th season")
        } else {
            emptyList()
        }

        var bestId: Int? = null
        var bestScore = Int.MIN_VALUE
        for (elem in data) {
            val obj = elem as? JsonObject ?: continue
            val malId = obj["mal_id"]?.jsonPrimitive?.intOrNull ?: continue
            val candidates = listOfNotNull(
                obj["title"]?.jsonPrimitive?.content,
                obj["title_english"]?.jsonPrimitive?.content,
            )
            var score = 0
            for (candidate in candidates) {
                val normCand = normalizeTitle(candidate)
                if (normCand == normTarget) score = maxOf(score, 100)
                else if (normTarget.isNotEmpty() && normCand.contains(normTarget)) score = maxOf(score, 50)
                val lower = candidate.lowercase()
                if (seasonNeedles.any { lower.contains(it) }) score += 30
            }
            if (score > bestScore) {
                bestScore = score
                bestId = malId
            }
        }
        return bestId?.toString()
    }

    private fun normalizeTitle(value: String): String =
        value.lowercase().replace(Regex("[^a-z0-9]+"), " ").trim()

    private fun percentEncodeQuery(value: String): String {
        val bytes = value.encodeToByteArray()
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val c = b.toInt() and 0xFF
            when {
                c in 'a'.code..'z'.code || c in 'A'.code..'Z'.code || c in '0'.code..'9'.code ||
                    c == '-'.code || c == '_'.code || c == '.'.code -> sb.append(c.toChar())
                c == ' '.code -> sb.append("%20")
                else -> {
                    sb.append('%')
                    val hex = c.toString(16).uppercase()
                    if (hex.length == 1) sb.append('0')
                    sb.append(hex)
                }
            }
        }
        return sb.toString()
    }
}
