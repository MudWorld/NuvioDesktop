package com.nuvio.app.features.player

import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.addons.enabledAddons
import com.nuvio.app.features.debrid.DebridSettingsRepository
import com.nuvio.app.features.debrid.DirectDebridPlayableResult
import com.nuvio.app.features.debrid.DirectDebridPlaybackResolver
import com.nuvio.app.features.debrid.toastMessage
import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.downloads.DownloadsRepository
import com.nuvio.app.features.player.skip.NextEpisodeInfo
import com.nuvio.app.features.player.skip.PlayerNextEpisodeRules
import com.nuvio.app.features.streams.StreamAutoPlayMode
import com.nuvio.app.features.streams.StreamAutoPlaySelector
import com.nuvio.app.features.streams.StreamAutoPlaySource
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.SmartStreamSelector
import com.nuvio.app.features.watching.domain.isShortPlaceholderDuration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.TimeSource

internal fun PlayerScreenRuntime.isAtNextEpisodeThreshold(): Boolean {
    if (playbackSnapshotKey != activePlaybackKey || playbackSnapshot.isLoading ||
        !initialSeekApplied || isScrubbingTimeline || errorMessage != null ||
        isShortPlaceholderDuration(playbackSnapshot.durationMs)
    ) return false
    // Preload: trigger source fetch at 70% of the episode or shortly before the card appears
    if (playerSettingsUiState.preloadNextEpisodeSources && !nextEpisodePreloadTriggered && nextEpisodeInfo != null) {
        val preloadLeadMs = maxOf(playerSettingsUiState.streamAutoPlayTimeoutSeconds.toLong() * 1_000L, 10_000L)
            .coerceAtMost(30_000L)
        val shouldPreloadByProgress = playbackSnapshot.durationMs >= 60_000L &&
            playbackSnapshot.positionMs >= (playbackSnapshot.durationMs * 0.70).toLong()
        val shouldPreloadByCard = PlayerNextEpisodeRules.shouldShowNextEpisodeCard(
            positionMs = playbackSnapshot.positionMs + preloadLeadMs,
            durationMs = playbackSnapshot.durationMs,
            skipIntervals = skipIntervals,
            thresholdMode = playerSettingsUiState.nextEpisodeThresholdMode,
            thresholdPercent = playerSettingsUiState.nextEpisodeThresholdPercent,
            thresholdMinutesBeforeEnd = playerSettingsUiState.nextEpisodeThresholdMinutesBeforeEnd,
        )
        val shouldPreloadByEnd = playbackSnapshot.durationMs > 0L &&
            (playbackSnapshot.durationMs - playbackSnapshot.positionMs) <= preloadLeadMs
        if (shouldPreloadByProgress || shouldPreloadByCard || shouldPreloadByEnd) {
            preloadNextEpisodeSources()
        }
    }
    return playbackSnapshot.isEnded || PlayerNextEpisodeRules.shouldShowNextEpisodeCard(
        positionMs = playbackSnapshot.positionMs,
        durationMs = playbackSnapshot.durationMs,
        skipIntervals = skipIntervals,
        thresholdMode = playerSettingsUiState.nextEpisodeThresholdMode,
        thresholdPercent = playerSettingsUiState.nextEpisodeThresholdPercent,
        thresholdMinutesBeforeEnd = playerSettingsUiState.nextEpisodeThresholdMinutesBeforeEnd,
    )
}

internal fun PlayerScreenRuntime.cancelNextEpisodeAutoPlay() {
    nextEpisodeAutoPlayJob?.cancel()
    nextEpisodeAutoPlayJob = null
    nextEpisodeAutoPlayAutomatic = false
    nextEpisodeAutoPlaySearching = false
    nextEpisodeAutoPlaySourceName = null
    nextEpisodeAutoPlayCountdown = null
}

