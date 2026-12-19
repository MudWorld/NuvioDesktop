package com.nuvio.app.features.friends

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.nuvio.app.core.format.formatLocalTime
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.notifications.EpisodeReleaseNotificationsClock
import com.nuvio.app.features.party.HostOnlyNote
import com.nuvio.app.features.party.HostSettings
import com.nuvio.app.features.party.PartyActions
import com.nuvio.app.features.party.PartyAvatar
import com.nuvio.app.features.party.PartyChat
import com.nuvio.app.features.party.PartyChatContent
import com.nuvio.app.features.party.PartyError
import com.nuvio.app.features.party.PartyMedia
import com.nuvio.app.features.party.PartyMember
import com.nuvio.app.features.party.PartyOverview
import com.nuvio.app.features.party.PartyRepository
import com.nuvio.app.features.party.PartyTabs
import com.nuvio.app.features.party.PartyUiState
import com.nuvio.app.features.party.SeatsHero
import com.nuvio.app.features.party.UnreadBadge
import com.nuvio.app.features.party.displayTitle
import com.nuvio.app.features.party.isLobby
import com.nuvio.app.features.party.isValidPartyCode
import com.nuvio.app.features.party.lobbyPartyMedia
import com.nuvio.app.features.party.messageRes
import com.nuvio.app.features.party.normalizePartyCode
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

sealed interface FriendsPage {
    data object List : FriendsPage
    data object Party : FriendsPage
    data object Settings : FriendsPage
    data class Person(val userId: String, val together: Boolean = false) : FriendsPage
}

/** Where the friends list stands; shared by the bar on the right and the small window. */
object FriendsPanelController {
    val page = MutableStateFlow<FriendsPage>(FriendsPage.List)
    val lastRootPage = MutableStateFlow<FriendsPage>(FriendsPage.List)
    /** The small window is open. */
    val windowOpen = MutableStateFlow(false)
    /** A title waits for "send to friends". */
    val shareMedia = MutableStateFlow<FriendMedia?>(null)

    /** Opens a top-level tab ([FriendsPage.List] or [FriendsPage.Party]) and remembers it for Back. */
    fun selectRoot(target: FriendsPage) {
        if (target == FriendsPage.List || target == FriendsPage.Party) {
            lastRootPage.value = target
        }
        page.value = target
    }

    /** Opens the list at [target], in the bar or, where there is none, in the small window. */
    fun show(target: FriendsPage, inBar: Boolean) {
        selectRoot(target)
        if (inBar) {
            FriendsSettings.update { it.copy(expanded = true) }
        } else {
            windowOpen.value = true
        }
    }
}

@Composable
internal fun FriendsPanel(
    onOpenMedia: (FriendMedia) -> Unit,
    onClose: () -> Unit,
    closeIcon: ImageVector,
    modifier: Modifier = Modifier,
    onOpenPartyMedia: (PartyMedia) -> Unit = {},
) {
    val state by FriendsRepository.state.collectAsStateWithLifecycle()
    val partyState by PartyRepository.state.collectAsStateWithLifecycle()
    val partyUnread by PartyChat.unread.collectAsStateWithLifecycle()
    val page by FriendsPanelController.page.collectAsStateWithLifecycle()
    val lastRootPage by FriendsPanelController.lastRootPage.collectAsStateWithLifecycle()
    val current = page
    val friend = (current as? FriendsPage.Person)?.let { state.friend(it.userId) }
    var addingFriend by remember { mutableStateOf(false) }
    // Someone who is no longer a friend has no page.
    LaunchedEffect(current, state.loaded, friend == null) {
        if (current is FriendsPage.Person && state.loaded && friend == null) {
            FriendsPanelController.selectRoot(FriendsPage.List)
        }
    }
    Column(modifier = modifier) {
        when {
            current is FriendsPage.Person && friend != null ->
                FriendPage(
                    friend = friend,
                    together = current.together,
                    onOpenMedia = onOpenMedia,
                    onClose = onClose,
                    closeIcon = closeIcon,
                )
            current is FriendsPage.Settings -> {
                PanelHeader(
                    title = stringResource(Res.string.friends_settings_title),
                    onBack = { FriendsPanelController.selectRoot(lastRootPage) },
                ) {
                    PanelIcon(closeIcon, stringResource(Res.string.friends_close), onClose)
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    FriendsSettingsContent(state.me)
                }
            }
            else -> FriendsRootShell(
                state = state,
                partyState = partyState,
                partyUnread = partyUnread,
                partySelected = current is FriendsPage.Party,
                adding = addingFriend,
                onToggleAdd = {
                    val opening = !addingFriend || current is FriendsPage.Party
                    addingFriend = opening
                    if (opening && current is FriendsPage.Party) {
                        FriendsPanelController.selectRoot(FriendsPage.List)
                    }
                },
                onClose = onClose,
                closeIcon = closeIcon,
                onOpenPartyMedia = onOpenPartyMedia,
                onOpenMedia = onOpenMedia,
            )
        }
    }
}

