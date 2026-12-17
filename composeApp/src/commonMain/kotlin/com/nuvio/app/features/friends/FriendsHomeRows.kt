package com.nuvio.app.features.friends

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.features.catalog.CatalogTarget
import com.nuvio.app.features.home.HomeCatalogSection
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.home.components.HomeCatalogRowSection
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.friends_from
import nuvio.composeapp.generated.resources.friends_home_recommended
import nuvio.composeapp.generated.resources.friends_home_watchlists
import org.jetbrains.compose.resources.stringResource

/** Home screen: what friends recommended to me, and what is on their watch lists. */
@Composable
internal fun FriendsHomeRow(
    recommended: Boolean,
    sectionPadding: Dp,
    watchedKeys: Set<String>,
    fullyWatchedSeriesKeys: Set<String>,
    onPosterClick: ((MetaPreview) -> Unit)?,
    onPosterLongClick: ((MetaPreview) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val home by FriendsRepository.home.collectAsStateWithLifecycle()
    val items = if (recommended) home.recommended else home.watchlists
    if (items.isEmpty()) return
    // The line below the title names the friends; a menu or a click gets the untouched title again.
    val originals = items.associateBy { it.media.metaId }
    val entries = items.map { item ->
        item.media.toPreview().copy(releaseInfo = stringResource(Res.string.friends_from, item.from.joinToString(", ")))
    }
    fun original(preview: MetaPreview): MetaPreview = originals[preview.id]?.media?.toPreview() ?: preview
    HomeCatalogRowSection(
        section = HomeCatalogSection(
            key = if (recommended) "friends_recommended" else "friends_watchlists",
            title = stringResource(if (recommended) Res.string.friends_home_recommended else Res.string.friends_home_watchlists),
            subtitle = "",
            addonName = "",
            target = CatalogTarget.Library(contentType = "movie", sectionType = "friends"),
            items = entries,
        ),
        modifier = modifier.padding(bottom = 12.dp),
        sectionPadding = sectionPadding,
        watchedKeys = watchedKeys,
        fullyWatchedSeriesKeys = fullyWatchedSeriesKeys,
        onPosterClick = onPosterClick?.let { click -> { click(original(it)) } },
        onPosterLongClick = onPosterLongClick?.let { click -> { click(original(it)) } },
    )
}
