package com.nuvio.app.features.player.desktop

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

class DesktopAnime4kManagerTest {
    @Test
    fun parsesMpvConfGlslShadersAndFiltersMissingFiles() {
        val tempDir = Files.createTempDirectory("anime4k-test")
        try {
            val s1 = Files.createFile(tempDir.resolve("Anime4K_Clamp_Highlights.glsl"))
            val s2 = Files.createFile(tempDir.resolve("Anime4K_Restore_CNN_M.glsl"))

            val mpvConf = """
                # Optimized shaders for lower-end GPU:
                profile=gpu-hq
                glsl-shaders="~~/shaders/Anime4K_Clamp_Highlights.glsl;~~/shaders/Anime4K_Restore_CNN_M.glsl;~~/shaders/DoesNotExist.glsl"
            """.trimIndent()

            val result = DesktopAnime4kManager.parseMpvConfShaderList(mpvConf, tempDir, ";")
            assertEquals("${s1.toAbsolutePath().normalize()};${s2.toAbsolutePath().normalize()}", result)
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }
}