@Composable
private fun FriendsRootShell(
    state: FriendsUiState,
    partyState: PartyUiState,
    partyUnread: Int,
    partySelected: Boolean,
    adding: Boolean,
    onToggleAdd: () -> Unit,
    onClose: () -> Unit,
    closeIcon: ImageVector,
    onOpenPartyMedia: (PartyMedia) -> Unit,
    onOpenMedia: (FriendMedia) -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    val partyActive = partyState.party != null
    Column(modifier = Modifier.fillMaxSize()) {
        PanelHeader(
            title = stringResource(Res.string.friends_title),
            subtitle = stringResource(Res.string.friends_online_count, state.onlineCount),
        ) {
            PanelIcon(Icons.Rounded.PersonAdd, stringResource(Res.string.friends_add), onToggleAdd, active = adding && !partySelected)
            PanelIcon(Icons.Rounded.Settings, stringResource(Res.string.friends_settings_title), {
                FriendsPanelController.page.value = FriendsPage.Settings
            })
            PanelIcon(closeIcon, stringResource(Res.string.friends_close), onClose)
        }
        FriendsModeTabs(
            partySelected = partySelected,
            partyActive = partyActive,
            partyUnread = partyUnread,
            friendsBadge = state.badge,
            onSelectParty = { party ->
                FriendsPanelController.selectRoot(if (party) FriendsPage.Party else FriendsPage.List)
            },
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
        )
        if (partySelected) {
            FriendsPartyPage(
                state = partyState,
                unread = partyUnread,
                onOpenPartyMedia = onOpenPartyMedia,
                onOpenMedia = onOpenMedia,
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
        } else {
            FriendsListPage(
                state = state,
                adding = adding,
                onOpenMedia = onOpenMedia,
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun FriendsModeTabs(
    partySelected: Boolean,
    partyActive: Boolean,
    partyUnread: Int,
    friendsBadge: Int,
    onSelectParty: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = MaterialTheme.nuvio
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(tokens.colors.surfaceCard)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        FriendsModeTab(
            label = stringResource(Res.string.friends_tab_friends),
            selected = !partySelected,
            badge = friendsBadge,
            liveDot = false,
            modifier = Modifier.weight(1f),
            onClick = { onSelectParty(false) },
        )
        FriendsModeTab(
            label = stringResource(Res.string.friends_tab_party),
            selected = partySelected,
            badge = if (partyActive) partyUnread else 0,
            liveDot = partyActive && partyUnread == 0,
            modifier = Modifier.weight(1f),
            onClick = { onSelectParty(true) },
        )
    }
}

@Composable
private fun FriendsModeTab(
    label: String,
    selected: Boolean,
    badge: Int,
    liveDot: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    Row(
        modifier = modifier
            .height(32.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) tokens.colors.textPrimary.copy(alpha = 0.12f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (selected) tokens.colors.textPrimary else tokens.colors.textMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (badge > 0) {
            UnreadBadge(count = badge)
        } else if (liveDot) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(tokens.colors.success),
            )
        }
    }
}

@Composable
private fun FriendsPartyPage(
    state: PartyUiState,
    unread: Int,
    onOpenPartyMedia: (PartyMedia) -> Unit,
    onOpenMedia: (FriendMedia) -> Unit,
    modifier: Modifier = Modifier,
) {
    val party = state.party
    val available by PartyRepository.available.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var showChat by remember { mutableStateOf(false) }
    val preferences by FriendsSettings.state.collectAsStateWithLifecycle()
    val pictures = preferences.partyLook == FriendsLook.Pictures

    if (party == null) {
        LaunchedEffect(Unit) { showChat = false }
        FriendsPartyStartContent(
            busy = state.busy,
            isSupported = available,
            canStart = PartyRepository.canUse,
            onStart = {
                scope.launch {
                    val error = PartyRepository.create(lobbyPartyMedia())
                    if (error != null) NuvioToastController.show(getString(error.messageRes))
                }
            },
            onJoined = { joined ->
                if (!joined.media.isLobby()) onOpenPartyMedia(joined.media)
            },
            modifier = modifier,
        )
        return
    }

    val lobby = party.media.isLobby()
    var lobbyDetails by remember(party.id, lobby) { mutableStateOf(false) }
    if (pictures && lobby && !lobbyDetails) {
        LobbyRoom(
            party = party,
            onOpenMedia = onOpenMedia,
            onDetails = { lobbyDetails = true },
            modifier = modifier,
        )
        return
    }
    // The waiting room with pictures already has the chat; here are only its settings.
    val lobbySettings = pictures && lobby
    val movieCard = pictures && !lobby
    Column(modifier = modifier) {
        if (lobbySettings) {
            PanelHeader(
                title = stringResource(Res.string.party_lobby_details),
                onBack = { lobbyDetails = false },
            ) {}
        }
        if (movieCard) {
            PartyMovieCard(
                media = party.media,
                onClick = { onOpenPartyMedia(party.media) },
                modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 4.dp),
            )
        }
        if (!lobbySettings) PartyTabs(
            chatSelected = showChat,
            unread = unread,
            onSelect = { showChat = it },
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        )
        if (showChat && !lobbySettings) {
            PartyChatContent(
                members = party.members,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
            )
        } else {
            val tokens = MaterialTheme.nuvio
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                if (!movieCard && !lobbySettings) Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(tokens.colors.surfaceCard)
                        .then(
                            if (!party.media.isLobby()) {
                                Modifier.clickable { onOpenPartyMedia(party.media) }
                            } else {
                                Modifier
                            },
                        )
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = stringResource(
                            if (party.media.isLobby()) Res.string.party_lobby_kicker else Res.string.party_lobby_watching_kicker,
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = tokens.colors.accent,
                    )
                    Text(
                        text = if (party.media.isLobby()) {
                            stringResource(if (party.isHost) Res.string.party_lobby_host_hint else Res.string.party_lobby_guest_hint)
                        } else {
                            party.media.displayTitle()
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = tokens.colors.textPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                if (lobby && !lobbySettings) LobbyPoll(party = party, onOpenMedia = onOpenMedia, showHint = false)

                PartyOverview(
                    party = party,
                    ringColor = tokens.colors.surface,
                    onRemove = { member -> PartyRepository.removeMember(member.id) },
                    tiles = pictures,
                )

                if (party.isHost) {
                    HostSettings(
                        party = party,
                        onHostOnlyChange = PartyRepository::setHostOnly,
                        onSharingChange = PartyRepository::setSharing,
                    )
                } else if (party.hostOnly) {
                    HostOnlyNote()
                }

                Column(
                    modifier = Modifier.padding(top = 2.dp, bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (!party.media.isLobby()) {
                        PanelButton(
                            text = stringResource(Res.string.party_watch_with_party),
                            primary = true,
                            modifier = Modifier.fillMaxWidth().height(38.dp),
                            onClick = { onOpenPartyMedia(party.media) },
                        )
                    }
                    PartyActions(
                        party = party,
                        onLeave = PartyRepository::leave,
                        onEnd = PartyRepository::end,
                        buttonModifier = Modifier.height(38.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun FriendsPartyStartContent(
    busy: Boolean,
    isSupported: Boolean,
    canStart: Boolean,
    onStart: () -> Unit,
    onJoined: (com.nuvio.app.features.party.ActiveParty) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = MaterialTheme.nuvio
    val scope = rememberCoroutineScope()
    var code by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<PartyError?>(null) }
    val blockedText = when {
        !isSupported -> stringResource(Res.string.party_unavailable)
        !canStart -> stringResource(Res.string.party_sign_in_required)
        else -> null
    }
    val joinAction = {
        if (!busy && blockedText == null && isValidPartyCode(code)) {
            error = null
            scope.launch {
                val result = PartyRepository.join(code)
                val joined = PartyRepository.state.value.party
                if (result == null && joined != null) {
                    code = ""
                    onJoined(joined)
                } else {
                    error = result ?: PartyError.Network
                }
            }
        }
    }
    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SeatsHero(
            size = 52.dp,
            ringColor = tokens.colors.surface,
            modifier = Modifier.padding(top = 4.dp),
        )
        Text(
            text = stringResource(Res.string.party_start_title),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            color = tokens.colors.textPrimary,
        )
        Text(
            text = stringResource(Res.string.party_lobby_description),
            style = MaterialTheme.typography.bodySmall,
            color = tokens.colors.textSecondary,
        )
        if (blockedText != null) {
            Text(
                text = blockedText,
                style = MaterialTheme.typography.bodySmall,
                color = tokens.colors.textMuted,
            )
        } else {
            PanelButton(
                text = stringResource(Res.string.party_start_action),
                primary = true,
                enabled = !busy,
                modifier = Modifier.fillMaxWidth().height(38.dp),
                onClick = onStart,
            )
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp)
                .height(1.dp)
                .background(tokens.colors.borderDefault),
        )

        Text(
            text = stringResource(Res.string.party_join_section_title),
            style = MaterialTheme.typography.labelMedium,
            color = tokens.colors.textMuted,
        )
        PanelTextField(
            value = code,
            onValueChange = { value ->
                code = normalizePartyCode(value).take(com.nuvio.app.features.party.PARTY_CODE_LENGTH)
                error = null
            },
            placeholder = stringResource(Res.string.party_join_code_placeholder),
            onDone = joinAction,
            modifier = Modifier.fillMaxWidth(),
        )
        error?.let { partyError ->
            Text(
                text = stringResource(partyError.messageRes),
                style = MaterialTheme.typography.bodySmall,
                color = tokens.colors.danger,
            )
        }
        PanelButton(
            text = stringResource(Res.string.party_join_action),
            enabled = !busy && blockedText == null && isValidPartyCode(code),
            modifier = Modifier.fillMaxWidth().height(36.dp),
            onClick = joinAction,
        )
        Text(
            text = stringResource(Res.string.party_join_friends_hint),
            style = MaterialTheme.typography.bodySmall,
            color = tokens.colors.textMuted,
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(tokens.colors.surfaceCard)
                .padding(12.dp),
        ) {
            Text(
                text = stringResource(Res.string.party_lobby_tip),
                style = MaterialTheme.typography.bodySmall,
                color = tokens.colors.textSecondary,
            )
        }
    }
}

@Composable
private fun FriendsListPage(
    state: FriendsUiState,
    adding: Boolean,
    onOpenMedia: (FriendMedia) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = MaterialTheme.nuvio
    val now = rememberServerNow()
    val preferences by FriendsSettings.state.collectAsStateWithLifecycle()
    val pictures = preferences.listLook == FriendsLook.Pictures
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(start = 8.dp, end = 8.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        if (adding) {
            item(key = "add") { AddFriend(outgoing = state.outgoing) }
        }
        items(state.invites, key = { "invite-${it.id}" }) { InviteCard(it) }
        items(state.incoming, key = { "request-${it.userId}" }) { RequestCard(it) }
        if (state.loaded && state.friends.isEmpty()) {
            item(key = "empty") {
                Text(
                    text = stringResource(Res.string.friends_empty),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 32.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = tokens.colors.textMuted,
                    textAlign = TextAlign.Center,
                )
            }
        }
        FriendStatus.entries.forEach { status ->
            val group = state.friends.filter { it.status == status }
            if (group.isEmpty()) return@forEach
            item(key = "header-${status.name}") {
                Text(
                    text = "${stringResource(status.titleRes)} · ${group.size}",
                    modifier = Modifier.padding(start = 8.dp, top = 16.dp, bottom = 4.dp),
                    style = MaterialTheme.typography.labelMedium,
                    color = tokens.colors.textMuted,
                )
            }
            items(group, key = { it.userId }) { friend ->
                val activity = friend.activity
                FriendMenuArea(
                    friend = friend,
                    onOpenMedia = onOpenMedia,
                    onShow = { FriendsPanelController.page.value = it },
                ) {
                    if (pictures && activity != null) {
                        FriendMovieCard(friend, activity, now)
                    } else {
                        FriendRow(friend, now, pictures)
                    }
                }
            }
        }
    }
}

private val FriendStatus.titleRes: StringResource
    get() = when (this) {
        FriendStatus.Watching -> Res.string.friends_group_watching
        FriendStatus.Online -> Res.string.friends_group_online
        FriendStatus.Offline -> Res.string.friends_group_offline
    }

@Composable
private fun FriendRow(friend: Friend, now: Long, pictures: Boolean) {
    val tokens = MaterialTheme.nuvio
    val activity = friend.activity
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable { FriendsPanelController.page.value = FriendsPage.Person(friend.userId) }
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FriendAvatar(friend, size = 40.dp)
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = friend.name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = if (friend.isOnline) tokens.colors.textPrimary else tokens.colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = friendStatusText(friend, now),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (activity != null) tokens.colors.accent else tokens.colors.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                friend.lastWatched?.takeIf { activity == null }?.let {
                    Text(
                        text = stringResource(Res.string.friends_last_watched, it.media.label()),
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.colors.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (friend.unread > 0) {
                UnreadBadge(count = friend.unread)
            } else if (activity != null && friend.canAsk) {
                WatchAlongButton(friend)
            } else if (pictures) {
                friend.lastWatched?.let { LastWatchedPicture(it.media) }
            }
        }
        activity?.progress(now)?.let { ProgressLine(it) }
    }
}

/** "Watch along" asks the friend; with an own watch party it invites instead. */
@Composable
internal fun WatchAlongButton(friend: Friend, modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    var busy by remember(friend.userId) { mutableStateOf(false) }
    PanelButton(
        text = stringResource(Res.string.friends_watch_along),
        enabled = !busy,
        primary = true,
        modifier = modifier,
    ) {
        busy = true
        scope.launch {
            FriendsRepository.askToJoin(friend)?.let { showFriendsError(it) }
            delay(5_000)
            busy = false
        }
    }
}

@Composable
internal fun InviteCard(invite: FriendInvite) {
    ActionCard(
        person = invite.from,
        text = stringResource(
            if (invite.isAsk) Res.string.friends_notice_ask else Res.string.friends_notice_invite,
            invite.from.name,
            invite.media?.title.orEmpty(),
        ),
        acceptLabel = stringResource(if (invite.isAsk) Res.string.friends_allow else Res.string.friends_join),
        onAccept = { FriendsRepository.accept(invite) },
        onDecline = { FriendsRepository.decline(invite) },
    )
}

@Composable
private fun RequestCard(person: FriendPerson) {
    ActionCard(
        person = person,
        text = stringResource(Res.string.friends_notice_request, person.name),
        acceptLabel = stringResource(Res.string.friends_accept),
        onAccept = { FriendsRepository.answerRequest(person.userId, true) },
        onDecline = { FriendsRepository.answerRequest(person.userId, false) },
    )
}

@Composable
private fun ActionCard(
    person: FriendPerson,
    text: String,
    acceptLabel: String,
    onAccept: () -> Unit,
    onDecline: () -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 4.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(tokens.colors.surfaceCard)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            PersonAvatar(person, size = 36.dp)
            Text(
                text = text,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
                color = tokens.colors.textPrimary,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PanelButton(text = acceptLabel, primary = true, onClick = onAccept)
            PanelButton(text = stringResource(Res.string.friends_decline), onClick = onDecline)
        }
    }
}

@Composable
private fun AddFriend(outgoing: List<FriendPerson>) {
    val tokens = MaterialTheme.nuvio
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val submit = {
        if (!busy && name.isNotBlank()) {
            busy = true
            scope.launch {
                message = when (val result = FriendsRepository.addFriend(name)) {
                    is FriendsActionResult.Failed -> getString(result.error.messageRes)
                    FriendsActionResult.NowFriends -> getString(Res.string.friends_added)
                    FriendsActionResult.Done -> getString(Res.string.friends_request_sent)
                }
                if (message == getString(Res.string.friends_request_sent)) name = ""
                busy = false
            }
        }
    }
    Column(
        modifier = Modifier.fillMaxWidth().padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            PanelTextField(
                value = name,
                onValueChange = { name = it.take(64); message = null },
                placeholder = stringResource(Res.string.friends_username),
                onDone = submit,
                modifier = Modifier.weight(1f),
            )
            PanelButton(
                text = stringResource(Res.string.friends_add_action),
                enabled = !busy && name.isNotBlank(),
                primary = true,
                onClick = submit,
            )
        }
        message?.let {
            Text(text = it, style = MaterialTheme.typography.bodySmall, color = tokens.colors.textSecondary)
        }
        outgoing.forEach { person ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(Res.string.friends_request_waiting, person.name),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.colors.textMuted,
                )
                PanelIcon(Icons.Rounded.Close, stringResource(Res.string.friends_request_cancel), {
                    FriendsRepository.removeFriend(person.userId)
                })
            }
        }
    }
}

// ---- settings ------------------------------------------------------------------------------

/** Used in the friends list and on the account page. */
@Composable
internal fun FriendsSettingsContent(me: FriendsMe) {
    val preferences by FriendsSettings.state.collectAsStateWithLifecycle()
    SettingsHeading(stringResource(Res.string.friends_layout))
    ChoiceRow(stringResource(Res.string.friends_layout_bar), preferences.layout == FriendsLayout.Bar) {
        FriendsSettings.update { it.copy(layout = FriendsLayout.Bar, expanded = true) }
        FriendsPanelController.windowOpen.value = false
    }
    ChoiceRow(stringResource(Res.string.friends_layout_window), preferences.layout == FriendsLayout.Window) {
        FriendsSettings.update { it.copy(layout = FriendsLayout.Window) }
        FriendsPanelController.windowOpen.value = true
    }
    ChoiceRow(stringResource(Res.string.friends_layout_off), preferences.layout == FriendsLayout.Off) {
        FriendsSettings.update { it.copy(layout = FriendsLayout.Off) }
        FriendsPanelController.windowOpen.value = false
    }

    SettingsHeading(stringResource(Res.string.friends_look_list))
    LookRows(preferences.listLook) { look -> FriendsSettings.update { it.copy(listLook = look) } }
    SettingsHeading(stringResource(Res.string.friends_look_party))
    LookRows(preferences.partyLook) { look -> FriendsSettings.update { it.copy(partyLook = look) } }

    SettingsHeading(stringResource(Res.string.friends_notifications))
    SwitchRow(stringResource(Res.string.friends_notify_messages), preferences.notifyMessages) { on ->
        FriendsSettings.update { it.copy(notifyMessages = on) }
    }
    SwitchRow(stringResource(Res.string.friends_notify_online), preferences.notifyOnline) { on ->
        FriendsSettings.update { it.copy(notifyOnline = on) }
    }
    SwitchRow(stringResource(Res.string.friends_notify_watching), preferences.notifyWatching) { on ->
        FriendsSettings.update { it.copy(notifyWatching = on) }
    }
    SwitchRow(stringResource(Res.string.friends_notify_invites), preferences.notifyInvites) { on ->
        FriendsSettings.update { it.copy(notifyInvites = on) }
    }
    SwitchRow(stringResource(Res.string.friends_notify_recommendations), preferences.notifyRecommendations) { on ->
        FriendsSettings.update { it.copy(notifyRecommendations = on) }
    }
    SwitchRow(stringResource(Res.string.friends_quiet_while_watching), preferences.quietWhileWatching) { on ->
        FriendsSettings.update { it.copy(quietWhileWatching = on) }
    }

    SettingsHeading(stringResource(Res.string.friends_privacy))
    ChoiceRow(stringResource(Res.string.friends_visibility_all), me.visibility == FriendsMe.VISIBILITY_ALL) {
        FriendsRepository.setVisibility(FriendsMe.VISIBILITY_ALL)
    }
    ChoiceRow(stringResource(Res.string.friends_visibility_online), me.visibility == FriendsMe.VISIBILITY_ONLINE) {
        FriendsRepository.setVisibility(FriendsMe.VISIBILITY_ONLINE)
    }
    ChoiceRow(stringResource(Res.string.friends_visibility_hidden), me.visibility == FriendsMe.VISIBILITY_HIDDEN) {
        FriendsRepository.setVisibility(FriendsMe.VISIBILITY_HIDDEN)
    }
    SwitchRow(stringResource(Res.string.friends_share_library), me.shareLibrary, FriendsRepository::setShareLibrary)
}

@Composable
private fun LookRows(selected: FriendsLook, onSelect: (FriendsLook) -> Unit) {
    ChoiceRow(stringResource(Res.string.friends_look_pictures), selected == FriendsLook.Pictures) { onSelect(FriendsLook.Pictures) }
    ChoiceRow(stringResource(Res.string.friends_look_minimal), selected == FriendsLook.Minimal) { onSelect(FriendsLook.Minimal) }
}

@Composable
internal fun SettingsHeading(text: String) {
    Text(
        text = text,
        modifier = Modifier.padding(top = 16.dp, bottom = 4.dp),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.nuvio.colors.textMuted,
    )
}

@Composable
private fun ChoiceRow(text: String, selected: Boolean, onClick: () -> Unit) {
    val tokens = MaterialTheme.nuvio
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            color = if (selected) tokens.colors.textPrimary else tokens.colors.textSecondary,
        )
        Box(modifier = Modifier.size(20.dp)) {
            if (selected) Icon(Icons.Rounded.Check, contentDescription = null, tint = tokens.colors.accent)
        }
    }
}

@Composable
internal fun SwitchRow(text: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.nuvio.colors.textPrimary,
        )
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

// ---- small parts ----------------------------------------------------------------------------

@Composable
internal fun PanelHeader(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    Row(
        modifier = modifier.fillMaxWidth().padding(start = if (onBack == null) 16.dp else 8.dp, end = 8.dp, top = 12.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        onBack?.let { PanelIcon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(Res.string.friends_back), it) }
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = tokens.colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            subtitle?.let {
                Text(text = it, style = MaterialTheme.typography.bodySmall, color = tokens.colors.textMuted, maxLines = 1)
            }
        }
        actions()
    }
}

@Composable
internal fun PanelIcon(
    icon: ImageVector,
    description: String,
    onClick: () -> Unit,
    active: Boolean = false,
) {
    val tokens = MaterialTheme.nuvio
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = description,
            tint = if (active) tokens.colors.accent else tokens.colors.textSecondary,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
internal fun PanelButton(
    text: String,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    val background = when {
        !enabled -> tokens.colors.textPrimary.copy(alpha = 0.06f)
        primary -> tokens.colors.accent
        else -> tokens.colors.textPrimary.copy(alpha = 0.1f)
    }
    Box(
        modifier = modifier
            .height(32.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(background)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Medium,
            color = when {
                !enabled -> tokens.colors.textMuted
                primary -> tokens.colors.onAccent
                else -> tokens.colors.textPrimary
            },
            maxLines = 1,
        )
    }
}

@Composable
internal fun PanelTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = MaterialTheme.nuvio
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyMedium.copy(color = tokens.colors.textPrimary),
        cursorBrush = SolidColor(tokens.colors.accent),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { onDone() }),
        decorationBox = { field ->
            Box(
                modifier = Modifier
                    .heightIn(min = 36.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(tokens.colors.surfaceCard)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (value.isEmpty()) {
                    Text(text = placeholder, style = MaterialTheme.typography.bodyMedium, color = tokens.colors.textMuted, maxLines = 1)
                }
                field()
            }
        },
    )
}

