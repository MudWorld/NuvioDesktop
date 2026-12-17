package com.nuvio.app.features.party

/**
 * Stops the sync from repeating the same second forever: if a player keeps landing off target
 * (coarse seeking, slow source), the sync pauses before it seeks again and lets the speed nudge help.
 */
internal class PartySeekBrake {
    private var misses = 0
    private var pending = false

    fun onSeek() {
        pending = true
    }

    /** The first position check after a seek has settled. */
    fun onSettled(distanceMs: Long, paused: Boolean = false) {
        if (!pending) return
        pending = false
        val tolerance = if (paused) PartySync.PAUSED_TOLERANCE_MS else PartySync.SEEK_THRESHOLD_MS
        misses = if (distanceMs > tolerance) misses + 1 else 0
    }

    fun blocks(distanceMs: Long, sinceSeekMs: Long): Boolean {
        if (misses < MAX_MISSES || distanceMs > MAX_HELD_DISTANCE_MS) return false
        return sinceSeekMs < FIRST_PAUSE_MS shl (misses - MAX_MISSES).coerceAtMost(2)
    }

    private companion object {
        const val MAX_MISSES = 2
        const val FIRST_PAUSE_MS = 10_000L
        const val MAX_HELD_DISTANCE_MS = 15_000L
    }
}
