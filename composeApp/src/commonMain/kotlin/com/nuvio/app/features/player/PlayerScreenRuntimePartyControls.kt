package com.nuvio.app.features.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.network.ServerConfigurationRepository
import com.nuvio.app.core.format.formatLocalTime
import com.nuvio.app.features.friends.Friend
import com.nuvio.app.features.friends.FriendMedia
import com.nuvio.app.features.friends.FriendsLook
import com.nuvio.app.features.friends.openableMedia
import com.nuvio.app.features.friends.pollTitles
import com.nuvio.app.features.friends.toPollMedia
import com.nuvio.app.features.friends.watchTime
import com.nuvio.app.features.friends.FriendsSettings
import com.nuvio.app.features.friends.friendCardText
import com.nuvio.app.features.friends.toFriendMedia
import com.nuvio.app.features.friends.widePicture
import com.nuvio.app.features.party.isLobby
import com.nuvio.app.features.friends.FriendDay
import com.nuvio.app.features.friends.FriendsRepository
import com.nuvio.app.features.friends.dayOf
import com.nuvio.app.features.friends.friendStatusText
import com.nuvio.app.features.friends.label
import com.nuvio.app.features.friends.messageRes
import com.nuvio.app.features.friends.momentText
import com.nuvio.app.features.friends.rememberServerNow
import com.nuvio.app.features.party.ActiveParty
import com.nuvio.app.features.party.PartyChat
import com.nuvio.app.features.party.PartyChatStatus
import com.nuvio.app.features.party.PartyMember
import com.nuvio.app.features.party.PartyPoll
import com.nuvio.app.features.party.PartyRepository
import com.nuvio.app.features.party.partyChatRows
import com.nuvio.app.features.party.behindMs
import com.nuvio.app.features.party.displayTitle
import com.nuvio.app.features.party.formatPartyCode
import com.nuvio.app.features.party.partyInviteLink
import com.nuvio.app.features.party.presenceState
import com.nuvio.app.features.party.rememberProfileAvatar
import com.nuvio.app.features.party.statusRes
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

