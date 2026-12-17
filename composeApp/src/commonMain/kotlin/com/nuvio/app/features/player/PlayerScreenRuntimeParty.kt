package com.nuvio.app.features.player

import androidx.compose.animation.AnimatedVisibility
import com.nuvio.app.features.party.OwnSeek
import com.nuvio.app.features.party.PartyMember
import com.nuvio.app.features.party.AvatarStack
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.animation.togetherWith
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.core.tween
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeContent
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import co.touchlab.kermit.Logger
import com.nuvio.app.features.party.ActiveParty
import com.nuvio.app.features.party.PartyAction
import com.nuvio.app.core.sync.AppForegroundMonitor
import com.nuvio.app.core.sync.AppVisibility
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.features.party.PartyChat
import com.nuvio.app.features.party.PartyCorrection
import com.nuvio.app.features.party.PartyEvent
import com.nuvio.app.features.party.PartyMedia
import com.nuvio.app.features.party.PartyMemberStatus
import com.nuvio.app.features.party.PartyNotice
import com.nuvio.app.features.party.PartyPanel
import com.nuvio.app.features.party.PartyPlayback
import com.nuvio.app.features.party.PartyRepository
import com.nuvio.app.features.party.PARTY_SOURCE_POLL_MS
import com.nuvio.app.features.party.PartySource
import com.nuvio.app.features.party.PartySeekBrake
import com.nuvio.app.features.party.PartySourceChoice
import com.nuvio.app.features.party.choosePartySource
import com.nuvio.app.features.party.isSearchingPartySource
import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.downloads.DownloadsRepository
import com.nuvio.app.features.streams.SmartStreamSelector
import com.nuvio.app.features.party.PartyStream
import com.nuvio.app.features.party.isShareableStreamUrl
import com.nuvio.app.core.ui.DialogButtonStyle
import com.nuvio.app.features.party.ConfirmDialog
import com.nuvio.app.features.party.PartyMove
import com.nuvio.app.features.party.displayTitle
import com.nuvio.app.features.party.PartySync
import com.nuvio.app.features.party.message
import com.nuvio.app.features.party.UnreadBadge
import com.nuvio.app.features.party.messageRes
import com.nuvio.app.features.party.partyMediaKey
import com.nuvio.app.isDesktop
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.party_action_paused
import nuvio.composeapp.generated.resources.party_action_resumed
import nuvio.composeapp.generated.resources.party_action_seeked
import nuvio.composeapp.generated.resources.party_action_speed
import nuvio.composeapp.generated.resources.party_behind
import nuvio.composeapp.generated.resources.party_caught_up
import nuvio.composeapp.generated.resources.party_host_only_note
import nuvio.composeapp.generated.resources.party_paused_for_you
import nuvio.composeapp.generated.resources.party_reconnecting
import nuvio.composeapp.generated.resources.party_switch_confirm
import nuvio.composeapp.generated.resources.party_switch_message
import nuvio.composeapp.generated.resources.party_switch_title
import nuvio.composeapp.generated.resources.party_waiting
import nuvio.composeapp.generated.resources.party_waiting_for
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource
import kotlin.math.abs
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

internal val PlayerScreenRuntime.partyKey: String
    get() = partyMediaKey(parentMetaType, parentMetaId, activeSeasonNumber, activeEpisodeNumber)

internal val PlayerScreenRuntime.isPartySynced: Boolean
    get() = PartyRepository.state.value.party?.media?.key == partyKey

internal val PlayerScreenRuntime.isPartyControlLocked: Boolean
    get() = PartyRepository.state.value.party?.let { party -> !party.canControl && party.media.key == partyKey } == true

internal fun PlayerScreenRuntime.partyBlocksControl(): Boolean {
    if (!isPartyControlLocked) return false
    scope.launch { showPartyMessage(getString(Res.string.party_host_only_note)) }
    return true
}

internal fun PlayerScreenRuntime.showPartyMessage(message: String) {
    if (isDesktop) {
        partyMessage = message
        partyMessageToken += 1L
    } else {
        showGestureMessage(message)
    }
}

internal fun PlayerScreenRuntime.openPartyPanel() {
    if (PartyChat.unread.value > 0) showPartyChat = true
    showPartyPanel = true
    if (!isDesktop) controlsVisible = false
    partyPanelToken += 1L
}

internal fun PlayerScreenRuntime.switchPartyMedia() {
    PartyRepository.publishMedia(currentPartyMedia(), positionMs = playbackSnapshot.positionMs)
}

