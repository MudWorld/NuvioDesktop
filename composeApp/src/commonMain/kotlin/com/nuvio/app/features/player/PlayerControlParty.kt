package com.nuvio.app.features.player

import kotlinx.serialization.Serializable

@Serializable
data class PlayerControlPartyState(
    val available: Boolean = false,
    val active: Boolean = false,
    val synced: Boolean = false,
    val panelToken: Long = 0L,
    val busy: Boolean = false,
    val canStart: Boolean = false,
    val startNote: String = "",
    val profile: PlayerControlPartyMember = PlayerControlPartyMember(),
    val code: String = "",
    val pin: String = "",
    val connected: Boolean = false,
    val isHost: Boolean = false,
    val hostOnly: Boolean = false,
    val sharing: Boolean = false,
    val shareNote: String = "",
    val canEnd: Boolean = false,
    val seatsLabel: String = "",
    val maxMembers: Int = 0,
    val members: List<PlayerControlPartyMember> = emptyList(),
    val behindTitle: String = "",
    val nowWatching: String = "",
    val switchLabel: String = "",
    val switchMessage: String = "",
    val pillMessage: String = "",
    val pillPinned: Boolean = false,
    val message: String = "",
    val messageToken: Long = 0L,
    val labels: Map<String, String> = emptyMap(),
    val chat: PlayerControlChatState = PlayerControlChatState(),
    val friends: PlayerControlFriendsState = PlayerControlFriendsState(),
    /** Film pictures and people next to each other instead of the plain list. */
    val pictures: Boolean = false,
    val picture: String = "",
    val pictureTitle: String = "",
    val poll: PlayerControlPoll = PlayerControlPoll(),
    /** Titles for a new poll, only while the host picks them. */
    val pollTitles: List<PlayerControlTitle> = emptyList(),
)

/** "What do we watch?", without an id there is no poll. */
@Serializable
data class PlayerControlPoll(
    val id: String = "",
    val votedLabel: String = "",
    val voted: Boolean = false,
    val openLabel: String = "",
    val hasLeader: Boolean = false,
    val options: List<PlayerControlTitle> = emptyList(),
)

@Serializable
data class PlayerControlTitle(
    val key: String = "",
    val title: String = "",
    val picture: String = "",
    val detail: String = "",
    val selected: Boolean = false,
)

/** What two friends have in common. */
@Serializable
data class PlayerControlTogether(
    val userId: String = "",
    val time: String = "",
    val titles: List<String> = emptyList(),
    val shared: List<PlayerControlTitle> = emptyList(),
    val forBoth: List<PlayerControlTitle> = emptyList(),
    val forBothNote: String = "",
)

@Serializable
data class PlayerControlFriendsState(
    val available: Boolean = false,
    val pictures: Boolean = false,
    val onlineCount: Int = 0,
    val badge: Int = 0,
    val invites: List<PlayerControlFriendInvite> = emptyList(),
    val requests: List<PlayerControlFriendPerson> = emptyList(),
    val friends: List<PlayerControlFriend> = emptyList(),
    val activeChatFriendId: String = "",
    val chatHasOlder: Boolean = false,
    val chatMessages: List<PlayerControlFriendChatMessage> = emptyList(),
    val together: PlayerControlTogether = PlayerControlTogether(),
    val labels: Map<String, String> = emptyMap(),
)

@Serializable
data class PlayerControlFriendPerson(
    val userId: String = "",
    val name: String = "",
    val initial: String = "",
    val imageUrl: String = "",
    val color: String = "",
    val acceptText: String = "",
)

@Serializable
data class PlayerControlFriendInvite(
    val id: String = "",
    val isAsk: Boolean = false,
    val senderName: String = "",
    val initial: String = "",
    val imageUrl: String = "",
    val color: String = "",
    val text: String = "",
    val acceptLabel: String = "",
    val declineLabel: String = "",
)

@Serializable
data class PlayerControlFriend(
    val userId: String = "",
    val name: String = "",
    val initial: String = "",
    val imageUrl: String = "",
    val color: String = "",
    val status: String = "offline",
    val statusText: String = "",
    val lastWatchedText: String = "",
    val progress: Float = -1f,
    val unread: Int = 0,
    val canAsk: Boolean = false,
    val canInvite: Boolean = false,
    val watchingTitle: String = "",
    val picture: String = "",
    val cardText: String = "",
    val partyLabel: String = "",
    val inviteLabel: String = "",
    val canInviteToParty: Boolean = false,
    val openLabel: String = "",
    val muted: Boolean = false,
    val removeMessage: String = "",
)

@Serializable
data class PlayerControlFriendChatMessage(
    val key: String = "",
    val body: String = "",
    val time: String = "",
    val showTime: Boolean = false,
    val mine: Boolean = false,
    val pending: Boolean = false,
    val failed: Boolean = false,
    val read: Boolean = false,
    val mediaTitle: String = "",
    val mediaSubtitle: String = "",
    val mediaPoster: String = "",
    val mediaKicker: String = "",
)

@Serializable
data class PlayerControlPartyMember(
    val id: String = "",
    val name: String = "",
    val initial: String = "",
    val imageUrl: String = "",
    val color: String = "",
    val isHost: Boolean = false,
    val status: String = "",
    val presence: String = "",
    val canRemove: Boolean = false,
    val removeTitle: String = "",
)

@Serializable
data class PlayerControlChatState(
    val unread: Int = 0,
    val ready: Boolean = false,
    val messages: List<PlayerControlChatMessage> = emptyList(),
)

@Serializable
data class PlayerControlChatMessage(
    val key: String = "",
    val memberId: String = "",
    val name: String = "",
    val initial: String = "",
    val imageUrl: String = "",
    val color: String = "",
    val body: String = "",
    val time: String = "",
    val mine: Boolean = false,
    val sent: Boolean = true,
    val failed: Boolean = false,
    val startsGroup: Boolean = false,
    val endsGroup: Boolean = false,
    val showTime: Boolean = false,
)
