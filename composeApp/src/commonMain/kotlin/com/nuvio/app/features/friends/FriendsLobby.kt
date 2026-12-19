package com.nuvio.app.features.friends

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtonStyle
import com.nuvio.app.core.ui.DialogButtons
import com.nuvio.app.core.ui.DialogSurface
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.home.HomeRepository
import com.nuvio.app.features.home.HomeUiState
import com.nuvio.app.features.library.LibraryRepository
import com.nuvio.app.features.library.LibraryUiState
import com.nuvio.app.features.library.toMetaPreview
import com.nuvio.app.features.party.ActiveParty
import com.nuvio.app.features.party.OpenSeat
import com.nuvio.app.features.party.PartyAvatar
import com.nuvio.app.features.party.PartyChat
import com.nuvio.app.features.party.PartyChatContent
import com.nuvio.app.features.party.PartyMedia
import com.nuvio.app.features.party.PartyPoll
import com.nuvio.app.features.party.PartyRepository
import com.nuvio.app.features.party.PartyTabs
import com.nuvio.app.features.party.formatPartyCode
import com.nuvio.app.features.party.partyInviteLink
import com.nuvio.app.features.party.presenceState
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

private const val POSTERS_PER_ROW = 3

/** The waiting room: room code, the people, a poll and the chat. */
@Composable
internal fun LobbyRoom(
    party: ActiveParty,
    onOpenMedia: (FriendMedia) -> Unit,
    onDetails: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = MaterialTheme.nuvio
    val clipboard = LocalClipboardManager.current
    val invite = stringResource(Res.string.party_invite_message, formatPartyCode(party.code), partyInviteLink(party.code))
    val copied = stringResource(Res.string.party_invite_copied)
    val copyInvite = {
        clipboard.setText(AnnotatedString(invite))
        NuvioToastController.show(copied)
    }
    val poll by PartyRepository.poll.collectAsStateWithLifecycle()
    val unread by PartyChat.unread.collectAsStateWithLifecycle()
    BoxWithConstraints(modifier = modifier.padding(horizontal = 12.dp)) {
        val pollRows = ((poll?.options?.size ?: 0) + POSTERS_PER_ROW - 1) / POSTERS_PER_ROW
        val posterHeight = posterHeight(maxWidth)
        // In a low window poll and chat take turns, otherwise the chat and the buttons would be pushed out.
        val takeTurns = poll != null && maxHeight < LOBBY_FIXED_HEIGHT + (posterHeight + 8.dp) * pollRows
        val avatarCount = ((maxWidth - 164.dp) / 44.dp).toInt().coerceAtLeast(1)
        var showChat by remember(poll?.id) { mutableStateOf(false) }
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(Res.string.wp_party_room_code),
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.colors.textMuted,
                    )
                    Text(
                        text = party.pin?.takeIf { it.isNotBlank() }?.toCharArray()?.joinToString(" ") ?: formatPartyCode(party.code),
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = tokens.colors.textPrimary,
                        maxLines = 1,
                    )
                }
                PanelIcon(Icons.Rounded.ContentCopy, stringResource(Res.string.party_copy_invite), copyInvite)
                PanelIcon(Icons.Rounded.Settings, stringResource(Res.string.party_lobby_details), onDetails)
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                party.members.take(avatarCount).forEach { member ->
                    PartyAvatar(
                        member = member,
                        size = 36.dp,
                        presence = party.presenceState(member),
                        ringColor = tokens.colors.surface,
                    )
                }
                if (party.members.size < party.maxMembers) {
                    Box(modifier = Modifier.clip(CircleShape).clickable(onClick = copyInvite)) { OpenSeat(size = 36.dp) }
                }
                Spacer(Modifier.weight(1f))
                Text(
                    text = stringResource(Res.string.party_seats, party.members.size, party.maxMembers),
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.colors.textMuted,
                    maxLines = 1,
                )
            }
            if (takeTurns) {
                PartyTabs(chatSelected = showChat, unread = unread, onSelect = { showChat = it })
            }
            if (!takeTurns || !showChat) {
                LobbyPoll(
                    party = party,
                    onOpenMedia = onOpenMedia,
                    modifier = if (takeTurns) Modifier.weight(1f).padding(bottom = 12.dp) else Modifier,
                    fill = takeTurns,
                )
            }
            if (!takeTurns || showChat) {
                PartyChatContent(
                    members = party.members,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                )
            }
        }
    }
}

