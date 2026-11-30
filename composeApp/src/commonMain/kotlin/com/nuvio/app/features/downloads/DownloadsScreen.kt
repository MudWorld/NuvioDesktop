package com.nuvio.app.features.downloads

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.i18n.localizedByteUnit
import com.nuvio.app.core.ui.NuvioAsyncImage
import com.nuvio.app.core.ui.NuvioScreen
import com.nuvio.app.core.ui.NuvioScreenHeader
import com.nuvio.app.core.ui.NuvioStatusModal
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

/**
 * WatchParty: Netflix-style downloads. The first page lists every downloaded series and film with its poster,
 * episode count and size, plus Smart Downloads and the storage used. A series opens its episodes with still,
 * title, runtime, size and description, all stored with the download so the page also works offline. Single
 * episodes, a whole series or everything can be deleted.
 */
@Composable
fun DownloadsScreen(
    onBack: () -> Unit,
    onOpenDownload: (DownloadItem) -> Unit,
    initialShowId: String? = null,
    onNavigateToShow: ((showId: String, title: String) -> Unit)? = null,
    onBackFromShow: (() -> Unit)? = null,
) {
    val uiState by remember {
        DownloadsRepository.ensureLoaded()
        DownloadsRepository.uiState
    }.collectAsStateWithLifecycle()
    val smartDownloads by DownloadsRepository.smartDownloads.collectAsStateWithLifecycle()
    LaunchedEffect(uiState.completedItems.size) {
        DownloadsRepository.markCompletedSeen()
    }
    LaunchedEffect(Unit) {
        DownloadsRepository.removeWatchedDownloads()
    }

    var selectedShowId by rememberSaveable(initialShowId) { mutableStateOf(initialShowId) }
    var pendingDeletion by remember { mutableStateOf<PendingDeletion?>(null) }

    val selectedShowTitle = remember(selectedShowId, uiState.items) {
        selectedShowId?.let { showId -> uiState.items.firstOrNull { it.parentMetaId == showId }?.title }
    }

    NuvioScreen {
        stickyHeader {
            NuvioScreenHeader(
                title = if (selectedShowId == null) {
                    stringResource(Res.string.compose_settings_root_downloads_title)
                } else {
                    selectedShowTitle ?: stringResource(Res.string.downloads_show_downloads)
                },
                onBack = {
                    if (selectedShowId != null) {
                        onBackFromShow?.invoke() ?: run { selectedShowId = null }
                    } else {
                        onBack()
                    }
                },
            )
        }

        if (selectedShowId == null) {
            downloadsOverview(
                uiState = uiState,
                smartDownloads = smartDownloads,
                onOpenDownload = onOpenDownload,
                onOpenShow = { showId, title ->
                    onNavigateToShow?.invoke(showId, title) ?: run { selectedShowId = showId }
                },
                onDelete = { pendingDeletion = it },
            )
        } else {
            downloadsShow(
                showId = selectedShowId.orEmpty(),
                items = uiState.items,
                onOpenDownload = onOpenDownload,
                onDelete = { pendingDeletion = it },
            )
        }
    }

    pendingDeletion?.let { deletion ->
        NuvioStatusModal(
            title = deletion.title,
            message = deletion.message,
            isVisible = true,
            destructive = true,
            confirmText = "Löschen",
            dismissText = stringResource(Res.string.action_no),
            onConfirm = {
                when (deletion) {
                    is PendingDeletion.Item -> DownloadsRepository.cancelDownload(deletion.id)
                    is PendingDeletion.Show -> {
                        DownloadsRepository.deleteShow(deletion.showId)
                        if (selectedShowId == deletion.showId) {
                            onBackFromShow?.invoke() ?: run { selectedShowId = null }
                        }
                    }
                    PendingDeletion.All -> DownloadsRepository.deleteAll()
                }
                pendingDeletion = null
            },
            onDismiss = { pendingDeletion = null },
        )
    }
}

private sealed interface PendingDeletion {
    val title: String
    val message: String

    data class Item(val id: String, val name: String) : PendingDeletion {
        override val title = "Download löschen?"
        override val message = "„$name“ wird vom Gerät gelöscht."
    }

    data class Show(val showId: String, val name: String, val count: Int) : PendingDeletion {
        override val title = "Alle Downloads dieser Serie löschen?"
        override val message = "$count ${if (count == 1) "Folge" else "Folgen"} von „$name“ werden vom Gerät gelöscht."
    }

    data object All : PendingDeletion {
        override val title = "Alle Downloads löschen?"
        override val message = "Alle heruntergeladenen Filme und Folgen werden vom Gerät gelöscht."
    }
}

// ---- overview ---------------------------------------------------------------------------------------------------

