package com.nuvio.app.features.downloads

import com.nuvio.app.core.storage.DesktopStorage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import java.awt.Desktop
import java.io.File
import java.io.FileOutputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.io.path.createDirectories

private val desktopDownloadHttpClient: HttpClient = HttpClient.newBuilder()
    .connectTimeout(Duration.ofSeconds(60))
    .followRedirects(HttpClient.Redirect.NORMAL)
    .build()

internal actual object DownloadsPlatformDownloader {
    private val downloadsDir: File
        get() = File(DesktopStorage.rootDir.resolve("downloads").also { it.createDirectories() }.toUri())

    actual fun restoreItem(item: DownloadItem): DownloadItem =
        if (item.status == DownloadStatus.Downloading) {
            item.copy(status = DownloadStatus.Paused, errorMessage = null)
        } else {
            item
        }

    actual fun onAllItemsRestored() = Unit

    actual fun start(
        request: DownloadPlatformRequest,
        onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
        onSuccess: (localFileUri: String, totalBytes: Long?) -> Unit,
        onFailure: (message: String) -> Unit,
        onPaused: () -> Unit,
    ): DownloadsTaskHandle {
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.IO)

        scope.launch {
            val destination = File(downloadsDir, request.destinationFileName)
            val tempFile = File(downloadsDir, "${request.destinationFileName}.part")
            val hlsPartsDir = File(downloadsDir, "${request.destinationFileName}.hls_parts")
            val mp4PartsDir = File(downloadsDir, "${request.destinationFileName}.mp4_parts")

            try {
                if (HlsPlaylistParser.isHlsUrl(request.sourceUrl)) {
                    val finalSize = downloadHlsParallelDesktop(
                        request = request,
                        partsDir = hlsPartsDir,
                        tempFile = tempFile,
                        destination = destination,
                        onProgress = onProgress,
                    )
                    onSuccess(destination.toURI().toString(), finalSize)
                    return@launch
                }
                if (isMultiRangeCandidateFile(request.destinationFileName) && !tempFile.exists()) {
                    val probe = probeByteRangeSupportDesktop(request)
                    if (probe.supportsRanges && probe.totalBytes != null) {
                        val blocks = computeDownloadWorkBlocks(probe.totalBytes)
                        if (blocks.size > 1) {
                            val multiSize = downloadMp4MultiRangeAdaptiveDesktop(
                                request = request,
                                totalBytes = probe.totalBytes,
                                blocks = blocks,
                                partsDir = mp4PartsDir,
                                tempFile = tempFile,
                                destination = destination,
                                onProgress = onProgress,
                            )
                            if (multiSize != null) {
                                onSuccess(destination.toURI().toString(), multiSize)
                                return@launch
                            }
                            runCatching { mp4PartsDir.deleteRecursively() }
                        }
                    }
                }
                var resumeFromBytes = tempFile.takeIf { it.exists() }?.length()?.coerceAtLeast(0L) ?: 0L
                var attemptedRangeRequest = resumeFromBytes > 0L
                var response = sendDownloadRequest(request, if (attemptedRangeRequest) resumeFromBytes else null)

                if (attemptedRangeRequest && response.statusCode() == 416) {
                    tempFile.delete()
                    resumeFromBytes = 0L
                    attemptedRangeRequest = false
                    response = sendDownloadRequest(request, null)
                }

                if (response.statusCode() !in 200..299) {
                    error("Download failed with HTTP ${response.statusCode()}")
                }

                val isPartialResume = attemptedRangeRequest && response.statusCode() == 206 && resumeFromBytes > 0L
                val appendToTemp = isPartialResume
                val startingBytes = if (appendToTemp) resumeFromBytes else 0L
                if (!appendToTemp && tempFile.exists()) {
                    tempFile.delete()
                }

                val totalBytes = resolveTotalBytesFromHeaders(
                    startingBytes = startingBytes,
                    isPartialResume = isPartialResume,
                    contentRangeHeader = response.headers().firstValue("Content-Range").orElse(null),
                    contentLength = response.headers().firstValue("Content-Length").orElse(null)?.toLongOrNull(),
                )
                var downloadedBytes = startingBytes
                onProgress(downloadedBytes, totalBytes)

                response.body().use { input ->
                    FileOutputStream(tempFile, appendToTemp).use { output ->
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                        while (true) {
                            ensureActive()
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            downloadedBytes += read.toLong()
                            onProgress(downloadedBytes, totalBytes)
                        }
                        output.flush()
                    }
                }

                if (destination.exists()) {
                    destination.delete()
                }
                if (!tempFile.renameTo(destination)) {
                    tempFile.copyTo(destination, overwrite = true)
                    tempFile.delete()
                }

                val finalSize = destination.length()
                onSuccess(destination.toURI().toString(), totalBytes ?: finalSize)
            } catch (error: CancellationException) {
                onPaused()
                throw error
            } catch (error: Throwable) {
                onFailure(error.message ?: "Download failed")
            }
        }

        return DesktopDownloadsTaskHandle(job)
    }

    actual fun removeFile(localFileUri: String?): Boolean {
        if (localFileUri.isNullOrBlank()) return false
        val file = localFileUri.toLocalFileOrNull() ?: return false
        return runCatching { file.delete() }.getOrDefault(false)
    }

    actual fun removePartialFile(destinationFileName: String): Boolean {
        val tempFile = File(downloadsDir, "$destinationFileName.part")
        val hlsPartsDir = File(downloadsDir, "$destinationFileName.hls_parts")
        val mp4PartsDir = File(downloadsDir, "$destinationFileName.mp4_parts")
        val tempOk = if (tempFile.exists()) runCatching { tempFile.delete() }.getOrDefault(false) else true
        val hlsOk = if (hlsPartsDir.exists()) runCatching { hlsPartsDir.deleteRecursively() }.getOrDefault(false) else true
        val mp4Ok = if (mp4PartsDir.exists()) runCatching { mp4PartsDir.deleteRecursively() }.getOrDefault(false) else true
        return tempOk && hlsOk && mp4Ok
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

    private fun sendDownloadRequest(
        request: DownloadPlatformRequest,
        rangeStart: Long?,
    ): HttpResponse<java.io.InputStream> {
        val builder = HttpRequest.newBuilder()
            .uri(URI(request.sourceUrl))
            .timeout(Duration.ofSeconds(60))
            .GET()
        request.sourceHeaders.forEach { (key, value) ->
            if (key.isNotBlank() && value.isNotBlank()) {
                builder.header(key, value)
            }
        }
        if (rangeStart != null && rangeStart > 0L) {
            builder.header("Range", "bytes=$rangeStart-")
        }
        return desktopDownloadHttpClient.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream())
    }

    private suspend fun downloadHlsParallelDesktop(
        request: DownloadPlatformRequest,
        partsDir: File,
        tempFile: File,
        destination: File,
        onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
    ): Long = coroutineScope {
        partsDir.mkdirs()
        var playlistUrl = request.sourceUrl
        var playlistText = fetchTextDesktop(playlistUrl, request.sourceHeaders)
        if (HlsPlaylistParser.isMasterPlaylist(playlistText)) {
            val variants = HlsPlaylistParser.parseMasterPlaylist(playlistText, playlistUrl)
            val chosen = variants.firstOrNull() ?: error("Keine HLS-Variante in Master-Playlist gefunden")
            playlistUrl = chosen.url
            playlistText = fetchTextDesktop(playlistUrl, request.sourceHeaders)
        }
        val media = HlsPlaylistParser.parseMediaPlaylist(playlistText, playlistUrl)
        val segments = media.segments
        if (segments.isEmpty()) error("HLS-Playlist enthält keine Segmente")

        val initFile = File(partsDir, "init.seg")
        if (media.initSegmentUrl != null && (!initFile.exists() || initFile.length() == 0L)) {
            val initBytes = fetchBytesWithRetryDesktop(
                url = media.initSegmentUrl,
                headers = request.sourceHeaders,
                byteRange = media.initSegmentByteRange,
            )
            writeAtomicDesktop(initFile, initBytes)
        }

        val keyMutex = Mutex()
        val keyCache = HashMap<String, ByteArray>()
        suspend fun loadKey(uri: String): ByteArray {
            keyMutex.withLock {
                keyCache[uri]?.let { return it }
            }
            val loaded = fetchBytesWithRetryDesktop(uri, request.sourceHeaders, null)
            keyMutex.withLock {
                keyCache[uri] = loaded
            }
            return loaded
        }

        val downloadedBytes = AtomicLong(if (initFile.exists()) initFile.length() else 0L)
        val completedCount = AtomicInteger(0)
        val totalSegments = segments.size
        val missingSegments = ArrayList<HlsSegment>(totalSegments)

        for (seg in segments) {
            val segFile = File(partsDir, segmentFileName(seg.index))
            if (segFile.exists() && segFile.length() > 0L) {
                downloadedBytes.addAndGet(segFile.length())
                completedCount.incrementAndGet()
            } else {
                missingSegments += seg
            }
        }

        fun reportCurrentProgress() {
            val done = completedCount.get()
            val bytes = downloadedBytes.get()
            val estimate = if (done > 0) ((bytes.toDouble() / done.toDouble()) * totalSegments.toDouble()).toLong() else null
            onProgress(bytes, estimate)
        }
        reportCurrentProgress()

        val semaphore = Semaphore(DOWNLOAD_HLS_CONCURRENCY)
        missingSegments.map { seg ->
            async(Dispatchers.IO) {
                semaphore.withPermit {
                    ensureActive()
                    val segFile = File(partsDir, segmentFileName(seg.index))
                    var data = fetchBytesWithRetryDesktop(seg.url, request.sourceHeaders, seg.byteRange)
                    val key = seg.key
                    if (key != null && key.method == "AES-128" && !key.uri.isNullOrBlank()) {
                        val keyBytes = loadKey(key.uri)
                        val iv = HlsPlaylistParser.deriveAesIv(key, seg.mediaSequence)
                        data = Aes128Cbc.decrypt(data, keyBytes, iv)
                    }
                    ensureActive()
                    writeAtomicDesktop(segFile, data)
                    downloadedBytes.addAndGet(data.size.toLong())
                    completedCount.incrementAndGet()
                    reportCurrentProgress()
                }
            }
        }.awaitAll()

        ensureActive()
        FileOutputStream(tempFile, false).use { out ->
            if (media.initSegmentUrl != null && initFile.exists()) {
                initFile.inputStream().use { it.copyTo(out) }
            }
            for (seg in segments) {
                ensureActive()
                val segFile = File(partsDir, segmentFileName(seg.index))
                segFile.inputStream().use { it.copyTo(out) }
            }
            out.flush()
        }

        if (destination.exists()) {
            destination.delete()
        }
        if (!tempFile.renameTo(destination)) {
            tempFile.copyTo(destination, overwrite = true)
            tempFile.delete()
        }
        runCatching { partsDir.deleteRecursively() }
        destination.length()
    }

    private fun segmentFileName(index: Int): String =
        "seg_${index.toString().padStart(6, '0')}.ts"

    private fun writeAtomicDesktop(target: File, data: ByteArray) {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        FileOutputStream(tmp, false).use { it.write(data) }
        if (target.exists()) target.delete()
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
    }

    private suspend fun fetchTextDesktop(url: String, headers: Map<String, String>): String =
        fetchBytesWithRetryDesktop(url, headers, null).decodeToString()

    private suspend fun fetchBytesWithRetryDesktop(
        url: String,
        headers: Map<String, String>,
        byteRange: HlsByteRange?,
    ): ByteArray {
        var lastError: Throwable? = null
        for (attempt in 0 until 3) {
            try {
                return fetchBytesDesktop(url, headers, byteRange)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                lastError = error
                if (attempt < 2) delay(400L * (attempt + 1))
            }
        }
        throw lastError ?: IllegalStateException("HLS-Download fehlgeschlagen")
    }

    private fun fetchBytesDesktop(
        url: String,
        headers: Map<String, String>,
        byteRange: HlsByteRange?,
    ): ByteArray {
        val builder = HttpRequest.newBuilder()
            .uri(URI(url))
            .timeout(Duration.ofSeconds(45))
            .GET()
        headers.forEach { (key, value) ->
            if (key.isNotBlank() && value.isNotBlank()) {
                builder.header(key, value)
            }
        }
        if (byteRange != null) {
            val start = byteRange.offset ?: 0L
            val end = start + byteRange.length - 1L
            builder.header("Range", "bytes=$start-$end")
        }
        val response = desktopDownloadHttpClient.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray())
        if (response.statusCode() !in 200..299) {
            error("HTTP ${response.statusCode()} beim Laden von HLS-Segment")
        }
        return response.body()
    }
}