internal fun PlayerScreenRuntime.watchWithParty() {
    val media = PartyRepository.state.value.party?.media ?: return
    showPartyPanel = false
    flushWatchProgress()
    args.onOpenPartyMedia(media)
}

internal fun PlayerScreenRuntime.catchUpWithParty() {
    partyBehind = false
    showPartyPanel = false
}

internal fun PlayerScreenRuntime.leaveParty() {
    showPartyPanel = false
    PartyRepository.leave()
}

internal fun PlayerScreenRuntime.endParty() {
    showPartyPanel = false
    PartyRepository.end()
}

internal fun PlayerScreenRuntime.toggleOwnPlayback(revealControls: Boolean = true) {
    if (revealControls) controlsVisible = true
    when {
        shouldPlay -> {
            partyBehind = true
            shouldPlay = false
            playerController?.pause()
        }
        partyBehind -> {
            shouldPlay = true
            playerController?.play()
        }
        else -> partyBlocksControl()
    }
}

internal fun PlayerScreenRuntime.ownSeekTarget(targetMs: Long): Long? {
    val playback = PartyRepository.playback.value ?: return targetMs
    val partyPositionMs = PartySync.expectedPositionMs(playback, PartyRepository.nowMs(), playbackSnapshot.durationMs)
    return when (val seek = PartySync.ownSeek(targetMs, partyPositionMs, partyBehind)) {
        is OwnSeek.Behind -> {
            partyBehind = true
            seek.positionMs
        }
        OwnSeek.CatchUp -> {
            partyBehind = false
            null
        }
        OwnSeek.Blocked -> {
            partyBlocksControl()
            null
        }
    }
}

internal fun PlayerScreenRuntime.currentPartyMedia(): PartyMedia = PartyMedia(
    type = contentType ?: parentMetaType,
    metaId = parentMetaId,
    metaType = parentMetaType,
    videoId = activeVideoId,
    season = activeSeasonNumber,
    episode = activeEpisodeNumber,
    title = title,
    episodeTitle = activeEpisodeTitle,
    description = activePauseDescription?.take(DESCRIPTION_LIMIT),
    poster = poster,
    background = background,
    logo = logo,
    source = PartySource(
        infoHash = activeTorrentInfoHash,
        fileIdx = activeTorrentFileIdx,
        filename = activeSourceFilename ?: activeTorrentFilename,
        bingeGroup = currentStreamBingeGroup,
        addonId = activeProviderAddonId,
        name = activeStreamTitle,
    ),
)

internal fun PlayerScreenRuntime.currentPartyStream(): PartyStream? {
    val stream = activeStream ?: return null
    if (!isShareableStreamUrl(activeSourceUrl) || activeSourceAudioUrl != null) return null
    return PartyStream(
        mediaKey = partyKey,
        url = activeSourceUrl,
        headers = activeSourceHeaders,
        responseHeaders = activeSourceResponseHeaders,
        name = stream.name,
        description = stream.description,
        addonName = stream.addonName,
        addonId = stream.addonId,
        addonLogo = stream.addonLogo,
        filename = activeSourceFilename ?: stream.behaviorHints.filename,
        videoSize = stream.behaviorHints.videoSize,
        bingeGroup = stream.behaviorHints.bingeGroup,
        streamType = activeStreamType,
        badges = stream.badges,
    )
}

internal fun PlayerScreenRuntime.partyBaseRate(): Float =
    PartyRepository.playback.value?.rate ?: playbackSnapshot.playbackSpeed

internal fun PlayerScreenRuntime.currentPlaybackPositionMs(): Long {
    val snapshot = playbackSnapshot
    if (!snapshot.isPlaying || snapshot.isLoading) return snapshot.positionMs
    val elapsedMs = playbackSnapshotMark?.elapsedNow()?.inWholeMilliseconds?.coerceIn(0L, 1_000L) ?: 0L
    return snapshot.positionMs + (elapsedMs * snapshot.playbackSpeed).toLong()
}

internal fun PlayerScreenRuntime.publishPartyPlayback(
    positionMs: Long = currentPlaybackPositionMs(),
    rate: Float = partyBaseRate(),
) {
    if (!isPartySynced) return
    PartyRepository.publishPlayback(paused = !shouldPlay, positionMs = positionMs, rate = rate)
}

