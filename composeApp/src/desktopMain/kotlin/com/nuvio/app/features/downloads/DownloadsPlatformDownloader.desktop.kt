package com.nuvio.app.features.downloads

import com.nuvio.app.core.storage.DesktopStorage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.awt.Desktop
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.io.path.createDirectories

internal actual object DownloadsPlatformDownloader {
    private val downloadsDir: File
        get() = File(DesktopStorage.rootDir.resolve("downloads").also { it.createDirectories() }.toUri())

    /** One transfer per file: a download that goes on waits until its paused predecessor has let go of the file. */
    private val fileLocks = ConcurrentHashMap<String, Mutex>()
    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun fileLock(name: String): Mutex = fileLocks.getOrPut(name) { Mutex() }

    actual fun restoreItem(item: DownloadItem): DownloadItem =
        if (item.status == DownloadStatus.Downloading) {
            item.copy(status = DownloadStatus.Paused, errorMessage = null)
        } else {
            item
        }

    actual fun start(
        request: DownloadPlatformRequest,
        onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
        onSuccess: (localFileUri: String, totalBytes: Long?) -> Unit,
        onFailure: (message: String) -> Unit,
        onPaused: () -> Unit,
    ): DownloadsTaskHandle {
        val job = SupervisorJob()
        CoroutineScope(job + Dispatchers.IO).launch {
            fileLock(request.destinationFileName).withLock {
                try {
                    val destination = transfer(request, onProgress)
                    onSuccess(destination.toURI().toString(), destination.length())
                } catch (cancelled: CancellationException) {
                    // whoever cancels has already set the new status; a late onPaused would undo a quick "continue"
                    throw cancelled
                } catch (error: Throwable) {
                    onFailure(error.message ?: "Download failed")
                }
            }
        }
        return DesktopDownloadsTaskHandle(job)
    }

    private suspend fun transfer(
        request: DownloadPlatformRequest,
        onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
    ): File {
        val name = request.destinationFileName
        val destination = File(downloadsDir, name)
        val tempFile = File(downloadsDir, "$name.part")

        if (HlsPlaylistParser.isHlsUrl(request.sourceUrl)) {
            DesktopHlsDownload(request, File(downloadsDir, "$name.hls_parts"), tempFile, onProgress).run()
            moveIntoPlace(tempFile, destination)
            return destination
        }

        if (isMultiRangeCandidateFile(name) && !tempFile.exists()) {
            val segmentedFile = File(downloadsDir, "$name.mpart")
            val stateFile = File(downloadsDir, "$name.mstate")
            val probe = probeRanges(request, alreadyStarted = stateFile.exists())
            if (probe != null) {
                try {
                    DesktopSegmentedDownload(
                        url = request.sourceUrl,
                        headers = request.sourceHeaders,
                        totalBytes = probe.totalBytes,
                        etag = probe.etag,
                        partFile = segmentedFile,
                        stateFile = stateFile,
                        onProgress = onProgress,
                    ).run()
                    moveIntoPlace(segmentedFile, destination)
                    return destination
                } catch (_: DesktopRangesUnsupportedException) {
                    // one piece then
                }
            }
            segmentedFile.delete()
            stateFile.delete()
        }

        downloadInOnePiece(request, tempFile, onProgress)
        moveIntoPlace(tempFile, destination)
        return destination
    }

    /** A server that is only busy gets a few more chances, with growing pauses. */
    private suspend fun sendPatiently(request: HttpRequest): HttpResponse<InputStream> {
        var round = 0
        while (true) {
            val response = sendDesktopDownload(request)
            if (response.statusCode() !in desktopBusyCodes || ++round >= 5) return response
            response.body().close()
            delay(desktopRefusedPauseMs(round, response.retryAfterSeconds()))
        }
    }

    private class RangeSupport(val totalBytes: Long, val etag: String?)

    /** Asks for a single byte: the answer shows whether parts work and how large the file is. */
    private suspend fun probeRanges(request: DownloadPlatformRequest, alreadyStarted: Boolean): RangeSupport? {
        val response = try {
            sendPatiently(
                desktopDownloadRequest(request.sourceUrl, request.sourceHeaders, "bytes=0-0", timeoutSeconds = 10L),
            )
        } catch (error: IOException) {
            if (alreadyStarted) throw error
            return null
        }
        val closed = runCatching { response.body().close() }
        val code = response.statusCode()
        // keep what is already there when the server only has a bad moment
        if (alreadyStarted && code !in 200..299) error("Download failed with HTTP $code")
        val total = parseContentRangeTotalBytes(response.headers().firstValue("Content-Range").orElse(null))
        return if (closed.isSuccess && code == 206 && total != null && total >= DOWNLOAD_MIN_MULTI_RANGE_BYTES) {
            RangeSupport(total, response.headers().firstValue("ETag").orElse(null))
        } else {
            null
        }
    }

    private suspend fun downloadInOnePiece(
        request: DownloadPlatformRequest,
        tempFile: File,
        onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
    ) = coroutineScope {
        var resumeFrom = if (tempFile.exists()) tempFile.length() else 0L
        suspend fun send() = sendPatiently(
            desktopDownloadRequest(
                url = request.sourceUrl,
                headers = request.sourceHeaders,
                range = if (resumeFrom > 0L) "bytes=$resumeFrom-" else null,
                timeoutSeconds = 60L,
            ),
        )
        var response = send()
        if (resumeFrom > 0L && response.statusCode() == 416) {
            response.body().close()
            tempFile.delete()
            resumeFrom = 0L
            response = send()
        }
        if (response.statusCode() !in 200..299) {
            response.body().close()
            error("Download failed with HTTP ${response.statusCode()}")
        }
        val resumed = resumeFrom > 0L && response.statusCode() == 206
        var downloaded = if (resumed) resumeFrom else 0L
        val total = resolveTotalBytesFromHeaders(
            startingBytes = downloaded,
            isPartialResume = resumed,
            contentRangeHeader = response.headers().firstValue("Content-Range").orElse(null),
            contentLength = response.headers().firstValue("Content-Length").orElse(null)?.toLongOrNull(),
        )
        onProgress(downloaded, total)

        val guard = DesktopStallGuard(timeoutMs = 30_000L)
        val helper = launch { guard.run() }
        val stream = response.body()
        val lastByteAt = guard.watch(stream)
        try {
            FileOutputStream(tempFile, resumed).use { output ->
                val buffer = ByteArray(256 * 1024)
                var reportedAt = System.currentTimeMillis()
                while (true) {
                    ensureActive()
                    val read = stream.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                    downloaded += read
                    val now = System.currentTimeMillis()
                    lastByteAt.set(now)
                    if (now - reportedAt >= 400L) {
                        reportedAt = now
                        onProgress(downloaded, total)
                    }
                }
            }
        } finally {
            guard.release(stream)
            helper.cancel()
        }
        if (total != null && downloaded < total) error("Verbindung zu früh beendet")
        onProgress(downloaded, total)
    }

    private fun moveIntoPlace(from: File, to: File) {
        Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }

    actual fun removeFile(localFileUri: String?): Boolean {
        if (localFileUri.isNullOrBlank()) return false
        val file = localFileUri.toLocalFileOrNull() ?: return false
        return runCatching { file.delete() }.getOrDefault(false)
    }

    actual fun removePartialFile(destinationFileName: String): Boolean {
        val lock = fileLock(destinationFileName)
        fun deleteAll(): Boolean = listOf(".part", ".mpart", ".mstate", ".mstate.new", ".hls_parts", ".mp4_parts")
            .map { File(downloadsDir, destinationFileName + it) }
            .all { !it.exists() || runCatching { it.deleteRecursively() }.getOrDefault(false) }
        if (lock.tryLock()) {
            return try {
                deleteAll()
            } finally {
                lock.unlock()
            }
        }
        // the cancelled transfer still has the files open, Windows would refuse to delete them now
        cleanupScope.launch { lock.withLock { deleteAll() } }
        return true
    }

    actual fun resolveLocalFileUri(localFileUri: String?, destinationFileName: String): String? {
        localFileUri
            ?.toLocalFileOrNull()
            ?.takeIf { it.exists() }
            ?.let { return it.toURI().toString() }

        val fileName = destinationFileName.trim().takeIf { it.isNotBlank() }
            ?: localFileUri?.toLocalFileOrNull()?.name?.takeIf { it.isNotBlank() }
            ?: return null
        return File(downloadsDir, fileName).takeIf { it.exists() }?.toURI()?.toString()
    }

    actual fun openDownloadsDirectory(): Boolean {
        val directory = downloadsDir
        val desktop = runCatching { Desktop.getDesktop() }.getOrNull()

        if (desktop != null && Desktop.isDesktopSupported() && desktop.isSupported(Desktop.Action.OPEN)) {
            val opened = runCatching { desktop.open(directory) }.isSuccess
            if (opened) return true
        }

        return openDirectoryWithPlatformCommand(directory)
    }
}