private class DesktopRangeRejectedException(val statusCode: Int) : IllegalStateException("Range rejected ($statusCode)")

private fun probeByteRangeSupportDesktop(request: DownloadPlatformRequest): ByteRangeProbeResult {
    fun buildReq(method: String, rangeHeader: String?): HttpRequest {
        val b = HttpRequest.newBuilder()
            .uri(URI(request.sourceUrl))
            .timeout(Duration.ofSeconds(8))
            .method(method, HttpRequest.BodyPublishers.noBody())
        request.sourceHeaders.forEach { (key, value) ->
            if (key.isNotBlank() && value.isNotBlank() && !key.equals("Range", ignoreCase = true)) {
                b.header(key, value)
            }
        }
        if (!rangeHeader.isNullOrBlank()) b.header("Range", rangeHeader)
        return b.build()
    }

    val headResp = runCatching {
        desktopDownloadHttpClient.send(buildReq("HEAD", null), HttpResponse.BodyHandlers.discarding())
    }.getOrNull()
    if (headResp != null && headResp.statusCode() in 200..299) {
        val evaluated = evaluateByteRangeProbe(
            statusCode = headResp.statusCode(),
            acceptRangesHeader = headResp.headers().firstValue("Accept-Ranges").orElse(null),
            contentRangeHeader = headResp.headers().firstValue("Content-Range").orElse(null),
            contentLength = headResp.headers().firstValue("Content-Length").orElse(null)?.toLongOrNull(),
        )
        if (evaluated.supportsRanges || headResp.headers().firstValue("Accept-Ranges").orElse(null)?.equals("none", ignoreCase = true) == true ||
            (evaluated.totalBytes != null && evaluated.totalBytes < DOWNLOAD_MIN_MULTI_RANGE_BYTES)
        ) {
            return evaluated
        }
    }

    val rangeResp = runCatching {
        desktopDownloadHttpClient.send(buildReq("GET", "bytes=0-0"), HttpResponse.BodyHandlers.ofInputStream())
    }.getOrNull() ?: return ByteRangeProbeResult(supportsRanges = false, totalBytes = null)

    return try {
        rangeResp.body().use {
            evaluateByteRangeProbe(
                statusCode = rangeResp.statusCode(),
                acceptRangesHeader = rangeResp.headers().firstValue("Accept-Ranges").orElse(null),
                contentRangeHeader = rangeResp.headers().firstValue("Content-Range").orElse(null),
                contentLength = rangeResp.headers().firstValue("Content-Length").orElse(null)?.toLongOrNull(),
            )
        }
    } catch (_: Throwable) {
        ByteRangeProbeResult(supportsRanges = false, totalBytes = null)
    }
}