internal fun PlayerScreenRuntime.startParty() {
    scope.launch {
        val error = PartyRepository.create(currentPartyMedia()) ?: return@launch
        val message = getString(error.messageRes)
        if (isDesktop) showPartyMessage(message) else NuvioToastController.show(message)
    }
}

private fun PlayerScreenRuntime.applyPartyPaused(paused: Boolean, force: Boolean) {
    if (!force && shouldPlay == !paused) return
    shouldPlay = !paused
    if (paused) playerController?.pause() else playerController?.play()
}

private fun PlayerScreenRuntime.handlePartyMediaChange(media: PartyMedia) {
    if (media.key == partyKey) return
    val season = media.season
    val episode = media.episode
    if (media.metaId == parentMetaId && isSeries && season != null && episode != null) {
        val video = playerMetaVideos.firstOrNull { it.season == season && it.episode == episode }
        if (video != null) {
            playPartyEpisode(media, video)
            return
        }
    }
    showPartyChat = false
    showPartyPanel = true
    partyPanelToken += 1L
}

/** The group moved to another episode: follow with the host's source, without asking for one. */
private fun PlayerScreenRuntime.playPartyEpisode(media: PartyMedia, video: MetaVideo) {
    cancelNextEpisodeAutoPlay()
    partyEpisodeJob?.cancel()
    showPartyPanel = false
    val downloaded = DownloadsRepository.findPlayableDownload(
        parentMetaId = parentMetaId,
        seasonNumber = video.season,
        episodeNumber = video.episode,
        videoId = video.id,
    )
    if (downloaded != null) {
        switchToDownloadedEpisode(downloaded, video)
        return
    }
    partyEpisodeJob = scope.launch {
        PlayerStreamsRepository.loadEpisodeStreams(
            type = contentType ?: parentMetaType,
            videoId = video.id,
            season = video.season,
            episode = video.episode,
        )
        val started = TimeSource.Monotonic.markNow()
        while (true) {
            val party = PartyRepository.state.value.party
            // Left the party, the group moved on, or this player is already there.
            if (party == null || party.media.key != media.key || partyKey == media.key) return@launch
            val state = PlayerStreamsRepository.episodeStreamsState.value
            val choice = choosePartySource(
                source = party.media.source,
                groups = state.groups,
                loading = state.isSearchingPartySource(),
                elapsedMs = started.elapsedNow().inWholeMilliseconds,
                shared = PartyRepository.sharedStream.value
                    ?.takeIf { it.mediaKey == media.key && !party.isHost }
                    ?.toStreamItem(),
                rank = { SmartStreamSelector.rank(it, parentMetaId) },
            )
            when (choice) {
                PartySourceChoice.Wait -> delay(PARTY_SOURCE_POLL_MS)
                is PartySourceChoice.Pick -> {
                    switchToEpisodeStream(choice.stream, video)
                    return@launch
                }
                PartySourceChoice.Nothing -> {
                    episodeStreamsPanelState = EpisodeStreamsPanelState(showStreams = true, selectedEpisode = video)
                    showEpisodesPanel = true
                    return@launch
                }
            }
        }
    }
}