@Composable
internal fun PlayerScreenRuntime.rememberPartyControlsState(): PlayerControlPartyState {
    val partyState by PartyRepository.state.collectAsStateWithLifecycle()
    val playback by PartyRepository.playback.collectAsStateWithLifecycle()
    val available by PartyRepository.available.collectAsStateWithLifecycle()
    val notice = rememberPartyNotice()
    val avatar = rememberProfileAvatar()
    val clipboard = LocalClipboardManager.current
    val party = partyState.party
    val invite = party?.let {
        stringResource(Res.string.party_invite_message, formatPartyCode(it.code), partyInviteLink(it.code))
    }
    val copiedLabel = stringResource(Res.string.party_invite_copied)
    SideEffect {
        copyPartyInvite = {
            if (invite != null) {
                clipboard.setText(AnnotatedString(invite))
                showPartyMessage(copiedLabel)
            }
        }
    }
    val chatMessages by PartyChat.messages.collectAsStateWithLifecycle()
    val unread by PartyChat.unread.collectAsStateWithLifecycle()
    val chatVisible = partyChatVisible && party != null
    DisposableEffect(chatVisible) {
        PartyChat.setOpen(chatVisible)
        onDispose { PartyChat.setOpen(false) }
    }
    val friendsAvailable by FriendsRepository.available.collectAsStateWithLifecycle()
    val friendsControlState = rememberPlayerControlFriendsState(partyActive = party != null)
    val canStart = PartyRepository.canUse
    val base = PlayerControlPartyState(
        available = available || friendsAvailable,
        panelToken = partyPanelToken,
        busy = partyState.busy,
        canStart = canStart,
        startNote = when {
            !available -> stringResource(Res.string.party_unavailable)
            !canStart -> stringResource(Res.string.party_sign_in_required)
            else -> ""
        },
        profile = PlayerControlPartyMember(
            name = avatar.name,
            initial = avatar.name.initial(),
            imageUrl = avatar.imageUrl.orEmpty(),
            color = avatar.color.orEmpty(),
        ),
        message = partyMessage,
        messageToken = partyMessageToken,
        labels = partyControlLabels(),
        chat = PlayerControlChatState(unread = unread),
        friends = friendsControlState,
    )
    val preferences by FriendsSettings.state.collectAsStateWithLifecycle()
    val poll by PartyRepository.poll.collectAsStateWithLifecycle()
    val picking = playerPollPickerOpen && playerPartyModalOpen && party?.isHost == true && poll == null
    val pollTitles = remember(picking) { if (picking) pollTitles().map { it.toControlTitle() } else emptyList() }
    if (party == null) return base

    val playerMedia = currentPartyMedia()
    val elsewhere = playerMedia.key != party.media.key
    val selfBehindMs = if (partyBehind) partyBehindMs ?: 0L else null
    val storage = "${ServerConfigurationRepository.active.value.backendUrl}/storage/v1/object/"
    val you = stringResource(Res.string.party_you)
    val members = party.members.map { member ->
        val isSelf = member.id == party.memberId
        val behindMs = if (isSelf) selfBehindMs else party.behindMs(member)
        PlayerControlPartyMember(
            id = member.id,
            name = if (isSelf) "${member.displayName} ($you)" else member.displayName,
            initial = member.displayName.initial(),
            imageUrl = member.avatarUrl?.takeIf { it.startsWith(storage) }.orEmpty(),
            color = member.avatarColor.orEmpty(),
            isHost = member.id == party.hostMemberId,
            status = if (behindMs != null) {
                stringResource(Res.string.party_behind, formatPlaybackTime(behindMs))
            } else {
                stringResource(party.statusRes(member))
            },
            presence = party.presenceState(member).name.lowercase(),
            canRemove = party.isHost && !isSelf,
            removeTitle = stringResource(Res.string.party_remove_title, member.displayName),
        )
    }
    val chat = if (chatVisible) {
        PlayerControlChatState(
            unread = unread,
            ready = true,
            messages = partyChatRows(chatMessages).map { row ->
                val message = row.message
                val member = party.member(message.memberId)
                    ?: PartyMember(
                        id = message.memberId,
                        displayName = message.name,
                        avatarUrl = message.avatarUrl,
                        avatarColor = message.avatarColor,
                    )
                PlayerControlChatMessage(
                    key = message.key,
                    memberId = message.memberId,
                    name = member.displayName,
                    initial = member.displayName.initial(),
                    imageUrl = member.avatarUrl?.takeIf { it.startsWith(storage) }.orEmpty(),
                    color = member.avatarColor.orEmpty(),
                    body = message.body,
                    time = if (row.showTime) formatLocalTime(message.sentAt) else "",
                    mine = message.mine,
                    sent = message.status == PartyChatStatus.Sent,
                    failed = message.status == PartyChatStatus.Failed,
                    startsGroup = row.startsGroup,
                    endsGroup = row.endsGroup,
                    showTime = row.showTime,
                )
            },
        )
    } else {
        PlayerControlChatState(unread = unread)
    }
    val canSwitch = elsewhere && party.isHost
    val partyPictures = preferences.partyLook == FriendsLook.Pictures
    val showMovie = partyPictures && !party.media.isLobby()
    return base.copy(
        pictures = partyPictures,
        picture = if (showMovie) party.media.toFriendMedia().widePicture.orEmpty() else "",
        pictureTitle = if (showMovie) party.media.displayTitle() else "",
        poll = poll?.let { pollControls(it, party) } ?: PlayerControlPoll(),
        pollTitles = pollTitles,
        active = true,
        synced = !elsewhere,
        code = party.code,
        pin = party.pin.orEmpty(),
        connected = party.connected,
        isHost = party.isHost,
        hostOnly = party.hostOnly,
        sharing = party.sharing,
        shareNote = if (party.sharing && currentPartyStream() == null) stringResource(Res.string.party_share_unavailable) else "",
        canEnd = party.isHost && party.members.size > 1,
        seatsLabel = stringResource(Res.string.party_seats, party.members.size, party.maxMembers),
        maxMembers = party.maxMembers,
        members = members,
        behindTitle = selfBehindMs?.let { stringResource(Res.string.party_behind_title, formatPlaybackTime(it)) }.orEmpty(),
        nowWatching = if (elsewhere) stringResource(Res.string.party_now_watching, party.media.displayTitle()) else "",
        switchLabel = if (canSwitch) stringResource(Res.string.party_switch, playerMedia.displayTitle()) else "",
        switchMessage = if (canSwitch) stringResource(Res.string.party_switch_message, playerMedia.displayTitle()) else "",
        pillMessage = partyPillMessage(party, playback, notice).orEmpty(),
        pillPinned = partyPillPinned(party, playback, notice),
        chat = chat,
    )
}