@Composable
internal fun FriendAvatar(
    friend: Friend,
    size: Dp,
    ringColor: Color = MaterialTheme.nuvio.colors.surface,
) {
    val tokens = MaterialTheme.nuvio
    Box(modifier = Modifier.size(size)) {
        PersonAvatar(friend.person, size)
        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .size(14.dp)
                .clip(CircleShape)
                .background(ringColor)
                .padding(3.dp)
                .clip(CircleShape)
                .then(
                    when (friend.status) {
                        FriendStatus.Watching -> Modifier.background(tokens.colors.accent)
                        FriendStatus.Online -> Modifier.background(tokens.colors.success)
                        FriendStatus.Offline -> Modifier.border(1.5.dp, tokens.colors.textMuted, CircleShape)
                    },
                ),
        )
    }
}

@Composable
internal fun PersonAvatar(person: FriendPerson, size: Dp) {
    // The member variant only shows pictures from the own server.
    PartyAvatar(
        member = PartyMember(
            id = person.userId,
            displayName = person.name,
            avatarUrl = person.avatarUrl,
            avatarColor = person.avatarColor,
        ),
        size = size,
    )
}

@Composable
internal fun ProgressLine(progress: Float, modifier: Modifier = Modifier) {
    val tokens = MaterialTheme.nuvio
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(3.dp)
            .clip(CircleShape)
            .background(tokens.colors.textPrimary.copy(alpha = 0.12f)),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(progress)
                .fillMaxHeight()
                .background(tokens.colors.accent),
        )
    }
}

