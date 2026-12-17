package com.nuvio.app.features.friends

import co.touchlab.kermit.Logger
import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.AuthState
import com.nuvio.app.core.network.ServerConfigurationRepository
import com.nuvio.app.core.network.SupabaseProvider
import com.nuvio.app.core.sync.AppForegroundMonitor
import com.nuvio.app.core.sync.AppVisibility
import com.nuvio.app.core.sync.SyncClientIdentity
import com.nuvio.app.features.downloads.DownloadsClock
import com.nuvio.app.features.party.PartyMedia
import com.nuvio.app.features.party.PartyRepository
import com.nuvio.app.features.party.messageRes
import com.nuvio.app.features.profiles.AvatarRepository
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.isDesktop
import com.nuvio.app.isIos
import io.github.jan.supabase.realtime.RealtimeChannel
import io.github.jan.supabase.realtime.broadcastFlow
import io.github.jan.supabase.realtime.channel
import io.github.jan.supabase.realtime.realtime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.friends_notice_accepted
import nuvio.composeapp.generated.resources.friends_notice_ask
import nuvio.composeapp.generated.resources.friends_notice_ask_sent
import nuvio.composeapp.generated.resources.friends_notice_declined_ask
import nuvio.composeapp.generated.resources.friends_notice_declined_invite
import nuvio.composeapp.generated.resources.friends_notice_invite
import nuvio.composeapp.generated.resources.friends_notice_invite_sent
import nuvio.composeapp.generated.resources.friends_notice_message
import nuvio.composeapp.generated.resources.friends_notice_nothing_running
import nuvio.composeapp.generated.resources.friends_notice_online
import nuvio.composeapp.generated.resources.friends_notice_recommendation
import nuvio.composeapp.generated.resources.friends_notice_request
import nuvio.composeapp.generated.resources.friends_notice_watching
import org.jetbrains.compose.resources.getString
import kotlin.math.abs
import kotlin.random.Random

/** The PC, the iPad and the iPhone have the friends list. */
internal val friendsSupported: Boolean get() = isDesktop || isIos

/** The player that runs right now: its title, and whether the picture moves. */
class FriendsPlayer(val media: () -> PartyMedia, val isPlaying: () -> Boolean)

internal class OpenChats {
    private val owners = LinkedHashMap<Any, String>()
    val active: String? get() = owners.values.lastOrNull()

    fun open(userId: String, owner: Any) {
        owners.remove(owner)
        owners[owner] = userId
    }

    fun close(owner: Any) {
        owners.remove(owner)
    }
}

internal class ActiveFriendsPlayer {
    var current: FriendsPlayer? = null
        private set

    fun started(player: FriendsPlayer) {
        current = player
    }

    /** Returns true when [player] was the active one and is now cleared. */
    fun closed(player: FriendsPlayer): Boolean {
        if (current !== player) return false
        current = null
        return true
    }

    /** Returns true when [player] may report now (resuming if nothing is above it). */
    fun canReport(player: FriendsPlayer): Boolean {
        val active = current ?: player.also { current = it }
        return active === player
    }
}

/** A short notification; [invite] is set when it can be answered. */
data class FriendNotice(
    val id: String,
    val kind: FriendNoticeKind,
    val friend: FriendPerson?,
    val text: String,
    val detail: String? = null,
    val invite: FriendInvite? = null,
)

/**
 * The friends list of the signed-in account: who is online, what they watch, private chat,
 * recommendations and "watch along". Live over the realtime channel "friends:<user id>", and read
 * again every minute in case an event got lost. Only the first profile takes part.
 */
@OptIn(ExperimentalCoroutinesApi::class)
object FriendsRepository {
    const val MAX_MESSAGE = 1000
    const val MAX_NOTE = 200
    const val KIND_RECOMMEND = "recommend"
    private const val MAIN_PROFILE = 1
    private const val MAX_NOTICES = 3
    private const val POLL_MS = 60_000L
    private const val HOME_EVERY_POLLS = 15
    private const val NOTICE_MS = 7_000L
    private const val INVITE_NOTICE_MS = 60_000L
    private const val ONLINE_QUIET_MS = 10 * 60_000L
    private const val WATCHING_QUIET_MS = 30 * 60_000L
    private const val ACTIVITY_INTERVAL_MS = 45_000L
    private const val ACTIVITY_MIN_GAP_MS = 5_000L
    private const val SEEK_MS = 15_000L
    private const val BACKGROUND_GRACE_MS = 1_000L
    private val EVENTS = listOf(
        "status", "message", "read", "read_here", "request", "friend_added", "friend_removed",
        "invite", "invite_closed", "declined",
    )