@Composable
private fun pollControls(poll: PartyPoll, party: ActiveParty): PlayerControlPoll {
    val leader = poll.leader
    val ownVote = poll.votes[party.memberId]
    return PlayerControlPoll(
        id = poll.id,
        votedLabel = stringResource(Res.string.party_poll_voted, poll.votes.size, party.members.size),
        voted = ownVote != null,
        openLabel = leader?.let { stringResource(Res.string.party_poll_open, it.title) }
            ?: stringResource(Res.string.party_poll_waiting),
        hasLeader = leader != null,
        options = poll.options.map { option ->
            val count = poll.count(option)
            PlayerControlTitle(
                key = option.key,
                title = option.title,
                picture = (option.poster ?: option.background).orEmpty(),
                detail = stringResource(if (count == 1) Res.string.party_poll_vote_one else Res.string.party_poll_votes, count),
                selected = option.key == ownVote,
            )
        },
    )
}

private fun FriendMedia.toControlTitle(detail: String = releaseInfo.orEmpty()): PlayerControlTitle =
    PlayerControlTitle(key = key, title = title, picture = (poster ?: background).orEmpty(), detail = detail)

/** Leaves the player for the page of a title. */
private fun PlayerScreenRuntime.openFriendMedia(media: FriendMedia) {
    showPartyPanel = false
    flushWatchProgress()
    args.onOpenFriendMedia(media)
}

@OptIn(ExperimentalEncodingApi::class)
private fun decodeText(encoded: String): String? = runCatching {
    Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT_OPTIONAL).decode(encoded).decodeToString()
}.getOrNull()

/** The poll in the player page; only the host starts, ends and opens. */
private fun PlayerScreenRuntime.handlePollControlsEvent(type: String, value: Double): Boolean {
    val isHost = PartyRepository.state.value.party?.isHost == true
    when {
        type == "partyPollPicker" -> playerPollPickerOpen = value >= 0.5
        type == "partyPollEnd" -> if (isHost) PartyRepository.endPoll()
        type == "partyPollOpen" -> {
            val leader = PartyRepository.poll.value?.leader
            if (isHost && leader != null) openFriendMedia(leader.toFriendMedia())
        }
        type.startsWith(POLL_VOTE_EVENT) -> decodeText(type.removePrefix(POLL_VOTE_EVENT))?.let { PartyRepository.vote(it) }
        type.startsWith(POLL_START_EVENT) -> {
            playerPollPickerOpen = false
            val keys = decodeText(type.removePrefix(POLL_START_EVENT))?.split('\n').orEmpty()
            val titles = pollTitles().associateBy { it.key }
            if (isHost) PartyRepository.startPoll(keys.mapNotNull { titles[it]?.toPollMedia() })
        }
        else -> return false
    }
    return true
}

@OptIn(ExperimentalEncodingApi::class)
internal fun PlayerScreenRuntime.handlePartyControlsEvent(type: String, value: Double): Boolean {
    if (type.startsWith(CHAT_SEND_EVENT)) {
        val text = runCatching {
            Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT_OPTIONAL)
                .decode(type.removePrefix(CHAT_SEND_EVENT))
                .decodeToString()
        }.getOrNull()
        if (text != null) PartyChat.send(text)
        return true
    }
    if (type.startsWith(CHAT_RETRY_EVENT)) {
        PartyChat.retry(type.removePrefix(CHAT_RETRY_EVENT))
        return true
    }
    if (type.startsWith(REMOVE_MEMBER_EVENT)) {
        val memberId = type.removePrefix(REMOVE_MEMBER_EVENT)
        val party = PartyRepository.state.value.party
        if (party != null && party.isHost && memberId != party.memberId && party.members.any { it.id == memberId }) {
            PartyRepository.removeMember(memberId)
        }
        return true
    }
    when (type) {
        "partyStart" -> startParty()
        "partyCopyInvite" -> copyPartyInvite()
        "partyHostOnly" -> PartyRepository.setHostOnly(value >= 0.5)
        "partySharing" -> PartyRepository.setSharing(value >= 0.5)
        "partyWatch" -> watchWithParty()
        "partySwitch" -> switchPartyMedia()
        "partyCatchUp" -> catchUpWithParty()
        "partyLeave" -> leaveParty()
        "partyEnd" -> endParty()
        "partyChatVisible" -> partyChatVisible = value >= 0.5
        "partyModalOpen" -> {
            playerPartyModalOpen = value >= 0.5
            if (!playerPartyModalOpen) {
                playerFriendChatUserId = null
                playerFriendTogetherUserId = null
                playerPollPickerOpen = false
            }
        }
        "friendCloseChat" -> {
            playerFriendChatUserId = null
            playerFriendTogetherUserId = null
        }
        else -> return handlePollControlsEvent(type, value) || handleFriendControlsEvent(type)
    }
    return true
}

