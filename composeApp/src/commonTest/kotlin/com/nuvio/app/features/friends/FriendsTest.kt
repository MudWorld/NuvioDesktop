package com.nuvio.app.features.friends

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FriendsTest {
    private fun friend(id: String, status: FriendStatus, title: String? = null, seen: Long? = null) = Friend(
        userId = id,
        name = id,
        status = status,
        activity = title?.let { FriendActivity(media = FriendMedia(metaId = it, title = it)) },
        lastSeenMs = seen,
    )

    @Test
    fun watchingComesFirstAndOfflineIsSortedByLastSeen() {
        val sorted = sortedFriends(
            listOf(
                friend("old", FriendStatus.Offline, seen = 1),
                friend("recent", FriendStatus.Offline, seen = 9),
                friend("b", FriendStatus.Online),
                friend("a", FriendStatus.Online),
                friend("tom", FriendStatus.Watching, "dune"),
            ),
        )
        assertEquals(listOf("tom", "a", "b", "recent", "old"), sorted.map { it.userId })
    }

    @Test
    fun onlyNewTitlesAndComingOnlineAreWorthANotice() {
        val offline = friend("tom", FriendStatus.Offline)
        val online = friend("tom", FriendStatus.Online)
        val dune = friend("tom", FriendStatus.Watching, "dune")
        assertEquals(FriendNoticeKind.Online, friendTransition(offline, online))
        assertEquals(FriendNoticeKind.Watching, friendTransition(online, dune))
        assertEquals(FriendNoticeKind.Watching, friendTransition(offline, dune))
        assertNull(friendTransition(dune, dune.copy(activity = dune.activity?.copy(paused = true))))
        assertNull(friendTransition(dune, online))
        assertNull(friendTransition(online, offline))
    }

    @Test
    fun sentMessageReplacesTheLocalCopy() {
        val pending = FriendMessage(sender = "me", target = "tom", body = "hi", clientId = "c1", mine = true, pending = true, sentAt = 5)
        val first = FriendMessage(id = 1, sender = "tom", target = "me", body = "na", sentAt = 1)
        val stored = pending.copy(id = 2, pending = false)
        val merged = mergeMessages(mergeMessages(listOf(first), listOf(pending)), listOf(stored))
        assertEquals(listOf(1L, 2L), merged.map { it.id })
        assertFalse(merged.last().pending)
        assertEquals(merged, mergeMessages(merged, listOf(first, stored)))
        assertEquals("tom", stored.friendId)
    }

    @Test
    fun settingsDecideWhatAppears() {
        val all = FriendsPreferences()
        assertTrue(all.allows(FriendNoticeKind.Message, "tom", watching = false))
        assertFalse(all.allows(FriendNoticeKind.Message, "tom", watching = true))
        assertTrue(all.allows(FriendNoticeKind.Ask, "tom", watching = true))
        assertTrue(all.copy(quietWhileWatching = false).allows(FriendNoticeKind.Online, "tom", watching = true))
        assertFalse(all.copy(notifyOnline = false).allows(FriendNoticeKind.Online, "tom", watching = false))
        assertFalse(all.copy(mutedFriends = setOf("tom")).allows(FriendNoticeKind.Invite, "tom", watching = false))
        assertTrue(all.copy(mutedFriends = setOf("tom")).allows(FriendNoticeKind.Info, "tom", watching = true))
    }

    @Test
    fun progressMovesOnlyWhileRunning() {
        val running = FriendActivity(positionMs = 10_000, durationMs = 100_000, at = 1_000)
        assertEquals(0.2f, running.progress(11_000))
        assertEquals(0.1f, running.copy(paused = true).progress(11_000))
        assertNull(running.copy(durationMs = 0).progress(11_000))
    }

    @Test
    fun readsTheServerAnswer() {
        val snapshot = FriendsApi.json.decodeFromString(
            FriendsSnapshot.serializer(),
            """{"me":{"user_id":"1","username":"jordan","name":"Jordan","avatar_url":null,"avatar_color":null,
                "visibility":"all","share_library":true},
               "friends":[{"user_id":"2","username":"tom","name":"Tom","avatar_url":null,"avatar_color":"#112233",
                "status":"watching","activity":{"media":{"type":"series","meta_id":"tt1","meta_type":"series","title":"Dune",
                "season":1,"episode":2},"position_ms":5,"duration_ms":10,"paused":false,"at":3},
                "last_seen_ms":null,"last_watched":{"media":{"type":"movie","meta_id":"tt2","meta_type":"movie","title":"Alien"},"at":7},"party":["Alex"],"can_ask":true,"unread":2}],
               "incoming":[],"outgoing":[],"invites":[{"id":"x","kind":"ask","from":{"user_id":"2","username":"tom","name":"Tom",
                "avatar_url":null,"avatar_color":null},"media":null,"created_at":1}],"server_time_ms":4}""",
        )
        val tom = snapshot.friends.single()
        assertEquals(FriendStatus.Watching, tom.status)
        assertEquals("tt1|1|2", tom.activity?.media?.key)
        assertEquals("Alien", tom.lastWatched?.media?.title)
        assertTrue(tom.canAsk && snapshot.invites.single().isAsk)
        assertEquals(3, FriendsUiState(friends = snapshot.friends, invites = snapshot.invites).badge)
    }

    @Test
    fun daysFollowTheCalendar() {
        val noon = 1_765_972_800_000L + 12 * 3_600_000L
        val hour = 3_600_000L
        assertEquals(FriendDay.Today, dayOf(noon, noon))
        assertEquals(FriendDay.Yesterday, dayOf(noon - 24 * hour, noon))
        assertEquals(FriendDay.Earlier, dayOf(noon - 48 * hour, noon))
        // A clock that runs a little ahead must not produce a date.
        assertEquals(FriendDay.Today, dayOf(noon + 30 * hour, noon))
    }
}
