package com.nuvio.app.features.friends

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardDoubleArrowRight
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.party.ActiveParty
import com.nuvio.app.features.party.PartyChat
import com.nuvio.app.features.party.PartyChatMessage
import com.nuvio.app.features.party.PartyMember
import com.nuvio.app.features.party.PartyPoll
import com.nuvio.app.features.party.PartyRepository
import com.nuvio.app.features.party.PartyUiState
import com.nuvio.app.features.party.lobbyPartyMedia
import kotlinx.coroutines.flow.MutableStateFlow
import com.sun.net.httpserver.HttpServer
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import java.net.InetSocketAddress
import java.util.Locale
import javax.imageio.ImageIO
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Draws the friends list into pictures (build/pictures), to look at it without starting the app. */
@OptIn(ExperimentalComposeUiApi::class)
class FriendsPicturesTest {
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply { start() }
    private val now = System.currentTimeMillis()

    @AfterTest
    fun stopServer() = server.stop(0)
    private val dune = FriendMedia(type = "movie", metaId = "tt1160419", metaType = "movie", title = "Dune", releaseInfo = "2021",
        poster = artwork("dune-p", 400, 600, 0xE0902A, 0x5A3208), background = artwork("dune-b", 960, 540, 0xE0902A, 0x5A3208))
    private val conan = FriendMedia(type = "series", metaId = "tt1", metaType = "series", title = "Detektiv Conan", season = 3, episode = 12,
        poster = artwork("conan-p", 400, 600, 0x2A62A8, 0x0A2340))

    private val state = FriendsUiState(
        loaded = true,
        me = FriendsMe(userId = "me", username = "jordan", name = "Jordan"),
        friends = listOf(
            Friend("tom", "tom", "Tom", avatarColor = "#8E24AA", status = FriendStatus.Watching, canAsk = true,
                activity = FriendActivity(dune, 2_400_000, 9_300_000, false, now), party = listOf("Alex")),
            Friend("alex", "alex", "Alex", avatarColor = "#1E88E5", status = FriendStatus.Watching,
                activity = FriendActivity(conan, 600_000, 1_440_000, true, now)),
            Friend("vin", "vincent", "vincent", avatarColor = "#43A047", status = FriendStatus.Online, unread = 2,
                lastWatched = FriendLastWatched(conan, now - 86_400_000)),
            Friend("may", "maylien", "Maylien", avatarColor = "#F4511E", status = FriendStatus.Offline, lastSeenMs = now - 60_000,
                lastWatched = FriendLastWatched(dune, now - 60_000)),
            Friend("mar", "markus", "markus", avatarColor = "#546E7A", status = FriendStatus.Offline, lastSeenMs = now - 3 * 86_400_000L,
                lastWatched = FriendLastWatched(dune, now - 3 * 86_400_000L)),
        ),
        incoming = listOf(FriendPerson("x", "lena", "Lena", avatarColor = "#D81B60")),
        invites = listOf(FriendInvite("i", "ask", FriendPerson("vin", "vincent", "vincent", avatarColor = "#43A047"), dune)),
    )
    private val messages = listOf(
        FriendMessage(1, "tom", "me", body = "Hast du heute Zeit für den zweiten Teil?", sentAt = now - 86_400_000),
        FriendMessage(2, "me", "tom", body = "Ja, ab 20 Uhr", sentAt = now - 600_000, mine = true, read = true),
        FriendMessage(3, "tom", "me", kind = "recommend", body = "Musst du sehen!", media = dune, sentAt = now - 500_000),
        FriendMessage(4, "me", "tom", body = "Mach ich", sentAt = now - 60_000, mine = true, read = true),
    )

