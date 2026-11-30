package com.nuvio.app.features.downloads

import com.nuvio.app.features.player.SubtitleAddonRequest
import com.nuvio.app.features.streams.StreamSubtitle
import kotlinx.serialization.Serializable
import kotlinx.coroutines.runBlocking
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.downloads_enqueue_missing_url
import nuvio.composeapp.generated.resources.downloads_enqueue_replaced
import nuvio.composeapp.generated.resources.downloads_enqueue_started
import nuvio.composeapp.generated.resources.downloads_enqueue_unsupported_format
import org.jetbrains.compose.resources.getString

@Serializable
enum class DownloadStatus {
    Downloading,
    Paused,
    Completed,
    Failed,
    /** WatchParty: waits in the download queue (one download runs at a time, like Netflix). */
    Queued,
}

@Serializable
data class DownloadItem(
    val id: String,
    val contentType: String,
    val parentMetaId: String,
    val parentMetaType: String,
    val videoId: String,
    val title: String,
    val logo: String? = null,
    val poster: String? = null,
    val background: String? = null,
    val seasonNumber: Int? = null,
    val episodeNumber: Int? = null,
    val episodeTitle: String? = null,
    val episodeThumbnail: String? = null,
    // WatchParty: kept with the download so the Downloads screen also works offline (Netflix-style)
    val episodeOverview: String? = null,
    val episodeRuntimeMinutes: Int? = null,
    val showDescription: String? = null,
    val posterFileName: String? = null,
    val thumbnailFileName: String? = null,
    /** Landscape artwork (backdrop) stored with the download for the Downloads pages. */
    val backgroundFileName: String? = null,
    /** "Teil 1/2" when German TV split this episode in two; every part is its own download. */
    val partLabel: String? = null,
    // WatchParty: information about the film or series, stored so the Downloads pages show it offline
    val releaseInfo: String? = null,
    val imdbRating: String? = null,
    val ageRating: String? = null,
    val metaRuntime: String? = null,
    val genres: List<String> = emptyList(),
    val director: List<String> = emptyList(),
    val logoFileName: String? = null,
    /** Found by the one-tap download; a failing source is then replaced by the next best one automatically. */
    val autoDownload: Boolean = false,
    /** Hosts already tried for this download (failed ones are skipped when switching source). */
    val triedHosts: List<String> = emptyList(),
    /** Set once the episode was watched to the end; Smart Downloads removes it later. */
    val watchedAtEpochMs: Long? = null,
    val streamTitle: String,
    val streamSubtitle: String? = null,
    val providerName: String,
    val providerAddonId: String? = null,
    val sourceUrl: String,
    val sourceHeaders: Map<String, String> = emptyMap(),
    val sourceResponseHeaders: Map<String, String> = emptyMap(),
    val subtitleRequests: List<SubtitleAddonRequest> = emptyList(),
    val sourceSubtitles: List<StreamSubtitle> = emptyList(),
    val localFileUri: String? = null,
    val fileName: String,
    val status: DownloadStatus,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long? = null,
    val errorMessage: String? = null,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
) {
    val isEpisode: Boolean
        get() = seasonNumber != null && episodeNumber != null

    val isPlayable: Boolean
        get() = status == DownloadStatus.Completed && !localFileUri.isNullOrBlank()

    val displaySubtitle: String
        get() = episodeTitle.orEmpty()

    val progressFraction: Float
        get() {
            val total = totalBytes?.takeIf { it > 0L } ?: return 0f
            return (downloadedBytes.toDouble() / total.toDouble())
                .toFloat()
                .coerceIn(0f, 1f)
        }

    /** Size on disk when finished, otherwise the expected size (or what is loaded so far). */
    val sizeBytes: Long
        get() = totalBytes?.takeIf { it > 0L } ?: downloadedBytes

    val isActive: Boolean
        get() = status == DownloadStatus.Downloading || status == DownloadStatus.Queued

    /** Part number of a split episode (1 when it is not split). */
    val partIndex: Int
        get() = partLabel?.let { splitPartLabelPattern.find(it)?.groupValues?.get(1)?.toIntOrNull() } ?: 1

    /** Same for every part of one episode. */
    val episodeContentKey: String
        get() = if (isEpisode) {
            "${parentMetaId.trim()}|${seasonNumber ?: -1}|${episodeNumber ?: -1}"
        } else {
            "${parentMetaId.trim()}|movie"
        }

    val logicalContentKey: String
        get() = if (partIndex > 1) "$episodeContentKey|p$partIndex" else episodeContentKey
}

/** WatchParty: what to download when an episode (or film) is downloaded with one tap. */
data class AutoDownloadRequest(
    /** Hosts to skip (they failed before). */
    val excludeHosts: List<String> = emptyList(),
    val contentType: String,
    val videoId: String,
    val parentMetaId: String,
    val parentMetaType: String,
    val title: String,
    val logo: String?,
    val poster: String?,
    val background: String?,
    val seasonNumber: Int?,
    val episodeNumber: Int?,
    val episodeTitle: String?,
    val episodeThumbnail: String?,
)

data class DownloadsUiState(
    val items: List<DownloadItem> = emptyList(),
) {
    val activeItems: List<DownloadItem>
        get() = items.filter { it.status != DownloadStatus.Completed }

    val completedItems: List<DownloadItem>
        get() = items.filter { it.status == DownloadStatus.Completed }
}

enum class DownloadEnqueueResult {
    Started,
    Replaced,
    MissingUrl,
    UnsupportedFormat;

    fun toastMessage(): String = runBlocking {
        when (this@DownloadEnqueueResult) {
            Started -> getString(Res.string.downloads_enqueue_started)
            Replaced -> getString(Res.string.downloads_enqueue_replaced)
            MissingUrl -> getString(Res.string.downloads_enqueue_missing_url)
            UnsupportedFormat -> getString(Res.string.downloads_enqueue_unsupported_format)
        }
    }
}

internal val splitPartLabelPattern = Regex("""Teil (\d+)/(\d+)""")

/** The state of one episode over all its parts: the part still loading wins, finished only when all are. */
fun List<DownloadItem>.episodeAggregate(): DownloadItem? =
    minByOrNull {
        when (it.status) {
            DownloadStatus.Downloading -> 0
            DownloadStatus.Queued -> 1
            DownloadStatus.Paused -> 2
            DownloadStatus.Failed -> 3
            DownloadStatus.Completed -> 4 + it.partIndex
        }
    }

internal fun List<DownloadItem>.sortedForSeriesDownloads(): List<DownloadItem> =
    sortedWith(downloadSeriesEpisodeComparator)

internal val downloadSeriesEpisodeComparator: Comparator<DownloadItem> =
    compareBy<DownloadItem> { it.seasonNumber ?: Int.MAX_VALUE }
        .thenBy { it.episodeNumber ?: Int.MAX_VALUE }
        .thenBy { it.partIndex }
        .thenBy { it.episodeTitle?.trim().orEmpty().lowercase() }
        .thenBy { it.title.trim().lowercase() }
        .thenBy { it.id }