    private val log = Logger.withTag("Friends")
    // One thread at a time: the state below needs no further lock.
    private val dispatcher = Dispatchers.Default.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)

    private val _state = MutableStateFlow(FriendsUiState())
    val state: StateFlow<FriendsUiState> = _state.asStateFlow()

    private val _chats = MutableStateFlow<Map<String, List<FriendMessage>>>(emptyMap())
    /** Loaded messages per friend, oldest first. */
    val chats: StateFlow<Map<String, List<FriendMessage>>> = _chats.asStateFlow()

    private val _olderAvailable = MutableStateFlow<Set<String>>(emptySet())
    val olderAvailable: StateFlow<Set<String>> = _olderAvailable.asStateFlow()

    private val _notices = MutableStateFlow<List<FriendNotice>>(emptyList())
    val notices: StateFlow<List<FriendNotice>> = _notices.asStateFlow()

    private val _noticeEvents = MutableSharedFlow<FriendNotice>(extraBufferCapacity = 16)
    /** Every new notice once, for the player that shows its own short messages. */
    val noticeEvents: SharedFlow<FriendNotice> = _noticeEvents.asSharedFlow()

    private val _pendingJoin = MutableStateFlow<FriendInvite?>(null)
    /** Invitation the app should join now. The screen in front takes it with [takeJoin]. */
    val pendingJoin: StateFlow<FriendInvite?> = _pendingJoin.asStateFlow()

    private val _home = MutableStateFlow(FriendsHome())
    val home: StateFlow<FriendsHome> = _home.asStateFlow()

    /** Unsent text per friend. */
    val drafts = MutableStateFlow<Map<String, String>>(emptyMap())

    private val account: StateFlow<String?> = combine(
        AuthRepository.state,
        ProfileRepository.state,
        ServerConfigurationRepository.active,
    ) { auth, profiles, server ->
        (auth as? AuthState.Authenticated)
            ?.takeIf { !it.isAnonymous && server.capabilities.watchParty && profiles.activeProfile?.profileIndex == MAIN_PROFILE }
            ?.userId
    }.stateIn(scope, SharingStarted.Eagerly, null)

    /** True when this device, account and profile have a friends list. */
    val available: StateFlow<Boolean> = account.map { friendsSupported && it != null }
        .stateIn(scope, SharingStarted.Eagerly, false)

    private var started = false
    private var channel: RealtimeChannel? = null
    private var channelJobs: List<Job> = emptyList()
    /** Chats on the screen by the place that shows them; iOS can have the same one in two hosts. */
    private val openChats = OpenChats()
    private val openChat: String? get() = openChats.active
    private var inForeground = true
    /** iOS: the app slept, so what changed meanwhile is no news any more. */
    private var resuming = false
    private var clockOffsetMs = 0L
    private val lastNotice = mutableMapOf<String, Long>()
    private val ownQuestions = mutableSetOf<String>()

    /** Set by the player: the title that runs, so a question can be answered with a new watch party. */
    private val activePlayer = ActiveFriendsPlayer()
    private val player: FriendsPlayer? get() = activePlayer.current
    private var sentActivity: SentActivity? = null

    private class SentActivity(val key: String, val paused: Boolean, val positionMs: Long, val at: Long)

    fun start() {
        if (started || !friendsSupported) return
        started = true
        scope.launch {
            account.collectLatest { userId ->
                close()
                if (userId != null) run(userId)
            }
        }
        scope.launch {
            AppForegroundMonitor.events().flowOn(Dispatchers.Main).collect { visibility ->
                val was = inForeground
                inForeground = visibility == AppVisibility.Foreground
                if (inForeground) {
                    if (!isDesktop && !was && account.value != null) refresh()
                    openChat?.let { markRead(it) }
                } else if (!isDesktop) {
                    resuming = true
                    scope.launch { leaveActivityInBackground() }
                }
            }
        }
    }

    /**
     * iOS stops a sleeping app within seconds, so a title that does not go on (picture in picture,
     * AirPlay) is taken back at once. The player reports it again when the app returns.
     */
    private suspend fun leaveActivityInBackground() {
        delay(BACKGROUND_GRACE_MS)
        if (!inForeground && player?.isPlaying?.invoke() != true) clearActivity()
    }

    /** True for exactly one caller, so an invitation is joined once. */
    fun takeJoin(invite: FriendInvite): Boolean = _pendingJoin.compareAndSet(invite, null)

    internal fun setPendingJoinForTest(invite: FriendInvite?) {
        _pendingJoin.value = invite
    }

    fun serverNowMs(): Long = DownloadsClock.nowEpochMs() + clockOffsetMs

    // ---- list, requests ---------------------------------------------------------------

    suspend fun addFriend(username: String): FriendsActionResult {
        val name = username.trim().removePrefix("@")
        if (name.isEmpty()) return FriendsActionResult.Failed(FriendsError.NotFound)
        val result = call { FriendsApi.request(name) } ?: return FriendsActionResult.Failed(FriendsError.Network)
        friendsErrorOf(result.error)?.let { return FriendsActionResult.Failed(it) }
        withContext(dispatcher) { refresh() }
        return if (result.friends) FriendsActionResult.NowFriends else FriendsActionResult.Done
    }

    fun answerRequest(userId: String, accept: Boolean) {
        scope.launch {
            _state.update { state -> state.copy(incoming = state.incoming.filter { it.userId != userId }) }
            dismissNotice("request-$userId")
            call { FriendsApi.respond(userId, accept) }
            refresh()
            if (accept) refreshHome()
        }
    }

    /** Ends a friendship, or takes back an own request. */
    fun removeFriend(userId: String) {
        scope.launch {
            call { FriendsApi.remove(userId) }
            forget(userId)
            refresh()
            refreshHome()
        }
    }

    fun setVisibility(visibility: String) {
        scope.launch {
            _state.update { it.copy(me = it.me.copy(visibility = visibility)) }
            call { FriendsApi.settings(visibility, null) }
            refresh()
        }
    }

    fun setShareLibrary(share: Boolean) {
        scope.launch {
            _state.update { it.copy(me = it.me.copy(shareLibrary = share)) }
            call { FriendsApi.settings(null, share) }
            refresh()
        }
    }

    // ---- chat -------------------------------------------------------------------------

    /** The user looks at this chat, its messages count as read. [owner] is the place that shows it. */
    fun openChat(userId: String, owner: Any) {
        scope.launch {
            openChats.open(userId, owner)
            dismissNotice("message-$userId")
            loadMessages(userId, before = null)
            if (inForeground && openChat == userId) markRead(userId)
        }
    }

    /** Closes only the chat this place had open (another one may have opened already). */
    fun closeChat(owner: Any) {
        scope.launch { openChats.close(owner) }
    }

    fun loadOlder(userId: String) {
        scope.launch {
            val oldest = _chats.value[userId]?.firstOrNull { it.id > 0L }?.id ?: return@launch
            loadMessages(userId, before = oldest)
        }
    }

    fun send(userId: String, text: String) {
        val body = text.trim().take(MAX_MESSAGE)
        if (body.isEmpty()) return
        scope.launch {
            val message = FriendMessage(
                sender = _state.value.me.userId,
                target = userId,
                body = body,
                clientId = Random.nextLong().toULong().toString(36) + Random.nextLong().toULong().toString(36),
                sentAt = serverNowMs(),
                mine = true,
                pending = true,
            )
            store(userId, listOf(message))
            deliver(message)
        }
    }

    fun retry(message: FriendMessage) {
        scope.launch {
            val again = message.copy(pending = true, failed = false)
            store(message.target, listOf(again))
            deliver(again)
        }
    }

    private suspend fun deliver(message: FriendMessage) {
        val clientId = message.clientId ?: return
        val stored = call { FriendsApi.send(message.target, message.body, clientId) }?.message
        store(message.target, listOf(stored ?: message.copy(pending = false, failed = true)))
    }

    private suspend fun loadMessages(userId: String, before: Long?) {
        val page = call { FriendsApi.messages(userId, before) }?.takeIf { it.error == null } ?: return
        store(userId, page.messages)
        // Reading the newest page again says nothing about the older ones that are loaded already.
        if (before != null || _chats.value[userId].orEmpty().count { it.id > 0L } <= page.messages.size) {
            _olderAvailable.update { if (page.more) it + userId else it - userId }
        }
    }

    private fun store(userId: String, messages: List<FriendMessage>) {
        _chats.update { chats -> chats + (userId to mergeMessages(chats[userId].orEmpty(), messages)) }
    }

    private suspend fun markRead(userId: String) {
        if ((_state.value.friend(userId)?.unread ?: 0) == 0) return
        setUnread(userId) { 0 }
        call { FriendsApi.read(userId) }
    }

    private fun setUnread(userId: String, change: (Int) -> Int) {
        _state.update { state ->
            state.copy(friends = state.friends.map { if (it.userId == userId) it.copy(unread = change(it.unread)) else it })
        }
    }

    // ---- recommendations, shared list ---------------------------------------------------

    suspend fun recommend(userIds: List<String>, media: FriendMedia, note: String): FriendsError? =
        result { FriendsApi.recommend(userIds, media, note.trim().take(MAX_NOTE).ifEmpty { null }) }

    suspend fun addShared(userIds: List<String>, media: FriendMedia): FriendsError? =
        result { FriendsApi.sharedAdd(userIds, media) }

    suspend fun removeShared(userId: String, metaId: String): FriendsError? =
        result { FriendsApi.sharedRemove(userId, metaId) }

    suspend fun sharedList(userId: String): List<SharedTitle>? =
        call { FriendsApi.sharedList(userId) }?.takeIf { it.error == null }?.items

    suspend fun profile(userId: String): FriendProfile? =
        call { FriendsApi.profile(userId) }?.takeIf { it.error == null }

    fun dismissRecommendation(metaId: String) {
        _home.update { home -> home.copy(recommended = home.recommended.filter { it.media.metaId != metaId }) }
        scope.launch { call { FriendsApi.dismissRecommendation(metaId) } }
    }

    // ---- watching along -----------------------------------------------------------------

    /** "May I watch along?" The friend's app answers with an invitation, which is joined by itself. */
    suspend fun askToJoin(friend: Friend): FriendsError? = withContext(dispatcher) {
        val result = call { FriendsApi.askJoin(friend.userId) } ?: return@withContext FriendsError.Network
        friendsErrorOf(result.error)?.let { return@withContext it }
        result.id?.let { ownQuestions += it }
        info(getString(Res.string.friends_notice_ask_sent, friend.name), friend.person)
        null
    }

    /** Invites a friend into the watch party that is running. */
    suspend fun invite(friend: Friend): FriendsError? = withContext(dispatcher) {
        val party = PartyRepository.state.value.party ?: return@withContext FriendsError.NotMember
        result { FriendsApi.invite(friend.userId, party.id, null) }?.let { return@withContext it }
        info(getString(Res.string.friends_notice_invite_sent, friend.name), friend.person)
        null
    }

    fun accept(invite: FriendInvite) {
        scope.launch {
            drop(invite.id)
            if (!invite.isAsk) {
                _pendingJoin.value = invite
                call { FriendsApi.inviteDone(invite.id, declined = false) }
                return@launch
            }
            if (PartyRepository.state.value.party == null) {
                val media = player?.media
                if (media == null) {
                    call { FriendsApi.inviteDone(invite.id, declined = true) }
                    info(getString(Res.string.friends_notice_nothing_running), null)
                    return@launch
                }
                PartyRepository.create(media())?.let { error ->
                    info(getString(error.messageRes), null)
                    return@launch
                }
            }
            val party = PartyRepository.state.value.party ?: return@launch
            val error = result { FriendsApi.invite(invite.from.userId, party.id, invite.id) }
            if (error == null) info(getString(Res.string.friends_notice_accepted, invite.from.name), invite.from)
        }
    }

    fun decline(invite: FriendInvite) {
        scope.launch {
            drop(invite.id)
            call { FriendsApi.inviteDone(invite.id, declined = true) }
        }
    }

    // ---- what runs here -----------------------------------------------------------------

    fun playerStarted(player: FriendsPlayer) {
        scope.launch { activePlayer.started(player) }
    }

    /** Ends the report as well, unless the next player has already taken over. */
    fun playerClosed(player: FriendsPlayer) {
        scope.launch {
            if (activePlayer.closed(player)) clearActivity()
        }
    }

    /** Called every few seconds by the player; only real changes and a sign of life go out. */
    fun reportActivity(player: FriendsPlayer, positionMs: Long, durationMs: Long, paused: Boolean) {
        if (!available.value) return
        scope.launch {
            // A player further down comes back when the one above it has closed.
            if (!activePlayer.canReport(player)) return@launch
            if (!isDesktop && !inForeground && paused) {
                clearActivity()
                return@launch
            }
            val media = player.media()
            val now = DownloadsClock.nowEpochMs()
            val last = sentActivity
            if (last != null && last.key == media.key && last.paused == paused) {
                val age = now - last.at
                val expected = last.positionMs + if (last.paused) 0L else age
                val jumped = age >= ACTIVITY_MIN_GAP_MS && abs(positionMs - expected) > SEEK_MS
                if (age < ACTIVITY_INTERVAL_MS && !jumped) return@launch
            }
            sentActivity = SentActivity(media.key, paused, positionMs, now)
            call {
                FriendsApi.activity(SyncClientIdentity.currentClientId(), media.toFriendMedia(), positionMs, durationMs, paused)
            }
        }
    }

    private suspend fun clearActivity() {
        if (sentActivity == null) return
        sentActivity = null
        if (account.value != null) {
            call { FriendsApi.activity(SyncClientIdentity.currentClientId(), null, 0L, 0L, true) }
        }
    }

    // ---- notices --------------------------------------------------------------------------

    fun dismissNotice(id: String) {
        _notices.update { list -> list.filter { it.id != id } }
    }

    private suspend fun info(text: String, friend: FriendPerson?) =
        show(FriendNotice(id = "info-${Random.nextInt()}", kind = FriendNoticeKind.Info, friend = friend, text = text))

    private suspend fun show(notice: FriendNotice) {
        val allowed = FriendsSettings.state.value.allows(
            kind = notice.kind,
            friendId = notice.friend?.userId.orEmpty(),
            watching = player != null,
        )
        if (!allowed) return
        _notices.update { list -> (list.filter { it.id != notice.id } + notice).takeLast(MAX_NOTICES) }
        _noticeEvents.emit(notice)
        scope.launch {
            delay(if (notice.invite != null) INVITE_NOTICE_MS else NOTICE_MS)
            // A newer notice may have taken the same place; it has its own timer.
            _notices.update { list -> list.filter { it !== notice } }
        }
    }

    /** False when the same thing was announced a moment ago. */
    private fun fresh(key: String, withinMs: Long): Boolean {
        val now = DownloadsClock.nowEpochMs()
        if (now - (lastNotice[key] ?: 0L) < withinMs) return false
        lastNotice[key] = now
        return true
    }

    private suspend fun announceChange(before: Friend, after: Friend) {
        val kind = friendTransition(before, after) ?: return
        val text = if (kind == FriendNoticeKind.Watching) {
            val media = after.activity?.media ?: return
            if (!fresh("watching-${after.userId}-${media.metaId}", WATCHING_QUIET_MS)) return
            lastNotice["online-${after.userId}"] = DownloadsClock.nowEpochMs()
            getString(Res.string.friends_notice_watching, after.name, media.title)
        } else {
            if (!fresh("online-${after.userId}", ONLINE_QUIET_MS)) return
            getString(Res.string.friends_notice_online, after.name)
        }
        show(FriendNotice(id = "friend-${after.userId}", kind = kind, friend = after.person, text = text))
    }

    // ---- connection ------------------------------------------------------------------------

    private suspend fun run(userId: String) {
        val avatar = call {
            ProfileRepository.state.value.activeProfile?.let { AvatarRepository.shareableImageUrl(it) }
        }?.takeIf { it.startsWith("https://") && it.length <= 512 }
        refresh(avatar)
        call { open(userId) }
        refreshHome()
        var round = 0
        while (true) {
            delay(POLL_MS)
            refresh()
            round += 1
            if (round % HOME_EVERY_POLLS == 0) refreshHome()
        }
    }

    private suspend fun open(userId: String) {
        val created = SupabaseProvider.client.channel("friends:$userId") {
            isPrivate = true
            broadcast {
                receiveOwnBroadcasts = false
                acknowledgeBroadcasts = false
            }
        }
        channel = created
        channelJobs = EVENTS.map { event ->
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                created.broadcastFlow<JsonObject>(event).collect { payload -> call { onEvent(event, payload) } }
            }
        } + scope.launch(start = CoroutineStart.UNDISPATCHED) {
            created.status.collect { status ->
                // Something may have been missed before the connection stood.
                if (status == RealtimeChannel.Status.SUBSCRIBED) refresh()
            }
        }
        yield()
        created.subscribe(blockUntilSubscribed = false)
    }

    private suspend fun close() {
        channelJobs.forEach { it.cancel() }
        channelJobs = emptyList()
        _state.value = FriendsUiState()
        _chats.value = emptyMap()
        _olderAvailable.value = emptySet()
        _notices.value = emptyList()
        _home.value = FriendsHome()
        drafts.value = emptyMap()
        ownQuestions.clear()
        lastNotice.clear()
        _pendingJoin.value = null
        sentActivity = null
        val current = channel ?: return
        channel = null
        call { SupabaseProvider.client.realtime.removeChannel(current) }
    }

    private suspend fun refresh(avatarUrl: String? = null) {
        val snapshot = call { FriendsApi.state(avatarUrl, withAvatar = avatarUrl != null) } ?: return
        snapshot.serverTimeMs?.let { clockOffsetMs = it - DownloadsClock.nowEpochMs() }
        val before = _state.value
        _state.value = FriendsUiState(
            loaded = true,
            me = snapshot.me,
            friends = sortedFriends(snapshot.friends),
            incoming = snapshot.incoming,
            outgoing = snapshot.outgoing,
            invites = snapshot.invites,
        )
        val quiet = resuming && inForeground
        if (quiet) resuming = false
        if (before.loaded && !quiet) {
            snapshot.friends.forEach { friend -> before.friend(friend.userId)?.let { announceChange(it, friend) } }
        }
        val open = openChat
        if (open != null && inForeground && (_state.value.friend(open)?.unread ?: 0) > 0) {
            loadMessages(open, before = null)
            markRead(open)
        }
    }

    private suspend fun refreshHome() {
        call { FriendsApi.home() }?.let { _home.value = it }
    }

    private suspend fun onEvent(event: String, payload: JsonObject) {
        when (event) {
            "status" -> decode(payload, FriendStatusEvent.serializer())?.let { onStatus(it) }
            "message" -> decode(payload, FriendMessage.serializer())?.let { onMessage(it) }
            "read" -> payload.text("user_id")?.let { reader ->
                _chats.update { chats ->
                    val known = chats[reader] ?: return@update chats
                    chats + (reader to known.map { if (it.mine && it.id > 0L) it.copy(read = true) else it })
                }
            }
            "read_here" -> payload.text("user_id")?.let { friend -> setUnread(friend) { 0 } }
            "request" -> {
                val person = decode(payload, FriendPerson.serializer()) ?: return
                refresh()
                show(
                    FriendNotice(
                        id = "request-${person.userId}",
                        kind = FriendNoticeKind.Request,
                        friend = person,
                        text = getString(Res.string.friends_notice_request, person.name),
                    ),
                )
            }
            "friend_added" -> {
                refresh()
                refreshHome()
            }
            "friend_removed" -> {
                payload.text("user_id")?.let(::forget)
                refresh()
                refreshHome()
            }
            "invite" -> decode(payload, FriendInvite.serializer())?.let { onInvite(it) }
            "invite_closed" -> payload.text("id")?.let(::drop)
            "declined" -> {
                payload.text("id")?.let { ownQuestions -= it }
                val friend = payload.text("user_id")?.let { _state.value.friend(it) } ?: return
                val text = if (payload.text("kind") == "ask") {
                    Res.string.friends_notice_declined_ask
                } else {
                    Res.string.friends_notice_declined_invite
                }
                info(getString(text, friend.name), friend.person)
            }
        }
    }

    private suspend fun onStatus(event: FriendStatusEvent) {
        event.serverTimeMs?.let { clockOffsetMs = it - DownloadsClock.nowEpochMs() }
        val before = _state.value.friend(event.userId) ?: return
        val after = before.copy(
            status = event.status,
            activity = event.activity,
            lastSeenMs = event.lastSeenMs,
            lastWatched = event.lastWatched,
            party = event.party,
            canAsk = event.canAsk,
        )
        _state.update { state ->
            state.copy(friends = sortedFriends(state.friends.map { if (it.userId == after.userId) after else it }))
        }
        announceChange(before, after)
    }

    private suspend fun onMessage(message: FriendMessage) {
        val friendId = message.friendId
        // Only chats that were opened hold messages; the others load them when they open.
        if (_chats.value.containsKey(friendId)) store(friendId, listOf(message))
        if (message.mine) return
        if (message.kind == KIND_RECOMMEND) refreshHome()
        setUnread(friendId) { it + 1 }
        if (openChat == friendId && inForeground) {
            markRead(friendId)
            return
        }
        val friend = _state.value.friend(friendId) ?: return
        val recommended = message.media?.takeIf { message.kind == KIND_RECOMMEND }
        show(
            FriendNotice(
                id = "message-$friendId",
                kind = if (recommended != null) FriendNoticeKind.Recommendation else FriendNoticeKind.Message,
                friend = friend.person,
                text = if (recommended != null) {
                    getString(Res.string.friends_notice_recommendation, friend.name, recommended.title)
                } else {
                    getString(Res.string.friends_notice_message, friend.name)
                },
                detail = message.body.takeIf { it.isNotBlank() },
            ),
        )
    }

    private suspend fun onInvite(invite: FriendInvite) {
        // The yes to my own question: join right away.
        if (invite.answers != null && ownQuestions.remove(invite.answers)) {
            _pendingJoin.value = invite
            call { FriendsApi.inviteDone(invite.id, declined = false) }
            return
        }
        _state.update { state ->
            state.copy(invites = state.invites.filter { it.from.userId != invite.from.userId || it.kind != invite.kind } + invite)
        }
        show(
            FriendNotice(
                id = invite.id,
                kind = if (invite.isAsk) FriendNoticeKind.Ask else FriendNoticeKind.Invite,
                friend = invite.from,
                text = getString(
                    if (invite.isAsk) Res.string.friends_notice_ask else Res.string.friends_notice_invite,
                    invite.from.name,
                    invite.media?.title.orEmpty(),
                ),
                invite = invite,
            ),
        )
    }

    private fun drop(inviteId: String) {
        _state.update { state -> state.copy(invites = state.invites.filter { it.id != inviteId }) }
        dismissNotice(inviteId)
    }

    private fun forget(userId: String) {
        _state.update { state -> state.copy(friends = state.friends.filter { it.userId != userId }) }
        _chats.update { it - userId }
        _notices.update { list -> list.filter { it.friend?.userId != userId } }
    }

    private suspend fun result(block: suspend () -> FriendsResult): FriendsError? {
        val result = call(block) ?: return FriendsError.Network
        return friendsErrorOf(result.error)
    }

    private suspend fun <T> call(block: suspend () -> T): T? =
        try {
            block()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            log.w { "Friends call failed: ${error.message}" }
            null
        }

    private fun <T> decode(payload: JsonObject, serializer: KSerializer<T>): T? =
        runCatching { FriendsApi.json.decodeFromJsonElement(serializer, payload) }
            .onFailure { log.w { "Friends event not understood: ${it.message}" } }
            .getOrNull()

    private fun JsonObject.text(key: String): String? =
        runCatching { get(key)?.jsonPrimitive?.contentOrNull }.getOrNull()
}

