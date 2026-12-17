package com.nuvio.app.features.party

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PartySeekBrakeTest {
    private fun PartySeekBrake.seekAndLand(distanceMs: Long) {
        onSeek()
        onSettled(distanceMs)
    }

    @Test
    fun goodSeeksAreNeverHeldBack() {
        val brake = PartySeekBrake()
        repeat(5) { brake.seekAndLand(200L) }
        assertFalse(brake.blocks(distanceMs = 8_000L, sinceSeekMs = 100L))
    }

    @Test
    fun holdsBackAfterTwoSeeksThatMissed() {
        val brake = PartySeekBrake()
        brake.seekAndLand(6_000L)
        assertFalse(brake.blocks(6_000L, 2_600L))
        brake.seekAndLand(7_000L)
        assertTrue(brake.blocks(7_000L, 2_600L))
        assertFalse(brake.blocks(7_000L, 10_000L))
        brake.seekAndLand(7_000L)
        assertTrue(brake.blocks(7_000L, 15_000L))
        assertFalse(brake.blocks(7_000L, 20_000L))
    }

    @Test
    fun aRealJumpStillGoesThrough() {
        val brake = PartySeekBrake()
        repeat(4) { brake.seekAndLand(6_000L) }
        assertFalse(brake.blocks(distanceMs = 60_000L, sinceSeekMs = 100L))
    }

    @Test
    fun oneSeekThatLandsReleasesTheBrake() {
        val brake = PartySeekBrake()
        repeat(3) { brake.seekAndLand(6_000L) }
        brake.seekAndLand(300L)
        assertFalse(brake.blocks(6_000L, 100L))
    }

    @Test
    fun pausedPartiesCountSmallMissesToo() {
        val brake = PartySeekBrake()
        repeat(2) {
            brake.onSeek()
            brake.onSettled(900L, paused = true)
        }
        assertTrue(brake.blocks(900L, 2_600L))
    }

    @Test
    fun checksWithoutASeekDoNotCount() {
        val brake = PartySeekBrake()
        repeat(5) { brake.onSettled(6_000L) }
        assertFalse(brake.blocks(6_000L, 100L))
    }

    @Test
    fun insteadOfSeekingTheSpeedCatchesUp() {
        val playing = PartyPlayback(seq = 1L, memberId = "a", paused = false, positionMs = 0L, rate = 1f, at = 0L)
        assertEquals(PartyCorrection.Nudge(1.05f), PartySync.withoutSeek(1_000L, 7_000L, playing))
        assertEquals(PartyCorrection.Nudge(0.95f), PartySync.withoutSeek(7_000L, 1_000L, playing))
        assertEquals(PartyCorrection.InSync, PartySync.withoutSeek(1_000L, 7_000L, playing.copy(paused = true)))
    }
}
