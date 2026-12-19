package com.nuvio.app.features.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.network.ServerConfigurationRepository
import com.nuvio.app.core.format.formatLocalTime
import com.nuvio.app.features.friends.FriendsLook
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
import com.nuvio.app.features.party.PartyChat
import com.nuvio.app.features.party.PartyChatStatus
import com.nuvio.app.features.party.PartyMember
import com.nuvio.app.features.party.PartyRepository
import com.nuvio.app.features.party.partyChatRows
import com.nuvio.app.features.party.behindMs
import com.nuvio.app.features.party.displayTitle
import com.nuvio.app.features.party.formatPartyCode
import com.nuvio.app.features.party.partyInviteLink
import com.nuvio.app.features.party.presenceState
import com.nuvio.app.features.party.rememberProfileAvatar
import com.nuvio.app.features.party.statusRes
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
            if (!playerPartyModalOpen) playerFriendChatUserId = null
        }
        "friendCloseChat" -> playerFriendChatUserId = null
        else -> return handleFriendControlsEvent(type)
    }
    return true
}

@OptIn(ExperimentalEncodingApi::class)
private fun PlayerScreenRuntime.handleFriendControlsEvent(type: String): Boolean {
    when {
        type.startsWith(FRIEND_OPEN_CHAT_EVENT) -> {
            playerFriendChatUserId = type.removePrefix(FRIEND_OPEN_CHAT_EVENT).takeIf { it.isNotBlank() }
        }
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
        labels = friendControlLabels(onlineCount = state.onlineCount, activeFriendName = activeFriend?.name),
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
)

private fun String.initial(): String = trim().take(1).uppercase()

private const val REMOVE_MEMBER_EVENT = "partyRemoveMember:"
private const val CHAT_SEND_EVENT = "partyChatSend:"
private const val CHAT_RETRY_EVENT = "partyChatRetry:"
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
