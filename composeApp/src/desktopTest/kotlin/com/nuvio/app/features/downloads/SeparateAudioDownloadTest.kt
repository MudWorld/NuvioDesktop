package com.nuvio.app.features.downloads

import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import java.net.URI
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A hoster like VOE: the playlist names one stream for the picture and another one for the sound. */
class SeparateAudioDownloadTest {
    private val master = """
        #EXTM3U
        #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="audio0",NAME="default",DEFAULT=YES,URI="audio.m3u8"
        #EXT-X-STREAM-INF:BANDWIDTH=1811881,AUDIO="audio0"
        video.m3u8
    """.trimIndent()

    @Test
    fun pictureAndSoundEndUpInOneFile() {
        val files = mapOf(
            "master.m3u8" to master.toByteArray(),
            "video.m3u8" to playlist("v", count = 3, seconds = 8),
            "audio.m3u8" to playlist("a", count = 4, seconds = 6),
            "v-init.mp4" to init("vide"),
            "a-init.mp4" to init("soun"),
        ) + (0 until 3).associate { "v$it.m4s" to segment("bild$it") } + (0 until 4).associate { "a$it.m4s" to segment("ton$it") }

        val (uri, failure) = download(files)
        assertNull(failure)
        val file = File(URI(assertNotNull(uri)))
        try {
            val data = file.readBytes()
            val top = boxes(data)
            assertEquals(listOf("ftyp", "moov") + List(7) { listOf("moof", "mdat") }.flatten(), top.map { it.first })

            val moov = boxes(top[1].second)
            val tracks = moov.filter { it.first == "trak" }.map { trak -> boxes(trak.second).first { it.first == "tkhd" }.second.int(12) }
            assertEquals(listOf(1, 2), tracks)
            assertEquals(listOf(1, 2), boxes(moov.first { it.first == "mvex" }.second).map { it.second.int(4) })
            assertEquals(3, moov.first { it.first == "mvhd" }.second.let { it.int(it.size - 4) })

            val fragments = top.filter { it.first == "moof" }.map { boxes(it.second) }
            assertEquals((1..7).toList(), fragments.map { it.first { box -> box.first == "mfhd" }.second.int(4) })
            val order = fragments.map { boxes(it.first { box -> box.first == "traf" }.second).first().second.int(4) }
            assertEquals(listOf(1, 2, 2, 1, 2, 1, 2), order)
            assertEquals(
                listOf("bild0", "ton0", "ton1", "bild1", "ton2", "bild2", "ton3"),
                top.filter { it.first == "mdat" }.map { it.second.decodeToString() },
            )
        } finally {
            file.delete()
        }
    }

    @Test
    fun soundThatCannotBeAddedIsReportedInsteadOfASilentVideo() {
        val plain = "#EXTM3U\n#EXTINF:8,\nv0.ts\n#EXT-X-ENDLIST\n".toByteArray()
        val (uri, failure) = download(mapOf("master.m3u8" to master.toByteArray(), "video.m3u8" to plain, "audio.m3u8" to plain))
        assertNull(uri)
        assertTrue("Ton" in assertNotNull(failure), failure)
    }

    @Test
    fun brokenSegmentIsNoticed() {
        val merger = Fmp4TrackMerger(init("vide"), init("soun"))
        assertFailsWith<IllegalStateException> { merger.fragment(segment("bild").copyOf(60), isAudio = false) }
    }

    private fun download(files: Map<String, ByteArray>): Pair<String?, String?> {
        val pool = Executors.newCachedThreadPool { Thread(it).apply { isDaemon = true } }
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 64).apply {
            executor = pool
            createContext("/") { exchange ->
                val body = files[exchange.requestURI.path.removePrefix("/")]
                exchange.sendResponseHeaders(if (body == null) 404 else 200, body?.size?.toLong() ?: -1L)
                if (body != null) exchange.responseBody.write(body)
                exchange.close()
            }
            start()
        }
        val done = CountDownLatch(1)
        var uri: String? = null
        var failure: String? = null
        val name = "test-${UUID.randomUUID()}.ts"
        try {
            DownloadsPlatformDownloader.start(
                request = request("http://127.0.0.1:${server.address.port}/master.m3u8", name),
                onProgress = { _, _ -> },
                onSuccess = { result, _ -> uri = result; done.countDown() },
                onFailure = { failure = it; done.countDown() },
                onPaused = { done.countDown() },
            )
            assertTrue(done.await(60, TimeUnit.SECONDS), "Download wurde nicht fertig")
        } finally {
            server.stop(0)
            pool.shutdownNow()
            DownloadsPlatformDownloader.removePartialFile(name)
        }
        return uri to failure
    }

    private fun playlist(prefix: String, count: Int, seconds: Int): ByteArray = buildString {
        append("#EXTM3U\n#EXT-X-MAP:URI=\"$prefix-init.mp4\"\n")
        repeat(count) { append("#EXTINF:$seconds,\n$prefix$it.m4s\n") }
        append("#EXT-X-ENDLIST\n")
    }.toByteArray()

    private fun init(handler: String): ByteArray = box("ftyp", "iso6".toByteArray()) + box(
        "moov",
        box("mvhd", ByteArray(96) + ints(2)) +
            box("mvex", box("trex", ints(0, 1, 1, 0, 0, 0))) +
            box(
                "trak",
                box("tkhd", ints(3, 0, 0, 1) + ByteArray(68)) +
                    box("mdia", box("hdlr", ints(0, 0) + handler.toByteArray() + ByteArray(12))),
            ),
    )

    private fun segment(content: String): ByteArray =
        box("styp", "msdh".toByteArray()) + box("sidx", ByteArray(36)) +
            box("moof", box("mfhd", ints(0, 99)) + box("traf", box("tfhd", ints(0x020000, 1)) + box("trun", ints(0, 0)))) +
            box("mdat", content.toByteArray())

    private fun ints(vararg values: Int): ByteArray =
        ByteBuffer.allocate(values.size * 4).also { buffer -> values.forEach(buffer::putInt) }.array()

    private fun box(type: String, content: ByteArray): ByteArray = ints(content.size + 8) + type.toByteArray() + content

    private fun ByteArray.int(position: Int): Int = ByteBuffer.wrap(this).getInt(position)

    private fun boxes(data: ByteArray): List<Pair<String, ByteArray>> {
        val found = ArrayList<Pair<String, ByteArray>>()
        var position = 0
        while (position < data.size) {
            val size = data.int(position)
            found += data.decodeToString(position + 4, position + 8) to data.copyOfRange(position + 8, position + size)
            position += size
        }
        return found
    }
}
