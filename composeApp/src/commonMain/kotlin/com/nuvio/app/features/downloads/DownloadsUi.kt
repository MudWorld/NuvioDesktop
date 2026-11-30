package com.nuvio.app.features.downloads

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.i18n.localizedByteUnit
import com.nuvio.app.core.ui.NuvioAsyncImage
import com.nuvio.app.core.ui.NuvioModalBottomSheet
import com.nuvio.app.core.ui.dismissNuvioBottomSheet
import com.nuvio.app.core.ui.nuvioSafeBottomPadding
import kotlinx.coroutines.launch

/** WatchParty: set by the app shell so the download pages, Home and Library can open titles and files. */
object DownloadsNavigation {
    /** Opens the downloads overview (showId null) or the downloaded episodes of one series. */
    var open: ((showId: String?, title: String) -> Unit)? = null

    /** Opens the details page of a series or film ("Mehr herunterladen"). */
    var openDetails: ((type: String, id: String, title: String) -> Unit)? = null

    /** Plays a finished download from the file on the device. */
    var play: ((DownloadItem) -> Unit)? = null
}

// ---- progress ring --------------------------------------------------------------------------------------------------

/**
 * Netflix-style download ring: a thin track with the loaded part drawn on top. [progress] null spins (link search or
 * unknown size).
 */
@Composable
fun DownloadProgressRing(
    progress: Float?,
    modifier: Modifier = Modifier,
    size: Dp = 30.dp,
    strokeWidth: Dp = 2.5.dp,
    color: Color = Color.White,
    icon: ImageVector? = Icons.Rounded.Download,
    iconSize: Dp = size * 0.5f,
) {
    val animated by animateFloatAsState(targetValue = progress ?: 0f, animationSpec = tween(400), label = "ringProgress")
    val spin = if (progress == null) {
        val transition = rememberInfiniteTransition(label = "ringSpin")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(tween(1100, easing = LinearEasing)),
            label = "ringSpinAngle",
        ).value
    } else {
        0f
    }
    Box(modifier = modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.fillMaxSize().rotate(spin)) {
            val stroke = strokeWidth.toPx()
            val inset = stroke / 2f
            val arcSize = Size(this.size.width - stroke, this.size.height - stroke)
            drawArc(
                color = color.copy(alpha = 0.28f),
                startAngle = 0f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = stroke),
            )
            drawArc(
                color = color,
                startAngle = -90f,
                sweepAngle = if (progress == null) 90f else (animated * 360f).coerceAtLeast(6f),
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
        }
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(iconSize))
        }
    }
}

// ---- episode badge --------------------------------------------------------------------------------------------------

/**
 * Top-right badge on an episode picture: a ring with the download progress while it loads (or waits in the queue),
 * a download sign once the episode is on the device. Nothing when it is not downloaded.
 */
@Composable
fun EpisodeDownloadBadge(
    parentMetaId: String,
    seasonNumber: Int?,
    episodeNumber: Int?,
    videoId: String?,
    modifier: Modifier = Modifier,
    size: Dp = 30.dp,
) {
    val uiState by remember {
        DownloadsRepository.ensureLoaded()
        DownloadsRepository.uiState
    }.collectAsStateWithLifecycle()
    val resolving by DownloadsRepository.resolving.collectAsStateWithLifecycle()
    val key = remember(parentMetaId, seasonNumber, episodeNumber) {
        DownloadsRepository.logicalKeyFor(parentMetaId, seasonNumber, episodeNumber)
    }
    val item = remember(uiState.items, key, videoId) {
        uiState.items.filter { it.episodeContentKey == key }.ifEmpty {
            videoId?.takeIf { it.isNotBlank() }?.let { id -> uiState.items.filter { it.videoId == id } }.orEmpty()
        }.episodeAggregate()
    }
    val isResolving = key in resolving
    if (item == null && !isResolving) return

    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.62f)),
        contentAlignment = Alignment.Center,
    ) {
        when {
            item == null -> DownloadProgressRing(progress = null, size = size - 4.dp, icon = null)
            item.status == DownloadStatus.Completed -> Icon(
                Icons.Rounded.DownloadDone,
                contentDescription = "Heruntergeladen",
                tint = Color.White,
                modifier = Modifier.size(size * 0.6f),
            )
            item.status == DownloadStatus.Failed -> Icon(
                Icons.Rounded.ErrorOutline,
                contentDescription = "Download fehlgeschlagen",
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(size * 0.62f),
            )
            else -> DownloadProgressRing(
                progress = item.ringProgress(),
                size = size - 4.dp,
                icon = when (item.status) {
                    DownloadStatus.Paused -> Icons.Rounded.Pause
                    else -> Icons.Rounded.Download
                },
                color = if (item.status == DownloadStatus.Queued) Color.White.copy(alpha = 0.7f) else Color.White,
            )
        }
    }
}

