package com.nuvio.app.features.player.skip

import kotlin.test.Test
import kotlin.test.assertEquals

class SkipButtonLabelTest {
    @Test
    fun mapsAllIntroOutroRecapAndCreditsTypesConsistently() {
        for (intro in listOf("intro", "op", "opening", "mixed-op", " Opening ")) {
            assertEquals(SkipButtonLabelKind.INTRO, resolveSkipButtonLabelKind(intro, skipsToPostCredits = false))
            assertEquals(SkipButtonLabelKind.INTRO, resolveSkipButtonLabelKind(intro, skipsToPostCredits = true))
        }

        assertEquals(SkipButtonLabelKind.RECAP, resolveSkipButtonLabelKind("recap", skipsToPostCredits = false))
        assertEquals(SkipButtonLabelKind.RECAP, resolveSkipButtonLabelKind(" RECAP ", skipsToPostCredits = true))

        for (outro in listOf("outro", "ed", "ending", "mixed-ed", "credits", " Ending ")) {
            assertEquals(SkipButtonLabelKind.OUTRO, resolveSkipButtonLabelKind(outro, skipsToPostCredits = false))
            assertEquals(SkipButtonLabelKind.TO_POST_CREDITS, resolveSkipButtonLabelKind(outro, skipsToPostCredits = true))
        }

        assertEquals(SkipButtonLabelKind.MOVIE_CREDITS, resolveSkipButtonLabelKind("movie-credits", skipsToPostCredits = false))
        assertEquals(SkipButtonLabelKind.TO_POST_CREDITS, resolveSkipButtonLabelKind("movie-credits", skipsToPostCredits = true))

        assertEquals(SkipButtonLabelKind.GENERIC, resolveSkipButtonLabelKind(null, skipsToPostCredits = false))
        assertEquals(SkipButtonLabelKind.GENERIC, resolveSkipButtonLabelKind("other", skipsToPostCredits = true))
    }
}
