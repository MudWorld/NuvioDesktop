package com.nuvio.app.features.updater

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.core.ui.nuvio
import java.io.File
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertTrue

/** Draws the "Was ist neu" window into build/pictures, to look at it without starting the app. */
@OptIn(ExperimentalComposeUiApi::class)
class WhatsNewPictureTest {
    @Test
    fun draw() {
        Locale.setDefault(Locale.GERMANY)
        val scene = ImageComposeScene(880, 1360, Density(2f)) {
            NuvioTheme {
                Box(Modifier.fillMaxSize().background(MaterialTheme.nuvio.colors.surfaceDialog).padding(24.dp)) {
                    WhatsNewContent(notes = WhatsNewNotes.all.take(1), onClose = {})
                }
            }
        }
        try {
            var time = 0L
            repeat(20) {
                scene.render(time)
                time += 50_000_000L
                Thread.sleep(50)
            }
            val bytes = scene.render(time).encodeToData()!!.bytes
            File("build/pictures").apply { mkdirs() }.resolve("8-was-ist-neu.png").writeBytes(bytes)
            assertTrue(bytes.size > 3_000)
        } finally {
            scene.close()
        }
    }
}
