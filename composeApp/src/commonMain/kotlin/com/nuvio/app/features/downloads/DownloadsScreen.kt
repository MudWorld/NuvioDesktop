package com.nuvio.app.features.downloads

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.NuvioAsyncImage
import com.nuvio.app.core.ui.NuvioScreen
import com.nuvio.app.core.ui.NuvioScreenHeader
import com.nuvio.app.core.ui.NuvioStatusModal
import com.nuvio.app.core.ui.nuvioSafeBottomPadding
import com.nuvio.app.features.friends.SuppressFriendsFloatingButton
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

/**
 * WatchParty: Netflix-style downloads.
 *
 * Overview: every downloaded series and film as a large landscape picture with its name below. A series opens its
 * downloaded episodes only, in order (episode 1 at the top): picture on the left, bold "E… Name" with the
 * description below, size and a bin on the right; a tap plays the file on the device. "Auswählen" deletes several
 * at once, "Mehr herunterladen" opens the series to download more. Pictures and texts are stored with the download,
 * so all of this works without internet.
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
    var selecting by rememberSaveable(selectedShowId) { mutableStateOf(false) }
    var selection by remember(selectedShowId) { mutableStateOf(emptySet<String>()) }
    var confirmDelete by remember { mutableStateOf(false) }
    var showQueue by remember { mutableStateOf(false) }
    SuppressFriendsFloatingButton(active = selecting)

    val showItems = remember(selectedShowId, uiState.items) {
        selectedShowId?.let { id -> uiState.items.filter { it.parentMetaId == id }.sortedForSeriesDownloads() }
    }
    val groups = remember(uiState.items) { uiState.items.downloadTitleGroups() }

    // a series whose last episode was deleted closes itself
    LaunchedEffect(showItems?.isEmpty()) {
        if (selectedShowId != null && showItems?.isEmpty() == true) {
            onBackFromShow?.invoke() ?: run { selectedShowId = null }
        }
    }

    val goBack: () -> Unit = {
        when {
            selecting -> {
                selecting = false
                selection = emptySet()
            }
            selectedShowId != null -> onBackFromShow?.invoke() ?: run { selectedShowId = null }
            else -> onBack()
        }
    }
    val toggle: (String) -> Unit = { key -> selection = if (key in selection) selection - key else selection + key }

    Box(modifier = Modifier.fillMaxSize()) {
        NuvioScreen(horizontalPadding = 0.dp) {
            stickyHeader {
                NuvioScreenHeader(
                    title = showItems?.firstOrNull()?.title ?: stringResource(Res.string.compose_settings_root_downloads_title),
                    modifier = Modifier.padding(horizontal = 16.dp),
                    onBack = goBack,
                    actions = {
                        val hasContent = if (selectedShowId == null) groups.isNotEmpty() else !showItems.isNullOrEmpty()
                        if (hasContent) {
                            TextButton(onClick = {
                                selecting = !selecting
                                selection = emptySet()
                            }) {
                                Text(if (selecting) "Fertig" else "Auswählen", fontWeight = FontWeight.SemiBold)
                            }
                        }
                    },
                )
            }

            if (selectedShowId == null) {
                downloadsOverview(
                    uiState = uiState,
                    groups = groups,
                    smartDownloads = smartDownloads,
                    selection = if (selecting) selection else null,
                    onOpenQueue = { showQueue = true },
                    onOpenGroup = { group ->
                        val first = group.first()
                        when {
                            selecting -> toggle(first.parentMetaId)
                            else -> onNavigateToShow?.invoke(first.parentMetaId, first.title)
                                ?: run { selectedShowId = first.parentMetaId }
                        }
                    },
                    onLongPressGroup = { group ->
                        selecting = true
                        toggle(group.first().parentMetaId)
                    },
                )
            } else {
                downloadsShow(
                    items = showItems.orEmpty(),
                    selection = if (selecting) selection else null,
                    onOpen = { item ->
                        when {
                            selecting -> toggle(item.id)
                            item.isPlayable -> onOpenDownload(item)
                            else -> showQueue = true
                        }
                    },
                    onLongPress = { item ->
                        selecting = true
                        toggle(item.id)
                    },
                )
            }
            item(key = "bottom-space") { Spacer(Modifier.height(if (selecting) 96.dp else 24.dp)) }
        }

        AnimatedVisibility(
            visible = selecting,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = slideInVertically { it },
            exit = slideOutVertically { it },
        ) {
            Surface(color = MaterialTheme.colorScheme.surfaceContainer, tonalElevation = 6.dp) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp)
                        .padding(bottom = nuvioSafeBottomPadding(0.dp)),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val allKeys = if (selectedShowId == null) groups.map { it.first().parentMetaId }.toSet()
                    else showItems.orEmpty().map { it.id }.toSet()
                    TextButton(onClick = { selection = if (selection.size == allKeys.size) emptySet() else allKeys }) {
                        Text(if (selection.size == allKeys.size && allKeys.isNotEmpty()) "Keine auswählen" else "Alle auswählen")
                    }
                    Spacer(Modifier.weight(1f))
                    Button(
                        onClick = { confirmDelete = true },
                        enabled = selection.isNotEmpty(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError,
                        ),
                    ) {
                        Icon(Icons.Rounded.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (selection.isEmpty()) "Löschen" else "Löschen (${selection.size})")
                    }
                }
            }
        }
    }

    if (confirmDelete) {
        val ids = if (selectedShowId == null) {
            uiState.items.filter { it.parentMetaId in selection }.map { it.id }
        } else {
            selection.toList()
        }
        NuvioStatusModal(
            title = if (ids.size == 1) "Download löschen?" else "${ids.size} Downloads löschen?",
            message = "Die ausgewählten Folgen und Filme werden vom Gerät gelöscht.",
            isVisible = true,
            destructive = true,
            confirmText = "Löschen",
            dismissText = stringResource(Res.string.action_no),
            onConfirm = {
                DownloadsRepository.deleteItems(ids)
                confirmDelete = false
                selecting = false
                selection = emptySet()
            },
            onDismiss = { confirmDelete = false },
        )
    }

    if (showQueue) {
        DownloadsQueueSheet(onDismiss = { showQueue = false })
    }
}

// ---- overview ---------------------------------------------------------------------------------------------------

private fun LazyListScope.downloadsOverview(
    uiState: DownloadsUiState,
    groups: List<List<DownloadItem>>,
    smartDownloads: Boolean,
    selection: Set<String>?,
    onOpenQueue: () -> Unit,
    onOpenGroup: (List<DownloadItem>) -> Unit,
    onLongPressGroup: (List<DownloadItem>) -> Unit,
) {
    val queue = uiState.items.filter { it.status != DownloadStatus.Completed }
    if (queue.isNotEmpty() && selection == null) {
        item(key = "queue") { QueueSummaryRow(queue = queue, onClick = onOpenQueue) }
    }

    if (groups.isEmpty()) {
        item(key = "empty") {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 64.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(88.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(44.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text("Noch keine Downloads", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface)
                Text(
                    "Halte eine Folge gedrückt und tippe auf „Herunterladen“, bei Filmen auf das Download-Symbol neben " +
                        "„Abspielen“. Die App sucht automatisch den besten MP4-Link und lädt ihn auf dein iPad – dann " +
                        "kannst du auch ohne Internet schauen.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        return
    }

    item(key = "grid") {
        DownloadTitleGrid(
            groups = groups,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            selection = selection,
            onClick = onOpenGroup,
            onLongClick = onLongPressGroup,
        )
    }

    if (selection == null) {
        item(key = "smart") { SmartDownloadsRow(enabled = smartDownloads) }
        item(key = "files-app") { FilesAppInfoRow() }
        item(key = "storage") {
            val total = uiState.items.sumOf { it.sizeBytes }
            Text(
                "${uiState.items.size} ${if (uiState.items.size == 1) "Download" else "Downloads"} · ${formatDownloadBytes(total)} auf diesem Gerät",
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun QueueSummaryRow(queue: List<DownloadItem>, onClick: () -> Unit) {
    val running = queue.firstOrNull { it.status == DownloadStatus.Downloading }
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).clip(MaterialTheme.shapes.medium)
            .clickable(onClick = onClick),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier.size(40.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.55f)),
                contentAlignment = Alignment.Center,
            ) {
                DownloadProgressRing(progress = DownloadsRepository.queueProgress(), size = 32.dp)
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    "${queue.size} ${if (queue.size == 1) "Download" else "Downloads"} in der Warteschlange",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    running?.let { "${it.title}${queueEpisodeLine(it.seasonNumber, it.episodeNumber, null)?.let { c -> " · $c" } ?: ""} · ${queueStatusLine(it)}" }
                        ?: "Tippe, um die Warteschlange zu sehen",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SmartDownloadsRow(enabled: Boolean) {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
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
                    "Standardmäßig aus, damit Offline-Folgen behalten werden. Wenn an, wird eine komplett zu Ende geschaute Folge gelöscht und die nächste geladen.",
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
private fun FilesAppInfoRow() {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.Folder,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(22.dp),
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    "In der Dateien-App verfügbar",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    "Fertige Filme und Folgen liegen sortiert unter „Auf meinem iPad“ → „WatchParty“ – auch wenn die App-Signatur abläuft.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(8.dp))
            TextButton(onClick = { DownloadsPlatformDownloader.openDownloadsDirectory() }) {
                Text("Öffnen", fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

// ---- one series -------------------------------------------------------------------------------------------------

private fun LazyListScope.downloadsShow(
    items: List<DownloadItem>,
    selection: Set<String>?,
    onOpen: (DownloadItem) -> Unit,
    onLongPress: (DownloadItem) -> Unit,
) {
    val first = items.firstOrNull() ?: return

    item(key = "hero") { ShowHero(first = first) }
    item(key = "info") { TitleInfoBlock(first = first, items = items) }

    // a film gets its own page: information and "Abspielen" instead of an episode list
    if (!first.isEpisode) {
        item(key = "movie-actions") { MovieActions(item = first, onPlay = { onOpen(first) }) }
        return
    }

    items(items = items, key = { it.id }) { item ->
        DownloadedEpisodeRow(
            item = item,
            selected = selection?.let { item.id in it },
            onClick = { onOpen(item) },
            onLongClick = { onLongPress(item) },
        )
    }

    if (selection == null && first.isEpisode) {
        item(key = "more") {
            OutlinedButton(
                onClick = { DownloadsNavigation.openDetails?.invoke(first.parentMetaType, first.parentMetaId, first.title) },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 16.dp).heightIn(min = 48.dp),
            ) {
                Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Mehr herunterladen", fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun ShowHero(first: DownloadItem) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(bottom = 4.dp)
            // fixed height: an aspect ratio larger than the allowed height drew over the first episode
            .height(280.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        NuvioAsyncImage(
            model = DownloadsRepository.backgroundUri(first),
            contentDescription = first.title,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop,
        )
        Box(
            modifier = Modifier.fillMaxSize().background(
                Brush.verticalGradient(0.35f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.85f)),
            ),
        )
        val logo = DownloadsRepository.logoUri(first)
        Box(modifier = Modifier.align(Alignment.BottomStart).padding(20.dp)) {
            if (logo != null) {
                NuvioAsyncImage(
                    model = logo,
                    contentDescription = first.title,
                    modifier = Modifier.width(320.dp).height(96.dp),
                    contentScale = ContentScale.Fit,
                    alignment = Alignment.BottomStart,
                )
            } else {
                Text(first.title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold,
                    color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/**
 * Year, runtime, age rating, IMDb rating, genres, director and description of the film or series, stored with the
 * download, so they also show without internet.
 */