@Composable
internal fun PlayerScreenRuntime.BindPartyEffects() {
    // This binding belongs to the player session, including background PiP.
    val partyState by PartyRepository.state.collectAsState()
    val partyId = partyState.party?.id
    val key = partyKey
    val sharing = partyState.party?.let { it.isHost && it.sharing } == true
    val sharedStream = if (sharing) currentPartyStream() else null

    DisposableEffect(playerController) {
        val source = playerController as? PlayerSystemControlSource
        // System controls follow the same party rules as the in-player controls.
        source?.setSystemControlHandler(object : PlayerSystemControlHandler {
            override fun handleSetPlaying(playing: Boolean): Boolean {
                if (!isPartySynced) return false
                setPlaybackPlaying(playing)
                return true
            }

            override fun handleSeekTo(positionMs: Long): Boolean {
                if (!isPartySynced) return false
                val targetMs = if (isPartyControlLocked) ownSeekTarget(positionMs) else positionMs
                if (targetMs != null) {
                    playerController?.seekTo(targetMs)
                    scheduleProgressSyncAfterSeek()
                    publishPartyPlayback(positionMs = targetMs)
                }
                return true
            }

            override fun handleSeekBy(offsetMs: Long): Boolean {
                if (!isPartySynced) return false
                this@BindPartyEffects.seekBy(offsetMs)
                return true
            }
        })
        onDispose { source?.setSystemControlHandler(null) }
    }

    val inParty = partyState.party?.media?.key == key
    LaunchedEffect(playerController, inParty) {
        playerController?.setPreciseSeek(inParty)
    }

    LaunchedEffect(sharing, sharedStream) {
        if (sharing) PartyRepository.shareStream(sharedStream)
    }

    LaunchedEffect(key) {
        partyBehind = false
        partySwitchPrompt = false
        val previous = partyPreviousKey
        partyPreviousKey = key
        val party = PartyRepository.state.value.party ?: return@LaunchedEffect
        if (previous != null && previous != key && party.media.key == previous) {
            PartyRepository.publishMedia(currentPartyMedia(), positionMs = 0L)
            return@LaunchedEffect
        }
        if (PartySync.moveFor(party, key) == PartyMove.None) return@LaunchedEffect
        // Wait until the title really plays: the group starts at this position.
        while (!initialLoadCompleted || !initialSeekApplied || playbackSnapshot.isLoading || playbackSnapshot.positionMs <= 0L) {
            delay(PARTY_TICK)
        }
        val current = PartyRepository.state.value.party ?: return@LaunchedEffect
        when (PartySync.moveFor(current, key)) {
            PartyMove.None -> Unit
            PartyMove.Silent -> switchPartyMedia()
            // Only once per player: whoever said no is not asked again on every episode.
            PartyMove.Ask -> if (previous != null) Unit else if (isDesktop) partySwitchPromptToken += 1L else partySwitchPrompt = true
        }
    }

    // The host changed the source in the middle of a title: guests who join later start with the new one.
    LaunchedEffect(partyId, key, activeStreamTitle, activeProviderAddonId) {
        val party = PartyRepository.state.value.party ?: return@LaunchedEffect
        if (party.isHost && party.media.key == key) {
            PartyRepository.publishMedia(currentPartyMedia(), positionMs = playbackSnapshot.positionMs)
        }
    }

    LaunchedEffect(Unit) {
        PartyRepository.events.collect { event ->
            if (isDesktop) showPartyMessage(event.message())
            if (event is PartyEvent.MediaChanged) handlePartyMediaChange(event.media)
        }
    }

    LaunchedEffect(Unit) {
        if (isDesktop) return@LaunchedEffect
        AppForegroundMonitor.events().collect { visibility ->
            partyAppInBackground = visibility == AppVisibility.Background
        }
    }

    LaunchedEffect(partyId) {
        if (partyId == null) {
            clearPartyNudge()
            return@LaunchedEffect
        }
        val clock = TimeSource.Monotonic
        var bufferingSince: TimeMark? = null
        var mismatchSince: TimeMark? = null
        var lastSeek: TimeMark? = null
        var lastCorrection: TimeMark? = null
        var lastSeq: Pair<Long, String?>? = null
        var lastStatus: Triple<PartyMemberStatus, String, Long?>? = null
        var wasInBackground = false
        var publishedInitial = false
        var seekLeadMs = 0L
        var measureSeekLead = false
        val seekBrake = PartySeekBrake()
        var wasBehind = false
        while (isActive) {
            delay(PARTY_TICK)
            val party = PartyRepository.state.value.party ?: break
            val snapshot = playbackSnapshot
            val awayFromPlayback = partyAppInBackground &&
                (playerController as? PlayerSystemControlSource)?.keepsPlaybackInBackground != true
            val resumedFromBackground = wasInBackground && !partyAppInBackground
            wasInBackground = partyAppInBackground
            if (resumedFromBackground) lastSeq = null
            val behindGap = PartyRepository.playback.value
                ?.takeIf { partyBehind && party.media.key == partyKey }
                ?.let { PartySync.expectedPositionMs(it, PartyRepository.nowMs(), snapshot.durationMs) - currentPlaybackPositionMs() }
            val status = when {
                errorMessage != null || awayFromPlayback -> PartyMemberStatus.Browsing
                behindGap != null -> PartyMemberStatus.Behind
                !initialLoadCompleted -> PartyMemberStatus.Loading
                snapshot.isLoading && !snapshot.isEnded -> {
                    val since = bufferingSince ?: clock.markNow().also { bufferingSince = it }
                    if (since.elapsedNow() > BUFFERING_REPORT_DELAY) PartyMemberStatus.Buffering else PartyMemberStatus.Ready
                }
                else -> {
                    bufferingSince = null
                    PartyMemberStatus.Ready
                }
            }
            val reportedStatus = Triple(
                status,
                partyKey,
                behindGap?.takeIf { status == PartyMemberStatus.Behind }?.let(PartySync::reportedGapMs),
            )
            if (reportedStatus != lastStatus) {
                lastStatus = reportedStatus
                PartyRepository.setLocalStatus(status, partyKey, reportedStatus.third)
            }

            val controller = playerController
            if (party.media.key != partyKey || controller == null || errorMessage != null || awayFromPlayback) {
                clearPartyNudge()
                continue
            }
            val playback = PartyRepository.playback.value
            if (playback == null) {
                if (initialLoadCompleted && !publishedInitial && party.isHost) {
                    publishedInitial = true
                    PartyRepository.publishPlayback(
                        paused = !shouldPlay,
                        positionMs = snapshot.positionMs,
                        rate = snapshot.playbackSpeed,
                    )
                }
                continue
            }
            publishedInitial = true
            if (!initialLoadCompleted) continue
            if (partyBehind && party.canControl) partyBehind = false
            if (partyBehind) {
                clearPartyNudge(playback)
                mismatchSince = null
                val gap = PartySync.expectedPositionMs(playback, PartyRepository.nowMs(), snapshot.durationMs) - currentPlaybackPositionMs()
                if (PartySync.shouldRejoin(gap, playing = shouldPlay && !snapshot.isLoading)) {
                    partyBehind = false
                } else {
                    val shown = partyBehindMs
                    if (shown == null || abs(gap - shown) >= BEHIND_DISPLAY_STEP_MS) partyBehindMs = gap.coerceAtLeast(0L)
                    wasBehind = true
                    continue
                }
            }
            if (wasBehind) {
                wasBehind = false
                lastSeq = null
                partyBehindMs = null
                if (!party.canControl) showPartyMessage(getString(Res.string.party_caught_up))
            }
            val expected = PartySync.expectedPositionMs(playback, PartyRepository.nowMs(), snapshot.durationMs)
            val identity = playback.seq to playback.memberId
            if (identity != lastSeq) {
                val forced = lastSeq == null
                lastSeq = identity
                applyPartyPaused(playback.paused, force = forced)
                val own = playback.memberId == party.memberId && !forced
                val distance = abs(snapshot.positionMs - expected)
                val held = seekBrake.blocks(distance, lastSeek?.elapsedNow()?.inWholeMilliseconds ?: Long.MAX_VALUE)
                if ((!own || playback.paused) && !held && distance > PartySync.PAUSED_TOLERANCE_MS) {
                    seekBrake.onSeek()
                    controller.seekTo(if (playback.paused) expected else expected + seekLeadMs)
                    measureSeekLead = !playback.paused
                }
                lastSeek = clock.markNow()
                if (partyRateNudge == null && abs(snapshot.playbackSpeed - playback.rate) > 0.01f) {
                    controller.setPlaybackSpeed(playback.rate)
                }
                mismatchSince = null
                continue
            }

            if (snapshot.isLoading || isScrubbingTimeline || snapshot.isEnded) {
                mismatchSince = null
                continue
            }

            if (snapshot.isPlaying != shouldPlay) {
                val since = mismatchSince ?: clock.markNow().also { mismatchSince = it }
                if (since.elapsedNow() > OUTSIDE_TOGGLE_DELAY) {
                    mismatchSince = null
                    when {
                        party.canControl -> {
                            shouldPlay = snapshot.isPlaying
                            PartyRepository.publishPlayback(
                                paused = !snapshot.isPlaying,
                                positionMs = snapshot.positionMs,
                                rate = playback.rate,
                            )
                        }
                        snapshot.isPlaying -> applyPartyPaused(playback.paused, force = true)
                        else -> {
                            partyBehind = true
                            shouldPlay = false
                        }
                    }
                }
                continue
            }
            mismatchSince = null

            val settled = lastSeek?.let { it.elapsedNow() > SEEK_SETTLE } ?: true
            val due = lastCorrection?.let { it.elapsedNow() >= CORRECTION_INTERVAL } ?: true
            if (!settled || !due) continue
            lastCorrection = clock.markNow()
            val drift = snapshot.positionMs - expected
            seekBrake.onSettled(abs(drift), playback.paused)
            if (measureSeekLead && !playback.paused) {
                measureSeekLead = false
                if (abs(drift) < MAX_SEEK_LEAD_MS) seekLeadMs = (seekLeadMs - drift).coerceIn(0L, MAX_SEEK_LEAD_MS)
            }
            val wanted = PartySync.correction(snapshot.positionMs, expected, playback, partyRateNudge != null)
            val held = wanted is PartyCorrection.Seek &&
                seekBrake.blocks(abs(drift), lastSeek?.elapsedNow()?.inWholeMilliseconds ?: Long.MAX_VALUE)
            when (val correction = if (held) PartySync.withoutSeek(snapshot.positionMs, expected, playback) else wanted) {
                is PartyCorrection.Seek -> {
                    partyLog.i { "Seeking $drift ms back into sync with ${seekLeadMs} ms lead" }
                    clearPartyNudge(playback)
                    val target = if (playback.paused) correction.positionMs else correction.positionMs + seekLeadMs
                    controller.seekTo(if (snapshot.durationMs > 0L) target.coerceAtMost(snapshot.durationMs) else target)
                    lastSeek = clock.markNow()
                    seekBrake.onSeek()
                    measureSeekLead = !playback.paused
                }
                is PartyCorrection.Nudge -> {
                    if (partyRateNudge != correction.rate) {
                        partyLog.i { "Nudging speed to ${correction.rate} for ${snapshot.positionMs - expected} ms drift" }
                        partyRateNudge = correction.rate
                        controller.setPlaybackSpeed(correction.rate)
                    }
                }
                PartyCorrection.InSync -> clearPartyNudge(playback)
            }
        }
        clearPartyNudge()
    }

    DisposableEffect(Unit) {
        onDispose {
            val party = PartyRepository.state.value.party ?: return@onDispose
            val playback = PartyRepository.playback.value
            val othersWatching = party.presence.values.any {
                it.memberId != party.memberId && it.mediaKey == party.media.key && it.status != PartyMemberStatus.Browsing
            }
            if (party.media.key == partyKey && playback != null && !playback.paused && !othersWatching) {
                PartyRepository.publishPlayback(paused = true, positionMs = playbackSnapshot.positionMs, rate = playback.rate)
            }
            PartyRepository.setLocalStatus(PartyMemberStatus.Browsing, null)
        }
    }
}