@Composable
internal fun MediaPoster(media: FriendMedia, width: Dp, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .width(width)
            .height(width * 1.5f)
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.nuvio.colors.textPrimary.copy(alpha = 0.08f)),
    ) {
        media.poster?.let {
            AsyncImage(
                model = it,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        }
    }
}

/** One title as a row: poster, name, small line, optional action at the end. */
@Composable
internal fun MediaRow(
    media: FriendMedia,
    detail: String?,
    onClick: () -> Unit,
    trailing: @Composable () -> Unit = {},
) {
    val tokens = MaterialTheme.nuvio
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MediaPoster(media, width = 36.dp)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = media.title,
                style = MaterialTheme.typography.bodyMedium,
                color = tokens.colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            detail?.takeIf { it.isNotBlank() }?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.colors.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        trailing()
    }
}

/** Server time, refreshed often enough for progress lines and "5 min ago". */
@Composable
internal fun rememberServerNow(active: Boolean = true): Long {
    var now by remember { mutableLongStateOf(FriendsRepository.serverNowMs()) }
    LaunchedEffect(active) {
        if (!active) return@LaunchedEffect
        while (true) {
            now = FriendsRepository.serverNowMs()
            delay(10_000)
        }
    }
    return now
}

@Composable
internal fun FriendMedia.label(): String {
    val season = season
    val episode = episode
    if (season == null || episode == null) return title
    return "$title · ${stringResource(Res.string.party_episode_format, season, episode)}"
}

