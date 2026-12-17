package com.nuvio.app.features.details.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.GroupAdd
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.settings.SourceLanguageMode
import com.nuvio.app.features.settings.SourceLanguageOverride
import com.nuvio.app.features.settings.ThemeSettingsRepository
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.friends_share_title
import nuvio.composeapp.generated.resources.wp_cancel
import nuvio.composeapp.generated.resources.wp_remote_play_on
import nuvio.composeapp.generated.resources.wp_reset_progress
import nuvio.composeapp.generated.resources.wp_reset_progress_confirm
import nuvio.composeapp.generated.resources.wp_reset_progress_confirm_body
import nuvio.composeapp.generated.resources.wp_reset_progress_confirm_title
import nuvio.composeapp.generated.resources.wp_title_language_both
import nuvio.composeapp.generated.resources.wp_title_language_english
import nuvio.composeapp.generated.resources.wp_title_language_german
import org.jetbrains.compose.resources.stringResource

/**
 * WatchParty actions for the detail page menu: the DE/EN switch for this one title (point 2) and
 * "Reset progress" (point 1, only when the title has progress). Emits its confirmation dialog
 * itself, so call it once per page from a composable.
 */
@Composable
fun watchPartyDetailExtraActions(meta: MetaDetails): List<DetailSecondaryAction> {
    // The page is the active title for every reader of the source language (stream search etc.).
    remember(meta.id) {
        SourceLanguageOverride.setActiveContent(meta.id)
        true
    }
    val overrides by SourceLanguageOverride.overrides.collectAsStateWithLifecycle()
    val deviceMode by ThemeSettingsRepository.sourceLanguageMode.collectAsStateWithLifecycle()
    val titleMode = overrides[meta.id] ?: deviceMode
    val progressState by WatchProgressRepository.uiState.collectAsStateWithLifecycle()
    val hasProgress = progressState.entries.any { it.parentMetaId == meta.id }
    var confirmReset by remember(meta.id) { mutableStateOf(false) }
    var showRemote by remember(meta.id) { mutableStateOf(false) }
    val remoteDevices by com.nuvio.app.features.remote.RemoteControlRepository.devices.collectAsStateWithLifecycle()

    if (showRemote) {
        // Series: continue where the last progress was, else first episode of season 1.
        val last = progressState.entries.filter { it.parentMetaId == meta.id }.maxByOrNull { it.lastUpdatedEpochMs }
        val firstEpisode = meta.videos.filter { (it.season ?: 0) > 0 }
            .minWithOrNull(compareBy({ it.season ?: 0 }, { it.episode ?: 0 }))
        val season = if (meta.type == "series") last?.seasonNumber ?: firstEpisode?.season else null
        val episode = if (meta.type == "series") last?.episodeNumber ?: firstEpisode?.episode else null
        com.nuvio.app.features.remote.RemoteControlDialog(
            media = com.nuvio.app.features.remote.RemoteMedia(
                type = meta.type,
                id = meta.id,
                season = season,
                episode = episode,
                title = meta.name,
                poster = meta.poster,
            ),
            onDismiss = { showRemote = false },
        )
    }

    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text(stringResource(Res.string.wp_reset_progress_confirm_title)) },
            text = { Text(stringResource(Res.string.wp_reset_progress_confirm_body, meta.name)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmReset = false
                    WatchProgressRepository.removeProgress(meta.id)
                }) { Text(stringResource(Res.string.wp_reset_progress_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmReset = false }) { Text(stringResource(Res.string.wp_cancel)) }
            },
        )
    }

    val languageLabel = stringResource(
        when (titleMode) {
            SourceLanguageMode.GERMAN_ONLY -> Res.string.wp_title_language_german
            SourceLanguageMode.ENGLISH_ONLY -> Res.string.wp_title_language_english
            SourceLanguageMode.BOTH -> Res.string.wp_title_language_both
        },
    )
    val resetLabel = stringResource(Res.string.wp_reset_progress)
    val remoteLabel = stringResource(Res.string.wp_remote_play_on)
    val friendsLabel = stringResource(Res.string.friends_share_title)
    val friendsAvailable by com.nuvio.app.features.friends.FriendsRepository.available.collectAsStateWithLifecycle()
    return buildList {
        if (friendsAvailable) {
            add(
                DetailSecondaryAction(
                    label = friendsLabel,
                    icon = Icons.Default.GroupAdd,
                    onClick = {
                        com.nuvio.app.features.friends.FriendsPanelController.shareMedia.value =
                            com.nuvio.app.features.friends.FriendMedia(
                                type = meta.type,
                                metaId = meta.id,
                                metaType = meta.type,
                                title = meta.name,
                                poster = meta.poster,
                                background = meta.background,
                                releaseInfo = meta.releaseInfo,
                                description = meta.description,
                            )
                    },
                ),
            )
        }
        add(
            DetailSecondaryAction(
                label = languageLabel,
                icon = Icons.Default.Translate,
                isActive = overrides.containsKey(meta.id),
                onClick = {
                    SourceLanguageOverride.set(
                        meta.id,
                        SourceLanguageOverride.toggledMode(titleMode, deviceMode),
                    )
                    SourceLanguageOverride.setActiveContent(meta.id)
                },
            ),
        )
        // Point 21: iPad / iPhone send this title to a PC of the same account.
        if (!com.nuvio.app.isDesktop && remoteDevices.values.any { it.platform == "pc" }) {
            add(
                DetailSecondaryAction(
                    label = remoteLabel,
                    icon = Icons.Default.Cast,
                    onClick = { showRemote = true },
                ),
            )
        }
        if (hasProgress) {
            add(
                DetailSecondaryAction(
                    label = resetLabel,
                    icon = Icons.Default.Replay,
                    onClick = { confirmReset = true },
                ),
            )
        }
    }
}