private fun posterHeight(width: Dp): Dp = (width - 8.dp * (POSTERS_PER_ROW - 1)) / POSTERS_PER_ROW / POSTER_RATIO

/** The running poll, or the button with which the host starts one. */
@Composable
internal fun LobbyPoll(
    party: ActiveParty,
    onOpenMedia: (FriendMedia) -> Unit,
    modifier: Modifier = Modifier,
    showHint: Boolean = true,
    /** Use the given height: the buttons stay at the bottom, the titles get the rest. */
    fill: Boolean = false,
) {
    val tokens = MaterialTheme.nuvio
    val poll by PartyRepository.poll.collectAsStateWithLifecycle()
    var picking by remember { mutableStateOf(false) }
    val current = poll
    if (current != null) {
        PollCard(poll = current, party = party, onOpenMedia = onOpenMedia, modifier = modifier, fill = fill)
    } else {
        Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (showHint) Text(
                text = stringResource(if (party.isHost) Res.string.party_lobby_host_hint else Res.string.party_lobby_guest_hint),
                style = MaterialTheme.typography.bodySmall,
                color = tokens.colors.textSecondary,
            )
            if (party.isHost) {
                PanelButton(
                    text = stringResource(Res.string.party_poll_start),
                    primary = true,
                    modifier = Modifier.fillMaxWidth().height(38.dp),
                    onClick = { picking = true },
                )
            }
        }
    }
    if (picking) {
        PollPicker(
            onDismiss = { picking = false },
            onStart = { options ->
                picking = false
                PartyRepository.startPoll(options)
            },
        )
    }
}

@Composable
private fun PollCard(
    poll: PartyPoll,
    party: ActiveParty,
    onOpenMedia: (FriendMedia) -> Unit,
    modifier: Modifier,
    fill: Boolean,
) {
    val tokens = MaterialTheme.nuvio
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(Res.string.party_poll_title),
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = tokens.colors.textPrimary,
            )
            Text(
                text = stringResource(Res.string.party_poll_voted, poll.votes.size, party.members.size),
                style = MaterialTheme.typography.bodySmall,
                color = tokens.colors.textMuted,
            )
        }
        val rows = poll.options.chunked(POSTERS_PER_ROW)
        BoxWithConstraints(modifier = if (fill) Modifier.weight(1f) else Modifier) {
            val full = posterHeight(maxWidth)
            val height = if (fill) {
                ((maxHeight - 8.dp * (rows.size - 1)) / rows.size).coerceAtMost(full).coerceAtLeast(MIN_POSTER_HEIGHT)
            } else {
                full
            }
            Column(
                modifier = if (fill) Modifier.verticalScroll(rememberScrollState()) else Modifier,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                rows.forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { option ->
                            val count = poll.count(option)
                            PosterTile(
                                title = option.title,
                                poster = option.poster ?: option.background,
                                detail = stringResource(
                                    if (count == 1) Res.string.party_poll_vote_one else Res.string.party_poll_votes,
                                    count,
                                ),
                                selected = poll.votes[party.memberId] == option.key,
                                modifier = Modifier.weight(1f).height(height),
                                onClick = { PartyRepository.vote(option.key) },
                            )
                        }
                        repeat(POSTERS_PER_ROW - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
        if (party.isHost) {
            val leader = poll.leader
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PanelButton(
                    text = stringResource(Res.string.party_poll_end),
                    modifier = Modifier.height(38.dp),
                    onClick = PartyRepository::endPoll,
                )
                PanelButton(
                    text = leader?.let { stringResource(Res.string.party_poll_open, it.title) }
                        ?: stringResource(Res.string.party_poll_waiting),
                    primary = true,
                    enabled = leader != null,
                    modifier = Modifier.weight(1f).height(38.dp),
                    onClick = { leader?.let { onOpenMedia(it.toFriendMedia()) } },
                )
            }
        }
    }
}

@Composable
private fun PosterTile(
    title: String,
    poster: String?,
    detail: String?,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = MaterialTheme.nuvio
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier = modifier
            .clip(shape)
            .background(tokens.colors.surfaceCard)
            .clickable(onClick = onClick)
            .then(if (selected) Modifier.border(2.dp, tokens.colors.accent, shape) else Modifier),
        contentAlignment = Alignment.BottomStart,
    ) {
        if (poster != null) {
            AsyncImage(
                model = poster,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color.Black.copy(alpha = 0.68f))
                .padding(8.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            detail?.let { CardDetail(it) }
        }
    }
}

