package com.nuvio.app.features.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.features.settings.SourceLanguageMode
import com.nuvio.app.features.settings.SourceLanguageOverride
import com.nuvio.app.features.settings.ThemeSettingsRepository
import com.nuvio.app.features.streams.SmartStreamSelector
import com.nuvio.app.features.streams.SourcePreferenceRepository
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.epochMs
import com.nuvio.app.isDesktop
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.wp_sleep_timer_end_of_episode
import nuvio.composeapp.generated.resources.wp_sleep_timer_minutes
import nuvio.composeapp.generated.resources.wp_sleep_timer_off
import nuvio.composeapp.generated.resources.wp_sleep_timer_paused
import nuvio.composeapp.generated.resources.wp_sleep_timer_set
import nuvio.composeapp.generated.resources.wp_source_fallback_switched
import org.jetbrains.compose.resources.getString

/** Point 5: the subtitle language that follows the source language of this title, or null. */
internal val PlayerScreenRuntime.sourceLanguageSubtitleTarget: String?
    get() {
        if (!WatchPartyPlayerExtras.current().subtitlesFollowSourceLanguage) return null
        return when (ThemeSettingsRepository.effectiveSourceLanguageMode(parentMetaId)) {
            SourceLanguageMode.ENGLISH_ONLY -> "en"
            SourceLanguageMode.GERMAN_ONLY -> "de"
            SourceLanguageMode.BOTH -> null
        }
    }

/** Point 3: the best-ranked stream that was not tried yet. */
internal fun <T> nextUntriedStream(ranked: List<T>, tried: Set<String>, keyOf: (T) -> String?): T? =
    ranked.firstOrNull { candidate -> keyOf(candidate)?.let { it !in tried } ?: false }

/**
 * Point 3: true when the source has not started after the grace time. In a watch party the group can be
 * paused while this device is still loading, so there the pause does not count as "nothing to do".
 */
internal fun sourceFailedToStart(
    positionMs: Long,
    isLoading: Boolean,
    shouldPlay: Boolean,
    inParty: Boolean,
    initialLoadCompleted: Boolean,
): Boolean {
    if (inParty) return !initialLoadCompleted
    return shouldPlay && !(positionMs > 0L && !isLoading)
}

internal fun StreamItem.fallbackKey(): String? =
    playerSourceIdentityKey() ?: playableDirectUrl ?: infoHash

