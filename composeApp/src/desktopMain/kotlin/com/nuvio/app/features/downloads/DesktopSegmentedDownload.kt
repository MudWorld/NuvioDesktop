package com.nuvio.app.features.downloads

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.future.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * HTTP/1.1 on purpose: with HTTP/2 all requests to a host share one connection, so a hoster that limits every
 * connection would limit the whole download. With 1.1 every request really has a connection of its own.
 */
internal val desktopDownloadHttpClient: HttpClient = HttpClient.newBuilder()
    .version(HttpClient.Version.HTTP_1_1)
    .connectTimeout(Duration.ofSeconds(20))
    .followRedirects(HttpClient.Redirect.NORMAL)
    .build()

internal fun desktopDownloadRequest(
    url: String,
    headers: Map<String, String>,
    range: String? = null,
    timeoutSeconds: Long = 30L,
): HttpRequest {
    val builder = HttpRequest.newBuilder().uri(URI(url)).timeout(Duration.ofSeconds(timeoutSeconds)).GET()
    headers.forEach { (key, value) ->
        if (key.isNotBlank() && value.isNotBlank() && !(range != null && key.equals("Range", ignoreCase = true))) {
            builder.header(key, value)
        }
    }
    if (range != null) builder.header("Range", range)
    return builder.build()
}

/** Cancelling the coroutine also cancels the request. */
internal suspend fun sendDesktopDownload(request: HttpRequest): HttpResponse<InputStream> =
    desktopDownloadHttpClient.sendAsync(request, HttpResponse.BodyHandlers.ofInputStream()).await()

/** Closes connections that deliver nothing any more, and all of them when the download is cancelled. */
internal class DesktopStallGuard(private val timeoutMs: Long = DOWNLOAD_STALL_TIMEOUT_MS) {
    private val lastByteAt = ConcurrentHashMap<InputStream, AtomicLong>()

    fun watch(stream: InputStream): AtomicLong = AtomicLong(System.currentTimeMillis()).also { lastByteAt[stream] = it }

    fun release(stream: InputStream) {
        lastByteAt.remove(stream)
        runCatching { stream.close() }
    }

    suspend fun run() {
        try {
            while (true) {
                delay(500L)
                val now = System.currentTimeMillis()
                lastByteAt.forEach { (stream, last) -> if (now - last.get() >= timeoutMs) release(stream) }
            }
        } finally {
            lastByteAt.keys.forEach(::release)
        }
    }
}

/**
 * Starts with a few connections and opens more as long as that makes the download clearly faster. A refusal from
 * the server ends the growth.
 */
internal suspend fun growDesktopConnections(
    start: Int,
    max: Int,
    receivedBytes: AtomicLong,
    mayGrow: () -> Boolean,
    launchWorker: () -> Unit,
) {
    var workers = start
    repeat(start) { launchWorker() }
    var previousRate = 0L
    while (workers < max) {
        val before = receivedBytes.get()
        delay(DESKTOP_GROW_INTERVAL_MS)
        val rate = receivedBytes.get() - before
        if (!mayGrow() || rate < previousRate * DESKTOP_GROW_CLEARLY_FASTER) return
        previousRate = rate
        repeat(minOf(4, max - workers)) {
            launchWorker()
            workers++
        }
        // the new connections need a moment before they can be measured
        delay(1_000L)
    }
}

internal const val DESKTOP_MAX_CONNECTIONS = 16
private const val DESKTOP_GROW_INTERVAL_MS = 3_000L
private const val DESKTOP_GROW_CLEARLY_FASTER = 1.15
private const val BUFFER_BYTES = 256 * 1024
private const val MIN_SPLIT_BYTES = 1024L * 1024L
private const val MAX_FAILURES_IN_A_ROW = 5
private const val MAX_LIMIT_RAISES = 3
private const val REFUSED_PAUSE_MS = 15_000L

/** A connection that just finished a part is often refused because the server still counts the old one. */
private const val REFUSED_AFTER_SUCCESS_PAUSE_MS = 500L
private const val MAX_QUICK_RETRIES = 2