/** The host picks the titles from the own library, from friends and from the home page. */
@Composable
private fun PollPicker(onDismiss: () -> Unit, onStart: (List<PartyMedia>) -> Unit) {
    val library by LibraryRepository.uiState.collectAsStateWithLifecycle()
    val home by HomeRepository.uiState.collectAsStateWithLifecycle()
    val friends by FriendsRepository.home.collectAsStateWithLifecycle()
    val titles = remember(library.items, home.sections, friends) {
        pollTitles(library, friends, home)
    }
    DialogSurface(
        onDismissRequest = onDismiss,
        title = stringResource(Res.string.party_poll_start),
        message = stringResource(Res.string.party_poll_pick, PartyPoll.MIN_OPTIONS, PartyPoll.MAX_OPTIONS),
    ) {
        PollPickerContent(titles = titles, onDismiss = onDismiss, onStart = onStart)
    }
}

@Composable
internal fun PollPickerContent(
    titles: List<FriendMedia>,
    onDismiss: () -> Unit,
    onStart: (List<PartyMedia>) -> Unit,
    preselected: List<FriendMedia> = emptyList(),
) {
    var filter by remember { mutableStateOf("") }
    var chosen by remember { mutableStateOf(preselected) }
    val shown = remember(titles, filter) { titles.filter { it.title.contains(filter.trim(), ignoreCase = true) } }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        PanelTextField(
            value = filter,
            onValueChange = { filter = it },
            placeholder = stringResource(Res.string.party_poll_filter),
            onDone = {},
            modifier = Modifier.fillMaxWidth(),
        )
        if (shown.isEmpty()) {
            Text(
                text = stringResource(Res.string.party_poll_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.nuvio.colors.textMuted,
            )
        }
        LazyVerticalGrid(
            columns = GridCells.Fixed(POSTERS_PER_ROW),
            modifier = Modifier.fillMaxWidth().height(340.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(shown, key = { it.key }) { media ->
                val selected = chosen.any { it.key == media.key }
                PosterTile(
                    title = media.title,
                    poster = media.poster ?: media.background,
                    detail = null,
                    selected = selected,
                    modifier = Modifier.aspectRatio(POSTER_RATIO),
                    onClick = {
                        chosen = when {
                            selected -> chosen.filterNot { it.key == media.key }
                            chosen.size < PartyPoll.MAX_OPTIONS -> chosen + media
                            else -> chosen
                        }
                    },
                )
            }
        }
        DialogButtons {
            DialogButton(text = stringResource(Res.string.action_cancel), onClick = onDismiss)
            DialogButton(
                text = stringResource(Res.string.party_poll_start_count, chosen.size),
                style = DialogButtonStyle.Primary,
                enabled = chosen.size >= PartyPoll.MIN_OPTIONS,
                onClick = { onStart(chosen.map { it.toPollMedia() }) },
            )
        }
    }
}

/** Everything the host can put to the vote. */
internal fun pollTitles(
    library: LibraryUiState = LibraryRepository.uiState.value,
    friends: FriendsHome = FriendsRepository.home.value,
    home: HomeUiState = HomeRepository.uiState.value,
): List<FriendMedia> = pollCandidates(
    library = library.items.map { it.toMetaPreview().toFriendMedia() },
    friends = (friends.recommended + friends.watchlists).map { it.media },
    home = home.sections.flatMap { section -> section.items.map { it.toFriendMedia() } },
)

/** Own titles first, every title once, whole films and series only. */
internal fun pollCandidates(
    library: List<FriendMedia>,
    friends: List<FriendMedia>,
    home: List<FriendMedia>,
): List<FriendMedia> = (library + friends + home)
    .filter { it.metaId.isNotBlank() && it.title.isNotBlank() && it.metaType.lowercase() in POLL_TYPES }
    .map { it.copy(season = null, episode = null, episodeTitle = null) }
    .distinctBy { it.metaId }

internal fun FriendMedia.toPollMedia(): PartyMedia = PartyMedia(
    type = type.ifBlank { metaType },
    metaId = metaId,
    metaType = metaType.ifBlank { type },
    title = title,
    poster = poster,
    background = background,
)

private val POLL_TYPES = setOf("movie", "series", "anime")
private const val POSTER_RATIO = 0.72f
private val MIN_POSTER_HEIGHT = 92.dp

/** Code, people, poll heading, buttons and a chat that is still useful. */
private val LOBBY_FIXED_HEIGHT = 376.dp
