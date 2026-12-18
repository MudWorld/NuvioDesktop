package com.nuvio.app.features.profiles

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.Density
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.core.ui.nuvio
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/** Draws the crop window into build/pictures, to look at it without starting the app. */
@OptIn(ExperimentalComposeUiApi::class)
class AvatarCropPictureTest {
    @Test
    fun drawCropWindow() {
        // A landscape "photo": sky, ground and a round face a bit left of the middle.
        val photo = BufferedImage(1200, 800, BufferedImage.TYPE_INT_RGB)
        val g = photo.createGraphics()
        g.color = Color(90, 150, 220)
        g.fillRect(0, 0, 1200, 500)
        g.color = Color(70, 130, 60)
        g.fillRect(0, 500, 1200, 300)
        g.color = Color(240, 200, 160)
        g.fillOval(380, 180, 360, 420)
        g.dispose()
        val image = PickedAvatarImage(photo.toComposeImageBitmap(), photo.width, photo.height, photo)

        val scene = ImageComposeScene(900 * 2, 760 * 2, Density(2f)) {
            NuvioTheme {
                Box(Modifier.fillMaxSize().background(MaterialTheme.nuvio.colors.surface)) {
                    AvatarCropDialog(image = image, onDismiss = {}, onConfirm = {})
                }
            }
        }
        try {
            var time = 0L
            repeat(30) {
                scene.render(time)
                time += 50_000_000L
                Thread.sleep(30)
            }
            val bytes = scene.render(time).encodeToData()!!.bytes
            File("build/pictures").apply { mkdirs() }.resolve("profile-crop.png").writeBytes(bytes)
            assertTrue(bytes.size > 3_000)
        } finally {
            scene.close()
        }
    }
}