internal fun CoroutineScope.launchPlayerNextEpisodeAutoPlay(
    previousJob: Job?,
    nextEpisodeInfo: NextEpisodeInfo?,
    allEpisodes: List<MetaVideo>,
    parentMetaId: String,
    parentMetaType: String,
    contentType: String?,
    settings: PlayerSettingsUiState,
    currentStreamBingeGroup: String?,
    onDownloadedEpisodeSelected: (DownloadItem, MetaVideo) -> Unit,
    onEpisodeStreamSelected: (StreamItem, MetaVideo) -> Unit,
    onManualSelectionRequired: (MetaVideo) -> Unit,
    onSearchingChanged: (Boolean) -> Unit,
    onSourceNameChanged: (String?) -> Unit,
    onCountdownChanged: (Int?) -> Unit,
    onNextEpisodeCardVisibleChanged: (Boolean) -> Unit,
): Job? {
    val nextVideoId = nextEpisodeInfo?.videoId ?: return null
    val nextVideo = allEpisodes.firstOrNull { video -> video.id == nextVideoId } ?: return null
    if (nextEpisodeInfo.hasAired != true) return null

    val downloadedNextEpisode = DownloadsRepository.findPlayableDownload(
        parentMetaId = parentMetaId,
        seasonNumber = nextVideo.season,
        episodeNumber = nextVideo.episode,
        videoId = nextVideo.id,
    )
    if (downloadedNextEpisode != null) {
        onDownloadedEpisodeSelected(downloadedNextEpisode, nextVideo)
        return null
    }

    previousJob?.cancel()
    onSearchingChanged(true)
    onSourceNameChanged(null)
    onCountdownChanged(null)

    val type = contentType ?: parentMetaType
    val shouldAutoSelectInManualMode =
        settings.streamAutoPlayMode == StreamAutoPlayMode.MANUAL &&
            (
                settings.streamAutoPlayNextEpisodeEnabled ||
                    settings.streamAutoPlayPreferBingeGroup
                )

    val bingeGroupOnlyManualMode =
        shouldAutoSelectInManualMode &&
            (!settings.streamAutoPlayNextEpisodeEnabled ||
                !settings.streamAutoPlayNextEpisodeFallbackEnabled) &&
            settings.streamAutoPlayPreferBingeGroup

    val effectiveMode = if (shouldAutoSelectInManualMode) {
        StreamAutoPlayMode.FIRST_STREAM
    } else {
        settings.streamAutoPlayMode
    }
    val effectiveSource = if (shouldAutoSelectInManualMode) {
        StreamAutoPlaySource.ALL_SOURCES
    } else {
        settings.streamAutoPlaySource
    }
    val effectiveSelectedAddons = if (shouldAutoSelectInManualMode) {
        emptySet()
    } else {
        settings.streamAutoPlaySelectedAddons
    }
    val effectiveSelectedPlugins = if (shouldAutoSelectInManualMode) {
        emptySet()
    } else {
        settings.streamAutoPlaySelectedPlugins
    }
    val effectiveRegex = if (shouldAutoSelectInManualMode) {
        ""
    } else {
        settings.streamAutoPlayRegex
    }
    val preferredBingeGroup = if (settings.streamAutoPlayPreferBingeGroup) {
        currentStreamBingeGroup
    } else {
        null
    }

    return launch {
        PlayerStreamsRepository.loadEpisodeStreams(
            type = type,
            videoId = nextVideo.id,
            season = nextVideo.season,
            episode = nextVideo.episode,
        )

        suspend fun finish(selectedStream: StreamItem?) {
            val selected = selectedStream?.let { stream ->
                when (val result = DirectDebridPlaybackResolver.resolveToPlayableStream(stream, nextVideo.season, nextVideo.episode)) {
                    is DirectDebridPlayableResult.Success -> result.stream
                    else -> {
                        result.toastMessage()?.let { NuvioToastController.show(it) }
                        PlayerStreamsRepository.loadEpisodeStreams(
                            type = type,
                            videoId = nextVideo.id,
                            season = nextVideo.season,
                            episode = nextVideo.episode,
                            forceRefresh = true,
                        )
                        null
                    }
                }
            }
            onSearchingChanged(false)
            if (selected != null) {
                onSourceNameChanged((selected.name?.takeIf { it.isNotBlank() } ?: selected.addonName).trim())
                for (i in 3 downTo 1) {
                    onCountdownChanged(i)
                    delay(1000)
                }
                onEpisodeStreamSelected(selected, nextVideo)
                onNextEpisodeCardVisibleChanged(false)
                onCountdownChanged(null)
                onSourceNameChanged(null)
            } else {
                onManualSelectionRequired(nextVideo)
                onNextEpisodeCardVisibleChanged(false)
            }
        }

        // WatchParty: SMART mode takes the provider used for this series (or the best MP4) as soon as it shows up,
        // and never waits longer than SmartStreamSelector.MAX_WAIT_MS.
        if (settings.streamAutoPlayMode == StreamAutoPlayMode.SMART) {
            val debrid = DebridSettingsRepository.snapshot()
            val started = TimeSource.Monotonic.markNow()
            var smartSelected: StreamItem? = null
            while (true) {
                val state = PlayerStreamsRepository.episodeStreamsState.value
                val decision = SmartStreamSelector.decide(
                    streams = state.groups.flatMap { it.streams },
                    stillLoading = state.isAnyLoading || state.groups.any { it.isLoading },
                    elapsedMs = started.elapsedNow().inWholeMilliseconds,
                    seriesKey = parentMetaId,
                    bingeGroup = currentStreamBingeGroup,
                    debridEnabled = debrid.canResolvePlayableLinks,
                )
                when (decision) {
                    is SmartStreamSelector.Decision.Select -> { smartSelected = decision.stream; break }
                    SmartStreamSelector.Decision.Nothing -> break
                    SmartStreamSelector.Decision.Wait -> delay(400L)
                }
            }
            finish(smartSelected)
            return@launch
        }

        if (effectiveMode == StreamAutoPlayMode.MANUAL) {
            onSearchingChanged(false)
            onNextEpisodeCardVisibleChanged(false)
            onManualSelectionRequired(nextVideo)
            return@launch
        }

        val installedAddonNames = AddonRepository.uiState.value.addons
            .enabledAddons()
            .map { it.displayTitle }
            .toSet()
        val debridSettings = DebridSettingsRepository.snapshot()

        val timeoutSeconds = settings.streamAutoPlayTimeoutSeconds
        var autoSelectTriggered = false
        var selectedStream: StreamItem? = null
        val autoSelectSettled = CompletableDeferred<Unit>()

        fun settleAutoSelect() {
            if (!autoSelectSettled.isCompleted) {
                autoSelectSettled.complete(Unit)
            }
        }

        fun selectStream(stream: StreamItem) {
            autoSelectTriggered = true
            selectedStream = stream
            settleAutoSelect()
        }

        fun finishWithoutSelection() {
            autoSelectTriggered = true
            settleAutoSelect()
        }

        fun trySelectStream(streams: List<StreamItem>): StreamItem? =
            StreamAutoPlaySelector.selectAutoPlayStream(
                streams = streams,
                mode = effectiveMode,
                regexPattern = effectiveRegex,
                source = effectiveSource,
                installedAddonNames = installedAddonNames,
                selectedAddons = effectiveSelectedAddons,
                selectedPlugins = effectiveSelectedPlugins,
                preferredBingeGroup = preferredBingeGroup,
                preferBingeGroupInSelection = settings.streamAutoPlayPreferBingeGroup,
                bingeGroupOnly = bingeGroupOnlyManualMode,
                debridEnabled = debridSettings.canResolvePlayableLinks,
                activeResolverProviderId = debridSettings.activeResolverProviderId,
            )

        fun tryBingeGroupOnly(streams: List<StreamItem>): StreamItem? {
            if (preferredBingeGroup == null || !settings.streamAutoPlayPreferBingeGroup) return null
            return StreamAutoPlaySelector.selectAutoPlayStream(
                streams = streams,
                mode = effectiveMode,
                regexPattern = effectiveRegex,
                source = effectiveSource,
                installedAddonNames = installedAddonNames,
                selectedAddons = effectiveSelectedAddons,
                selectedPlugins = effectiveSelectedPlugins,
                preferredBingeGroup = preferredBingeGroup,
                preferBingeGroupInSelection = true,
                bingeGroupOnly = true,
                debridEnabled = debridSettings.canResolvePlayableLinks,
                activeResolverProviderId = debridSettings.activeResolverProviderId,
            )
        }

        val selectionCoordinator = NextEpisodeStreamSelectionCoordinator(
            selectAfterDelay = ::trySelectStream,
            selectPreferred = ::tryBingeGroupOnly,
        )

        fun applySelectionDecision(decision: NextEpisodeStreamSelectionDecision) {
            if (autoSelectTriggered) return
            when (decision) {
                is NextEpisodeStreamSelectionDecision.Selected -> selectStream(decision.stream)
                NextEpisodeStreamSelectionDecision.ManualSelection -> finishWithoutSelection()
                NextEpisodeStreamSelectionDecision.Waiting -> Unit
            }
        }

        val innerJob = launch {
            PlayerStreamsRepository.episodeStreamsState.collectLatest { state ->
                applySelectionDecision(selectionCoordinator.onStreamsChanged(state))
            }
        }

        val timeoutMs = timeoutSeconds * 1_000L
        val isBoundedTimeout = timeoutSeconds in 1..30

        if (isBoundedTimeout) {
            withTimeoutOrNull(timeoutMs) { autoSelectSettled.await() }
        }
        applySelectionDecision(
            selectionCoordinator.onSelectionDelayElapsed(PlayerStreamsRepository.episodeStreamsState.value),
        )
        val completed = withTimeoutOrNull(NEXT_EPISODE_HARD_TIMEOUT_MS) { autoSelectSettled.await() }
        innerJob.cancel()
        if (completed == null && !autoSelectTriggered) {
            val allStreams = PlayerStreamsRepository.episodeStreamsState.value.groups.flatMap { it.streams }
            trySelectStream(allStreams)?.let(::selectStream) ?: finishWithoutSelection()
        }

        finish(selectedStream)
    }
}

