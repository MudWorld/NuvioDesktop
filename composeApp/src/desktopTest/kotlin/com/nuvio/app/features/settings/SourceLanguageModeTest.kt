package com.nuvio.app.features.settings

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
}
