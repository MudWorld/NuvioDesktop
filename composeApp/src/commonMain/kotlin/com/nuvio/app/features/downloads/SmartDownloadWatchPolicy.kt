package com.nuvio.app.features.downloads

internal const val SMART_DOWNLOAD_MIN_DURATION_MS = 180_000L
internal const val SMART_DOWNLOAD_MIN_ACTIVE_WATCH_MS = 60_000L
internal const val SMART_DOWNLOAD_COMPLETION_PERCENT = 92
internal const val SMART_DOWNLOAD_ENDED_MIN_PERCENT = 85
internal const val SMART_DOWNLOAD_MIN_RUNTIME_RATIO_PERCENT = 50

/**
 * Guards Smart Downloads against falsely marking an offline episode as finished (and deleting it)
 * when playback was started and aborted early, when mpv transiently reports a tiny or single-segment
 * probe duration for fragmented MP4/TS files, or when switching episodes with a stale snapshot.
 */
internal fun shouldMarkDownloadedEpisodeWatched(
    smartDownloadsEnabled: Boolean,
    isEpisode: Boolean,
    isLocalPlayback: Boolean,
    snapshotMatchesActivePlayback: Boolean,
    isLoading: Boolean,
    isEnded: Boolean,
    positionMs: Long,
    durationMs: Long,
    expectedRuntimeMinutes: Int?,
    activeWatchedMs: Long,
): Boolean {
    if (!smartDownloadsEnabled) return false
    if (!isEpisode) return false
    if (!isLocalPlayback) return false
    if (!snapshotMatchesActivePlayback) return false
    if (isLoading) return false
    if (durationMs < SMART_DOWNLOAD_MIN_DURATION_MS) return false
    if (positionMs <= 0L) return false
    if (activeWatchedMs < SMART_DOWNLOAD_MIN_ACTIVE_WATCH_MS) return false

    if (expectedRuntimeMinutes != null && expectedRuntimeMinutes >= 5) {
        val minExpectedDurationMs = expectedRuntimeMinutes.toLong() * 60_000L *
            SMART_DOWNLOAD_MIN_RUNTIME_RATIO_PERCENT / 100L
        if (durationMs < minExpectedDurationMs) return false
    }

    val completionThresholdMs = durationMs * SMART_DOWNLOAD_COMPLETION_PERCENT / 100L
    if (positionMs >= completionThresholdMs) return true

    val endedThresholdMs = durationMs * SMART_DOWNLOAD_ENDED_MIN_PERCENT / 100L
    return isEnded && positionMs >= endedThresholdMs
}
