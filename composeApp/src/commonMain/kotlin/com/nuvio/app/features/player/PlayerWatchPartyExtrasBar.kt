package com.nuvio.app.features.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.wp_ends_at
import nuvio.composeapp.generated.resources.wp_night_mode
import nuvio.composeapp.generated.resources.wp_secondary_subtitle
import nuvio.composeapp.generated.resources.wp_secondary_subtitle_none
import nuvio.composeapp.generated.resources.wp_sleep_timer
import nuvio.composeapp.generated.resources.wp_sleep_timer_end_of_episode
import nuvio.composeapp.generated.resources.wp_sleep_timer_minutes
import nuvio.composeapp.generated.resources.wp_sleep_timer_off
import org.jetbrains.compose.resources.stringResource

/**
 * WatchParty extras on iPad / iPhone (the PC has them in its own controls page):
 * "Ends at" clock (17), sleep timer (10), night mode (16) and second subtitle (12).
 */
@Composable
internal fun PlayerScreenRuntime.WatchPartyPlayerExtrasBar(
    displayedPositionMs: Long,
    modifier: Modifier = Modifier,
) {
    val extras by WatchPartyPlayerExtras.state.collectAsStateWithLifecycle()
    var minuteOfDay by remember { mutableIntStateOf(localMinuteOfDay()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(15_000L)
            minuteOfDay = localMinuteOfDay()
        }
    }
    val endsAt = endsAtMinuteOfDay(
        positionMs = displayedPositionMs,
        durationMs = playbackSnapshot.durationMs,
        speed = playbackSnapshot.playbackSpeed,
        nowMinuteOfDay = minuteOfDay,
    )

    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (endsAt != null) {
            ExtrasChip(text = stringResource(Res.string.wp_ends_at, formatMinuteOfDay24h(endsAt)), active = false, onClick = null)
        }

        // Sleep timer
        var sleepMenuOpen by remember { mutableStateOf(false) }
        val offLabel = stringResource(Res.string.wp_sleep_timer_off)
        val endOfEpisodeLabel = stringResource(Res.string.wp_sleep_timer_end_of_episode)
        val minuteLabels = SleepTimerMode.MENU_VALUES.filter { it > 1 }
            .associateWith { stringResource(Res.string.wp_sleep_timer_minutes, it) }
        fun labelFor(value: Int) = when (value) {
            0 -> offLabel
            1 -> endOfEpisodeLabel
            else -> minuteLabels[value].orEmpty()
        }
        val currentValue = sleepTimer.menuValue()
        Box {
            ExtrasChip(
                text = if (currentValue == 0) stringResource(Res.string.wp_sleep_timer) else labelFor(currentValue),
                active = currentValue != 0,
                onClick = { sleepMenuOpen = true },
            )
            DropdownMenu(expanded = sleepMenuOpen, onDismissRequest = { sleepMenuOpen = false }) {
                SleepTimerMode.MENU_VALUES.forEach { value ->
                    DropdownMenuItem(
                        text = { Text(labelFor(value), fontWeight = if (value == currentValue) FontWeight.Bold else FontWeight.Normal) },
                        onClick = {
                            sleepMenuOpen = false
                            setSleepTimerFromMenu(value)
                        },
                    )
                }
            }
        }

        // Night mode
        ExtrasChip(
            text = stringResource(Res.string.wp_night_mode),
            active = extras.nightModeEnabled,
            onClick = { WatchPartyPlayerExtras.update { it.copy(nightModeEnabled = !it.nightModeEnabled) } },
        )

        // Second subtitle
        if (playerController?.supportsSecondarySubtitle == true && subtitleTracks.size >= 2) {
            var subsMenuOpen by remember { mutableStateOf(false) }
            Box {
                ExtrasChip(
                    text = stringResource(Res.string.wp_secondary_subtitle),
                    active = secondarySubtitleIndex >= 0,
                    onClick = { subsMenuOpen = true },
                )
                DropdownMenu(expanded = subsMenuOpen, onDismissRequest = { subsMenuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(Res.string.wp_secondary_subtitle_none)) },
                        onClick = {
                            subsMenuOpen = false
                            secondarySubtitleIndex = -1
                        },
                    )
                    subtitleTracks.filter { !it.isSelected }.forEach { track ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    track.label.ifBlank { track.language ?: track.id },
                                    fontWeight = if (track.index == secondarySubtitleIndex) FontWeight.Bold else FontWeight.Normal,
                                )
                            },
                            onClick = {
                                subsMenuOpen = false
                                secondarySubtitleIndex = track.index
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ExtrasChip(text: String, active: Boolean, onClick: (() -> Unit)?) {
    val shape = RoundedCornerShape(16.dp)
    Box(
        modifier = Modifier
            .clip(shape)
            .background(if (active) Color.White.copy(alpha = 0.9f) else Color.Black.copy(alpha = 0.5f))
            .border(1.dp, Color.White.copy(alpha = 0.2f), shape)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Text(
            text = text,
            color = if (active) Color.Black else Color.White.copy(alpha = 0.92f),
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}