@Composable
internal fun friendStatusText(friend: Friend, now: Long): String {
    val activity = friend.activity
    if (activity != null) {
        val title = activity.media.label()
        return if (activity.paused) stringResource(Res.string.friends_status_paused, title) else title
    }
    if (friend.isOnline) return stringResource(Res.string.friends_group_online)
    val seen = friend.lastSeenMs ?: return stringResource(Res.string.friends_group_offline)
    val clock = formatLocalTime(seen)
    return when (dayOf(seen, now)) {
        FriendDay.Today -> stringResource(Res.string.friends_seen_today, clock)
        FriendDay.Yesterday -> stringResource(Res.string.friends_seen_yesterday, clock)
        FriendDay.Earlier -> stringResource(Res.string.friends_seen_date, shortDate(seen, now), clock)
    }
}

/** "Today at 18:30", "Yesterday at 18:30" or "12.12. at 18:30". */
@Composable
internal fun momentText(at: Long, now: Long): String {
    val clock = formatLocalTime(at)
    return when (dayOf(at, now)) {
        FriendDay.Today -> stringResource(Res.string.friends_at_today, clock)
        FriendDay.Yesterday -> stringResource(Res.string.friends_at_yesterday, clock)
        FriendDay.Earlier -> stringResource(Res.string.friends_at_date, shortDate(at, now), clock)
    }
}

