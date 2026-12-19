package com.nuvio.app.features.downloads

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import java.net.URI
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Runs the PC downloader against a small server on this computer that behaves like the video hosters do. */
class DesktopDownloadTransferTest {
    private val created = mutableListOf<String>()
    private val servers = mutableListOf<FakeHoster>()

    @AfterTest
    fun cleanUp() {
        servers.forEach(FakeHoster::stop)
        created.forEach { name ->
            DownloadsPlatformDownloader.resolveLocalFileUri(null, name)?.let(DownloadsPlatformDownloader::removeFile)
            DownloadsPlatformDownloader.removePartialFile(name)
        }
    }

    @Test
    fun oneSlowConnectionDoesNotHoldUpTheDownload() {
        val hoster = hoster(size = 96 * MB, bytesPerSecond = 3 * MB, slowRequest = 3, slowBytesPerSecond = 300 * 1024L)
        val run = download(hoster)
        println("MESSUNG langsame Leitung: ${run.describe(hoster)}")
        assertIntact(run, hoster)
    }

    @Test
    fun hosterThatAllowsThreeConnectionsStillLoadsInParallel() {
        val hoster = hoster(size = 96 * MB, bytesPerSecond = 3 * MB, maxConnections = 3)
        val run = download(hoster)
        println("MESSUNG nur 3 Leitungen erlaubt: ${run.describe(hoster)}")
        assertIntact(run, hoster)
    }

    /** One connection at a time, and whoever asks again too soon is refused as well. */
    @Test
    fun veryStrictHosterIsStillLoaded() {
        val hoster = hoster(size = 48 * MB, bytesPerSecond = 6 * MB, maxConnections = 1, minRequestGapMs = 1_500L)
        val run = download(hoster)
        println("MESSUNG sehr strenger Hoster: ${run.describe(hoster)}")
        assertIntact(run, hoster)
    }

    @Test
    fun evenConnections() {
        val hoster = hoster(size = 96 * MB, bytesPerSecond = 3 * MB)
        val run = download(hoster)
        println("MESSUNG gleichmaessig: ${run.describe(hoster)}")
        assertIntact(run, hoster)
    }

    @Test
    fun withoutAnyLimit() {
        val hoster = hoster(size = 512 * MB, bytesPerSecond = Long.MAX_VALUE)
        val run = download(hoster)
        println("MESSUNG ohne Bremse: ${run.describe(hoster)}")
        assertIntact(run, hoster)
    }

    @Test
    fun hosterWithoutPartialDownloads() {
        val hoster = hoster(size = 64 * MB, bytesPerSecond = Long.MAX_VALUE, ranges = false)
        val run = download(hoster)
        println("MESSUNG ohne Teilstuecke: ${run.describe(hoster)}")
        assertIntact(run, hoster)
    }

    @Test
    fun silentConnectionIsReplaced() {
        val hoster = hoster(size = 32 * MB, bytesPerSecond = 4 * MB, slowRequest = 2, slowBytesPerSecond = 1L)
        val run = download(hoster)
        println("MESSUNG stumme Leitung: ${run.describe(hoster)}")
        assertIntact(run, hoster)
    }

    @Test
    fun pausedDownloadGoesOnWhereItStopped() {
        val hoster = hoster(size = 64 * MB, bytesPerSecond = 2 * MB)
        val name = newName()
        val reached = CountDownLatch(1)
        val handle = DownloadsPlatformDownloader.start(
            request = request(hoster.url, name),
            onProgress = { bytes, _ -> if (bytes > 24 * MB) reached.countDown() },
            onSuccess = { _, _ -> }, onFailure = { }, onPaused = { },
        )
        assertTrue(reached.await(60, TimeUnit.SECONDS))
        handle.cancel()
        // at once, like a quick tap on pause and continue
        val run = download(hoster, name)
        println("MESSUNG Pause und weiter: ${run.describe(hoster)}")
        assertIntact(run, hoster)
        assertTrue(hoster.sent.get() < hoster.size + 16 * MB, "zu viel doppelt geladen: ${hoster.sent.get() / MB} MB")
    }