enum class FriendsError {
    NotFound, Self, AlreadyFriends, TooMany, RateLimited, NotFriends, NotWatching, CannotAnswer, NotMember, Network,
}

sealed interface FriendsActionResult {
    data object Done : FriendsActionResult
    data object NowFriends : FriendsActionResult
    data class Failed(val error: FriendsError) : FriendsActionResult
}

internal fun friendsErrorOf(code: String?): FriendsError? = when (code) {
    null -> null
    "not_found" -> FriendsError.NotFound
    "self" -> FriendsError.Self
    "already_friends" -> FriendsError.AlreadyFriends
    "too_many" -> FriendsError.TooMany
    "rate_limited" -> FriendsError.RateLimited
    "not_friends" -> FriendsError.NotFriends
    "not_watching" -> FriendsError.NotWatching
    "cannot_answer" -> FriendsError.CannotAnswer
    "not_member" -> FriendsError.NotMember
    else -> FriendsError.Network
}

/** What a change of a friend is worth telling: a new title, or coming online. */
internal fun friendTransition(before: Friend, after: Friend): FriendNoticeKind? {
    val now = after.activity?.media?.metaId
    return when {
        now != null && now != before.activity?.media?.metaId -> FriendNoticeKind.Watching
        !before.isOnline && after.isOnline -> FriendNoticeKind.Online
        else -> null
    }
}
