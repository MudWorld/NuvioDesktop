package com.nuvio.app.features.friends

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardDoubleArrowRight
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.unit.Density
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.core.ui.nuvio
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Draws the friends list into pictures (build/pictures), to look at it without starting the app. */
@OptIn(ExperimentalComposeUiApi::class)
class FriendsPicturesTest {
    private val now = System.currentTimeMillis()
    private val dune = FriendMedia(type = "movie", metaId = "tt1160419", metaType = "movie", title = "Dune", releaseInfo = "2021")
    private val conan = FriendMedia(type = "series", metaId = "tt1", metaType = "series", title = "Detektiv Conan", season = 3, episode = 12)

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

    @Suppress("UNCHECKED_CAST")
    private fun <T> seed(field: String, value: T) {
        val declared = FriendsRepository::class.java.getDeclaredField(field).apply { isAccessible = true }
        (declared.get(FriendsRepository) as MutableStateFlow<T>).value = value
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
    fun ipadDrawerStaysNarrow() {
        seed("_state", state)
        FriendsPanelController.page.value = FriendsPage.List
        for ((width, height) in listOf(1180 to 820, 820 to 1180, 1366 to 1024, 600 to 800)) {
            val scene = ImageComposeScene(width, height, Density(1f)) {
                NuvioTheme { Box(Modifier.fillMaxSize().background(Color.White)) { FriendsIosDrawer({}, {}) } }
            }
            try {
                scene.render(0L)
                val bitmap = scene.render(100_000_000L).toComposeImageBitmap().toPixelMap()
                // The last row is free of text: the dimmed app on the left, the drawer on the right.
                val drawer = bitmap[width - 1, height - 1]
                val drawerWidth = (0 until width).count { bitmap[it, height - 1] == drawer }
                assertEquals(360, drawerWidth, "$width x $height")
            } finally {
                scene.close()
            }
        }
    }

    @Test
    fun drawAll() {
        Locale.setDefault(Locale.GERMANY)
        seed("_state", state)
        seed("_chats", mapOf("tom" to messages))
        picture("1-leiste-zu", 64, 640) { CollapsedFriends(state) }
        FriendsPanelController.page.value = FriendsPage.List
        picture("2-liste", 320, 820) { Panel() }
        picture("9-ipad-quer", 1180, 820) { FriendsIosDrawer({}, {}) }
        picture("10-ipad-hoch", 820, 1180) { FriendsIosDrawer({}, {}) }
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
        val ask = FriendInvite("i-prompt", "ask", tom, dune)
        picture("8-player-hinweis", 360, 180) {
            FriendPlayerPrompt(
                notice = FriendNotice("p", FriendNoticeKind.Ask, tom, "Tom möchte bei Dune mitgucken", invite = ask),
                visible = true,
            )
        }
    }
}