internal fun PlayerScreenRuntime.preloadNextEpisodeSources() {
    if (nextEpisodePreloadTriggered) return
    val nextEp = nextEpisodeInfo ?: return
    if (nextEp.hasAired != true) return
    val type = contentType ?: return

    nextEpisodePreloadTriggered = true
    nextEpisodePreloadJob?.cancel()
    nextEpisodePreloadJob = scope.launch {
        PlayerStreamsRepository.loadEpisodeStreams(
            type = type,
            videoId = nextEp.videoId,
            season = nextEp.season,
            episode = nextEp.episode
        )
    }
}

internal fun PlayerScreenRuntime.cancelNextEpisodePreload() {
    nextEpisodePreloadJob?.cancel()
    nextEpisodePreloadJob = null
    nextEpisodePreloadTriggered = false
}

/**
 * WatchParty: the next part of a split episode from the downloads ("Teil 2/2" after "Teil 1/2"), from the
 * beginning. Returns false when there is no next part or it is not downloaded.
 */
internal fun PlayerScreenRuntime.continueWithDownloadedSplitPart(): Boolean {
    val label = nextSplitPartLabel(activeStream?.name ?: activeStreamTitle) ?: return false
    val season = activeSeasonNumber
    val episodeNumber = activeEpisodeNumber
    val item = DownloadsRepository.downloadedSplitPart(parentMetaId, season, episodeNumber, label) ?: return false
    val episode = playerMetaVideos.firstOrNull { it.season == season && it.episode == episodeNumber }
        ?: MetaVideo(
            id = activeVideoId?.takeIf { it.isNotBlank() } ?: item.videoId,
            title = activeEpisodeTitle?.takeIf { it.isNotBlank() } ?: item.episodeTitle.orEmpty(),
            thumbnail = item.episodeThumbnail,
            season = season,
            episode = episodeNumber,
            overview = item.episodeOverview,
        )
    nextEpisodeAutoPlayJob?.cancel()
    nextEpisodeAutoPlaySearching = false
    nextEpisodeAutoPlayCountdown = null
    showNextEpisodeCard = false
    switchToDownloadedEpisode(item, episode)
    activeInitialPositionMs = 0L
    activeInitialProgressFraction = null
    return true
}