@OptIn(ExperimentalEncodingApi::class)
private fun PlayerScreenRuntime.handleFriendControlsEvent(type: String): Boolean {
    when {
        type.startsWith(FRIEND_OPEN_CHAT_EVENT) -> {
            playerFriendChatUserId = type.removePrefix(FRIEND_OPEN_CHAT_EVENT).takeIf { it.isNotBlank() }
            playerFriendTogetherUserId = null
        }
        type.startsWith(FRIEND_TOGETHER_EVENT) -> {
            playerFriendTogetherUserId = type.removePrefix(FRIEND_TOGETHER_EVENT).takeIf { it.isNotBlank() }
            playerFriendChatUserId = null
        }
        type.startsWith(FRIEND_PARTY_INVITE_EVENT) -> {
            val friend = FriendsRepository.state.value.friend(type.removePrefix(FRIEND_PARTY_INVITE_EVENT))
            if (friend != null) FriendsRepository.inviteToParty(friend)
        }
        type.startsWith(FRIEND_OPEN_TITLE_EVENT) -> {
            val friend = FriendsRepository.state.value.friend(type.removePrefix(FRIEND_OPEN_TITLE_EVENT))
            friend?.openableMedia?.let { openFriendMedia(it) }
        }
        type.startsWith(FRIEND_OPEN_COMMON_EVENT) -> {
            val key = decodeText(type.removePrefix(FRIEND_OPEN_COMMON_EVENT))
            val titles = playerTogetherShared.map { it.media } + playerTogetherProfile?.forBoth.orEmpty()
            titles.firstOrNull { it.key == key }?.let { openFriendMedia(it) }
        }
        type.startsWith(FRIEND_MUTE_EVENT) -> {
            val userId = type.removePrefix(FRIEND_MUTE_EVENT)
            FriendsSettings.update {
                it.copy(mutedFriends = if (userId in it.mutedFriends) it.mutedFriends - userId else it.mutedFriends + userId)
            }
        }
        type.startsWith(FRIEND_REMOVE_EVENT) -> FriendsRepository.removeFriend(type.removePrefix(FRIEND_REMOVE_EVENT))
        type.startsWith(FRIEND_CHAT_SEND_EVENT) -> {
            val payload = type.removePrefix(FRIEND_CHAT_SEND_EVENT)
            val separator = payload.indexOf(':')
            if (separator <= 0) return true
            val userId = payload.substring(0, separator)
            val encoded = payload.substring(separator + 1)
            val text = runCatching {
                Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT_OPTIONAL)
                    .decode(encoded)
                    .decodeToString()
            }.getOrNull()
            if (!text.isNullOrBlank()) FriendsRepository.send(userId, text)
        }
        type.startsWith(FRIEND_CHAT_RETRY_EVENT) -> {
            val payload = type.removePrefix(FRIEND_CHAT_RETRY_EVENT)
            val separator = payload.indexOf(':')
            if (separator <= 0) return true
            val userId = payload.substring(0, separator)
            val key = payload.substring(separator + 1)
            val msg = FriendsRepository.chats.value[userId]?.firstOrNull { it.key == key }
            if (msg != null) FriendsRepository.retry(msg)
        }
        type.startsWith(FRIEND_CHAT_OLDER_EVENT) -> {
            FriendsRepository.loadOlder(type.removePrefix(FRIEND_CHAT_OLDER_EVENT))
        }
        type.startsWith(FRIEND_WATCH_ALONG_EVENT) -> {
            val userId = type.removePrefix(FRIEND_WATCH_ALONG_EVENT)
            val friend = FriendsRepository.state.value.friend(userId) ?: return true
            scope.launch {
                val error = FriendsRepository.askToJoin(friend)
                if (error != null) showPartyMessage(getString(error.messageRes))
            }
        }
        type.startsWith(FRIEND_INVITE_EVENT) -> {
            val userId = type.removePrefix(FRIEND_INVITE_EVENT)
            val friend = FriendsRepository.state.value.friend(userId) ?: return true
            scope.launch {
                val error = FriendsRepository.invite(friend)
                if (error != null) showPartyMessage(getString(error.messageRes))
            }
        }
        type.startsWith(FRIEND_INVITE_ACCEPT_EVENT) -> {
            val inviteId = type.removePrefix(FRIEND_INVITE_ACCEPT_EVENT)
            FriendsRepository.state.value.invites.firstOrNull { it.id == inviteId }?.let(FriendsRepository::accept)
        }
        type.startsWith(FRIEND_INVITE_DECLINE_EVENT) -> {
            val inviteId = type.removePrefix(FRIEND_INVITE_DECLINE_EVENT)
            FriendsRepository.state.value.invites.firstOrNull { it.id == inviteId }?.let(FriendsRepository::decline)
        }
        type.startsWith(FRIEND_REQUEST_ACCEPT_EVENT) -> {
            FriendsRepository.answerRequest(type.removePrefix(FRIEND_REQUEST_ACCEPT_EVENT), accept = true)
        }
        type.startsWith(FRIEND_REQUEST_DECLINE_EVENT) -> {
            FriendsRepository.answerRequest(type.removePrefix(FRIEND_REQUEST_DECLINE_EVENT), accept = false)
        }
        else -> return false
    }
    return true
}