    @Test
    fun removingARunningDownloadLeavesNothingBehind() {
        val hoster = hoster(size = 64 * MB, bytesPerSecond = 2 * MB)
        val name = newName()
        val reached = CountDownLatch(1)
        val handle = DownloadsPlatformDownloader.start(
            request = request(hoster.url, name),
            onProgress = { bytes, _ -> if (bytes > 8 * MB) reached.countDown() },
            onSuccess = { _, _ -> }, onFailure = { }, onPaused = { },
        )
        assertTrue(reached.await(60, TimeUnit.SECONDS))
        handle.cancel()
        DownloadsPlatformDownloader.removePartialFile(name)
        val folder = com.nuvio.app.core.storage.DesktopStorage.rootDir.resolve("downloads").toFile()
        val deadline = System.currentTimeMillis() + 5_000L
        while (folder.list().orEmpty().any { it.startsWith(name) } && System.currentTimeMillis() < deadline) Thread.sleep(50)
        assertEquals(emptyList(), folder.list().orEmpty().filter { it.startsWith(name) })
    }

    @Test
    fun hlsStreamIsPutTogetherInOrder() {
        val hoster = hoster(size = 96 * MB, bytesPerSecond = 3 * MB, maxConnections = 10)
        val run = download(hoster, newName(), hoster.playlistUrl)
        println("MESSUNG HLS: ${run.describe(hoster)}")
        assertIntact(run, hoster)
    }

    private fun assertIntact(run: Run, hoster: FakeHoster) {
        assertNull(run.failure)
        val file = File(URI(assertNotNull(run.fileUri)))
        assertEquals(hoster.size, file.length())
        assertEquals(-1L, firstWrongByte(file), "Datei ist beschaedigt")
    }

    private fun hoster(
        size: Long,
        bytesPerSecond: Long,
        slowRequest: Int = -1,
        slowBytesPerSecond: Long = bytesPerSecond,
        maxConnections: Int = Int.MAX_VALUE,
        ranges: Boolean = true,
        minRequestGapMs: Long = 0L,
    ) = FakeHoster(size, bytesPerSecond, slowRequest, slowBytesPerSecond, maxConnections, ranges, minRequestGapMs).also { servers += it }

    private fun download(hoster: FakeHoster, name: String = newName(), url: String = hoster.url): Run {
        val done = CountDownLatch(1)
        val run = Run()
        val started = System.nanoTime()
        DownloadsPlatformDownloader.start(
            request = request(url, name),
            onProgress = { bytes, _ -> run.reports.incrementAndGet(); run.lastBytes = bytes },
            onSuccess = { uri, _ -> run.fileUri = uri; done.countDown() },
            onFailure = { run.failure = it; done.countDown() },
            onPaused = { done.countDown() },
        )
        assertTrue(done.await(180, TimeUnit.SECONDS), "Download wurde nicht fertig")
        run.seconds = (System.nanoTime() - started) / 1e9
        return run
    }

    private fun newName() = "test-${UUID.randomUUID()}.mp4".also { created += it }

    private class Run {
        @Volatile var fileUri: String? = null
        @Volatile var failure: String? = null
        @Volatile var lastBytes = 0L
        var seconds = 0.0
        val reports = AtomicInteger()

        fun describe(hoster: FakeHoster): String =
            "%.1f s, %.1f MB/s, vom Server geschickt %d von %d MB, Meldungen %d".format(
                seconds, hoster.size / 1048576.0 / seconds, hoster.sent.get() / MB, hoster.size / MB, reports.get(),
            )
    }
}

internal const val MB = 1024L * 1024L

internal fun request(url: String, name: String) = DownloadPlatformRequest(
    DownloadItem(
        id = name, contentType = "movie", parentMetaId = "t", parentMetaType = "movie", videoId = "t", title = "t",
        streamTitle = "t", providerName = "t", sourceUrl = url, fileName = name, status = DownloadStatus.Downloading,
        createdAtEpochMs = 0L, updatedAtEpochMs = 0L,
    ),
)

/** The byte the test file has at [position]; every 8 bytes carry their own place, so mixed up parts are noticed. */
internal fun expectedByte(position: Long): Byte =
    (((position ushr 3) * -0x61c8864680b583ebL) ushr (((position and 7L) * 8L).toInt())).toByte()

