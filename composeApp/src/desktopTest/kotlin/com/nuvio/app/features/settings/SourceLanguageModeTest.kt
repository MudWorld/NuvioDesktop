package com.nuvio.app.features.settings

import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.StreamLanguageClassifier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SourceLanguageModeTest {
    @Test
    fun matchesScraperFiltersByContentLanguage() {
        assertTrue(SourceLanguageMode.GERMAN_ONLY.matchesScraper(listOf("de")))
        assertFalse(SourceLanguageMode.GERMAN_ONLY.matchesScraper(listOf("en")))
        assertTrue(SourceLanguageMode.GERMAN_ONLY.matchesScraper(emptyList()))

        assertTrue(SourceLanguageMode.ENGLISH_ONLY.matchesScraper(listOf("en")))
        assertTrue(SourceLanguageMode.ENGLISH_ONLY.matchesScraper(listOf("en", "hi")))
        assertFalse(SourceLanguageMode.ENGLISH_ONLY.matchesScraper(listOf("de")))
        assertFalse(SourceLanguageMode.ENGLISH_ONLY.matchesScraper(emptyList()))

        assertTrue(SourceLanguageMode.BOTH.matchesScraper(listOf("de")))
        assertTrue(SourceLanguageMode.BOTH.matchesScraper(listOf("en")))
        assertTrue(SourceLanguageMode.BOTH.matchesScraper(emptyList()))
    }

    @Test
    fun defaultForAppLanguageFollowsAppChoice() {
        assertEquals(
            SourceLanguageMode.ENGLISH_ONLY,
            SourceLanguageMode.defaultForAppLanguage(AppLanguage.ENGLISH),
        )
        assertEquals(
            SourceLanguageMode.GERMAN_ONLY,
            SourceLanguageMode.defaultForAppLanguage(AppLanguage.GERMAN),
        )
    }

    @Test
    fun fromCodeOrNullParsesStoredValues() {
        assertEquals(SourceLanguageMode.GERMAN_ONLY, SourceLanguageMode.fromCodeOrNull("de"))
        assertEquals(SourceLanguageMode.ENGLISH_ONLY, SourceLanguageMode.fromCodeOrNull("EN"))
        assertEquals(SourceLanguageMode.BOTH, SourceLanguageMode.fromCodeOrNull("both"))
        assertEquals(null, SourceLanguageMode.fromCodeOrNull("fr"))
    }

    @Test
    fun strictGermanAndEnglishStreamFilterBlocksForeignOnlyStreams() {
        fun stream(name: String, title: String) = StreamItem(
            name = name,
            title = title,
            url = "https://example.invalid/video.mkv",
            addonName = "Test",
            addonId = "test",
        )

        val russian = stream("Release", "Brand New Day 1080p Russian Audio")
        val hindiOnly = stream("Release", "Movie 1080p Hindi Dubbed")
        val spanishOnly = stream("Release", "Serie S01E01 Spanish Audio")
        val frenchOnly = stream("Release", "Film VF French 1080p")
        val dualAudio = stream("4KHDHub", "The Hobbit [Hindi DD 2.0 + English TrueHD 7.1]")
        val multiAudio = stream("CinemaCity | 1080p | Multi-Audio", "The Matrix")
        val germanOnly = stream("Aniworld · Deutsch · voe.sx", "Deutsch")

        for (foreign in listOf(russian, hindiOnly, spanishOnly, frenchOnly)) {
            assertFalse(StreamLanguageClassifier.isGermanOrEnglishAllowed(foreign, SourceLanguageMode.GERMAN_ONLY))
            assertFalse(StreamLanguageClassifier.isGermanOrEnglishAllowed(foreign, SourceLanguageMode.ENGLISH_ONLY))
            assertFalse(StreamLanguageClassifier.isGermanOrEnglishAllowed(foreign, SourceLanguageMode.BOTH))
        }

        assertTrue(StreamLanguageClassifier.isGermanOrEnglishAllowed(dualAudio, SourceLanguageMode.ENGLISH_ONLY))
        assertTrue(StreamLanguageClassifier.isGermanOrEnglishAllowed(dualAudio, SourceLanguageMode.BOTH))

        assertTrue(StreamLanguageClassifier.isGermanOrEnglishAllowed(multiAudio, SourceLanguageMode.ENGLISH_ONLY))
        assertTrue(StreamLanguageClassifier.isGermanOrEnglishAllowed(multiAudio, SourceLanguageMode.BOTH))

        assertFalse(StreamLanguageClassifier.isGermanOrEnglishAllowed(germanOnly, SourceLanguageMode.ENGLISH_ONLY))
        assertTrue(StreamLanguageClassifier.isGermanOrEnglishAllowed(germanOnly, SourceLanguageMode.GERMAN_ONLY))
        assertTrue(StreamLanguageClassifier.isGermanOrEnglishAllowed(germanOnly, SourceLanguageMode.BOTH))
    }
}
