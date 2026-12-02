package com.nuvio.app.features.plugins

import com.nuvio.app.features.plugins.runtime.PluginRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PluginRuntimeDesktopTest {
    @Test
    fun `desktop runtime executes scraper code`() = runBlocking {
        val results = PluginRuntime.executePlugin(
            code = """
                module.exports.getStreams = async function(tmdbId, mediaType) {
                    return [{
                        title: "Desktop stream " + tmdbId + " " + mediaType,
                        url: "https://example.test/movie.mp4",
                        quality: "1080p",
                        provider: "Desktop Test"
                    }];
                };
            """.trimIndent(),
            tmdbId = "603",
            mediaType = "movie",
            season = null,
            episode = null,
            scraperId = "desktop-runtime-test",
        )

        assertEquals(1, results.size)
        assertEquals("Desktop stream 603 movie", results.single().title)
        assertEquals("https://example.test/movie.mp4", results.single().url)
        assertEquals("1080p", results.single().quality)
        assertEquals("Desktop Test", results.single().provider)
    }

    @Test
    fun `desktop runtime handles concurrent scraper executions`() = runBlocking {
        val results = coroutineScope {
            (0 until 32).map { index ->
                async(Dispatchers.Default) {
                    PluginRuntime.executePlugin(
                        code = """
                            module.exports.getStreams = async function(tmdbId, mediaType) {
                                await Promise.resolve();
                                return [{
                                    title: "Concurrent stream " + tmdbId + " " + mediaType,
                                    url: "https://example.test/" + tmdbId + ".mp4",
                                    provider: "Desktop Stress Test"
                                }];
                            };
                        """.trimIndent(),
                        tmdbId = index.toString(),
                        mediaType = "movie",
                        season = null,
                        episode = null,
                        scraperId = "desktop-runtime-stress-$index",
                    )
                }
            }.awaitAll()
        }

        assertEquals(32, results.size)
        results.forEachIndexed { index, streams ->
            assertEquals(1, streams.size)
            assertEquals("https://example.test/$index.mp4", streams.single().url)
        }
    }

    @Test
    fun `clearTimeout cancels pending plugin sleep promptly`() = runBlocking {
        val elapsedMs = withTimeout(5_000L) {
            val started = kotlin.system.measureTimeMillis {
                val results = PluginRuntime.executePlugin(
                    code = """
                        module.exports.getStreams = async function() {
                            var id = setTimeout(function() {}, 60000);
                            clearTimeout(id);
                            return [{
                                title: "Cancelled timer stream",
                                url: "https://example.test/timer.mp4",
                                provider: "Timer Test"
                            }];
                        };
                    """.trimIndent(),
                    tmdbId = "603",
                    mediaType = "movie",
                    season = null,
                    episode = null,
                    scraperId = "desktop-runtime-clear-timeout",
                )
                assertEquals(1, results.size)
                assertEquals("https://example.test/timer.mp4", results.single().url)
            }
            started
        }
        assertTrue(elapsedMs < 2_000L, "Expected clearTimeout test to finish quickly, took ${elapsedMs}ms")
    }

    @Test
    fun `cancelling concurrent plugins with active timers and pauses exits cleanly`() = runBlocking {
        try {
            val parent = launch(Dispatchers.Default) {
                repeat(10) { index ->
                    launch {
                        PluginRuntime.executePlugin(
                            code = """
                                module.exports.getStreams = async function() {
                                    await new Promise(function(resolve) {
                                        setTimeout(resolve, 30000);
                                    });
                                    return [];
                                };
                            """.trimIndent(),
                            tmdbId = "603",
                            mediaType = "movie",
                            season = null,
                            episode = null,
                            scraperId = "desktop-runtime-cancel-$index",
                        )
                    }
                }
            }
            delay(150L)
            PluginRuntime.setSearchPaused(true)
            parent.cancel()
            withTimeout(5_000L) {
                parent.join()
            }
        } finally {
            PluginRuntime.setSearchPaused(false)
        }

        val followUp = withTimeout(5_000L) {
            PluginRuntime.executePlugin(
                code = """
                    module.exports.getStreams = async function() {
                        return [{
                            title: "Follow-up stream",
                            url: "https://example.test/after-cancel.mp4",
                            provider: "After Cancel"
                        }];
                    };
                """.trimIndent(),
                tmdbId = "603",
                mediaType = "movie",
                season = null,
                episode = null,
                scraperId = "desktop-runtime-after-cancel",
            )
        }
        assertEquals(1, followUp.size)
        assertEquals("https://example.test/after-cancel.mp4", followUp.single().url)
    }
}
