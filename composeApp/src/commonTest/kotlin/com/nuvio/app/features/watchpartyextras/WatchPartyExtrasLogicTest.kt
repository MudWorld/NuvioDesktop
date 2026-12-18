package com.nuvio.app.features.watchpartyextras

import com.nuvio.app.features.details.AnimeEpisodeKind
import com.nuvio.app.features.details.AnimeFillerRepository
import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.party.isPartyPin
import com.nuvio.app.features.party.isValidPartyCode
import com.nuvio.app.features.party.normalizePartyCode
import com.nuvio.app.features.player.CURRENT_SCRUB_PREVIEW_DEFAULT_VERSION
import com.nuvio.app.features.player.SleepTimerMode
import com.nuvio.app.features.player.WatchPartyPlayerExtras
import com.nuvio.app.features.player.WatchPartyPlayerExtrasState
import com.nuvio.app.features.player.endsAtMinuteOfDay
import com.nuvio.app.features.player.formatMinuteOfDay24h
import com.nuvio.app.features.player.menuValue
import com.nuvio.app.features.player.minutesExpired
import com.nuvio.app.features.player.nextUntriedStream
import com.nuvio.app.features.player.remainingMinutes
import com.nuvio.app.features.player.sourceFailedToStart
import com.nuvio.app.features.remote.RemoteMedia
import com.nuvio.app.features.remote.playbackVideoId
import com.nuvio.app.features.settings.SourceLanguageMode
import com.nuvio.app.features.settings.SourceLanguageOverride
import com.nuvio.app.features.shuffle.RandomTitlePicker
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WatchPartyExtrasLogicTest {

    // --- 14: random movie --------------------------------------------------------------
    private data class Movie(val id: String, val watched: Boolean)

    @Test
    fun randomPickerPrefersUnwatchedAndAvoidsRepeats() {
        val movies = listOf(Movie("a", false), Movie("b", true), Movie("c", false), Movie("a", false))
        val picker = RandomTitlePicker(movies, { it.id }, { it.watched }, Random(7))
        val first = assertNotNull(picker.pick(moreCount = 1))
        assertFalse(first.main.watched)
        val second = assertNotNull(picker.pick(moreCount = 0))
        assertFalse(second.main.watched)
        assertTrue(second.main.id != first.main.id || first.more.isEmpty())
        assertEquals(1, first.more.size)
    }

    @Test
    fun randomPickerHandlesEmptyLibrary() {
        val picker = RandomTitlePicker(emptyList<Movie>(), { it.id }, { it.watched })
        assertTrue(picker.isEmpty)
        assertNull(picker.pick())
    }

    // --- 2: per-title language ---------------------------------------------------------
    @Test
    fun overrideMatchesEpisodeIdsByPrefix() {
        val map = mapOf("tt0944947" to SourceLanguageMode.ENGLISH_ONLY)
        assertEquals(SourceLanguageMode.ENGLISH_ONLY, SourceLanguageOverride.matchOverride(map, "tt0944947"))
        assertEquals(SourceLanguageMode.ENGLISH_ONLY, SourceLanguageOverride.matchOverride(map, "tt0944947:1:2"))
        assertNull(SourceLanguageOverride.matchOverride(map, "tt09449470"))
    }

    @Test
    fun overrideEncodeDecodeRoundTrip() {
        val map = mapOf("tt1" to SourceLanguageMode.GERMAN_ONLY, "tmdb:5" to SourceLanguageMode.ENGLISH_ONLY)
        assertEquals(map, SourceLanguageOverride.decode(SourceLanguageOverride.encode(map)))
        assertEquals(emptyMap(), SourceLanguageOverride.decode("not json"))
        assertEquals(emptyMap(), SourceLanguageOverride.decode(null))
    }

    @Test
    fun toggleClearsWhenBackOnDeviceMode() {
        assertEquals(
            SourceLanguageMode.ENGLISH_ONLY,
            SourceLanguageOverride.toggledMode(SourceLanguageMode.GERMAN_ONLY, SourceLanguageMode.GERMAN_ONLY),
        )
        assertNull(SourceLanguageOverride.toggledMode(SourceLanguageMode.ENGLISH_ONLY, SourceLanguageMode.GERMAN_ONLY))
    }

    // --- 3: silent fallback ------------------------------------------------------------
    @Test
    fun nextUntriedStreamSkipsTriedAndKeyless() {
        val ranked = listOf("a", "", "b", "c")
        assertEquals("b", nextUntriedStream(ranked, setOf("a")) { it.ifBlank { null } })
        assertNull(nextUntriedStream(ranked, setOf("a", "b", "c")) { it.ifBlank { null } })
    }

    @Test
    fun slowSourceOutsideAPartyOnlyCountsWhilePlaying() {
        assertTrue(sourceFailedToStart(0L, isLoading = true, shouldPlay = true, inParty = false, initialLoadCompleted = false))
        assertTrue(sourceFailedToStart(60_000L, isLoading = true, shouldPlay = true, inParty = false, initialLoadCompleted = false))
        assertFalse(sourceFailedToStart(0L, isLoading = true, shouldPlay = false, inParty = false, initialLoadCompleted = false))
        assertFalse(sourceFailedToStart(500L, isLoading = false, shouldPlay = true, inParty = false, initialLoadCompleted = true))
    }

    @Test
    fun partyMemberSwitchesSourceEvenWhileThePartyIsPaused() {
        assertTrue(sourceFailedToStart(0L, isLoading = true, shouldPlay = false, inParty = true, initialLoadCompleted = false))
        assertFalse(sourceFailedToStart(0L, isLoading = false, shouldPlay = false, inParty = true, initialLoadCompleted = true))
    }

    // --- 10 + 17: sleep timer and ends-at ----------------------------------------------
    @Test
    fun sleepTimerMenuValues() {
        assertEquals(SleepTimerMode.Off, SleepTimerMode.fromMenuValue(0, 0L))
        assertEquals(SleepTimerMode.EndOfEpisode, SleepTimerMode.fromMenuValue(1, 0L))
        val timer = SleepTimerMode.fromMenuValue(30, 1_000L)
        assertEquals(30, timer.menuValue())
        assertFalse(timer.minutesExpired(1_000L + 29 * 60_000L))
        assertTrue(timer.minutesExpired(1_000L + 30 * 60_000L))
        assertEquals(30, timer.remainingMinutes(1_000L))
        assertEquals(1, timer.remainingMinutes(1_000L + 29 * 60_000L + 1))
    }

    @Test
    fun endsAtTakesSpeedAndMidnightIntoAccount() {
        // 22:30, 60 min left at 2x -> 23:00
        assertEquals(23 * 60, endsAtMinuteOfDay(0L, 3_600_000L, 2f, 22 * 60 + 30))
        // 23:50 + 30 min -> 00:20
        assertEquals(20, endsAtMinuteOfDay(0L, 1_800_000L, 1f, 23 * 60 + 50))
        assertNull(endsAtMinuteOfDay(0L, 0L, 1f, 0))
        assertEquals("00:20", formatMinuteOfDay24h(20))
        assertEquals("23:05", formatMinuteOfDay24h(23 * 60 + 5))
    }

    // --- 15: room PIN ------------------------------------------------------------------
    @Test
    fun pinKeepsZeroAndOne() {
        assertEquals("0101", normalizePartyCode(" 01-01 "))
        assertTrue(isPartyPin("0101"))
        assertTrue(isValidPartyCode("4821"))
        assertFalse(isPartyPin("482"))
        assertFalse(isPartyPin("ABCD"))
    }

    // --- 7: filler ---------------------------------------------------------------------
    @Test
    fun fillerParsingAndSeasonMapping() {
        val parsed = AnimeFillerRepository.parseFillerEpisodes(
            """{"episodes":{"2":"filler","3":"canon","4":"recap","x":"filler"}}""",
        )
        assertEquals(mapOf(2 to AnimeEpisodeKind.FILLER, 4 to AnimeEpisodeKind.RECAP), parsed)
        val videos = listOf(
            MetaVideo(id = "s0", title = "special", season = 0, episode = 1),
            MetaVideo(id = "a", title = "1", season = 1, episode = 1),
            MetaVideo(id = "b", title = "2", season = 1, episode = 2),
            MetaVideo(id = "c", title = "3", season = 2, episode = 1),
            MetaVideo(id = "d", title = "4", season = 2, episode = 2),
        )
        assertEquals(
            mapOf((1 to 2) to AnimeEpisodeKind.FILLER, (2 to 2) to AnimeEpisodeKind.RECAP),
            AnimeFillerRepository.mapToSeasonEpisodes(videos, parsed),
        )
        assertEquals(emptyMap(), AnimeFillerRepository.parseFillerEpisodes("oops"))
    }

    // --- 21: remote --------------------------------------------------------------------
    @Test
    fun remotePlaybackVideoId() {
        assertEquals("tt1:2:3", RemoteMedia(type = "series", id = "tt1", season = 2, episode = 3).playbackVideoId())
        assertEquals("tt9", RemoteMedia(type = "movie", id = "tt9").playbackVideoId())
    }

    // --- 20: scrub preview defaults & migration ----------------------------------------
    @Test
    fun scrubPreviewIsEnabledByDefaultAndMigratesLegacyFalseOnce() {
        assertTrue(WatchPartyPlayerExtrasState().scrubPreviewEnabled)
        assertEquals(CURRENT_SCRUB_PREVIEW_DEFAULT_VERSION, WatchPartyPlayerExtrasState().scrubPreviewDefaultVersion)

        val (migrated, didMigrate) = WatchPartyPlayerExtras.decodeAndMigrate(
            """{"scrubPreviewEnabled":false,"nightModeEnabled":true}""",
        )
        assertTrue(didMigrate)
        assertTrue(migrated.scrubPreviewEnabled)
        assertTrue(migrated.nightModeEnabled)
        assertEquals(CURRENT_SCRUB_PREVIEW_DEFAULT_VERSION, migrated.scrubPreviewDefaultVersion)

        val (keptOff, didMigrateAgain) = WatchPartyPlayerExtras.decodeAndMigrate(
            """{"scrubPreviewEnabled":false,"scrubPreviewDefaultVersion":$CURRENT_SCRUB_PREVIEW_DEFAULT_VERSION}""",
        )
        assertFalse(didMigrateAgain)
        assertFalse(keptOff.scrubPreviewEnabled)
    }
}
