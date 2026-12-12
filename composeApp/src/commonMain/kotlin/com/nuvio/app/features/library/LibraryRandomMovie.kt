package com.nuvio.app.features.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Casino
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.NuvioAsyncImage
import com.nuvio.app.features.shuffle.RandomTitlePicker
import com.nuvio.app.features.watched.WatchedRepository
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.wp_cancel
import nuvio.composeapp.generated.resources.wp_random_again
import nuvio.composeapp.generated.resources.wp_random_empty
import nuvio.composeapp.generated.resources.wp_random_more
import nuvio.composeapp.generated.resources.wp_random_movie
import nuvio.composeapp.generated.resources.wp_random_open
import nuvio.composeapp.generated.resources.wp_random_title
import org.jetbrains.compose.resources.stringResource

/** The movies of the library, without duplicates across sections. */
internal fun libraryMovies(items: List<LibraryItem>): List<LibraryItem> =
    items.filter { it.type.equals("movie", ignoreCase = true) }.distinctBy { it.id }

/** WatchParty point 14: dice button in the library header that suggests a random movie. */
@Composable
internal fun LibraryRandomMovieButton(
    items: List<LibraryItem>,
    onOpen: (LibraryItem) -> Unit,
) {
    var showDialog by remember { mutableStateOf(false) }
    IconButton(onClick = { showDialog = true }) {
        Icon(
            imageVector = Icons.Default.Casino,
            contentDescription = stringResource(Res.string.wp_random_movie),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (showDialog) {
        LibraryRandomMovieDialog(
            movies = libraryMovies(items),
            onOpen = { item ->
                showDialog = false
                onOpen(item)
            },
            onDismiss = { showDialog = false },
        )
    }
}

@Composable
private fun LibraryRandomMovieDialog(
    movies: List<LibraryItem>,
    onOpen: (LibraryItem) -> Unit,
    onDismiss: () -> Unit,
) {
    val watched by WatchedRepository.uiState.collectAsStateWithLifecycle()
    val progress by WatchProgressRepository.uiState.collectAsStateWithLifecycle()
    val picker = remember(movies) {
        RandomTitlePicker(
            items = movies,
            idOf = { it.id },
            isWatched = { movie ->
                watched.items.any { it.id == movie.id && it.season == null } ||
                    progress.entries.any { it.parentMetaId == movie.id && it.isEffectivelyCompleted }
            },
        )
    }
    var pick by remember(picker) { mutableStateOf(picker.pick()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(Res.string.wp_random_title)) },
        text = {
            val current = pick
            if (current == null) {
                Text(stringResource(Res.string.wp_random_empty))
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.clickable { onOpen(current.main) },
                    ) {
                        RandomPoster(current.main, Modifier.width(110.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = current.main.name,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            current.main.releaseInfo?.let {
                                Text(it, style = MaterialTheme.typography.bodySmall)
                            }
                            current.main.description?.let {
                                Text(
                                    text = it,
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 5,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    if (current.more.isNotEmpty()) {
                        Text(
                            text = stringResource(Res.string.wp_random_more),
                            style = MaterialTheme.typography.labelLarge,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            current.more.forEach { item ->
                                Column(
                                    modifier = Modifier
                                        .widthIn(max = 90.dp)
                                        .clickable { onOpen(item) },
                                ) {
                                    RandomPoster(item, Modifier.width(80.dp))
                                    Text(
                                        text = item.name,
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(top = 4.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            val current = pick
            if (current != null) {
                TextButton(onClick = { onOpen(current.main) }) { Text(stringResource(Res.string.wp_random_open)) }
            }
        },
        dismissButton = {
            Row {
                if (!picker.isEmpty) {
                    TextButton(onClick = { pick = picker.pick() }) { Text(stringResource(Res.string.wp_random_again)) }
                }
                TextButton(onClick = onDismiss) { Text(stringResource(Res.string.wp_cancel)) }
            }
        },
    )
}

@Composable
private fun RandomPoster(item: LibraryItem, modifier: Modifier) {
    NuvioAsyncImage(
        model = item.poster ?: item.banner,
        contentDescription = item.name,
        contentScale = ContentScale.Crop,
        modifier = modifier
            .aspectRatio(2f / 3f)
            .clip(RoundedCornerShape(8.dp)),
    )
}