@Composable
private fun PlayerScreenRuntime.rememberPlayerControlFriendsState(partyActive: Boolean): PlayerControlFriendsState {
    val available by FriendsRepository.available.collectAsStateWithLifecycle()
    val state by FriendsRepository.state.collectAsStateWithLifecycle()
    val chats by FriendsRepository.chats.collectAsStateWithLifecycle()
    val older by FriendsRepository.olderAvailable.collectAsStateWithLifecycle()
    val now = rememberServerNow(active = available && playerPartyModalOpen)
    val activeFriend = playerFriendChatUserId?.takeIf { playerPartyModalOpen }?.let(state::friend)
    val openChatId = activeFriend?.userId
    DisposableEffect(openChatId) {
        if (openChatId != null) FriendsRepository.setOpenChat(openChatId)
        onDispose { if (openChatId != null) FriendsRepository.closeChat(openChatId) }
    }
    val preferences by FriendsSettings.state.collectAsStateWithLifecycle()
    val pictures = preferences.listLook == FriendsLook.Pictures
    if (!available) return PlayerControlFriendsState()
    val partyState by PartyRepository.state.collectAsStateWithLifecycle()
    val partyAvailable by PartyRepository.available.collectAsStateWithLifecycle()
    val inviteLabel = stringResource(if (partyActive) Res.string.friends_menu_invite else Res.string.friends_menu_start_party)
    val together = rememberTogetherControls(playerFriendTogetherUserId?.takeIf { playerPartyModalOpen }?.let(state::friend))
    val friends = state.friends.map { friend ->
        val activity = friend.activity
        val watchingTitle = activity?.media?.label().orEmpty()
        val lastWatchedText = friend.lastWatched?.takeIf { activity == null }?.let {
            stringResource(Res.string.friends_last_watched, it.media.label())
        }.orEmpty()
        val partyLabel = friend.party?.takeIf { it.isNotEmpty() }?.let {
            stringResource(Res.string.friends_party_with, it.joinToString(", "))
        }.orEmpty()
        PlayerControlFriend(
            userId = friend.userId,
            name = friend.name,
            initial = friend.name.initial(),
            imageUrl = friend.avatarUrl.orEmpty(),
            color = friend.avatarColor.orEmpty(),
            status = friend.status.name.lowercase(),
            statusText = friendStatusText(friend, now),
            lastWatchedText = lastWatchedText,
            progress = activity?.progress(now) ?: -1f,
            unread = friend.unread,
            canAsk = activity != null && friend.canAsk,
            canInvite = partyActive,
            watchingTitle = watchingTitle,
            picture = if (pictures) (activity?.media ?: friend.lastWatched?.media)?.widePicture.orEmpty() else "",
            cardText = if (activity != null) friendCardText(friend, now) else "",
            partyLabel = partyLabel,
            inviteLabel = if (partyAvailable) inviteLabel else "",
            canInviteToParty = friend.isOnline && !partyState.busy,
            openLabel = friend.openableMedia?.let { stringResource(Res.string.party_poll_open, it.title) }.orEmpty(),
            muted = friend.userId in preferences.mutedFriends,
            removeMessage = stringResource(Res.string.friends_menu_remove_message, friend.name),
        )
    }
    val invites = state.invites.map { invite ->
        PlayerControlFriendInvite(
            id = invite.id,
            isAsk = invite.isAsk,
            senderName = invite.from.name,
            initial = invite.from.name.initial(),
            imageUrl = invite.from.avatarUrl.orEmpty(),
            color = invite.from.avatarColor.orEmpty(),
            text = stringResource(
                if (invite.isAsk) Res.string.friends_notice_ask else Res.string.friends_notice_invite,
                invite.from.name,
                invite.media?.title.orEmpty(),
            ),
            acceptLabel = stringResource(if (invite.isAsk) Res.string.friends_allow else Res.string.friends_join),
            declineLabel = stringResource(Res.string.friends_decline),
        )
    }
    val requests = state.incoming.map { person ->
        PlayerControlFriendPerson(
            userId = person.userId,
            name = person.name,
            initial = person.name.initial(),
            imageUrl = person.avatarUrl.orEmpty(),
            color = person.avatarColor.orEmpty(),
            acceptText = stringResource(Res.string.friends_notice_request, person.name),
        )
    }
    val rawMessages = if (openChatId != null) chats[openChatId].orEmpty() else emptyList()
    val newestIndex = rawMessages.lastIndex
    val mappedMessages = rawMessages.mapIndexed { index, msg ->
        val previous = rawMessages.getOrNull(index - 1)
        val showTime = previous == null || msg.sentAt - previous.sentAt > 15 * 60_000L
        val clock = formatLocalTime(msg.sentAt)
        val timeText = if (dayOf(msg.sentAt, now) == FriendDay.Today) clock else momentText(msg.sentAt, now)
        val media = msg.media
        PlayerControlFriendChatMessage(
            key = msg.key,
            body = msg.body,
            time = if (showTime) timeText else "",
            showTime = showTime,
            mine = msg.mine,
            pending = msg.pending,
            failed = msg.failed,
            read = index == newestIndex && msg.mine && msg.read,
            mediaTitle = media?.title.orEmpty(),
            mediaSubtitle = media?.releaseInfo.orEmpty(),
            mediaPoster = media?.poster.orEmpty(),
            mediaKicker = if (media != null) {
                stringResource(if (msg.mine) Res.string.friends_you_recommended else Res.string.friends_recommended_you)
            } else {
                ""
            },
        )
    }
    return PlayerControlFriendsState(
        available = true,
        pictures = pictures,
        onlineCount = state.onlineCount,
        badge = state.badge,
        invites = invites,
        requests = requests,
        friends = friends,
        activeChatFriendId = openChatId.orEmpty(),
        chatHasOlder = openChatId != null && openChatId in older,
        chatMessages = mappedMessages,
        together = together,
        labels = friendControlLabels(onlineCount = state.onlineCount, activeFriendName = activeFriend?.name),
    )
}

