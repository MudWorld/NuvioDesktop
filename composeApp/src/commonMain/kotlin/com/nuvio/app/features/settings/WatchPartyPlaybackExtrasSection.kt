package com.nuvio.app.features.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.features.player.WatchPartyPlayerExtras
import com.nuvio.app.isDesktop
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.wp_extras_section
import nuvio.composeapp.generated.resources.wp_night_mode
import nuvio.composeapp.generated.resources.wp_night_mode_description
import nuvio.composeapp.generated.resources.wp_scrub_preview
import nuvio.composeapp.generated.resources.wp_scrub_preview_description
import nuvio.composeapp.generated.resources.wp_skip_filler
import nuvio.composeapp.generated.resources.wp_skip_filler_description
import nuvio.composeapp.generated.resources.wp_source_fallback
import nuvio.composeapp.generated.resources.wp_source_fallback_description
import nuvio.composeapp.generated.resources.wp_subtitles_follow_source
import nuvio.composeapp.generated.resources.wp_subtitles_follow_source_description
import nuvio.composeapp.generated.resources.wp_volume_boost
import nuvio.composeapp.generated.resources.wp_volume_boost_description
import org.jetbrains.compose.resources.stringResource

/** WatchParty switches in the playback settings (device-local, see [WatchPartyPlayerExtras]). */
@Composable
internal fun WatchPartyPlaybackExtrasSection(isTablet: Boolean) {
    val extras by WatchPartyPlayerExtras.state.collectAsStateWithLifecycle()
    SettingsSection(
        title = stringResource(Res.string.wp_extras_section),
        isTablet = isTablet,
    ) {
        SettingsGroup(isTablet = isTablet) {
            SettingsSwitchRow(
                title = stringResource(Res.string.wp_source_fallback),
                description = stringResource(Res.string.wp_source_fallback_description),
                checked = extras.silentSourceFallbackEnabled,
                isTablet = isTablet,
                onCheckedChange = { enabled -> WatchPartyPlayerExtras.update { it.copy(silentSourceFallbackEnabled = enabled) } },
            )
            SettingsGroupDivider(isTablet = isTablet)
            SettingsSwitchRow(
                title = stringResource(Res.string.wp_subtitles_follow_source),
                description = stringResource(Res.string.wp_subtitles_follow_source_description),
                checked = extras.subtitlesFollowSourceLanguage,
                isTablet = isTablet,
                onCheckedChange = { enabled -> WatchPartyPlayerExtras.update { it.copy(subtitlesFollowSourceLanguage = enabled) } },
            )
            SettingsGroupDivider(isTablet = isTablet)
            SettingsSwitchRow(
                title = stringResource(Res.string.wp_skip_filler),
                description = stringResource(Res.string.wp_skip_filler_description),
                checked = extras.skipFillerEpisodes,
                isTablet = isTablet,
                onCheckedChange = { enabled -> WatchPartyPlayerExtras.update { it.copy(skipFillerEpisodes = enabled) } },
            )
            SettingsGroupDivider(isTablet = isTablet)
            SettingsSwitchRow(
                title = stringResource(Res.string.wp_night_mode),
                description = stringResource(Res.string.wp_night_mode_description),
                checked = extras.nightModeEnabled,
                isTablet = isTablet,
                onCheckedChange = { enabled -> WatchPartyPlayerExtras.update { it.copy(nightModeEnabled = enabled) } },
            )
            if (!isDesktop) {
                SettingsGroupDivider(isTablet = isTablet)
                SettingsSwitchRow(
                    title = stringResource(Res.string.wp_volume_boost),
                    description = stringResource(Res.string.wp_volume_boost_description),
                    checked = extras.volumeBoostEnabled,
                    isTablet = isTablet,
                    onCheckedChange = { enabled -> WatchPartyPlayerExtras.update { it.copy(volumeBoostEnabled = enabled) } },
                )
            }
            SettingsGroupDivider(isTablet = isTablet)
            SettingsSwitchRow(
                title = stringResource(Res.string.wp_scrub_preview),
                description = stringResource(Res.string.wp_scrub_preview_description),
                checked = extras.scrubPreviewEnabled,
                isTablet = isTablet,
                onCheckedChange = { enabled -> WatchPartyPlayerExtras.update { it.copy(scrubPreviewEnabled = enabled) } },
            )
        }
    }
}