// ---- WatchParty: episodes split for German TV ("Teil 1/2", "Teil 2/2" from the Aniworld plugin) ----------------

private val splitPartPattern = Regex("""Teil (\d+)/(\d+)""")

/** "Teil 2/2" when [streamName] is part 1 of 2, null when it is not a split episode or already the last part. */
internal fun nextSplitPartLabel(streamName: String?): String? {
    val match = splitPartPattern.find(streamName ?: return null) ?: return null
    val part = match.groupValues[1].toIntOrNull() ?: return null
    val total = match.groupValues[2].toIntOrNull() ?: return null
    return if (part < total) "Teil ${part + 1}/$total" else null
}

/**
 * Instead of the next episode, plays the next part of the current one: same episode, the link named [label],
 * preferably from the same hoster and in the same format as the part that just ended, from the beginning.
 * Returns false when the current link is not a part with a successor.
 */
internal fun PlayerScreenRuntime.continueWithNextSplitPart(): Boolean {
    val current = activeStream
    val label = nextSplitPartLabel(current?.name ?: activeStreamTitle) ?: return false
    // a downloaded next part plays from the device (also offline)
    if (continueWithDownloadedSplitPart()) return true
    val videoId = activeVideoId ?: return false
    val type = contentType ?: parentMetaType
    val season = activeSeasonNumber
    val episodeNumber = activeEpisodeNumber
    val currentHost = current?.name?.substringAfterLast(" · ")
    val currentFormat = current?.let(SmartStreamSelector::format)
    nextEpisodeAutoPlayJob?.cancel()
    nextEpisodeAutoPlaySearching = true
    nextEpisodeAutoPlaySourceName = null
    nextEpisodeAutoPlayCountdown = null
    nextEpisodeAutoPlayJob = scope.launch {
        PlayerStreamsRepository.loadSources(type = type, videoId = videoId, season = season, episode = episodeNumber)
        val started = TimeSource.Monotonic.markNow()
        var chosen: StreamItem? = null
        while (started.elapsedNow().inWholeMilliseconds < SmartStreamSelector.MAX_WAIT_MS) {
            val state = PlayerStreamsRepository.sourceState.value
            val loading = state.isAnyLoading || state.groups.any { it.isLoading }
            val candidates = state.groups.flatMap { it.streams }
                .filter { it.name?.contains(label) == true && it.playableDirectUrl != null }
            fun rank(s: StreamItem): Int =
                (if (currentHost != null && s.name?.substringAfterLast(" · ") == currentHost) 2 else 0) +
                    (if (currentFormat != null && SmartStreamSelector.format(s) == currentFormat) 1 else 0) +
                    (if (SmartStreamSelector.format(s) == SmartStreamSelector.Format.MP4) 1 else 0)
            val best = candidates.maxByOrNull(::rank)
            if (best != null && (!loading || rank(best) >= 3)) { chosen = best; break }
            if (!loading) break
            delay(400L)
        }
        nextEpisodeAutoPlaySearching = false
        val part = chosen
        if (part == null) {
            showNextEpisodeCard = false
            openSourcesPanel()
            return@launch
        }
        nextEpisodeAutoPlaySourceName = label
        for (i in 3 downTo 1) {
            nextEpisodeAutoPlayCountdown = i
            delay(1000)
        }
        nextEpisodeAutoPlayCountdown = null
        nextEpisodeAutoPlaySourceName = null
        showNextEpisodeCard = false
        switchToSource(part)
        if (activeStream == part) {
            // a new part starts at its beginning, not at the position where the previous part ended
            activeInitialPositionMs = 0L
            activeInitialProgressFraction = null
        }
    }
    return true
}