/** Loads the pieces of an HLS stream over several connections and puts them together in [target]. */
private class DesktopHlsDownload(
    private val request: DownloadPlatformRequest,
    private val partsDir: File,
    private val target: File,
    private val onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
) {
    private val guard = DesktopStallGuard()
    private val received = AtomicLong(0L)
    private val keyMutex = Mutex()
    private val keys = HashMap<String, ByteArray>()

    suspend fun run() = coroutineScope {
        val guardJob = launch { guard.run() }
        partsDir.mkdirs()
        var playlistUrl = request.sourceUrl
        var playlistText = fetch(playlistUrl).decodeToString()
        var audio: HlsMediaPlaylist? = null
        if (HlsPlaylistParser.isMasterPlaylist(playlistText)) {
            val variant = HlsPlaylistParser.parseMasterPlaylist(playlistText, playlistUrl).firstOrNull()
                ?: error("Keine HLS-Variante in Master-Playlist gefunden")
            playlistUrl = variant.url
            playlistText = fetch(playlistUrl).decodeToString()
            audio = variant.audioUrl?.let { HlsPlaylistParser.parseMediaPlaylist(fetch(it).decodeToString(), it) }
        }
        val media = HlsPlaylistParser.parseMediaPlaylist(playlistText, playlistUrl)
        if (media.segments.isEmpty()) error("HLS-Playlist enthält keine Segmente")
        if (audio != null) {
            loadWithSeparateAudio(media, audio)
            guardJob.cancel()
            partsDir.deleteRecursively()
            return@coroutineScope
        }

        val initFile = File(partsDir, "init.seg")
        if (media.initSegmentUrl != null && initFile.length() == 0L) {
            writeAtomic(initFile, fetch(media.initSegmentUrl, media.initSegmentByteRange))
        }
        loadSegments(media.segments, initBytes = if (media.initSegmentUrl != null) initFile.length() else 0L)
        guardJob.cancel()

        val parts = listOfNotNull(initFile.takeIf { media.initSegmentUrl != null }) + media.segments.map(::segmentFile)
        FileChannel.open(
            target.toPath(), StandardOpenOption.WRITE, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
        ).use { out ->
            for (part in parts) {
                ensureActive()
                FileChannel.open(part.toPath(), StandardOpenOption.READ).use { input ->
                    var position = 0L
                    val size = input.size()
                    while (position < size) position += input.transferTo(position, size - position, out)
                }
            }
        }
        partsDir.deleteRecursively()
        Unit
    }

    /** Picture and sound are two streams here; they end up in one file, see [Fmp4TrackMerger]. */
    private suspend fun loadWithSeparateAudio(video: HlsMediaPlaylist, audio: HlsMediaPlaylist) = coroutineScope {
        if (video.initSegmentUrl == null || audio.initSegmentUrl == null || audio.segments.isEmpty()) {
            error("Ton und Bild kommen getrennt und lassen sich bei diesem Hoster nicht zusammenfügen")
        }
        val videoInit = File(partsDir, "init.seg")
        val audioInit = File(partsDir, "init_audio.seg")
        if (videoInit.length() == 0L) writeAtomic(videoInit, fetch(video.initSegmentUrl, video.initSegmentByteRange))
        if (audioInit.length() == 0L) writeAtomic(audioInit, fetch(audio.initSegmentUrl, audio.initSegmentByteRange))

        // by playing time, so that the player finds picture and sound of one moment close together
        val segments = ArrayList<HlsSegment>(video.segments.size + audio.segments.size)
        var videoTime = 0.0
        var audioTime = 0.0
        val videoLeft = ArrayDeque(video.segments)
        val audioLeft = ArrayDeque(audio.segments)
        while (videoLeft.isNotEmpty() || audioLeft.isNotEmpty()) {
            if (audioLeft.isEmpty() || (videoLeft.isNotEmpty() && videoTime <= audioTime)) {
                segments += videoLeft.removeFirst().also { videoTime += it.durationSec }
            } else {
                // numbers behind those of the picture, so that the file names stay different
                segments += audioLeft.removeFirst().let { it.copy(index = video.segments.size + it.index) }
                    .also { audioTime += it.durationSec }
            }
        }
        loadSegments(segments, initBytes = videoInit.length() + audioInit.length())

        val merger = Fmp4TrackMerger(videoInit.readBytes(), audioInit.readBytes())
        target.outputStream().buffered(1024 * 1024).use { out ->
            out.write(merger.header)
            for (segment in segments) {
                ensureActive()
                out.write(merger.fragment(segmentFile(segment).readBytes(), isAudio = segment.index >= video.segments.size))
            }
        }
    }

    private suspend fun loadSegments(segments: List<HlsSegment>, initBytes: Long) = coroutineScope {
        val storedBytes = AtomicLong(initBytes)
        val storedCount = AtomicInteger(0)
        val lock = Any()
        // guarded by lock
        val missing = ArrayDeque<HlsSegment>()
        var workers = 0
        var refused = false

        for (segment in segments) {
            val size = segmentFile(segment).length()
            if (size > 0L) {
                storedBytes.addAndGet(size)
                storedCount.incrementAndGet()
            } else {
                missing += segment
            }
        }
        fun report() {
            val count = storedCount.get()
            val bytes = storedBytes.get()
            onProgress(bytes, if (count > 0) (bytes.toDouble() / count * segments.size).toLong() else null)
        }
        report()
        if (missing.isEmpty()) return@coroutineScope

        val finished = CompletableDeferred<Unit>()
        suspend fun work() {
            var rounds = 0
            while (true) {
                val segment = synchronized(lock) { missing.removeFirstOrNull().also { if (it == null) workers-- } } ?: return
                try {
                    writeAtomic(segmentFile(segment), decrypt(segment, fetch(segment.url, segment.byteRange)))
                } catch (error: IOException) {
                    // the hoster may not like this many connections: the others take over, only the last one gives up
                    val othersLoad = synchronized(lock) {
                        refused = true
                        (workers > 1).also { if (it) { missing.addFirst(segment); workers-- } }
                    }
                    if (othersLoad) return
                    if (error !is DesktopRefusedException || ++rounds >= error.maxRounds) throw error
                    synchronized(lock) { missing.addFirst(segment) }
                    delay(desktopRefusedPauseMs(rounds, error.retryAfterSeconds))
                    continue
                }
                rounds = 0
                storedBytes.addAndGet(segmentFile(segment).length())
                if (storedCount.incrementAndGet() == segments.size) finished.complete(Unit)
            }
        }

        val helpers = launch {
            launch {
                while (true) {
                    delay(400L)
                    report()
                }
            }
            growDesktopConnections(
                start = DOWNLOAD_HLS_CONCURRENCY,
                max = DESKTOP_MAX_CONNECTIONS,
                receivedBytes = received,
                mayGrow = { synchronized(lock) { !refused && missing.isNotEmpty() } },
                launchWorker = {
                    synchronized(lock) { workers++ }
                    this@coroutineScope.launch(Dispatchers.IO) { work() }
                },
            )
        }
        finished.await()
        helpers.cancel()
        report()
    }

    private suspend fun decrypt(segment: HlsSegment, data: ByteArray): ByteArray {
        val key = segment.key
        if (key == null || key.method != "AES-128" || key.uri.isNullOrBlank()) return data
        val keyBytes = keyMutex.withLock { keys[key.uri] ?: fetch(key.uri).also { keys[key.uri] = it } }
        return Aes128Cbc.decrypt(data, keyBytes, HlsPlaylistParser.deriveAesIv(key, segment.mediaSequence))
    }

    private suspend fun fetch(url: String, byteRange: HlsByteRange? = null): ByteArray {
        val range = byteRange?.let { "bytes=${it.offset ?: 0L}-${(it.offset ?: 0L) + it.length - 1L}" }
        var attempt = 0
        while (true) {
            try {
                return fetchOnce(url, range)
            } catch (error: IOException) {
                if (++attempt >= 3) throw error
                delay(400L * attempt)
            }
        }
    }

    private suspend fun fetchOnce(url: String, range: String?): ByteArray = coroutineScope {
        val response = sendDesktopDownload(desktopDownloadRequest(url, request.sourceHeaders, range))
        val stream = response.body()
        val lastByteAt = guard.watch(stream)
        try {
            val code = response.statusCode()
            if (code in desktopBusyCodes) throw DesktopRefusedException(code, response.retryAfterSeconds())
            if (code !in 200..299) throw IOException("HTTP $code beim Laden von HLS-Segment")
            val length = response.headers().firstValueAsLong("Content-Length").orElse(0L)
            val bytes = ByteArrayOutputStream(length.coerceIn(0L, 32L * 1024L * 1024L).toInt())
            val buffer = ByteArray(64 * 1024)
            while (true) {
                ensureActive()
                val read = stream.read(buffer)
                if (read < 0) break
                bytes.write(buffer, 0, read)
                received.addAndGet(read.toLong())
                lastByteAt.set(System.currentTimeMillis())
            }
            bytes.toByteArray()
        } finally {
            guard.release(stream)
        }
    }

    private fun segmentFile(segment: HlsSegment) =
        File(partsDir, "seg_${segment.index.toString().padStart(6, '0')}.ts")

    private fun writeAtomic(file: File, data: ByteArray) {
        val fresh = File(file.path + ".tmp")
        fresh.writeBytes(data)
        Files.move(fresh.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }
}

private fun openDirectoryWithPlatformCommand(directory: File): Boolean {
    val osName = System.getProperty("os.name").orEmpty().lowercase()
    val command = when {
        osName.contains("mac") -> listOf("open", directory.absolutePath)
        osName.contains("win") -> listOf("explorer", directory.absolutePath)
        else -> listOf("xdg-open", directory.absolutePath)
    }
    return runCatching { ProcessBuilder(command).start() }.isSuccess
}

private class DesktopDownloadsTaskHandle(
    private val job: Job,
) : DownloadsTaskHandle {
    override fun cancel() {
        job.cancel()
    }
}

private fun String.toLocalFileOrNull(): File? =
    runCatching {
        if (startsWith("file:")) {
            File(URI(this))
        } else {
            File(this)
        }
    }.getOrNull()