/** Watched together, the shared list and ideas for both, like the page in the friends list. */
@Composable
private fun PlayerScreenRuntime.rememberTogetherControls(friend: Friend?): PlayerControlTogether {
    val userId = friend?.userId
    LaunchedEffect(userId) {
        playerTogetherProfile = null
        playerTogetherShared = emptyList()
        if (userId == null) return@LaunchedEffect
        playerTogetherShared = FriendsRepository.sharedList(userId).orEmpty()
        // The suggestions are worked out on the server the first time.
        repeat(12) {
            FriendsRepository.profile(userId)?.let { playerTogetherProfile = it }
            if (playerTogetherProfile?.forBothReady == true) return@LaunchedEffect
            delay(3_000)
        }
    }
    if (friend == null) return PlayerControlTogether()
    val profile = playerTogetherProfile
    val time = profile?.together
    return PlayerControlTogether(
        userId = friend.userId,
        time = when {
            time == null -> "…"
            !time.counted -> stringResource(Res.string.friends_together_off)
            else -> watchTime(time.minutes)
        },
        titles = time?.titles.orEmpty().take(3).map { "${it.title} · ${watchTime(it.minutes)}" },
        shared = playerTogetherShared.map {
            it.media.toControlTitle(
                stringResource(Res.string.friends_shared_by, if (it.mine) stringResource(Res.string.friends_you) else friend.name),
            )
        },
        forBoth = profile?.forBoth.orEmpty().take(10).map { it.toControlTitle() },
        forBothNote = stringResource(
            if (profile?.forBothReady == true) Res.string.friends_for_both_empty else Res.string.friends_for_both_loading,
        ),
    )
}