@Composable
internal fun PlayerScreenRuntime.BindWatchPartyExtrasEffects() {
    val extras by WatchPartyPlayerExtras.state.collectAsStateWithLifecycle()

    // The player is the active title for every reader of the per-title source language.
    LaunchedEffect(parentMetaId) {
        SourceLanguageOverride.setActiveContent(parentMetaId)
    }

    // Point 7: filler data for "skip filler" also when the player was opened from Continue Watching.
    LaunchedEffect(playerMeta?.id, playerMetaVideos.size) {
        playerMeta?.let { com.nuvio.app.features.details.AnimeFillerRepository.ensureLoaded(it) }
    }

    // Point 21: the PC is a remote-control receiver (iPad / iPhone send the commands).
    if (com.nuvio.app.features.remote.RemoteControlRepository.isReceiver) {
        LaunchedEffect(Unit) {
            com.nuvio.app.features.remote.RemoteControlRepository.commands.collect { command ->
                when (command.action) {
                    com.nuvio.app.features.remote.RemoteCommand.PLAY_PAUSE -> togglePlayback(revealControls = true)
                    com.nuvio.app.features.remote.RemoteCommand.SEEK_BY -> seekBy(command.value, revealControls = true)
                    com.nuvio.app.features.remote.RemoteCommand.SEEK_TO -> finishTimelineSeek(command.value.coerceAtLeast(0L))
                    com.nuvio.app.features.remote.RemoteCommand.STOP -> requestBack()
                }
            }
        }
        LaunchedEffect(Unit) {
            try {
                while (true) {
                    val snapshot = playbackSnapshot
                    com.nuvio.app.features.remote.RemoteControlRepository.updatePlaying(
                        com.nuvio.app.features.remote.RemotePlaying(
                            title = listOfNotNull(
                                title,
                                activeSeasonNumber?.let { season -> activeEpisodeNumber?.let { "S${season}E$it" } },
                            ).joinToString(" "),
                            positionMs = snapshot.positionMs / 5_000L * 5_000L,
                            durationMs = snapshot.durationMs,
                            paused = !snapshot.isPlaying,
                        ),
                    )
                    delay(5_000L)
                }
            } finally {
                com.nuvio.app.features.remote.RemoteControlRepository.updatePlaying(null)
            }
        }
    }

    // Friends: what runs here, their notifications, and the title for a watch party on request.
    LaunchedEffect(Unit) {
        val friends = com.nuvio.app.features.friends.FriendsRepository
        val player = com.nuvio.app.features.friends.FriendsPlayer(
            media = { currentPartyMedia() },
            isPlaying = { playbackSnapshot.isPlaying },
        )
        friends.playerStarted(player)
        try {
            while (true) {
                val snapshot = playbackSnapshot
                if (initialLoadCompleted && errorMessage == null) {
                    friends.reportActivity(
                        player = player,
                        positionMs = snapshot.positionMs,
                        durationMs = snapshot.durationMs,
                        paused = !shouldPlay,
                    )
                }
                delay(5_000L)
            }
        } finally {
            friends.playerClosed(player)
        }
    }
    LaunchedEffect(Unit) {
        com.nuvio.app.features.friends.FriendsRepository.noticeEvents.collect { notice ->
            // Questions and invitations get their own card with buttons.
            if (notice.invite == null) {
                val text = listOfNotNull(notice.text, notice.detail).joinToString(": ")
                if (isDesktop) {
                    showPartyMessage(text)
                } else {
                    NuvioToastController.show(text)
                }
            }
        }
    }

    // Point 16: night mode and the 200 % volume limit follow the switches live.
    LaunchedEffect(playerController, extras.nightModeEnabled) {
        playerController?.setNightMode(extras.nightModeEnabled)
    }
    LaunchedEffect(playerController, extras.volumeBoostEnabled) {
        playerController?.setVolumeBoost(extras.volumeBoostEnabled)
    }

    // Point 12: the second subtitle is cleared on every new source.
    LaunchedEffect(activeSourceUrl) {
        secondarySubtitleIndex = -1
    }
    LaunchedEffect(playerController, secondarySubtitleIndex) {
        playerController?.selectSecondarySubtitleTrack(secondarySubtitleIndex)
    }

    // Point 10: sleep timer.
    LaunchedEffect(sleepTimer) {
        val timer = sleepTimer as? SleepTimerMode.Minutes ?: return@LaunchedEffect
        val waitMs = timer.deadlineEpochMs - epochMs()
        if (waitMs > 0) delay(waitMs)
        if (sleepTimer == timer) pauseForSleepTimer()
    }
    LaunchedEffect(playbackSnapshot.isEnded) {
        if (playbackSnapshot.isEnded && sleepTimer is SleepTimerMode.EndOfEpisode) pauseForSleepTimer()
    }

    // Point 3: silent fallback – tried sources are remembered per episode.
    LaunchedEffect(activeVideoId) {
        if (fallbackVideoId != activeVideoId) {
            fallbackVideoId = activeVideoId
            fallbackTriedKeys.clear()
            fallbackAttempts = 0
        }
    }
    LaunchedEffect(activePlaybackKey, activeSourceUrl) {
        if (!extras.silentSourceFallbackEnabled) return@LaunchedEffect
        val url = activeSourceUrl.orEmpty()
        if (!url.startsWith("http", ignoreCase = true) && activeTorrentInfoHash == null) return@LaunchedEffect
        (activeSourceIdentityKey ?: url).takeIf { it.isNotBlank() }?.let(fallbackTriedKeys::add)
        val graceMs = if (activeTorrentInfoHash != null) 30_000L else 8_000L
        delay(graceMs)
        val failed = sourceFailedToStart(
            positionMs = playbackSnapshot.positionMs,
            isLoading = playbackSnapshot.isLoading,
            shouldPlay = shouldPlay,
            inParty = isPartySynced,
            initialLoadCompleted = initialLoadCompleted,
        )
        if (!failed || errorMessage != null) return@LaunchedEffect
        attemptSilentSourceFallback(reason = "timeout")
    }
    // Watch party: a source that got stuck in the middle would hold up the whole group.
    LaunchedEffect(activePlaybackKey, activeSourceUrl, playbackSnapshot.isLoading, initialLoadCompleted) {
        if (!extras.silentSourceFallbackEnabled || !playbackSnapshot.isLoading || !initialLoadCompleted) return@LaunchedEffect
        if (activeTorrentInfoHash != null || !activeSourceUrl.orEmpty().startsWith("http", ignoreCase = true)) return@LaunchedEffect
        delay(PARTY_STALL_MS)
        if (!isPartySynced || playbackSnapshot.isEnded || errorMessage != null) return@LaunchedEffect
        attemptSilentSourceFallback(reason = "stall")
    }
    LaunchedEffect(errorMessage) {
        if (errorMessage == null || !extras.silentSourceFallbackEnabled) return@LaunchedEffect
        attemptSilentSourceFallback(reason = "error")
    }
}

