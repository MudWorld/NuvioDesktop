package com.nuvio.app.features.updater

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class WhatsNewTest {
    private val notes = (1..5).map { PatchNotes(id = it, added = listOf("n$it")) }

    private fun ids(lastSeen: Int?) = WhatsNew.unseen(notes, lastSeen).map { it.id }

    @Test
    fun theFirstStartShowsOnlyTheNewestPatch() = assertEquals(listOf(5), ids(null))

    @Test
    fun aSeenPatchIsNotShownAgain() = assertEquals(emptyList(), ids(5))

    @Test
    fun skippedPatchesAreShownTooButNotEndlessly() {
        assertEquals(listOf(5, 4), ids(3))
        assertEquals(listOf(5, 4, 3), ids(0))
    }

    @Test
    fun everyPatchHasItsOwnIdAndSomethingToSay() {
        val all = WhatsNewNotes.all
        assertEquals(all.size, all.map { it.id }.toSet().size)
        assertEquals(all.sortedByDescending { it.id }, all)
        assertTrue(all.all { it.added.isNotEmpty() || it.fixed.isNotEmpty() })
    }
}