private fun PlayerScreenRuntime.clearPartyNudge(playback: PartyPlayback? = PartyRepository.playback.value) {
    if (partyRateNudge == null) return
    partyRateNudge = null
    playerController?.setPlaybackSpeed(playback?.rate ?: 1f)
}

@Composable
internal fun BoxScope.RenderParty(runtime: PlayerScreenRuntime) {
    val partyState by PartyRepository.state.collectAsStateWithLifecycle()
    val playback by PartyRepository.playback.collectAsStateWithLifecycle()
    val unread by PartyChat.unread.collectAsStateWithLifecycle()
    val notice = rememberPartyNotice()
    val party = partyState.party
    runtime.run {
        if (party != null) {
            PartyStatusPill(
                visible = (controlsVisible || partyPillPinned(party, playback, notice)) && !playerControlsLocked && !showPartyPanel,
                members = party.members,
                unread = unread,
                message = partyPillMessage(party, playback, notice),
                onClick = { openPartyPanel() },
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .windowInsetsPadding(WindowInsets.safeContent.only(WindowInsetsSides.Top))
                    .padding(top = metrics.verticalPadding / 4 + 8.dp),
            )
        }
        PartyPanel(
            visible = showPartyPanel,
            state = partyState,
            showChat = showPartyChat,
            onShowChatChange = { showPartyChat = it },
            playerMedia = currentPartyMedia(),
            isSupported = PartyRepository.available.collectAsStateWithLifecycle().value,
            canStart = PartyRepository.canUse,
            onStart = { startParty() },
            onSwitchParty = { switchPartyMedia() },
            onWatchWithParty = { watchWithParty() },
            onLeave = { leaveParty() },
            onEnd = { endParty() },
            onRemove = { member -> PartyRepository.removeMember(member.id) },
            onHostOnlyChange = { enabled -> PartyRepository.setHostOnly(enabled) },
            canShareStream = currentPartyStream() != null,
            onSharingChange = { enabled -> PartyRepository.setSharing(enabled) },
            behindMs = if (partyBehind) partyBehindMs ?: 0L else null,
            onCatchUp = { catchUpWithParty() },
            onDismiss = { showPartyPanel = false },
        )
        val promptVisible = partySwitchPrompt && party != null && PartySync.moveFor(party, partyKey) == PartyMove.Ask
        if (promptVisible) {
            ConfirmDialog(
                title = stringResource(Res.string.party_switch_title),
                message = stringResource(Res.string.party_switch_message, currentPartyMedia().displayTitle()),
                confirmLabel = stringResource(Res.string.party_switch_confirm),
                confirmStyle = DialogButtonStyle.Primary,
                onConfirm = {
                    partySwitchPrompt = false
                    switchPartyMedia()
                },
                onDismiss = { partySwitchPrompt = false },
            )
        }
    }
}