@Composable
private fun friendControlLabels(onlineCount: Int, activeFriendName: String?): Map<String, String> = mapOf(
    "panelTitle" to stringResource(Res.string.friends_panel_title),
    "onlineCount" to stringResource(Res.string.friends_online_count, onlineCount),
    "tabFriends" to stringResource(Res.string.friends_tab_friends),
    "tabParty" to stringResource(Res.string.friends_tab_party),
    "empty" to stringResource(Res.string.friends_empty),
    "groupWatching" to stringResource(Res.string.friends_group_watching),
    "groupOnline" to stringResource(Res.string.friends_group_online),
    "groupOffline" to stringResource(Res.string.friends_group_offline),
    "watchAlong" to stringResource(Res.string.friends_watch_along),
    "invite" to stringResource(Res.string.friends_invite_party),
    "accept" to stringResource(Res.string.friends_accept),
    "decline" to stringResource(Res.string.friends_decline),
    "watchingNow" to stringResource(Res.string.friends_watching_now),
    "back" to stringResource(Res.string.friends_back),
    "chatHint" to stringResource(Res.string.friends_player_chat_hint),
    "chatEmpty" to activeFriendName?.let { stringResource(Res.string.friends_chat_empty, it) }.orEmpty(),
    "chatOlder" to stringResource(Res.string.friends_chat_older),
    "chatNotSent" to stringResource(Res.string.friends_chat_not_sent),
    "chatRead" to stringResource(Res.string.friends_chat_read),
    "chatPlaceholder" to stringResource(Res.string.party_chat_placeholder),
    "chatSend" to stringResource(Res.string.party_chat_send),
    "tabChat" to stringResource(Res.string.friends_tab_chat),
    "tabTogether" to stringResource(Res.string.friends_tab_together),
    "menuMessage" to stringResource(Res.string.friends_menu_message),
    "menuTogether" to stringResource(Res.string.friends_menu_together),
    "mute" to stringResource(Res.string.friends_mute),
    "unmute" to stringResource(Res.string.friends_menu_unmute),
    "remove" to stringResource(Res.string.friends_remove),
    "togetherTime" to stringResource(Res.string.friends_together_time),
    "sharedList" to stringResource(Res.string.friends_shared_list),
    "sharedEmpty" to stringResource(Res.string.friends_shared_empty),
    "forBoth" to stringResource(Res.string.friends_for_both),
)

