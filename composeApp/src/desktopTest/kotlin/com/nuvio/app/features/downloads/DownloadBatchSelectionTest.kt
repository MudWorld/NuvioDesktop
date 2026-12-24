package com.nuvio.app.features.downloads

import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.friends.FriendsFloatingButtonVisibility
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DownloadBatchSelectionTest {
    private fun video(season: Int, episode: Int, title: String = "Folge $episode"): MetaVideo =
        MetaVideo(
            id = "tmdb:124364:$season:$episode",
            title = title,
            season = season,
            episode = episode,
        )

    private fun request(season: Int, episode: Int): AutoDownloadRequest =
        AutoDownloadRequest(
            contentType = "series",
            videoId = "tmdb:124364:$season:$episode",
            parentMetaId = "tmdb:124364",
            parentMetaType = "series",
            title = "From",
            logo = null,
            poster = null,
            background = null,
            seasonNumber = season,
            episodeNumber = episode,
            episodeTitle = "Folge $episode",
            episodeThumbnail = null,
        )

    private fun downloadItem(
        id: String,
        season: Int,
        episode: Int,
        status: DownloadStatus,
        partLabel: String? = null,
    ): DownloadItem = DownloadItem(
        id = id,
        contentType = "series",
        parentMetaId = "tmdb:124364",
        parentMetaType = "series",
        videoId = "tmdb:124364:$season:$episode",
        title = "From",
        seasonNumber = season,
        episodeNumber = episode,
        episodeTitle = "Folge $episode",
        partLabel = partLabel,
        streamTitle = "From",
        providerName = "Huhu",
        sourceUrl = "https://example.invalid/s${season}e${episode}.mp4",
        fileName = "from_s${season}e${episode}_$id.mp4",
        status = status,
        createdAtEpochMs = 1L,
        updatedAtEpochMs = 1L,
    )

    @Test
    fun ordersBatchRequestsDeduplicatesAndSeparatesPausedAndCompleted() {
        val existing = listOf(
            downloadItem("d1", 1, 1, DownloadStatus.Completed),
            downloadItem("d2", 1, 2, DownloadStatus.Paused),
            downloadItem("d3", 1, 3, DownloadStatus.Downloading),
            downloadItem("d4", 1, 4, DownloadStatus.Failed),
        )
        val resolving = setOf(DownloadsRepository.logicalKeyFor("tmdb:124364", 1, 5))

        // Deliberately unsorted with duplicates
        val plan = planBatchAutoDownloads(
            requests = listOf(
                request(1, 6),
                request(1, 4),
                request(1, 1),
                request(1, 5),
                request(1, 2),
                request(1, 3),
                request(1, 4),
                request(2, 1),
            ),
            existingItems = existing,
            resolvingKeys = resolving,
        )

        assertEquals(listOf(1 to 4, 1 to 6, 2 to 1), plan.requestsToResolve.map { it.seasonNumber to it.episodeNumber })
        assertEquals(listOf("d2"), plan.pausedDownloadIdsToResume)
        assertEquals(3, plan.skippedCount) // E1 completed, E3 downloading, E5 resolving
    }

    @Test
    fun summarizesSeasonDownloadsIncludingSplitEpisodes() {
        val episodes = listOf(
            video(1, 4),
            video(1, 1),
            video(1, 3),
            video(1, 2),
            video(1, 5),
        )
        val existing = listOf(
            // E1 split episode: both parts completed -> downloaded
            downloadItem("p1", 1, 1, DownloadStatus.Completed, partLabel = "Teil 1/2"),
            downloadItem("p2", 1, 1, DownloadStatus.Completed, partLabel = "Teil 2/2"),
            // E2 split episode: part 1 done, part 2 still downloading -> inProgress
            downloadItem("p3", 1, 2, DownloadStatus.Completed, partLabel = "Teil 1/2"),
            downloadItem("p4", 1, 2, DownloadStatus.Downloading, partLabel = "Teil 2/2"),
            // E3 failed -> downloadable again
            downloadItem("p5", 1, 3, DownloadStatus.Failed),
        )
        val resolving = setOf(DownloadsRepository.logicalKeyFor("tmdb:124364", 1, 4))

        val summary = summarizeSeasonDownloads(
            parentMetaId = "tmdb:124364",
            episodes = episodes,
            existingItems = existing,
            resolvingKeys = resolving,
        )

        assertEquals(5, summary.totalEpisodes)
        assertEquals(listOf(3, 5), summary.downloadableEpisodes.map { it.episode })
        assertEquals(listOf(1), summary.downloadedEpisodes.map { it.episode })
        assertEquals(listOf(2, 4), summary.inProgressEpisodes.map { it.episode })

        assertFalse(isEpisodeDownloadableForSelection("tmdb:124364", video(1, 1), existing, resolving))
        assertFalse(isEpisodeDownloadableForSelection("tmdb:124364", video(1, 2), existing, resolving))
        assertTrue(isEpisodeDownloadableForSelection("tmdb:124364", video(1, 3), existing, resolving))
        assertFalse(isEpisodeDownloadableForSelection("tmdb:124364", video(1, 4), existing, resolving))
        assertTrue(isEpisodeDownloadableForSelection("tmdb:124364", video(1, 5), existing, resolving))
    }

    @Test
    fun friendsFloatingButtonSuppressionUsesReferenceCountingSafely() {
        assertFalse(FriendsFloatingButtonVisibility.suppressed.value)
        FriendsFloatingButtonVisibility.acquire()
        assertTrue(FriendsFloatingButtonVisibility.suppressed.value)
        FriendsFloatingButtonVisibility.acquire()
        assertTrue(FriendsFloatingButtonVisibility.suppressed.value)
        FriendsFloatingButtonVisibility.release()
        assertTrue(FriendsFloatingButtonVisibility.suppressed.value)
        FriendsFloatingButtonVisibility.release()
        assertFalse(FriendsFloatingButtonVisibility.suppressed.value)
        // Extra release must never underflow
        FriendsFloatingButtonVisibility.release()
        assertFalse(FriendsFloatingButtonVisibility.suppressed.value)
    }
}