@Composable
private fun TitleInfoBlock(first: DownloadItem, items: List<DownloadItem>) {
    var expanded by remember { mutableStateOf(false) }
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            first.releaseInfo?.let {
                Text(it, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface)
            }
            val runtime = first.metaRuntime ?: first.episodeRuntimeMinutes?.takeIf { !first.isEpisode }?.let { "$it Min." }
            runtime?.let {
                Text(it, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface)
            }
            first.ageRating?.let {
                Text(
                    it,
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            first.imdbRating?.let {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(
                        "IMDb",
                        modifier = Modifier
                            .clip(RoundedCornerShape(3.dp))
                            .background(Color(0xFFF5C518))
                            .padding(horizontal = 4.dp, vertical = 1.dp),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Black,
                        color = Color.Black,
                    )
                    Text(it, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                        color = Color(0xFFF5C518))
                }
            }
        }
        if (first.genres.isNotEmpty()) {
            Text(first.genres.joinToString(" • "), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.SemiBold)
        }
        if (first.director.isNotEmpty()) {
            Text("Regie: ${first.director.joinToString(", ")}", style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        first.showDescription?.let { description ->
            Text(
                description,
                modifier = Modifier.clickable { expanded = !expanded },
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = if (expanded) Int.MAX_VALUE else 4,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            "${items.titleGroupDetail()} auf diesem Gerät",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Film page: "Abspielen" (or the download state while it loads) and delete. */
@Composable
private fun MovieActions(item: DownloadItem, onPlay: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(
                onClick = onPlay,
                modifier = Modifier.weight(1f, fill = false).width(360.dp).height(54.dp),
                shape = RoundedCornerShape(40.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.onBackground,
                    contentColor = MaterialTheme.colorScheme.background,
                ),
            ) {
                Icon(
                    if (item.isPlayable) Icons.Rounded.PlayArrow else Icons.Rounded.Download,
                    contentDescription = null,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    if (item.isPlayable) "Abspielen" else "Wird heruntergeladen",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Box(
                modifier = Modifier
                    .size(54.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    .clickable { DownloadsRepository.cancelDownload(item.id) },
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.Delete, contentDescription = "Download löschen", tint = MaterialTheme.colorScheme.onSurface)
            }
        }
        if (item.status != DownloadStatus.Completed) {
            Text(
                queueStatusLine(item),
                style = MaterialTheme.typography.labelMedium,
                color = if (item.status == DownloadStatus.Failed) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.primary,
            )
            if (item.status == DownloadStatus.Downloading && (item.totalBytes ?: 0L) > 0L) {
                LinearProgressIndicator(progress = { item.progressFraction }, modifier = Modifier.width(360.dp))
            }
        }
    }
}

/**
 * One downloaded episode: picture on the left, bold "E5 Name" with the description below, size and bin on the right.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DownloadedEpisodeRow(
    item: DownloadItem,
    selected: Boolean?,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(
            modifier = Modifier
                .width(184.dp)
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center,
        ) {
            NuvioAsyncImage(
                model = DownloadsRepository.thumbnailUri(item),
                contentDescription = item.episodeTitle ?: item.title,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
            Box(
                modifier = Modifier.size(40.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.55f)),
                contentAlignment = Alignment.Center,
            ) {
                when {
                    item.isPlayable -> Icon(Icons.Rounded.PlayArrow, contentDescription = "Abspielen", tint = Color.White)
                    item.status == DownloadStatus.Failed ->
                        Icon(Icons.Rounded.ErrorOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                    else -> DownloadProgressRing(
                        progress = item.totalBytes?.takeIf { it > 0L }?.let { item.progressFraction },
                        size = 34.dp,
                    )
                }
            }
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = downloadedEpisodeTitle(item),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (item.status != DownloadStatus.Completed) {
                Text(
                    queueStatusLine(item),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (item.status == DownloadStatus.Failed) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (item.status == DownloadStatus.Downloading) {
                    val total = item.totalBytes
                    if (total != null && total > 0L) {
                        LinearProgressIndicator(progress = { item.progressFraction }, modifier = Modifier.fillMaxWidth())
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }
            }
            val description = item.episodeOverview ?: item.showDescription.takeIf { !item.isEpisode }
            if (!description.isNullOrBlank()) {
                Text(
                    description,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Normal,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                formatDownloadBytes(item.sizeBytes),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (selected != null) {
                Box(modifier = Modifier.padding(10.dp)) { SelectionMark(selected = selected) }
            } else {
                IconButton(onClick = { DownloadsRepository.cancelDownload(item.id) }) {
                    Icon(Icons.Rounded.Delete, contentDescription = "Löschen", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

private fun downloadedEpisodeTitle(item: DownloadItem): String {
    if (!item.isEpisode) return item.title
    val name = item.episodeTitle?.trim()?.takeIf { it.isNotBlank() }
    val number = item.episodeNumber?.let { "E$it" }
    return listOfNotNull(number, name ?: item.title, item.partLabel?.let { "· $it" }).joinToString("  ")
}