    /** A painted stand-in for a film picture, loaded over HTTP like the real ones. */
    private fun artwork(name: String, width: Int, height: Int, sky: Int, ground: Int): String {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        image.createGraphics().apply {
            color = Color(sky)
            fillRect(0, 0, width, height)
            color = Color(0xFAEEDA)
            fillOval(width / 2, height / 8, width / 5, width / 5)
            color = Color(ground)
            fillOval(-width / 4, height / 2, width * 3 / 2, height)
            dispose()
        }
        val file = File("build/pictures").apply { mkdirs() }.resolve("art-$name.png")
        ImageIO.write(image, "png", file)
        server.createContext("/$name.png") { exchange ->
            val bytes = file.readBytes()
            exchange.responseHeaders.add("Content-Type", "image/png")
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        return "http://127.0.0.1:${server.address.port}/$name.png"
    }

    private fun <T> seed(field: String, value: T) = seed(FriendsRepository, field, value)

    @Suppress("UNCHECKED_CAST")
    private fun <T> seed(owner: Any, field: String, value: T) {
        val declared = owner::class.java.getDeclaredField(field).apply { isAccessible = true }
        (declared.get(owner) as MutableStateFlow<T>).value = value
    }

    private fun picture(name: String, width: Int, height: Int, content: @Composable () -> Unit) {
        val scene = ImageComposeScene(width * 2, height * 2, Density(2f)) {
            NuvioTheme { Box(Modifier.fillMaxSize().background(MaterialTheme.nuvio.colors.surface)) { content() } }
        }
        try {
            var time = 0L
            repeat(40) {
                scene.render(time)
                time += 50_000_000L
                Thread.sleep(50)
            }
            val bytes = scene.render(time).encodeToData()!!.bytes
            File("build/pictures").apply { mkdirs() }.resolve("$name.png").writeBytes(bytes)
            assertTrue(bytes.size > 3_000, name)
        } finally {
            scene.close()
        }
    }

    @Composable
    private fun Panel() = FriendsPanel({}, {}, Icons.Rounded.KeyboardDoubleArrowRight, Modifier.fillMaxSize())

    @Test
    fun drawAll() {
        Locale.setDefault(Locale.GERMANY)
        seed("_state", state)
        seed("_chats", mapOf("tom" to messages))
        picture("1-leiste-zu", 64, 640) { CollapsedFriends(state) }
        FriendsPanelController.page.value = FriendsPage.List
        picture("2-liste", 320, 820) { Panel() }
        FriendsPanelController.page.value = FriendsPage.Person("tom")
        picture("3-chat", 320, 820) { Panel() }
        FriendsPanelController.page.value = FriendsPage.Person("tom", together = true)
        picture("4-gemeinsam", 320, 820) { Panel() }
        FriendsPanelController.page.value = FriendsPage.Person("mar")
        picture("7-offline", 320, 520) { Panel() }
        FriendsPanelController.page.value = FriendsPage.Settings
        picture("5-einstellungen", 320, 960) { Panel() }
        val tom = state.friends.first().person
        seed(
            "_notices",
            listOf(
                FriendNotice("a", FriendNoticeKind.Message, tom, "Nachricht von Tom", "Hast du heute Zeit?"),
                FriendNotice("b", FriendNoticeKind.Ask, tom, "Tom möchte bei Dune mitgucken", invite = FriendInvite("b", "ask", tom, dune)),
            ),
        )
        picture("6-mitteilungen", 360, 240) { FriendsNotices(barVisible = true) }
    }

    @Test
    fun drawLooks() {
        Locale.setDefault(Locale.GERMANY)
        seed("_state", state)
        val media = dune.toPollMedia()
        val other = conan.toPollMedia()
        val people = listOf(
            PartyMember("me", "Jordan", avatarColor = "#1565C0"),
            PartyMember("tom", "Tom", avatarColor = "#8E24AA"),
        )
        val party = ActiveParty(
            id = "p", code = "ABCD2345", pin = "4821", memberId = "me", hostMemberId = "me", members = people,
            presence = emptyMap(), media = media, maxMembers = 3, connected = true,
        )
        val waiting = party.copy(media = lobbyPartyMedia())
        val poll = PartyPoll("x", "me", listOf(media, other, media.copy(metaId = "tt9", title = "Ein sehr langer Filmtitel", poster = null, background = null)))
            .withVote("me", media.key)
        seed(
            PartyChat, "_messages",
            listOf(
                PartyChatMessage("1", 1, "tom", "Tom", null, "#8E24AA", "Habt ihr Popcorn?", now - 60_000, mine = false),
                PartyChatMessage("2", 2, "me", "Jordan", null, "#1565C0", "Klar, was gucken wir?", now - 30_000, mine = true),
            ),
        )
        picture("15-titel-waehlen", 400, 560) { PollPickerContent(listOf(dune, conan), {}, {}, preselected = listOf(dune)) }
        FriendsPanelController.page.value = FriendsPage.Party
        for (look in FriendsLook.entries) {
            // Not through update(), which would write into the real settings of this computer.
            seed(FriendsSettings, "_state", FriendsPreferences(listLook = look, partyLook = look))
            val name = look.name.lowercase()
            FriendsPanelController.page.value = FriendsPage.List
            picture("10-liste-$name", 320, 820) { Panel() }
            FriendsPanelController.page.value = FriendsPage.Party
            seed(PartyRepository, "_state", PartyUiState(party = party))
            picture("11-party-$name", 320, 900) { Panel() }
            seed(PartyRepository, "_state", PartyUiState(party = waiting))
            picture("12-warteraum-$name", 320, 820) { Panel() }
            seed(PartyRepository, "_poll", poll)
            picture("13-abstimmung-$name", 320, 820) { Panel() }
            seed(PartyRepository, "_state", PartyUiState(party = waiting.copy(hostMemberId = "tom")))
            picture("14-abstimmung-gast-$name", 320, 820) { Panel() }
            seed(PartyRepository, "_poll", null as PartyPoll?)
        }
        seed(FriendsSettings, "_state", FriendsPreferences())
        // The small window is only 340 x 560: six titles, with the buttons of the host and the chat in turns.
        val many = poll.copy(options = listOf("A", "B", "C", "D", "E").map { media.copy(metaId = it, title = "Titel $it") } + other)
        FriendsPanelController.page.value = FriendsPage.Party
        seed(PartyRepository, "_state", PartyUiState(party = waiting.copy(maxMembers = 8)))
        seed(PartyRepository, "_poll", many)
        picture("16-kleines-fenster", 340, 560) { Panel() }
        picture("17-leiste-sechs-titel", 320, 900) { Panel() }
        seed(PartyRepository, "_poll", null as PartyPoll?)
        picture("18-rechtsklick", 320, 420) {
            Column { FriendMenuItems(friend = state.friends.first(), onOpenMedia = {}, onShow = {}, onRemove = {}, onClose = {}) }
        }
        seed(PartyRepository, "_state", PartyUiState())
    }

    @Test
    fun pollOffersEveryTitleOnce() {
        val movie = dune.copy(season = 1, episode = 2)
        val channel = FriendMedia(type = "tv", metaId = "tv1", metaType = "tv", title = "Sender")
        val titles = pollCandidates(library = listOf(movie), friends = listOf(dune, conan), home = listOf(channel))
        assertEquals(listOf("Dune", "Detektiv Conan"), titles.map { it.title })
        assertTrue(titles.all { it.season == null && it.episode == null })
    }
}