private fun DownloadItem.ringProgress(): Float? = when (status) {
    DownloadStatus.Queued -> progressFraction
    else -> totalBytes?.takeIf { it > 0L }?.let { progressFraction }
}

// ---- top-right download button with the queue ----------------------------------------------------------------------

/**
 * Netflix-style download button for the top right corner: shown while something downloads, waits in the queue or
 * failed. The ring shows the progress of the whole queue; a tap opens the queue with size, loaded part and progress
 * of every download.
 */
@Composable
fun DownloadsQueueButton(modifier: Modifier = Modifier) {
    val uiState by remember {
        DownloadsRepository.ensureLoaded()
        DownloadsRepository.uiState
    }.collectAsStateWithLifecycle()
    val resolving by DownloadsRepository.resolving.collectAsStateWithLifecycle()
    val queue = remember(uiState.items) { uiState.items.filter { it.status != DownloadStatus.Completed } }
    val count = queue.size + resolving.size
    var showQueue by remember { mutableStateOf(false) }

    AnimatedVisibility(
        visible = count > 0,
        modifier = modifier,
        enter = fadeIn() + scaleIn(initialScale = 0.6f),
        exit = fadeOut() + scaleOut(targetScale = 0.6f),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.6f))
                    .border(1.dp, Color.White.copy(alpha = 0.18f), CircleShape)
                    .clickable { showQueue = true },
                contentAlignment = Alignment.Center,
            ) {
                val hasFailure = queue.isNotEmpty() && queue.all { it.status == DownloadStatus.Failed }
                if (hasFailure) {
                    Icon(Icons.Rounded.ErrorOutline, contentDescription = "Downloads", tint = MaterialTheme.colorScheme.error)
                } else {
                    DownloadProgressRing(
                        progress = DownloadsRepository.queueProgress(uiState),
                        size = 32.dp,
                        icon = Icons.Rounded.Download,
                    )
                }
            }
            if (count > 1) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .offset(x = 4.dp, y = (-2).dp)
                        .size(18.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = count.coerceAtMost(99).toString(),
                        color = MaterialTheme.colorScheme.onPrimary,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
    }

    if (showQueue) {
        DownloadsQueueSheet(onDismiss = { showQueue = false })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadsQueueSheet(onDismiss: () -> Unit) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val uiState by DownloadsRepository.uiState.collectAsStateWithLifecycle()
    val resolving by DownloadsRepository.resolving.collectAsStateWithLifecycle()
    val queue = remember(uiState.items) {
        uiState.items
            .filter { it.status != DownloadStatus.Completed }
            .sortedWith(
                compareBy<DownloadItem> {
                    when (it.status) {
                        DownloadStatus.Downloading -> 0
                        DownloadStatus.Queued -> 1
                        DownloadStatus.Paused -> 2
                        DownloadStatus.Failed -> 3
                        DownloadStatus.Completed -> 4
                    }
                }.thenBy { it.createdAtEpochMs },
            )
    }
    val dismiss: () -> Unit = { scope.launch { dismissNuvioBottomSheet(sheetState = sheetState, onDismiss = onDismiss) } }

    NuvioModalBottomSheet(onDismissRequest = dismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = nuvioSafeBottomPadding(12.dp)),
        ) {
            Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
                Text("Downloads", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                val waiting = queue.count { it.status == DownloadStatus.Queued } + resolving.size
                Text(
                    text = when {
                        queue.isEmpty() && resolving.isEmpty() -> "Alles heruntergeladen"
                        waiting > 0 -> "$waiting ${if (waiting == 1) "wartet" else "warten"} in der Warteschlange"
                        else -> "Läuft"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 520.dp)) {
                items(items = resolving.entries.toList(), key = { "resolving-" + it.key }) { (key, request) ->
                    QueueRow(
                        imageUrl = request.episodeThumbnail ?: request.background ?: request.poster,
                        title = request.title,
                        subtitle = queueEpisodeLine(request.seasonNumber, request.episodeNumber, request.episodeTitle),
                        status = "Bester MP4-Link wird gesucht …",
                        progress = null,
                        showProgress = true,
                        trailing = {
                            IconButton(onClick = { DownloadsRepository.cancelResolving(key) }) {
                                Icon(Icons.Rounded.Close, contentDescription = "Abbrechen")
                            }
                        },
                    )
                }
                items(items = queue, key = { it.id }) { item ->
                    QueueRow(
                        imageUrl = DownloadsRepository.thumbnailUri(item),
                        title = item.title,
                        subtitle = listOfNotNull(
                            queueEpisodeLine(item.seasonNumber, item.episodeNumber, item.episodeTitle),
                            item.partLabel,
                        ).joinToString(" · ").ifBlank { null },
                        status = queueStatusLine(item),
                        statusIsError = item.status == DownloadStatus.Failed,
                        progress = item.totalBytes?.takeIf { it > 0L }?.let { item.progressFraction },
                        showProgress = item.status != DownloadStatus.Failed,
                        trailing = {
                            when (item.status) {
                                DownloadStatus.Downloading, DownloadStatus.Queued ->
                                    IconButton(onClick = { DownloadsRepository.pauseDownload(item.id) }) {
                                        Icon(Icons.Rounded.Pause, contentDescription = "Pausieren")
                                    }
                                DownloadStatus.Paused ->
                                    IconButton(onClick = { DownloadsRepository.resumeDownload(item.id) }) {
                                        Icon(Icons.Rounded.PlayArrow, contentDescription = "Fortsetzen")
                                    }
                                DownloadStatus.Failed ->
                                    IconButton(onClick = { DownloadsRepository.retryDownload(item.id) }) {
                                        Icon(Icons.Rounded.Refresh, contentDescription = "Erneut versuchen")
                                    }
                                DownloadStatus.Completed -> Unit
                            }
                            IconButton(onClick = { DownloadsRepository.cancelDownload(item.id) }) {
                                Icon(Icons.Rounded.Close, contentDescription = "Download abbrechen")
                            }
                        },
                    )
                }
            }
            TextButton(
                onClick = {
                    dismiss()
                    DownloadsNavigation.open?.invoke(null, "Downloads")
                },
                modifier = Modifier.align(Alignment.CenterHorizontally).padding(top = 6.dp),
            ) {
                Text("Alle Downloads anzeigen")
            }
        }
    }
}

