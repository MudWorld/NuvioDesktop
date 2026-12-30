package com.nuvio.app.features.player

import kotlin.math.abs

/**
 * Throttles continuous hardware brightness/volume IPC writes during 60-120 Hz touch drags
 * while keeping the latest target value available immediately for smooth UI rendering.
 */
internal class PlayerHardwareLevelThrottler(
    private val minDelta: Float,
    private val minIntervalMs: Long,
) {
    private var trackedValue: Float? = null
    private var lastCommittedValue: Float? = null
    private var lastCommitEpochMs: Long = Long.MIN_VALUE

    fun reset(currentHardwareValue: Float? = null) {
        val clamped = currentHardwareValue?.takeIf { it.isFinite() }?.coerceIn(0f, 1f)
        trackedValue = clamped
        lastCommittedValue = clamped
        lastCommitEpochMs = Long.MIN_VALUE
    }

    fun currentTrackedValue(): Float? = trackedValue

    fun onUpdate(
        target: Float,
        nowEpochMs: Long,
        force: Boolean = false,
    ): Float? {
        if (!target.isFinite()) return null
        val clamped = target.coerceIn(0f, 1f)
        trackedValue = clamped

        val previousCommitted = lastCommittedValue
        val delta = if (previousCommitted == null) Float.MAX_VALUE else abs(clamped - previousCommitted)
        val elapsedMs = if (lastCommitEpochMs == Long.MIN_VALUE) Long.MAX_VALUE else (nowEpochMs - lastCommitEpochMs)
        val isBoundaryHit = (clamped <= 0.001f || clamped >= 0.999f) && delta > 0.0005f

        val shouldCommit = force ||
            previousCommitted == null ||
            isBoundaryHit ||
            (delta >= minDelta && elapsedMs >= minIntervalMs)

        if (!shouldCommit) return null

        lastCommittedValue = clamped
        lastCommitEpochMs = nowEpochMs
        return clamped
    }

    fun flush(nowEpochMs: Long): Float? {
        val pending = trackedValue ?: return null
        val previousCommitted = lastCommittedValue
        if (previousCommitted != null && abs(pending - previousCommitted) <= 0.0005f) {
            return null
        }
        lastCommittedValue = pending
        lastCommitEpochMs = nowEpochMs
        return pending
    }
}
