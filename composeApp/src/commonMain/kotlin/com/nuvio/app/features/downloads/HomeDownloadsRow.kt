package com.nuvio.app.features.downloads

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/**
 * WatchParty: "Deine Downloads" on Home, like Netflix: every downloaded (or downloading) series and film as a large
 * landscape picture with its name below. Hidden while there is nothing downloaded.
 */
@Composable
fun HomeDownloadsRow(
    modifier: Modifier = Modifier,
    sectionPadding: Dp = 16.dp,
) {
    val uiState by remember {
        DownloadsRepository.ensureLoaded()
        DownloadsRepository.uiState
    }.collectAsStateWithLifecycle()
    val groups = remember(uiState.items) {
        uiState.items.filter { it.status != DownloadStatus.Failed }.downloadTitleGroups()
    }
    if (groups.isEmpty()) return

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { DownloadsNavigation.open?.invoke(null, "Downloads") }
                .padding(horizontal = sectionPadding, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(Icons.Rounded.DownloadDone, contentDescription = null, tint = MaterialTheme.colorScheme.onSurface)
            Text(
                "Deine Downloads",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            Text("Alle", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Icon(
                Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        LazyRow(
            contentPadding = PaddingValues(horizontal = sectionPadding),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(groups, key = { it.first().parentMetaId }) { group ->
                DownloadTitleCard(
                    group = group,
                    modifier = Modifier.width(250.dp),
                    onClick = { openDownloadGroup(group) },
                )
            }
        }
    }
}

/**
 * Home without internet: only the downloads, as a grid of large landscape pictures. Everything here comes from the
 * device (pictures, names, files).
 */
@Composable
fun HomeOfflineDownloads(
    modifier: Modifier = Modifier,
    sectionPadding: Dp = 16.dp,
) {
    val uiState by remember {
        DownloadsRepository.ensureLoaded()
        DownloadsRepository.uiState
    }.collectAsStateWithLifecycle()
    val groups = remember(uiState.items) { uiState.completedItems.downloadTitleGroups() }

    Column(
        modifier = modifier.fillMaxWidth().padding(horizontal = sectionPadding),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(Icons.Rounded.CloudOff, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp))
            Column {
                Text("Du bist offline", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface)
                Text(
                    "Deine Downloads kannst du trotzdem schauen.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        DownloadTitleGrid(groups = groups, onClick = ::openDownloadGroup)
    }
}

/** Library → Downloads: the downloaded series and films with a link to the full downloads page. */
@Composable
fun LibraryDownloadsGrid(
    groups: List<List<DownloadItem>>,
    onOpenAll: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val total = groups.sumOf { group -> group.sumOf { it.sizeBytes } }
            Text(
                "Auf diesem Gerät · ${formatDownloadBytes(total)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            if (onOpenAll != null) {
                androidx.compose.material3.TextButton(onClick = onOpenAll) { Text("Verwalten") }
            }
        }
        DownloadTitleGrid(groups = groups, onClick = ::openDownloadGroup)
    }
}

/** Grid of landscape title cards; the number of columns follows the screen width (iPad: 3–4). */
@Composable
internal fun DownloadTitleGrid(
    groups: List<List<DownloadItem>>,
    modifier: Modifier = Modifier,
    selection: Set<String>? = null,
    onClick: (List<DownloadItem>) -> Unit,
    onLongClick: ((List<DownloadItem>) -> Unit)? = null,
) {
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val spacing = 14.dp
        val columns = ((maxWidth + spacing) / (240.dp + spacing)).toInt().coerceIn(2, 5)
        Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
            groups.chunked(columns).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(spacing)) {
                    row.forEach { group ->
                        DownloadTitleCard(
                            group = group,
                            modifier = Modifier.weight(1f),
                            selected = selection?.let { group.first().parentMetaId in it },
                            onClick = { onClick(group) },
                            onLongClick = onLongClick?.let { { it(group) } },
                        )
                    }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}