internal fun firstWrongByte(file: File): Long {
    var position = 0L
    file.inputStream().buffered(1 shl 20).use { input ->
        val buffer = ByteArray(1 shl 20)
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) return -1L
            for (i in 0 until read) if (buffer[i] != expectedByte(position + i)) return position + i
            position += read
        }
    }
}

internal class FakeHoster(
    val size: Long,
    private val bytesPerSecond: Long,
    private val slowRequest: Int,
    private val slowBytesPerSecond: Long,
    private val maxConnections: Int,
    private val ranges: Boolean,
    private val minRequestGapMs: Long,
) {
    private val lastRequestAt = AtomicLong(0L)
    val sent = AtomicLong()
    private val open = AtomicInteger()
    private val dataRequests = AtomicInteger()
    private val pool = Executors.newCachedThreadPool { Thread(it).apply { isDaemon = true } }
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 64).apply {
        executor = pool
        createContext("/") { exchange -> runCatching { handle(exchange) }; runCatching { exchange.close() } }
        start()
    }
    val url = "http://127.0.0.1:${server.address.port}/video.mp4"
    val playlistUrl = "http://127.0.0.1:${server.address.port}/index.m3u8"

    fun stop() {
        server.stop(0)
        pool.shutdownNow()
    }

    private fun handle(exchange: HttpExchange) {
        val path = exchange.requestURI.path
        if (path.endsWith(".m3u8")) {
            val list = "#EXTM3U\n" + (0 until size / MB).joinToString("") { "#EXTINF:4.0,\npiece$it.ts\n" } + "#EXT-X-ENDLIST\n"
            exchange.sendResponseHeaders(200, list.length.toLong())
            exchange.responseBody.use { it.write(list.toByteArray()) }
            return
        }
        if (path.startsWith("/piece")) {
            val piece = path.removePrefix("/piece").removeSuffix(".ts").toLong()
            val opened = open.incrementAndGet()
            try {
                if (opened > maxConnections) {
                    exchange.sendResponseHeaders(503, -1)
                } else {
                    exchange.sendResponseHeaders(200, MB)
                    send(exchange, piece * MB, (piece + 1) * MB - 1, bytesPerSecond)
                }
            } finally {
                open.decrementAndGet()
            }
            return
        }
        val range = exchange.requestHeaders.getFirst("Range")?.takeIf { ranges }?.removePrefix("bytes=")?.split('-')
        val start = range?.get(0)?.toLong() ?: 0L
        val end = range?.getOrNull(1)?.toLongOrNull()?.coerceAtMost(size - 1) ?: (size - 1)
        if (ranges) exchange.responseHeaders.set("Accept-Ranges", "bytes")
        if (exchange.requestMethod == "HEAD") {
            exchange.responseHeaders.set("Content-Length", size.toString())
            exchange.sendResponseHeaders(200, -1)
            return
        }
        val opened = open.incrementAndGet()
        try {
            val now = System.currentTimeMillis()
            if (opened > maxConnections || now - lastRequestAt.getAndSet(now) < minRequestGapMs) {
                exchange.sendResponseHeaders(if (minRequestGapMs > 0L) 429 else 503, -1)
                return
            }
            if (range != null) exchange.responseHeaders.set("Content-Range", "bytes $start-$end/$size")
            exchange.sendResponseHeaders(if (range != null) 206 else 200, end - start + 1)
            val rate = if (end - start > 1024 && dataRequests.incrementAndGet() == slowRequest) slowBytesPerSecond else bytesPerSecond
            send(exchange, start, end, rate)
        } finally {
            open.decrementAndGet()
        }
    }

    private fun send(exchange: HttpExchange, start: Long, end: Long, rate: Long) {
        val buffer = ByteArray(64 * 1024)
        val began = System.nanoTime()
        var position = start
        while (position <= end) {
            val count = minOf(buffer.size.toLong(), end - position + 1).toInt()
            for (i in 0 until count) buffer[i] = expectedByte(position + i)
            exchange.responseBody.write(buffer, 0, count)
            position += count
            sent.addAndGet(count.toLong())
            if (rate != Long.MAX_VALUE) {
                val ahead = (position - start) * 1000L / rate - (System.nanoTime() - began) / 1_000_000L
                if (ahead > 0) Thread.sleep(ahead)
            }
        }
        exchange.responseBody.close()
    }
}