@Composable
internal fun rememberPartyNotice(): PartyNotice? {
    var notice by remember { mutableStateOf<PartyNotice?>(null) }
    LaunchedEffect(Unit) {
        PartyRepository.notices.collectLatest { next ->
            notice = next
            delay(NOTICE_DURATION)
            notice = null
        }
    }
    return notice
}

internal fun PlayerScreenRuntime.partyPillPinned(party: ActiveParty, playback: PartyPlayback?, notice: PartyNotice?): Boolean =
    party.waitingNames(playback).isNotEmpty() || !party.connected || notice != null || (partyBehind && !shouldPlay)

@Composable
internal fun PlayerScreenRuntime.partyPillMessage(party: ActiveParty, playback: PartyPlayback?, notice: PartyNotice?): String? {
    val waitingNames = party.waitingNames(playback)
    return when {
        !party.connected -> stringResource(Res.string.party_reconnecting)
        waitingNames.isNotEmpty() -> stringResource(Res.string.party_waiting_for, waitingNames.joinToString())
        playback?.waiting == true -> stringResource(Res.string.party_waiting)
        notice != null -> notice.text()
        partyBehind && !shouldPlay -> stringResource(Res.string.party_paused_for_you)
        partyBehind -> partyBehindMs?.let { stringResource(Res.string.party_behind, formatPlaybackTime(it)) }
        else -> null
    }
}