private suspend fun downloadMp4MultiRangeAdaptiveDesktop(
    request: DownloadPlatformRequest,
    totalBytes: Long,
    blocks: List<DownloadByteRange>,
    partsDir: File,
    tempFile: File,
    destination: File,
    onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
): Long? {
    var concurrency = DOWNLOAD_PARALLEL_RANGE_COUNT.coerceAtMost(blocks.size)
    while (true) {
        try {
            return downloadMp4MultiRangeDesktop(
                request = request,
                totalBytes = totalBytes,
                ranges = blocks,
                concurrency = concurrency,
                partsDir = partsDir,
                tempFile = tempFile,
                destination = destination,
                onProgress = onProgress,
            )
        } catch (rejected: DesktopRangeRejectedException) {
            val nextTier = if (rejected.statusCode != 200 && shouldDowngradeRangeConcurrency(rejected.statusCode)) {
                nextConcurrencyTier(concurrency)
            } else {
                null
            }
            if (nextTier == null) return null
            concurrency = nextTier.coerceAtMost(blocks.size)
            delay(500L)
        }
    }
}

private suspend fun downloadMp4MultiRangeDesktop(
    request: DownloadPlatformRequest,
    totalBytes: Long,
    ranges: List<DownloadByteRange>,
    concurrency: Int,
    partsDir: File,
    tempFile: File,
    destination: File,
    onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
): Long? = coroutineScope {
    val metaFile = File(partsDir, "meta.txt")
    val previousTotal = runCatching { if (metaFile.exists()) metaFile.readText().trim().toLongOrNull() else null }.getOrNull()
    if (previousTotal != null && previousTotal != totalBytes) {
        runCatching { partsDir.deleteRecursively() }
    }
    partsDir.mkdirs()
    metaFile.writeText("$totalBytes\n")

    val chunkDownloaded = LongArray(ranges.size)
    val pending = ArrayList<DownloadByteRange>(ranges.size)
    for (range in ranges) {
        val partFile = File(partsDir, "part_${range.index}.bin")
        val existing = if (partFile.exists()) partFile.length().coerceAtLeast(0L) else 0L
        if (existing == range.length) {
            chunkDownloaded[range.index] = existing
        } else if (existing > range.length) {
            partFile.delete()
            chunkDownloaded[range.index] = 0L
            pending += range
        } else {
            chunkDownloaded[range.index] = existing
            pending += range
        }
    }

    val progressLock = Any()
    var lastReportMs = 0L
    fun report(force: Boolean) {
        val sum: Long
        synchronized(progressLock) {
            sum = chunkDownloaded.sum().coerceAtMost(totalBytes)
            val now = System.currentTimeMillis()
            if (!force && sum < totalBytes && now - lastReportMs < 350L) return
            lastReportMs = now
        }
        onProgress(sum, totalBytes)
    }
    report(force = true)

    val nextIndex = AtomicInteger(0)
    val workers = concurrency.coerceAtMost(pending.size)
    if (workers > 0) {
        (0 until workers).map {
            async(Dispatchers.IO) {
                while (true) {
                    ensureActive()
                    val idx = nextIndex.getAndIncrement()
                    if (idx >= pending.size) break
                    val range = pending[idx]
                    var lastError: Throwable? = null
                    var succeeded = false
                    for (attempt in 0 until 3) {
                        ensureActive()
                        try {
                            val partFile = File(partsDir, "part_${range.index}.bin")
                            val existing = if (partFile.exists()) partFile.length().coerceAtLeast(0L) else 0L
                            if (existing >= range.length) {
                                succeeded = true
                                break
                            }
                            val start = range.start + existing
                            val builder = HttpRequest.newBuilder()
                                .uri(URI(request.sourceUrl))
                                .timeout(Duration.ofSeconds(30))
                                .GET()
                            request.sourceHeaders.forEach { (key, value) ->
                                if (key.isNotBlank() && value.isNotBlank() && !key.equals("Range", ignoreCase = true)) {
                                    builder.header(key, value)
                                }
                            }
                            builder.header("Range", "bytes=$start-${range.endInclusive}")
                            val response = desktopDownloadHttpClient.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream())
                            val code = response.statusCode()
                            if (code != 206) {
                                response.body().close()
                                if (code == 200 || shouldDowngradeRangeConcurrency(code)) {
                                    throw DesktopRangeRejectedException(code)
                                }
                                error("HTTP $code beim Teilstück-Download")
                            }
                            var written = existing
                            val lastByteAtMs = AtomicLong(System.currentTimeMillis())
                            val rawStream = response.body()
                            coroutineScope {
                                val watchdog = launch(Dispatchers.IO) {
                                    while (true) {
                                        delay(1_000L)
                                        if (System.currentTimeMillis() - lastByteAtMs.get() >= DOWNLOAD_STALL_TIMEOUT_MS) {
                                            runCatching { rawStream.close() }
                                            break
                                        }
                                    }
                                }
                                try {
                                    rawStream.use { input ->
                                        FileOutputStream(partFile, existing > 0L).use { output ->
                                            val buffer = ByteArray(128 * 1024)
                                            while (written < range.length) {
                                                ensureActive()
                                                val maxRead = minOf(buffer.size.toLong(), range.length - written).toInt()
                                                val read = input.read(buffer, 0, maxRead)
                                                if (read <= 0) break
                                                lastByteAtMs.set(System.currentTimeMillis())
                                                output.write(buffer, 0, read)
                                                written += read.toLong()
                                                synchronized(progressLock) { chunkDownloaded[range.index] = written }
                                                report(force = false)
                                            }
                                            output.flush()
                                        }
                                    }
                                } finally {
                                    watchdog.cancel()
                                }
                            }
                            if (written < range.length) {
                                error("Unvollständiges Teilstück ${range.index} ($written/${range.length})")
                            }
                            succeeded = true
                            break
                        } catch (rejected: DesktopRangeRejectedException) {
                            throw rejected
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (err: Throwable) {
                            lastError = err
                            if (attempt < 2) delay(400L * (attempt + 1))
                        }
                    }
                    if (!succeeded) throw (lastError ?: IllegalStateException("Teilstück-Download fehlgeschlagen"))
                }
            }
        }.awaitAll()
    }

    ensureActive()
    report(force = true)

    FileOutputStream(tempFile, false).use { out ->
        val buf = ByteArray(512 * 1024)
        for (range in ranges) {
            ensureActive()
            val partFile = File(partsDir, "part_${range.index}.bin")
            partFile.inputStream().use { input ->
                while (true) {
                    val r = input.read(buf)
                    if (r <= 0) break
                    out.write(buf, 0, r)
                }
            }
        }
        out.flush()
    }
    if (destination.exists()) destination.delete()
    if (!tempFile.renameTo(destination)) {
        tempFile.copyTo(destination, overwrite = true)
        tempFile.delete()
    }
    runCatching { partsDir.deleteRecursively() }
    destination.length()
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