/** Pauses only this device: in a watch party the others keep watching (point 10). */
internal fun PlayerScreenRuntime.pauseForSleepTimer() {
    sleepTimer = SleepTimerMode.Off
    if (isPartySynced) partyBehind = true
    shouldPlay = false
    playerController?.pause()
    controlsVisible = true
    scope.launch {
        playerNotificationMessage = getString(Res.string.wp_sleep_timer_paused)
        playerNotificationToken += 1L
    }
}

/** Sets the sleep timer from a menu value (0 off, 1 end of episode, otherwise minutes). */
internal fun PlayerScreenRuntime.setSleepTimerFromMenu(value: Int) {
    sleepTimer = SleepTimerMode.fromMenuValue(value, epochMs())
    scope.launch {
        val label = sleepTimerLabel(sleepTimer)
        playerNotificationMessage = getString(Res.string.wp_sleep_timer_set, label)
        playerNotificationToken += 1L
    }
}

internal suspend fun sleepTimerLabel(mode: SleepTimerMode): String = when (mode) {
    SleepTimerMode.Off -> getString(Res.string.wp_sleep_timer_off)
    SleepTimerMode.EndOfEpisode -> getString(Res.string.wp_sleep_timer_end_of_episode)
    is SleepTimerMode.Minutes -> getString(Res.string.wp_sleep_timer_minutes, mode.minutes)
}

private suspend fun PlayerScreenRuntime.attemptSilentSourceFallback(reason: String) {
    if (fallbackInFlight || fallbackAttempts >= MAX_SILENT_FALLBACKS) return
    val videoId = activeVideoId ?: return
    // In a watch party everyone plays from their own source, so this only changes this device.
    fallbackInFlight = true
    try {
        var streams = sourceStreamsState.groups.flatMap { it.streams }
        if (streams.isEmpty()) {
            PlayerStreamsRepository.loadSources(
                type = contentType ?: parentMetaType,
                videoId = videoId,
                season = activeSeasonNumber,
                episode = activeEpisodeNumber,
            )
            var waitedMs = 0L
            while (waitedMs < 15_000L) {
                delay(500L)
                waitedMs += 500L
                streams = sourceStreamsState.groups.flatMap { it.streams }
                if (streams.isNotEmpty() && !sourceStreamsState.isAnyLoading) break
            }
        }
        if (videoId != activeVideoId) return
        val seriesKey = parentMetaId.takeIf { activeSeasonNumber != null || activeEpisodeNumber != null }
        val ranked = SmartStreamSelector.rank(streams, seriesKey)
        val next = nextUntriedStream(ranked, fallbackTriedKeys) { it.fallbackKey() } ?: return
        if (reason != "error") {
            activeStream?.let { SourcePreferenceRepository.recordFailure(SmartStreamSelector.providerKey(it)) }
        }
        next.fallbackKey()?.let(fallbackTriedKeys::add)
        fallbackAttempts += 1
        errorMessage = null
        switchToSource(next)
        val label = listOfNotNull(next.addonName.takeIf { it.isNotBlank() }, next.name?.takeIf { it.isNotBlank() })
            .joinToString(" · ")
        playerNotificationMessage = getString(Res.string.wp_source_fallback_switched, label)
        playerNotificationToken += 1L
    } finally {
        fallbackInFlight = false
    }
}

private const val MAX_SILENT_FALLBACKS = 3
private const val PARTY_STALL_MS = 12_000L