private fun LazyListScope.downloadsOverview(
    uiState: DownloadsUiState,
    smartDownloads: Boolean,
    onOpenDownload: (DownloadItem) -> Unit,
    onOpenShow: (showId: String, title: String) -> Unit,
    onDelete: (PendingDeletion) -> Unit,
) {
    item(key = "smart") { SmartDownloadsRow(enabled = smartDownloads) }

    val activeItems = uiState.activeItems
    if (activeItems.isNotEmpty()) {
        item(key = "active-title") { SectionTitle("Wird heruntergeladen") }
        items(items = activeItems, key = { "active-" + it.id }) { item ->
            EpisodeRow(item = item, onOpen = { onOpenDownload(item) }, onDelete = {
                onDelete(PendingDeletion.Item(item.id, item.episodeTitle?.takeIf { it.isNotBlank() } ?: item.title))
            })
        }
    }

    // series and films, newest download first
    val titles = uiState.completedItems
        .groupBy { it.parentMetaId }
        .values
        .sortedByDescending { group -> group.maxOf { it.createdAtEpochMs } }
    if (titles.isNotEmpty()) {
        item(key = "titles-title") { SectionTitle("Serien & Filme") }
        items(items = titles, key = { "title-" + it.first().parentMetaId }) { group ->
            val first = group.first()
            TitleRow(
                item = first,
                episodes = group,
                onClick = {
                    if (first.isEpisode) onOpenShow(first.parentMetaId, first.title) else onOpenDownload(first)
                },
                onDelete = {
                    if (first.isEpisode) {
                        onDelete(PendingDeletion.Show(first.parentMetaId, first.title, group.size))
                    } else {
                        onDelete(PendingDeletion.Item(first.id, first.title))
                    }
                },
            )
        }
    }

    if (uiState.items.isEmpty()) {
        item(key = "empty") {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 48.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Rounded.DownloadDone, contentDescription = null, modifier = Modifier.size(48.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("Noch keine Downloads", style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface)
                Text(
                    "Tippe in der Quellenliste einer Folge oder eines Films auf „Herunterladen“, um sie ohne Internet zu schauen.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    } else {
        item(key = "storage") {
            val totalBytes = uiState.items.sumOf { it.totalBytes ?: it.downloadedBytes }
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    "${uiState.items.size} ${if (uiState.items.size == 1) "Download" else "Downloads"} · ${formatBytes(totalBytes)} belegt",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = { onDelete(PendingDeletion.All) }) {
                    Text("Alle löschen", color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

@Composable
private fun SmartDownloadsRow(enabled: Boolean) {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Smart Downloads", style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                Text(
                    "Ist eine heruntergeladene Folge zu Ende geschaut, wird sie gelöscht und die nächste geladen.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(12.dp))
            Switch(checked = enabled, onCheckedChange = { DownloadsRepository.setSmartDownloads(it) })
        }
    }
}

@Composable
private fun TitleRow(
    item: DownloadItem,
    episodes: List<DownloadItem>,
    onClick: () -> Unit,
    onDelete: () -> Unit,
) {
    val size = episodes.sumOf { it.totalBytes ?: it.downloadedBytes }
    val detail = if (item.isEpisode) {
        "${episodes.size} ${if (episodes.size == 1) "Folge" else "Folgen"} · ${formatBytes(size)}"
    } else {
        listOfNotNull("Film", item.episodeRuntimeMinutes?.let(::formatRuntime), formatBytes(size)).joinToString(" · ")
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        NuvioAsyncImage(
            model = DownloadsRepository.posterUri(item),
            contentDescription = item.title,
            modifier = Modifier
                .width(72.dp)
                .aspectRatio(2f / 3f)
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentScale = ContentScale.Crop,
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(item.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        IconButton(onClick = onDelete) {
            Icon(Icons.Rounded.Delete, contentDescription = "Löschen", tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (item.isEpisode) {
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

// ---- one series -------------------------------------------------------------------------------------------------

private fun LazyListScope.downloadsShow(
    showId: String,
    items: List<DownloadItem>,
    onOpenDownload: (DownloadItem) -> Unit,
    onDelete: (PendingDeletion) -> Unit,
) {
    val episodes = items.filter { it.parentMetaId == showId }.sortedForSeriesDownloads()
    val first = episodes.firstOrNull()
    if (first == null) {
        item(key = "empty") {
            Text(
                stringResource(Res.string.downloads_empty_episodes),
                modifier = Modifier.fillMaxWidth().padding(24.dp),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }

    item(key = "header") {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            NuvioAsyncImage(
                model = DownloadsRepository.posterUri(first),
                contentDescription = first.title,
                modifier = Modifier
                    .width(96.dp)
                    .aspectRatio(2f / 3f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                contentScale = ContentScale.Crop,
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(first.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface)
                val size = episodes.sumOf { it.totalBytes ?: it.downloadedBytes }
                Text("${episodes.size} ${if (episodes.size == 1) "Folge" else "Folgen"} · ${formatBytes(size)}",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                first.showDescription?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 4, overflow = TextOverflow.Ellipsis)
                }
                TextButton(onClick = { onDelete(PendingDeletion.Show(showId, first.title, episodes.size)) }) {
                    Icon(Icons.Rounded.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                    Spacer(Modifier.width(6.dp))
                    Text("Serie löschen", color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }

    episodes.groupBy { it.seasonNumber ?: 0 }.entries.sortedBy { it.key }.forEach { (season, seasonEpisodes) ->
        item(key = "season-$season") {
            SectionTitle(
                if (season == 0) stringResource(Res.string.episodes_specials)
                else stringResource(Res.string.episodes_season, season),
            )
        }
        items(items = seasonEpisodes, key = { it.id }) { episode ->
            EpisodeRow(item = episode, onOpen = { onOpenDownload(episode) }, onDelete = {
                onDelete(PendingDeletion.Item(episode.id, episode.episodeTitle?.takeIf { it.isNotBlank() } ?: episode.title))
            })
        }
    }
}

/** Netflix-style episode row: still with play button and progress, title, runtime and size, description below. */
@Composable
private fun EpisodeRow(
    item: DownloadItem,
    onOpen: () -> Unit,
    onDelete: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = item.isPlayable, onClick = onOpen)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(
                modifier = Modifier
                    .width(136.dp)
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(6.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                contentAlignment = Alignment.Center,
            ) {
                NuvioAsyncImage(
                    model = DownloadsRepository.thumbnailUri(item),
                    contentDescription = item.episodeTitle ?: item.title,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
                if (item.isPlayable) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(RoundedCornerShape(17.dp))
                            .background(Color.Black.copy(alpha = 0.55f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = Color.White)
                    }
                }
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = episodeTitleLine(item),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = statusLine(item),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (item.status == DownloadStatus.Failed) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            when (item.status) {
                DownloadStatus.Downloading -> IconButton(onClick = { DownloadsRepository.pauseDownload(item.id) }) {
                    Icon(Icons.Rounded.Pause, contentDescription = stringResource(Res.string.compose_action_pause))
                }
                DownloadStatus.Paused -> IconButton(onClick = { DownloadsRepository.resumeDownload(item.id) }) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = stringResource(Res.string.action_resume))
                }
                DownloadStatus.Failed -> IconButton(onClick = { DownloadsRepository.retryDownload(item.id) }) {
                    Icon(Icons.Rounded.Refresh, contentDescription = stringResource(Res.string.action_retry))
                }
                DownloadStatus.Completed -> Unit
            }
            IconButton(onClick = onDelete) {
                Icon(Icons.Rounded.Delete, contentDescription = "Löschen", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (item.status == DownloadStatus.Downloading) {
            val total = item.totalBytes
            if (total != null && total > 0L) {
                LinearProgressIndicator(progress = item.progressFraction, modifier = Modifier.fillMaxWidth())
            } else {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        }
        item.episodeOverview?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.height(2.dp))
    }
}

private fun episodeTitleLine(item: DownloadItem): String {
    if (!item.isEpisode) return item.title
    val name = item.episodeTitle?.trim()?.takeIf { it.isNotBlank() }
    val number = item.episodeNumber?.let { "$it." }
    return listOfNotNull(number, name ?: item.title).joinToString(" ")
}

private fun statusLine(item: DownloadItem): String {
    val size = formatBytes(item.totalBytes ?: item.downloadedBytes)
    return when (item.status) {
        DownloadStatus.Completed ->
            listOfNotNull(item.episodeRuntimeMinutes?.let(::formatRuntime), size).joinToString(" · ")
        DownloadStatus.Downloading -> {
            val total = item.totalBytes?.takeIf { it > 0L }
            if (total != null) "${formatBytes(item.downloadedBytes)} von ${formatBytes(total)}" else "Wird heruntergeladen …"
        }
        DownloadStatus.Paused -> "Pausiert · ${formatBytes(item.downloadedBytes)}"
        DownloadStatus.Failed -> item.errorMessage ?: "Fehlgeschlagen"
    }
}

private fun formatRuntime(minutes: Int): String =
    if (minutes >= 60) "${minutes / 60} Std. ${minutes % 60} Min." else "$minutes Min."

@Composable
private fun SectionTitle(title: String) {
    Text(
        text = title,
        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.onSurface,
        fontWeight = FontWeight.Bold,
    )
}

private fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 ${localizedByteUnit("B")}"
    val kib = 1024.0
    val mib = kib * 1024.0
    val gib = mib * 1024.0
    val value = bytes.toDouble()
    return when {
        value >= gib -> "${((value / gib) * 10.0).toInt() / 10.0} ${localizedByteUnit("GB")}"
        value >= mib -> "${((value / mib) * 10.0).toInt() / 10.0} ${localizedByteUnit("MB")}"
        value >= kib -> "${((value / kib) * 10.0).toInt() / 10.0} ${localizedByteUnit("KB")}"
        else -> "$bytes ${localizedByteUnit("B")}"
    }
}