/** The server does not deliver parts of the file (or a different file): it can only be loaded in one piece. */
internal class DesktopRangesUnsupportedException : IOException("Server liefert keine Teilstücke")

internal val desktopBusyCodes = setOf(429, 503, 509)

/** The server does not want this (or so many) connections right now. */
internal class DesktopRefusedException(code: Int, val retryAfterSeconds: Long?) : IOException("HTTP $code beim Download") {
    /** A busy server gets time; any other refusal, like an expired link, does not get better by waiting. */
    val maxRounds: Int = if (code in desktopBusyCodes) 6 else 3
}

internal fun HttpResponse<*>.retryAfterSeconds(): Long? =
    headers().firstValue("Retry-After").orElse(null)?.trim()?.toLongOrNull()

/** 1, 2, 4, 8, 16 seconds, or what the server asks for (at most a minute). */
internal fun desktopRefusedPauseMs(round: Int, retryAfterSeconds: Long?): Long =
    maxOf(1_000L shl (round - 1).coerceIn(0, 4), (retryAfterSeconds ?: 0L).coerceIn(0L, 60L) * 1_000L)

/**
 * Loads one file over several connections straight into its final place, so nothing has to be put together at the
 * end. A connection that is done takes over half of what the slowest one still has to load. What is missing is kept
 * in [stateFile], so a paused download goes on where it stopped.
 */
