package com.nuvio.app.features.downloads

import com.nuvio.app.features.details.MetaVideo

internal data class BatchDownloadPlan(
    val requestsToResolve: List<AutoDownloadRequest>,
    val pausedDownloadIdsToResume: List<String>,
    val skippedCount: Int,
)

internal data class SeasonDownloadSummary(
    val totalEpisodes: Int,
    val downloadableEpisodes: List<MetaVideo>,
    val downloadedEpisodes: List<MetaVideo>,
    val inProgressEpisodes: List<MetaVideo>,
)

/**
 * Pure helper for batch episode downloads (multi-select and full-season downloads):
 * deduplicates, keeps episodes strictly in season/episode order, resumes paused downloads,
 * and skips episodes that are already downloaded, queued, downloading or resolving.
 */
internal fun planBatchAutoDownloads(
    requests: List<AutoDownloadRequest>,
    existingItems: List<DownloadItem>,
    resolvingKeys: Set<String>,
): BatchDownloadPlan {
    val orderedUnique = requests
        .distinctBy { DownloadsRepository.logicalKeyFor(it.parentMetaId, it.seasonNumber, it.episodeNumber) }
        .sortedWith(
            compareBy<AutoDownloadRequest> { it.seasonNumber ?: Int.MAX_VALUE }
                .thenBy { it.episodeNumber ?: Int.MAX_VALUE }
                .thenBy { it.videoId },
        )

    val toResolve = mutableListOf<AutoDownloadRequest>()
    val pausedIds = mutableListOf<String>()
    var skipped = 0

    for (request in orderedUnique) {
        val key = DownloadsRepository.logicalKeyFor(request.parentMetaId, request.seasonNumber, request.episodeNumber)
        if (key in resolvingKeys) {
            skipped += 1
            continue
        }
        val existing = existingItems.filter { it.episodeContentKey == key }
            .ifEmpty {
                request.videoId.takeIf { it.isNotBlank() }?.let { id ->
                    existingItems.filter { it.videoId == id }
                }.orEmpty()
            }
            .episodeAggregate()

        when {
            existing == null || existing.status == DownloadStatus.Failed -> toResolve += request
            existing.status == DownloadStatus.Paused -> pausedIds += existing.id
            else -> skipped += 1
        }
    }

    return BatchDownloadPlan(
        requestsToResolve = toResolve,
        pausedDownloadIdsToResume = pausedIds,
        skippedCount = skipped,
    )
}

internal fun summarizeSeasonDownloads(
    parentMetaId: String,
    episodes: List<MetaVideo>,
    existingItems: List<DownloadItem>,
    resolvingKeys: Set<String>,
): SeasonDownloadSummary {
    val ordered = episodes
        .distinctBy { DownloadsRepository.logicalKeyFor(parentMetaId, it.season, it.episode) }
        .sortedWith(compareBy<MetaVideo> { it.season ?: Int.MAX_VALUE }.thenBy { it.episode ?: Int.MAX_VALUE })

    val downloadable = mutableListOf<MetaVideo>()
    val downloaded = mutableListOf<MetaVideo>()
    val inProgress = mutableListOf<MetaVideo>()

    for (episode in ordered) {
        val key = DownloadsRepository.logicalKeyFor(parentMetaId, episode.season, episode.episode)
        val existing = existingItems.filter { it.episodeContentKey == key }
            .ifEmpty {
                episode.id.takeIf { it.isNotBlank() }?.let { id ->
                    existingItems.filter { it.videoId == id }
                }.orEmpty()
            }
            .episodeAggregate()

        when {
            key in resolvingKeys -> inProgress += episode
            existing == null || existing.status == DownloadStatus.Failed -> downloadable += episode
            existing.status == DownloadStatus.Completed -> downloaded += episode
            else -> inProgress += episode
        }
    }

    return SeasonDownloadSummary(
        totalEpisodes = ordered.size,
        downloadableEpisodes = downloadable,
        downloadedEpisodes = downloaded,
        inProgressEpisodes = inProgress,
    )
}

internal fun isEpisodeDownloadableForSelection(
    parentMetaId: String,
    episode: MetaVideo,
    existingItems: List<DownloadItem>,
    resolvingKeys: Set<String>,
): Boolean {
    val key = DownloadsRepository.logicalKeyFor(parentMetaId, episode.season, episode.episode)
    if (key in resolvingKeys) return false
    val existing = existingItems.filter { it.episodeContentKey == key }
        .ifEmpty {
            episode.id.takeIf { it.isNotBlank() }?.let { id ->
                existingItems.filter { it.videoId == id }
            }.orEmpty()
        }
        .episodeAggregate()
    return existing == null || existing.status == DownloadStatus.Failed
}