@Composable
private fun QueueRow(
    imageUrl: String?,
    title: String,
    subtitle: String?,
    status: String,
    progress: Float?,
    showProgress: Boolean,
    statusIsError: Boolean = false,
    trailing: @Composable () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        NuvioAsyncImage(
            model = imageUrl,
            contentDescription = title,
            modifier = Modifier
                .width(104.dp)
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(6.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentScale = ContentScale.Crop,
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(
                status,
                style = MaterialTheme.typography.labelSmall,
                color = if (statusIsError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (showProgress) {
                if (progress != null) {
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().padding(top = 2.dp))
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(top = 2.dp))
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) { trailing() }
    }
}

internal fun queueEpisodeLine(season: Int?, episode: Int?, episodeTitle: String?): String? {
    if (season == null || episode == null) return null
    val code = "S$season E$episode"
    val name = episodeTitle?.trim()?.takeIf { it.isNotBlank() }
    return if (name != null) "$code · $name" else code
}

internal fun queueStatusLine(item: DownloadItem): String {
    val total = item.totalBytes?.takeIf { it > 0L }
    val percent = total?.let { ((item.downloadedBytes.toDouble() / it.toDouble()) * 100).toInt().coerceIn(0, 100) }
    return when (item.status) {
        DownloadStatus.Downloading ->
            if (total != null) "${formatDownloadBytes(item.downloadedBytes)} von ${formatDownloadBytes(total)} · $percent %"
            else "Wird heruntergeladen · ${formatDownloadBytes(item.downloadedBytes)}"
        DownloadStatus.Queued ->
            if (item.downloadedBytes > 0L && total != null) {
                "In der Warteschlange · ${formatDownloadBytes(item.downloadedBytes)} von ${formatDownloadBytes(total)}"
            } else {
                "In der Warteschlange"
            }
        DownloadStatus.Paused ->
            if (total != null) "Pausiert · ${formatDownloadBytes(item.downloadedBytes)} von ${formatDownloadBytes(total)}"
            else "Pausiert"
        DownloadStatus.Failed -> item.errorMessage?.takeIf { it.isNotBlank() }?.let { "Fehlgeschlagen · $it" } ?: "Fehlgeschlagen"
        DownloadStatus.Completed -> formatDownloadBytes(item.sizeBytes)
    }
}

// ---- landscape title card (Home, Library, Downloads) ---------------------------------------------------------------

/** All downloads grouped by series or film, newest first. */
internal fun List<DownloadItem>.downloadTitleGroups(): List<List<DownloadItem>> =
    groupBy { it.parentMetaId }
        .values
        .sortedByDescending { group -> group.maxOf { it.createdAtEpochMs } }

internal fun List<DownloadItem>.titleGroupDetail(): String {
    val first = first()
    val size = formatDownloadBytes(sumOf { it.sizeBytes })
    val episodes = episodeCount()
    return if (first.isEpisode) {
        "$episodes ${if (episodes == 1) "Folge" else "Folgen"} · $size"
    } else {
        "Film · $size"
    }
}

/**
 * Large landscape picture of a downloaded series or film with its name below, like Netflix's downloads page.
 * Uses the artwork stored with the download, so it also looks right without internet.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DownloadTitleCard(
    group: List<DownloadItem>,
    modifier: Modifier = Modifier,
    selected: Boolean? = null,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
) {
    val first = group.first()
    val active = group.firstOrNull { it.isActive || it.status == DownloadStatus.Paused }
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .combinedClickable(onClick = onClick, onLongClick = onLongClick),
        ) {
            NuvioAsyncImage(
                model = DownloadsRepository.backgroundUri(first),
                contentDescription = first.title,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0.55f to Color.Transparent,
                            1f to Color.Black.copy(alpha = 0.7f),
                        ),
                    ),
            )
            Text(
                text = if (first.isEpisode) {
                    group.episodeCount().let { "$it ${if (it == 1) "Folge" else "Folgen"}" }
                } else {
                    "Film"
                },
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(8.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(Color.Black.copy(alpha = 0.6f))
                    .padding(horizontal = 7.dp, vertical = 3.dp),
                style = MaterialTheme.typography.labelSmall,
                color = Color.White,
                fontWeight = FontWeight.SemiBold,
            )
            if (active != null && selected == null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp)
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.6f)),
                    contentAlignment = Alignment.Center,
                ) {
                    DownloadProgressRing(progress = active.ringProgress(), size = 28.dp)
                }
            } else if (!first.isEpisode && first.isPlayable && selected == null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.55f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = "Abspielen", tint = Color.White)
                }
            }
            if (selected != null) {
                SelectionMark(selected = selected, modifier = Modifier.align(Alignment.TopEnd).padding(8.dp))
            }
        }
        Text(
            text = first.title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = group.titleGroupDetail(),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

@Composable
internal fun SelectionMark(selected: Boolean, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(28.dp)
            .clip(CircleShape)
            .background(if (selected) Color.White else Color.Black.copy(alpha = 0.45f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = if (selected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
            contentDescription = if (selected) "Ausgewählt" else "Nicht ausgewählt",
            tint = if (selected) MaterialTheme.colorScheme.primary else Color.White,
            modifier = Modifier.size(28.dp),
        )
    }
}

/** Opens a title group: a series opens its downloaded episodes, a finished film plays right away. */
internal fun openDownloadGroup(group: List<DownloadItem>) {
    val first = group.first()
    if (!first.isEpisode && first.isPlayable) {
        DownloadsNavigation.play?.invoke(first)
    } else {
        DownloadsNavigation.open?.invoke(first.parentMetaId, first.title)
    }
}

/** Episodes in a group; the parts of a split episode count once. */
internal fun List<DownloadItem>.episodeCount(): Int = map { it.episodeContentKey }.distinct().size

internal fun formatDownloadBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 ${localizedByteUnit("MB")}"
    val kib = 1024.0
    val mib = kib * 1024.0
    val gib = mib * 1024.0
    val value = bytes.toDouble()
    fun oneDecimal(v: Double): String {
        val tenths = (v * 10.0).toLong()
        return "${tenths / 10},${tenths % 10}"
    }
    return when {
        value >= gib -> "${oneDecimal(value / gib)} ${localizedByteUnit("GB")}"
        value >= mib -> "${(value / mib).toLong()} ${localizedByteUnit("MB")}"
        value >= kib -> "${(value / kib).toLong()} ${localizedByteUnit("KB")}"
        else -> "$bytes ${localizedByteUnit("B")}"
    }
}