/** Day and month, with the year only when it is not the current one. */
@Composable
internal fun shortDate(at: Long, now: Long): String {
    val (year, month, day) = isoDate(at).split("-")
    return if (year == isoDate(now).substringBefore("-")) {
        stringResource(Res.string.friends_date, day, month)
    } else {
        stringResource(Res.string.friends_date_year, day, month, year)
    }
}

private fun isoDate(at: Long): String = EpisodeReleaseNotificationsClock.isoDateFromEpochMs(at)

internal enum class FriendDay { Today, Yesterday, Earlier }

/** By the calendar, not by hours: 23:50 is "yesterday" ten minutes later. */
internal fun dayOf(at: Long, now: Long): FriendDay = when (isoDate(at)) {
    isoDate(now) -> FriendDay.Today
    isoDate(now - 24 * 3_600_000L) -> FriendDay.Yesterday
    else -> if (at > now) FriendDay.Today else FriendDay.Earlier
}

internal val FriendsError.messageRes: StringResource
    get() = when (this) {
        FriendsError.NotFound -> Res.string.friends_error_not_found
        FriendsError.Self -> Res.string.friends_error_self
        FriendsError.AlreadyFriends -> Res.string.friends_error_already
        FriendsError.TooMany -> Res.string.friends_error_too_many
        FriendsError.RateLimited -> Res.string.friends_error_rate_limited
        FriendsError.NotFriends -> Res.string.friends_error_not_friends
        FriendsError.NotWatching -> Res.string.friends_error_not_watching
        FriendsError.CannotAnswer -> Res.string.friends_error_cannot_answer
        FriendsError.NotMember -> Res.string.friends_error_no_party
        FriendsError.Network -> Res.string.friends_error_network
    }

internal suspend fun showFriendsError(error: FriendsError) {
    com.nuvio.app.core.ui.NuvioToastController.show(getString(error.messageRes))
}
