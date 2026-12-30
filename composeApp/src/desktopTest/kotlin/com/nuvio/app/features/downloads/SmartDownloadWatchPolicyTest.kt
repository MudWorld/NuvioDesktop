package com.nuvio.app.features.downloads

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SmartDownloadWatchPolicyTest {
    @Test
    fun blocksTinyOrFragmentProbeDurationsOnStartup() {
        // Reproduces mpv reporting 1..9ms or a single 4s fMP4/TS fragment on playback start.
        assertFalse(
            shouldMarkDownloadedEpisodeWatched(
                smartDownloadsEnabled = true,
                isEpisode = true,
                isLocalPlayback = true,
                snapshotMatchesActivePlayback = true,
                isLoading = false,
                isEnded = false,
                positionMs = 0L,
                durationMs = 1L,
                expectedRuntimeMinutes = 45,
                activeWatchedMs = 120_000L,
            ),
        )
        assertFalse(
            shouldMarkDownloadedEpisodeWatched(
                smartDownloadsEnabled = true,
                isEpisode = true,
                isLocalPlayback = true,
                snapshotMatchesActivePlayback = true,
                isLoading = false,
                isEnded = false,
                positionMs = 3_900L,
                durationMs = 4_000L,
                expectedRuntimeMinutes = 45,
                activeWatchedMs = 120_000L,
            ),
        )
        // Truncated 5-minute probed duration on a 45-minute episode must not pass.
        assertFalse(
            shouldMarkDownloadedEpisodeWatched(
                smartDownloadsEnabled = true,
                isEpisode = true,
                isLocalPlayback = true,
                snapshotMatchesActivePlayback = true,
                isLoading = false,
                isEnded = false,
                positionMs = 290_000L,
                durationMs = 300_000L,
                expectedRuntimeMinutes = 45,
                activeWatchedMs = 120_000L,
            ),
        )
    }

    @Test
    fun blocksAbortedEarlyPlaybackStaleSnapshotsMoviesAndDisabledSetting() {
        // Started offline and aborted after 20 seconds (even if position was near end from prior progress).
        assertFalse(
            shouldMarkDownloadedEpisodeWatched(
                smartDownloadsEnabled = true,
                isEpisode = true,
                isLocalPlayback = true,
                snapshotMatchesActivePlayback = true,
                isLoading = false,
                isEnded = false,
                positionMs = 2_600_000L,
                durationMs = 2_700_000L,
                expectedRuntimeMinutes = 45,
                activeWatchedMs = 20_000L,
            ),
        )
        // Stale snapshot from previous episode during switch.
        assertFalse(
            shouldMarkDownloadedEpisodeWatched(
                smartDownloadsEnabled = true,
                isEpisode = true,
                isLocalPlayback = true,
                snapshotMatchesActivePlayback = false,
                isLoading = false,
                isEnded = false,
                positionMs = 2_600_000L,
                durationMs = 2_700_000L,
                expectedRuntimeMinutes = 45,
                activeWatchedMs = 120_000L,
            ),
        )
        // Movies are never auto-deleted by Smart Downloads.
        assertFalse(
            shouldMarkDownloadedEpisodeWatched(
                smartDownloadsEnabled = true,
                isEpisode = false,
                isLocalPlayback = true,
                snapshotMatchesActivePlayback = true,
                isLoading = false,
                isEnded = true,
                positionMs = 7_000_000L,
                durationMs = 7_200_000L,
                expectedRuntimeMinutes = 120,
                activeWatchedMs = 600_000L,
            ),
        )
        // Disabled Smart Downloads never marks watched.
        assertFalse(
            shouldMarkDownloadedEpisodeWatched(
                smartDownloadsEnabled = false,
                isEpisode = true,
                isLocalPlayback = true,
                snapshotMatchesActivePlayback = true,
                isLoading = false,
                isEnded = true,
                positionMs = 2_600_000L,
                durationMs = 2_700_000L,
                expectedRuntimeMinutes = 45,
                activeWatchedMs = 600_000L,
            ),
        )
    }

    @Test
    fun allowsGenuinelyWatchedEpisodeWhenSmartDownloadsEnabled() {
        assertTrue(
            shouldMarkDownloadedEpisodeWatched(
                smartDownloadsEnabled = true,
                isEpisode = true,
                isLocalPlayback = true,
                snapshotMatchesActivePlayback = true,
                isLoading = false,
                isEnded = false,
                positionMs = 2_500_000L,
                durationMs = 2_700_000L,
                expectedRuntimeMinutes = 45,
                activeWatchedMs = 90_000L,
            ),
        )
        // Short episode (e.g. 22 min anime) without metadata runtime still works above 3 min minimum.
        assertTrue(
            shouldMarkDownloadedEpisodeWatched(
                smartDownloadsEnabled = true,
                isEpisode = true,
                isLocalPlayback = true,
                snapshotMatchesActivePlayback = true,
                isLoading = false,
                isEnded = true,
                positionMs = 1_150_000L,
                durationMs = 1_320_000L,
                expectedRuntimeMinutes = null,
                activeWatchedMs = 65_000L,
            ),
        )
    }
}
