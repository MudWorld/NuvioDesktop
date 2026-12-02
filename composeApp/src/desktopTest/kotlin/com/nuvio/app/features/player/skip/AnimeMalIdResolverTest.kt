package com.nuvio.app.features.player.skip

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class AnimeMalIdResolverTest {
    @Test
    fun resolvesTmdbLookup() {
        val lookup = resolveSkipIntervalLookup(
            videoId = "tmdb:30983:1:70",
            season = null,
            episode = null,
        )
        val tmdb = assertIs<SkipIntervalLookup.Tmdb>(lookup)
        assertEquals("30983", tmdb.tmdbId)
        assertEquals(1, tmdb.season)
        assertEquals(70, tmdb.episode)
    }

    @Test
    fun parsesArmTvEntryMatchingSeason() {
        val armJson = """
            [
              {"myanimelist": 16498, "media": "TV", "themoviedb-season": 1, "thetvdb-season": 1},
              {"myanimelist": 25777, "media": "TV", "themoviedb-season": 2, "thetvdb-season": 2},
              {"myanimelist": 99999, "media": "MOVIE", "themoviedb-season": 0, "thetvdb-season": 0}
            ]
        """.trimIndent()
        assertEquals("16498", AnimeMalIdResolver.parseArmMalId(armJson, 1))
        assertEquals("25777", AnimeMalIdResolver.parseArmMalId(armJson, 2))
    }

    @Test
    fun parsesJikanBestTitleMatch() {
        val jikanJson = """
            {
              "data": [
                {"mal_id": 100, "title": "Other Anime"},
                {"mal_id": 235, "title": "Meitantei Conan", "title_english": "Case Closed"}
              ]
            }
        """.trimIndent()
        assertEquals("235", AnimeMalIdResolver.parseJikanMalId(jikanJson, "Case Closed", 1))
    }
}