@Composable
private fun partyControlLabels(): Map<String, String> = mapOf(
    "title" to stringResource(Res.string.party_title),
    "close" to stringResource(Res.string.action_close),
    "cancel" to stringResource(Res.string.action_cancel),
    "startTitle" to stringResource(Res.string.party_start_title),
    "startDescription" to stringResource(Res.string.party_start_description),
    "startAction" to stringResource(Res.string.party_start_action),
    "experimental" to stringResource(Res.string.party_experimental),
    "codeLabel" to stringResource(Res.string.party_code_label),
    "pinLabel" to stringResource(Res.string.wp_party_room_code),
    "copyInvite" to stringResource(Res.string.party_copy_invite),
    "reconnecting" to stringResource(Res.string.party_reconnecting),
    "host" to stringResource(Res.string.party_host),
    "openSeat" to stringResource(Res.string.party_open_seat),
    "remove" to stringResource(Res.string.action_remove),
    "removeMessage" to stringResource(Res.string.party_remove_message),
    "hostOnlyTitle" to stringResource(Res.string.party_host_only_title),
    "hostOnlyDescription" to stringResource(Res.string.party_host_only_description),
    "hostOnlyNote" to stringResource(Res.string.party_host_only_note),
    "shareTitle" to stringResource(Res.string.party_share_title),
    "shareDescription" to stringResource(Res.string.party_share_description),
    "watchWithParty" to stringResource(Res.string.party_watch_with_party),
    "switchTitle" to stringResource(Res.string.party_switch_title),
    "switchConfirm" to stringResource(Res.string.party_switch_confirm),
    "catchUp" to stringResource(Res.string.party_catch_up),
    "leave" to stringResource(Res.string.party_leave),
    "end" to stringResource(Res.string.party_end),
    "endTitle" to stringResource(Res.string.party_end_title),
    "endMessage" to stringResource(Res.string.party_end_message),
    "tabParty" to stringResource(Res.string.party_tab_party),
    "tabChat" to stringResource(Res.string.party_tab_chat),
    "chatEmptyTitle" to stringResource(Res.string.party_chat_empty_title),
    "chatEmptyMessage" to stringResource(Res.string.party_chat_empty_message),
    "chatPlaceholder" to stringResource(Res.string.party_chat_placeholder),
    "chatSend" to stringResource(Res.string.party_chat_send),
    "chatNotSent" to stringResource(Res.string.party_chat_not_sent),
    "chatNewMessages" to stringResource(Res.string.party_chat_new_messages),
    "pollStart" to stringResource(Res.string.party_poll_start),
    "pollTitle" to stringResource(Res.string.party_poll_title),
    "pollEnd" to stringResource(Res.string.party_poll_end),
    "pollPick" to stringResource(Res.string.party_poll_pick, PartyPoll.MIN_OPTIONS, PartyPoll.MAX_OPTIONS),
    "pollFilter" to stringResource(Res.string.party_poll_filter),
    "pollEmpty" to stringResource(Res.string.party_poll_empty),
    // The page puts the real number in the place of the 0.
    "pollStartCount" to stringResource(Res.string.party_poll_start_count, 0),
)

private fun String.initial(): String = trim().take(1).uppercase()

private const val REMOVE_MEMBER_EVENT = "partyRemoveMember:"
private const val CHAT_SEND_EVENT = "partyChatSend:"
private const val CHAT_RETRY_EVENT = "partyChatRetry:"
private const val POLL_VOTE_EVENT = "partyVote:"
private const val POLL_START_EVENT = "partyPollStart:"
private const val FRIEND_TOGETHER_EVENT = "friendTogether:"
private const val FRIEND_PARTY_INVITE_EVENT = "friendPartyInvite:"
private const val FRIEND_OPEN_TITLE_EVENT = "friendOpenTitle:"
private const val FRIEND_OPEN_COMMON_EVENT = "friendOpenCommon:"
private const val FRIEND_MUTE_EVENT = "friendMute:"
private const val FRIEND_REMOVE_EVENT = "friendRemove:"
private const val FRIEND_OPEN_CHAT_EVENT = "friendOpenChat:"
private const val FRIEND_CHAT_SEND_EVENT = "friendChatSend:"
private const val FRIEND_CHAT_RETRY_EVENT = "friendChatRetry:"
private const val FRIEND_CHAT_OLDER_EVENT = "friendChatOlder:"
private const val FRIEND_WATCH_ALONG_EVENT = "friendWatchAlong:"
private const val FRIEND_INVITE_EVENT = "friendInvite:"
private const val FRIEND_INVITE_ACCEPT_EVENT = "friendInviteAccept:"
private const val FRIEND_INVITE_DECLINE_EVENT = "friendInviteDecline:"
private const val FRIEND_REQUEST_ACCEPT_EVENT = "friendRequestAccept:"
private const val FRIEND_REQUEST_DECLINE_EVENT = "friendRequestDecline:"
