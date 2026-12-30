package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PlayerHardwareLevelThrottlerTest {
    @Test
    fun throttlesHighFrequencyUpdatesAndFlushesFinalExactValueOnRelease() {
        val throttler = PlayerHardwareLevelThrottler(minDelta = 0.02f, minIntervalMs = 45L)
        throttler.reset(0.50f)

        // Small immediate move within 10ms should not hammer hardware IPC.
        assertNull(throttler.onUpdate(target = 0.51f, nowEpochMs = 1_000L))
        assertEquals(0.51f, throttler.currentTrackedValue())

        // Larger move but still under minIntervalMs after a commit: first commit passes because lastCommitEpochMs == MIN_VALUE.
        assertEquals(0.54f, throttler.onUpdate(target = 0.54f, nowEpochMs = 1_010L))

        // Rapid 120 Hz frames within 45 ms window are coalesced.
        assertNull(throttler.onUpdate(target = 0.57f, nowEpochMs = 1_020L))
        assertNull(throttler.onUpdate(target = 0.61f, nowEpochMs = 1_035L))
        assertEquals(0.61f, throttler.currentTrackedValue())

        // Once 45 ms passed and delta >= 0.02, commit proceeds.
        assertEquals(0.63f, throttler.onUpdate(target = 0.63f, nowEpochMs = 1_060L))

        // Tiny move at the end of a drag is skipped during drag, then committed on flush().
        assertNull(throttler.onUpdate(target = 0.645f, nowEpochMs = 1_070L))
        assertEquals(0.645f, throttler.flush(nowEpochMs = 1_075L))
        assertNull(throttler.flush(nowEpochMs = 1_080L))
    }

    @Test
    fun commitsEndpointsImmediatelyAndHonorsForcedUpdates() {
        val throttler = PlayerHardwareLevelThrottler(minDelta = 0.02f, minIntervalMs = 45L)
        throttler.reset(0.05f)
        assertEquals(0.02f, throttler.onUpdate(target = 0.02f, nowEpochMs = 2_000L))

        // Hitting mute (0f) commits immediately even inside the 45 ms window.
        assertEquals(0f, throttler.onUpdate(target = 0f, nowEpochMs = 2_005L))
        // Repeated 0f does not re-commit.
        assertNull(throttler.onUpdate(target = 0f, nowEpochMs = 2_010L))

        // Forced discrete keyboard step commits immediately regardless of interval/delta.
        assertEquals(0.0625f, throttler.onUpdate(target = 0.0625f, nowEpochMs = 2_015L, force = true))
        assertEquals(1f, throttler.onUpdate(target = 1.5f, nowEpochMs = 2_020L))
    }
}
