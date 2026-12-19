package com.nuvio.app.features.friends

import com.nuvio.app.features.watchparty.WatchPartyPlatform
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** How the friends list is shown on this device. */
@Serializable
enum class FriendsLayout { Bar, Window, Off }

/** Film pictures on cards, or the plain list. */
@Serializable
enum class FriendsLook { Pictures, Minimal }

/** Kept on this device only: which notifications appear and how the list looks. */
@Serializable
data class FriendsPreferences(
    val layout: FriendsLayout = FriendsLayout.Bar,
    val expanded: Boolean = false,
    val listLook: FriendsLook = FriendsLook.Pictures,
    val partyLook: FriendsLook = FriendsLook.Pictures,
    val notifyMessages: Boolean = true,
    val notifyOnline: Boolean = true,
    val notifyWatching: Boolean = true,
    val notifyInvites: Boolean = true,
    val notifyRecommendations: Boolean = true,
    /** While a film runs only invitations may appear. */
    val quietWhileWatching: Boolean = true,
    val mutedFriends: Set<String> = emptySet(),
)

object FriendsSettings {
    private const val KEY = "friends_preferences"
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; coerceInputValues = true }

    private val _state = MutableStateFlow(load())
    val state: StateFlow<FriendsPreferences> = _state.asStateFlow()

    fun update(transform: (FriendsPreferences) -> FriendsPreferences) {
        val next = transform(_state.value)
        if (next == _state.value) return
        _state.value = next
        runCatching { WatchPartyPlatform.putString(KEY, json.encodeToString(next)) }
    }

    private fun load(): FriendsPreferences =
        runCatching { WatchPartyPlatform.getString(KEY)?.let { json.decodeFromString<FriendsPreferences>(it) } }
            .getOrNull() ?: FriendsPreferences()
}

enum class FriendNoticeKind { Message, Online, Watching, Ask, Invite, Request, Recommendation, Info }

/** Whether a notification may appear. Invitations and questions get through even while a film runs. */
internal fun FriendsPreferences.allows(kind: FriendNoticeKind, friendId: String, watching: Boolean): Boolean {
    if (kind == FriendNoticeKind.Info) return true
    if (friendId in mutedFriends) return false
    val wanted = when (kind) {
        FriendNoticeKind.Message -> notifyMessages
        FriendNoticeKind.Online -> notifyOnline
        FriendNoticeKind.Watching -> notifyWatching
        FriendNoticeKind.Ask, FriendNoticeKind.Invite, FriendNoticeKind.Request -> notifyInvites
        FriendNoticeKind.Recommendation -> notifyRecommendations
        FriendNoticeKind.Info -> true
    }
    if (!wanted) return false
    return !watching || !quietWhileWatching || kind == FriendNoticeKind.Ask || kind == FriendNoticeKind.Invite
}