@Composable
private fun PartyNotice.text(): String = when (action) {
    PartyAction.Paused -> stringResource(Res.string.party_action_paused, name)
    PartyAction.Resumed -> stringResource(Res.string.party_action_resumed, name)
    PartyAction.Seeked -> stringResource(Res.string.party_action_seeked, name, formatPlaybackTime(positionMs))
    PartyAction.Speed -> stringResource(Res.string.party_action_speed, name, formatPlaybackSpeedLabel(rate))
}

private fun ActiveParty.waitingNames(playback: PartyPlayback?): List<String> {
    if (playback?.paused != true || !playback.waiting) return emptyList()
    return PartySync.waitingMemberIds(this, emptySet())
        .filter { it != memberId }
        .mapNotNull { id -> member(id)?.displayName }
}

@Composable
private fun PartyStatusPill(
    visible: Boolean,
    members: List<PartyMember>,
    unread: Int,
    message: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier
                .clip(CircleShape)
                .clickable(onClick = onClick)
                .animateContentSize()
                .padding(6.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AvatarStack(
                members = members,
                size = 28.dp,
                ringColor = Color.Black.copy(alpha = 0.5f),
            )
            UnreadBadge(count = unread, icon = true)
            AnimatedContent(
                targetState = message,
                transitionSpec = {
                    (fadeIn(tween(200)) + slideInVertically(tween(240)) { it / 2 }) togetherWith
                        (fadeOut(tween(120)) + slideOutVertically(tween(160)) { -it / 2 })
                },
            ) { text ->
                if (text != null) {
                    Text(
                        text = text,
                        style = MaterialTheme.typography.labelLarge.copy(
                            shadow = Shadow(color = Color.Black.copy(alpha = 0.8f), blurRadius = 12f),
                        ),
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

private val partyLog = Logger.withTag("Party")
private val PARTY_TICK = 250.milliseconds
private val NOTICE_DURATION = 3_000.milliseconds
private val BUFFERING_REPORT_DELAY = 1_000.milliseconds
private val OUTSIDE_TOGGLE_DELAY = 1_200.milliseconds
private val SEEK_SETTLE = 2_500.milliseconds
private val CORRECTION_INTERVAL = 500.milliseconds
private const val MAX_SEEK_LEAD_MS = 3_000L
private const val BEHIND_DISPLAY_STEP_MS = 1_000L
private const val DESCRIPTION_LIMIT = 600