internal class DesktopSegmentedDownload(
    private val url: String,
    private val headers: Map<String, String>,
    private val totalBytes: Long,
    private val etag: String?,
    private val partFile: File,
    private val stateFile: File,
    private val onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
) {
    /** Bytes [position] until [end] (exclusive) are still missing. Guarded by [lock]. */
    private class Segment(var position: Long, var end: Long) {
        var busy = false
        var connectedAt = 0L
        var connectedPosition = 0L
        val remaining: Long get() = end - position

        fun secondsLeft(now: Long): Double {
            val loaded = position - connectedPosition
            if (connectedAt == 0L || loaded <= 0L) return Double.MAX_VALUE
            return remaining.toDouble() * (now - connectedAt).coerceAtLeast(1L) / loaded / 1000.0
        }
    }

    private val lock = Any()
    private var segments = mutableListOf<Segment>()
    private val received = AtomicLong(0L)
    private val finished = CompletableDeferred<Unit>()
    private val guard = DesktopStallGuard()

    // guarded by lock
    private var loadingWorkers = 0
    private var refused = false
    private var partsDelivered = false
    private var connectionLimit = DESKTOP_MAX_CONNECTIONS
    private var limitRaises = 0
    private var raiseLimitAt = 0L
    private var waitUntil = 0L
    private var refusedRounds = 0

    suspend fun run() {
        val restored = readState()
        if (restored != null) {
            segments = restored
        } else {
            partFile.delete()
            stateFile.delete()
            segments = computeDownloadRangeSplits(totalBytes).map { Segment(it.start, it.endInclusive + 1L) }.toMutableList()
        }
        if (partFile.parentFile.usableSpace < segments.sumOf { it.remaining }) error("Nicht genug Speicherplatz für den Download")

        // sparse: otherwise Windows first fills everything before a later part with zeros
        val options = if (partFile.exists()) {
            setOf(StandardOpenOption.WRITE)
        } else {
            setOf(StandardOpenOption.WRITE, StandardOpenOption.CREATE_NEW, StandardOpenOption.SPARSE)
        }
        FileChannel.open(partFile.toPath(), options).use { file ->
            try {
                coroutineScope {
                    val helpers = launch {
                        launch { guard.run() }
                        launch { reportAndSave(file) }
                        growDesktopConnections(
                            start = DOWNLOAD_PARALLEL_RANGE_COUNT,
                            max = DESKTOP_MAX_CONNECTIONS,
                            receivedBytes = received,
                            mayGrow = { synchronized(lock) { !refused } },
                            launchWorker = { this@coroutineScope.launch(Dispatchers.IO) { work(file) } },
                        )
                    }
                    finishIfComplete()
                    finished.await()
                    helpers.cancel()
                }
                file.force(false)
            } catch (error: Throwable) {
                runCatching { saveState(file) }
                throw error
            }
        }
        onProgress(totalBytes, totalBytes)
        stateFile.delete()
    }

    private suspend fun work(file: FileChannel) {
        var failures = 0
        var quickRetries = 0
        while (!finished.isCompleted) {
            val segment = takeSegment()
            if (segment == null) {
                withTimeoutOrNull(250L) { finished.await() }
                continue
            }
            val before = synchronized(lock) { segment.position }
            var problem: IOException? = null
            try {
                load(segment, file)
            } catch (unsupported: DesktopRangesUnsupportedException) {
                // only an answer to the very first requests; later it is one more way to refuse a connection
                if (!synchronized(lock) { partsDelivered }) throw unsupported
                problem = DesktopRefusedException(200, null)
            } catch (error: IOException) {
                problem = error
            } finally {
                giveBack(segment)
            }
            finishIfComplete()
            if (problem == null) {
                failures = 0
                quickRetries = MAX_QUICK_RETRIES
                continue
            }
            failures = if (synchronized(lock) { segment.position } > before) 1 else failures + 1
            if (problem is DesktopRefusedException) {
                failures = 0
                if (quickRetries > 0) {
                    quickRetries--
                    withTimeoutOrNull(REFUSED_AFTER_SUCCESS_PAUSE_MS) { finished.await() }
                } else {
                    noteRefusal(problem)
                }
            } else if (failures >= MAX_FAILURES_IN_A_ROW) {
                // as long as others load, this connection is simply one too many
                if (synchronized(lock) { loadingWorkers == 0 }) throw problem
                return
            } else {
                delay(500L * (1L shl (failures - 1).coerceIn(0, 4)))
            }
        }
    }

    /** All connections share what one of them learns: how many the server allows, or that all have to wait. */
    private fun noteRefusal(refusal: DesktopRefusedException) = synchronized(lock) {
        val now = System.currentTimeMillis()
        refused = true
        connectionLimit = loadingWorkers.coerceAtLeast(1)
        raiseLimitAt = now + REFUSED_PAUSE_MS
        if (loadingWorkers == 0 && now >= waitUntil) {
            // several refusals at the same moment count once
            if (++refusedRounds >= refusal.maxRounds) throw refusal
            waitUntil = now + desktopRefusedPauseMs(refusedRounds, refusal.retryAfterSeconds)
        }
    }

    private fun takeSegment(): Segment? = synchronized(lock) {
        val now = System.currentTimeMillis()
        if (now < waitUntil) return null
        if (segments.count { it.busy } >= connectionLimit) {
            if (now < raiseLimitAt || limitRaises >= MAX_LIMIT_RAISES) return null
            limitRaises++
            connectionLimit++
            raiseLimitAt = now + REFUSED_PAUSE_MS
        }
        segments.removeAll { !it.busy && it.remaining <= 0L }
        val segment = segments.firstOrNull { !it.busy } ?: run {
            val slowest = segments
                .filter { it.remaining >= MIN_SPLIT_BYTES && it.secondsLeft(now) > 2.0 }
                .maxByOrNull { it.secondsLeft(now).coerceAtMost(1e9) * 1e6 + it.remaining / 1e6 }
                ?: return null
            val middle = slowest.position + slowest.remaining / 2
            Segment(middle, slowest.end).also {
                slowest.end = middle
                segments += it
            }
        }
        segment.busy = true
        segment.connectedAt = 0L
        segment
    }

    /** How much [segment] may read next. At its end it goes on into the next part when nobody loads that one. */
    private fun nextRead(segment: Segment, most: Int): Pair<Long, Int> = synchronized(lock) {
        if (segment.remaining <= 0L) {
            segments.firstOrNull { !it.busy && it.remaining > 0L && it.position == segment.end }?.let { next ->
                segments.remove(next)
                segment.end = next.end
            }
        }
        segment.position to minOf(most.toLong(), segment.remaining).toInt()
    }

    private fun giveBack(segment: Segment) = synchronized(lock) {
        segment.busy = false
        segment.connectedAt = 0L
    }

    private fun finishIfComplete() {
        if (synchronized(lock) { segments.all { it.remaining <= 0L } }) finished.complete(Unit)
    }

    private suspend fun load(segment: Segment, file: FileChannel) = coroutineScope {
        val start = synchronized(lock) { segment.position }
        // open end: the same connection can go on with the next part, every request less is one less to be refused
        val response = sendDesktopDownload(desktopDownloadRequest(url, headers, "bytes=$start-"))
        val stream = response.body()
        val lastByteAt = guard.watch(stream)
        var counted = false
        try {
            when (val code = response.statusCode()) {
                206 -> {
                    val contentRange = response.headers().firstValue("Content-Range").orElse(null)
                    val sentStart = contentRange?.substringAfter(' ', "")?.substringBefore('-')?.trim()?.toLongOrNull()
                    val sentTotal = parseContentRangeTotalBytes(contentRange)
                    if (sentStart != start || (sentTotal != null && sentTotal != totalBytes)) throw DesktopRangesUnsupportedException()
                }
                200 -> throw DesktopRangesUnsupportedException()
                403, in desktopBusyCodes -> throw DesktopRefusedException(code, response.retryAfterSeconds())
                else -> throw IOException("HTTP $code beim Teilstück-Download")
            }
            synchronized(lock) {
                loadingWorkers++
                counted = true
                partsDelivered = true
                connectionLimit = maxOf(connectionLimit, loadingWorkers)
                waitUntil = 0L
                refusedRounds = 0
                segment.connectedAt = System.currentTimeMillis()
                segment.connectedPosition = start
            }
            val buffer = ByteArray(BUFFER_BYTES)
            while (true) {
                ensureActive()
                val (position, wanted) = nextRead(segment, buffer.size)
                if (wanted <= 0) break
                val read = stream.read(buffer, 0, wanted)
                if (read < 0) throw IOException("Verbindung zu früh beendet")
                lastByteAt.set(System.currentTimeMillis())
                // a split always leaves at least half of MIN_SPLIT_BYTES here, so these bytes still belong to us
                val bytes = ByteBuffer.wrap(buffer, 0, read)
                var writeAt = position
                while (bytes.hasRemaining()) writeAt += file.write(bytes, writeAt)
                synchronized(lock) { segment.position = writeAt }
                received.addAndGet(read.toLong())
            }
        } finally {
            if (counted) synchronized(lock) { loadingWorkers-- }
            guard.release(stream)
        }
    }

    private suspend fun CoroutineScope.reportAndSave(file: FileChannel) {
        var round = 0
        while (true) {
            ensureActive()
            onProgress(synchronized(lock) { totalBytes - segments.sumOf { it.remaining.coerceAtLeast(0L) } }, totalBytes)
            if (++round % 12 == 0) saveState(file)
            delay(400L)
        }
    }

    /** First the bytes, then the note about them: after a power cut the note never promises too much. */
    private fun saveState(file: FileChannel) {
        val missing = synchronized(lock) { segments.filter { it.remaining > 0L }.map { it.position to it.end } }
        file.force(false)
        val text = buildString {
            appendLine("$totalBytes ${etag.orEmpty()}".trim())
            missing.forEach { (position, end) -> appendLine("$position $end") }
            append("ok")
        }
        val fresh = File(stateFile.path + ".new")
        fresh.writeText(text)
        Files.move(fresh.toPath(), stateFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }

    private fun readState(): MutableList<Segment>? = runCatching {
        if (!partFile.exists() || !stateFile.exists()) return null
        val lines = stateFile.readLines()
        if (lines.first() != "$totalBytes ${etag.orEmpty()}".trim() || lines.last() != "ok") return null
        lines.subList(1, lines.size - 1).map { line ->
            val (position, end) = line.split(' ').map(String::toLong)
            check(position in 0L..end && end <= totalBytes)
            Segment(position, end)
        }.toMutableList()
    }.getOrNull()
}
