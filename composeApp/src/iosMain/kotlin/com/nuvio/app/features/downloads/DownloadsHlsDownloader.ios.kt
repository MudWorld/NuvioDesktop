package com.nuvio.app.features.downloads

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import platform.Foundation.NSData
import platform.Foundation.NSDate
import platform.Foundation.NSError
import platform.Foundation.NSFileManager
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSLock
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSURL
import platform.Foundation.NSURLRequestReloadIgnoringLocalCacheData
import platform.Foundation.NSURLResponse
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionConfiguration
import platform.Foundation.NSURLSessionDataDelegateProtocol
import platform.Foundation.NSURLSessionDataTask
import platform.Foundation.NSURLSessionTask
import platform.Foundation.setHTTPMethod
import platform.Foundation.setValue
import platform.Foundation.timeIntervalSince1970
import platform.darwin.NSObject
import platform.posix.SEEK_END
import platform.posix.fclose
import platform.posix.fflush
import platform.posix.fopen
import platform.posix.fread
import platform.posix.fseek
import platform.posix.ftell
import platform.posix.fwrite
import platform.posix.memcpy
import platform.posix.rewind

private const val IOS_HLS_CONCURRENCY = DOWNLOAD_HLS_CONCURRENCY
private const val IOS_HLS_TIMEOUT_SECONDS = 12.0
private const val IOS_HLS_PROGRESS_MIN_INTERVAL_SEC = 0.45

internal data class IosHlsDownloadResult(
    val finalDestinationPath: String,
    val totalBytes: Long,
)

@OptIn(ExperimentalForeignApi::class)
internal suspend fun downloadHlsParallelIos(
    sourceUrl: String,
    sourceHeaders: Map<String, String>,
    partsDir: String,
    tempPath: String,
    finalizeTempFile: (tempPath: String, defaultExtension: String) -> Pair<String, Long?>,
    onAttachCleanup: (() -> Unit) -> Unit,
    onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
): IosHlsDownloadResult = coroutineScope {
    NSFileManager.defaultManager.createDirectoryAtPath(
        path = partsDir,
        withIntermediateDirectories = true,
        attributes = null,
        error = null,
    )

    val delegate = IosHlsSessionDelegate()
    val configuration = NSURLSessionConfiguration.defaultSessionConfiguration().apply {
        timeoutIntervalForRequest = IOS_HLS_TIMEOUT_SECONDS
        timeoutIntervalForResource = 24.0 * 60.0 * 60.0
        waitsForConnectivity = true
        allowsCellularAccess = true
        allowsExpensiveNetworkAccess = true
        allowsConstrainedNetworkAccess = true
        HTTPMaximumConnectionsPerHost = IOS_HLS_CONCURRENCY.convert()
    }
    val session = NSURLSession.sessionWithConfiguration(
        configuration = configuration,
        delegate = delegate,
        delegateQueue = NSOperationQueue().apply { maxConcurrentOperationCount = 1 },
    )
    onAttachCleanup {
        delegate.cancelAll()
        session.invalidateAndCancel()
    }

    try {
        var playlistUrl = sourceUrl
        var playlistText = fetchTextWithRetryIos(session, delegate, playlistUrl, sourceHeaders)
        var audio: HlsMediaPlaylist? = null
        if (HlsPlaylistParser.isMasterPlaylist(playlistText)) {
            val variants = HlsPlaylistParser.parseMasterPlaylist(playlistText, playlistUrl)
            val chosen = variants.firstOrNull() ?: error("Keine HLS-Variante gefunden")
            playlistUrl = chosen.url
            playlistText = fetchTextWithRetryIos(session, delegate, playlistUrl, sourceHeaders)
            audio = chosen.audioUrl?.let { audioUrl ->
                val audioText = fetchTextWithRetryIos(session, delegate, audioUrl, sourceHeaders)
                HlsPlaylistParser.parseMediaPlaylist(audioText, audioUrl)
            }
        }
        val media = HlsPlaylistParser.parseMediaPlaylist(playlistText, playlistUrl)
        if (media.segments.isEmpty()) error("HLS-Playlist enthält keine Segmente")

        val audioIndexOffset = media.segments.size
        val segments: List<HlsSegment>
        val initPath = "$partsDir/init.seg"
        val audioInitPath = "$partsDir/init_audio.seg"
        var initialInitBytes = 0L

        if (audio != null) {
            if (media.initSegmentUrl == null || audio.initSegmentUrl == null || audio.segments.isEmpty()) {
                error("Ton und Bild kommen getrennt und lassen sich bei diesem Hoster nicht zusammenfügen")
            }
            if ((iosFileSize(initPath) ?: 0L) <= 0L) {
                val videoInitBytes = fetchBytesWithRetryIos(
                    session = session,
                    delegate = delegate,
                    url = media.initSegmentUrl,
                    headers = sourceHeaders,
                    byteRange = media.initSegmentByteRange,
                )
                writeAtomicIos(initPath, videoInitBytes)
            }
            if ((iosFileSize(audioInitPath) ?: 0L) <= 0L) {
                val audioInitBytes = fetchBytesWithRetryIos(
                    session = session,
                    delegate = delegate,
                    url = audio.initSegmentUrl,
                    headers = sourceHeaders,
                    byteRange = audio.initSegmentByteRange,
                )
                writeAtomicIos(audioInitPath, audioInitBytes)
            }
            initialInitBytes = (iosFileSize(initPath) ?: 0L) + (iosFileSize(audioInitPath) ?: 0L)

            // Interleave picture and sound segments by playing time so they sit close together in the output file.
            val combined = ArrayList<HlsSegment>(media.segments.size + audio.segments.size)
            var videoTime = 0.0
            var audioTime = 0.0
            val videoLeft = ArrayDeque(media.segments)
            val audioLeft = ArrayDeque(audio.segments)
            while (videoLeft.isNotEmpty() || audioLeft.isNotEmpty()) {
                if (audioLeft.isEmpty() || (videoLeft.isNotEmpty() && videoTime <= audioTime)) {
                    combined += videoLeft.removeFirst().also { videoTime += it.durationSec }
                } else {
                    combined += audioLeft.removeFirst().let { it.copy(index = audioIndexOffset + it.index) }
                        .also { audioTime += it.durationSec }
                }
            }
            segments = combined
        } else {
            segments = media.segments
            if (media.initSegmentUrl != null && (iosFileSize(initPath) ?: 0L) <= 0L) {
                val initBytes = fetchBytesWithRetryIos(
                    session = session,
                    delegate = delegate,
                    url = media.initSegmentUrl,
                    headers = sourceHeaders,
                    byteRange = media.initSegmentByteRange,
                )
                writeAtomicIos(initPath, initBytes)
            }
            initialInitBytes = iosFileSize(initPath)?.coerceAtLeast(0L) ?: 0L
        }

        val keyMutex = Mutex()
        val keyCache = HashMap<String, ByteArray>()
        suspend fun loadKey(uri: String): ByteArray {
            keyMutex.withLock {
                keyCache[uri]?.let { return it }
            }
            val loaded = fetchBytesWithRetryIos(session, delegate, uri, sourceHeaders, null)
            keyMutex.withLock {
                keyCache[uri] = loaded
            }
            return loaded
        }

        val progressLock = NSLock()
        var downloadedBytes = initialInitBytes
        var completedCount = 0
        var lastProgressTs = 0.0
        val totalSegments = segments.size
        val missingSegments = ArrayList<HlsSegment>(totalSegments)

        for (seg in segments) {
            val segPath = "$partsDir/${iosSegmentName(seg.index)}"
            val existingSize = iosFileSize(segPath)
            if (existingSize != null && existingSize > 0L) {
                downloadedBytes += existingSize
                completedCount += 1
            } else {
                missingSegments += seg
            }
        }

        fun report(force: Boolean) {
            progressLock.lock()
            val bytes = downloadedBytes
            val done = completedCount
            val now = NSDate().timeIntervalSince1970
            val shouldEmit = force || (now - lastProgressTs >= IOS_HLS_PROGRESS_MIN_INTERVAL_SEC) || done >= totalSegments
            if (shouldEmit) {
                lastProgressTs = now
            }
            progressLock.unlock()
            if (shouldEmit) {
                val estimate = if (done > 0) ((bytes.toDouble() / done.toDouble()) * totalSegments.toDouble()).toLong() else null
                onProgress(bytes, estimate)
            }
        }
        report(force = true)

        val semaphore = Semaphore(IOS_HLS_CONCURRENCY)
        missingSegments.map { seg ->
            async(Dispatchers.Default) {
                semaphore.withPermit {
                    ensureActive()
                    var data = fetchBytesWithRetryIos(session, delegate, seg.url, sourceHeaders, seg.byteRange)
                    val key = seg.key
                    if (key != null && key.method == "AES-128" && !key.uri.isNullOrBlank()) {
                        val keyBytes = loadKey(key.uri)
                        val iv = HlsPlaylistParser.deriveAesIv(key, seg.mediaSequence)
                        data = Aes128Cbc.decrypt(data, keyBytes, iv)
                    }
                    ensureActive()
                    val segPath = "$partsDir/${iosSegmentName(seg.index)}"
                    writeAtomicIos(segPath, data)

                    progressLock.lock()
                    downloadedBytes += data.size.toLong()
                    completedCount += 1
                    progressLock.unlock()
                    report(force = false)
                }
            }
        }.awaitAll()

        ensureActive()
        report(force = true)

        // Assemble segments sequentially (merging video + separate audio via Fmp4TrackMerger when needed).
        val merger = if (audio != null) {
            val videoInitData = readBytesIos(initPath)?.takeIf { it.isNotEmpty() }
                ?: error("Video-Initialisierung für Ton-Zusammenführung fehlt")
            val audioInitData = readBytesIos(audioInitPath)?.takeIf { it.isNotEmpty() }
                ?: error("Ton-Initialisierung für Ton-Zusammenführung fehlt")
            try {
                Fmp4TrackMerger(videoInitData, audioInitData)
            } catch (err: Throwable) {
                error("Ton und Bild ließen sich nicht zusammenfügen: ${err.message ?: "unbekannter Fehler"}")
            }
        } else {
            null
        }

        val out = fopen(tempPath, "wb") ?: error("Ausgabedatei konnte nicht geöffnet werden")
        var writeSucceeded = false
        try {
            if (merger != null) {
                writeBytesToOpenFile(out, merger.header)
                for (seg in segments) {
                    ensureActive()
                    val segPath = "$partsDir/${iosSegmentName(seg.index)}"
                    val segData = readBytesIos(segPath) ?: error("Fehlendes Segment ${seg.index}")
                    val mergedChunk = try {
                        merger.fragment(segData, isAudio = seg.index >= audioIndexOffset)
                    } catch (err: Throwable) {
                        error("Ton und Bild ließen sich nicht zusammenfügen: ${err.message ?: "fehlerhaftes Segment"}")
                    }
                    writeBytesToOpenFile(out, mergedChunk)
                }
            } else {
                if (media.initSegmentUrl != null) {
                    val initData = readBytesIos(initPath)
                    if (initData != null && initData.isNotEmpty()) {
                        writeBytesToOpenFile(out, initData)
                    }
                }
                for (seg in segments) {
                    ensureActive()
                    val segPath = "$partsDir/${iosSegmentName(seg.index)}"
                    val segData = readBytesIos(segPath) ?: error("Fehlendes Segment ${seg.index}")
                    writeBytesToOpenFile(out, segData)
                }
            }
            fflush(out)
            writeSucceeded = true
        } finally {
            fclose(out)
            if (!writeSucceeded) {
                NSFileManager.defaultManager.removeItemAtPath(tempPath, null)
            }
        }

        val defaultExtension = if (merger != null || media.initSegmentUrl != null) "mp4" else "ts"
        val (finalDestinationPath, finalizedSize) = finalizeTempFile(tempPath, defaultExtension)
        NSFileManager.defaultManager.removeItemAtPath(partsDir, null)
        IosHlsDownloadResult(
            finalDestinationPath = finalDestinationPath,
            totalBytes = finalizedSize ?: iosFileSize(finalDestinationPath) ?: downloadedBytes,
        )
    } finally {
        session.finishTasksAndInvalidate()
    }
}

private fun iosSegmentName(index: Int): String =
    "seg_${index.toString().padStart(6, '0')}.ts"

private suspend fun fetchTextWithRetryIos(
    session: NSURLSession,
    delegate: IosHlsSessionDelegate,
    url: String,
    headers: Map<String, String>,
): String = fetchBytesWithRetryIos(session, delegate, url, headers, null).decodeToString()

private suspend fun fetchBytesWithRetryIos(
    session: NSURLSession,
    delegate: IosHlsSessionDelegate,
    url: String,
    headers: Map<String, String>,
    byteRange: HlsByteRange?,
): ByteArray {
    var lastError: Throwable? = null
    for (attempt in 0 until 3) {
        try {
            return fetchBytesOnceIos(session, delegate, url, headers, byteRange)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            lastError = error
            if (attempt < 2) delay(400L * (attempt + 1))
        }
    }
    throw lastError ?: IllegalStateException("HLS-Segment konnte nicht geladen werden")
}

private suspend fun fetchBytesOnceIos(
    session: NSURLSession,
    delegate: IosHlsSessionDelegate,
    url: String,
    headers: Map<String, String>,
    byteRange: HlsByteRange?,
): ByteArray {
    val nsUrl = NSURL(string = url)
    val req = NSMutableURLRequest(
        uRL = nsUrl,
        cachePolicy = NSURLRequestReloadIgnoringLocalCacheData,
        timeoutInterval = IOS_HLS_TIMEOUT_SECONDS,
    )
    req.setHTTPMethod("GET")
    req.setAllowsCellularAccess(true)
    req.setAllowsExpensiveNetworkAccess(true)
    req.setAllowsConstrainedNetworkAccess(true)
    headers.forEach { (key, value) ->
        if (key.isNotBlank() && value.isNotBlank()) {
            req.setValue(value, forHTTPHeaderField = key)
        }
    }
    if (byteRange != null) {
        val start = byteRange.offset ?: 0L
        val end = start + byteRange.length - 1L
        req.setValue("bytes=$start-$end", forHTTPHeaderField = "Range")
    }

    val task = session.dataTaskWithRequest(req)
    val deferred = delegate.register(task)
    task.resume()
    return try {
        deferred.await()
    } catch (cancelled: CancellationException) {
        task.cancel()
        throw cancelled
    }
}

private class IosHlsPendingTransfer {
    var statusCode: Int = 200
    val chunks: MutableList<ByteArray> = ArrayList()
    var totalSize: Int = 0
    val deferred: CompletableDeferred<ByteArray> = CompletableDeferred()

    fun append(chunk: ByteArray) {
        if (chunk.isEmpty()) return
        chunks.add(chunk)
        totalSize += chunk.size
    }

    fun toByteArray(): ByteArray {
        val out = ByteArray(totalSize)
        var offset = 0
        for (chunk in chunks) {
            chunk.copyInto(out, destinationOffset = offset)
            offset += chunk.size
        }
        return out
    }
}

@OptIn(ExperimentalForeignApi::class)
private class IosHlsSessionDelegate : NSObject(), NSURLSessionDataDelegateProtocol {
    private val lock = NSLock()
    private val transfers = HashMap<Long, IosHlsPendingTransfer>()

    fun register(task: NSURLSessionDataTask): CompletableDeferred<ByteArray> {
        val transfer = IosHlsPendingTransfer()
        lock.lock()
        transfers[task.taskIdentifier.toLong()] = transfer
        lock.unlock()
        return transfer.deferred
    }

    fun cancelAll() {
        lock.lock()
        val snapshot = transfers.values.toList()
        transfers.clear()
        lock.unlock()
        snapshot.forEach { it.deferred.cancel() }
    }

    override fun URLSession(
        session: NSURLSession,
        dataTask: NSURLSessionDataTask,
        didReceiveResponse: NSURLResponse,
        completionHandler: (Long) -> Unit,
    ) {
        val code = (didReceiveResponse as? NSHTTPURLResponse)?.statusCode?.toInt() ?: 200
        lock.lock()
        val transfer = transfers[dataTask.taskIdentifier.toLong()]
        if (transfer != null) {
            transfer.statusCode = code
        }
        lock.unlock()
        completionHandler(1L)
    }

    override fun URLSession(
        session: NSURLSession,
        dataTask: NSURLSessionDataTask,
        didReceiveData: NSData,
    ) {
        lock.lock()
        val transfer = transfers[dataTask.taskIdentifier.toLong()]
        lock.unlock()
        transfer?.append(didReceiveData.nsDataToByteArray())
    }

    override fun URLSession(
        session: NSURLSession,
        task: NSURLSessionTask,
        didCompleteWithError: NSError?,
    ) {
        lock.lock()
        val transfer = transfers.remove(task.taskIdentifier.toLong())
        lock.unlock()
        if (transfer == null) return

        if (didCompleteWithError != null) {
            transfer.deferred.completeExceptionally(
                IllegalStateException(didCompleteWithError.localizedDescription),
            )
            return
        }
        if (transfer.statusCode !in 200..299) {
            transfer.deferred.completeExceptionally(
                IllegalStateException("HTTP ${transfer.statusCode} beim Laden von HLS-Segment"),
            )
            return
        }
        transfer.deferred.complete(transfer.toByteArray())
    }
}

@OptIn(ExperimentalForeignApi::class)
private fun NSData.nsDataToByteArray(): ByteArray {
    val size = length.toInt()
    val result = ByteArray(size)
    if (size > 0) {
        result.usePinned { pinned ->
            memcpy(pinned.addressOf(0), bytes, length)
        }
    }
    return result
}

@OptIn(ExperimentalForeignApi::class)
private fun writeAtomicIos(targetPath: String, bytes: ByteArray) {
    val tmpPath = "$targetPath.tmp"
    val file = fopen(tmpPath, "wb") ?: error("Zwischendatei konnte nicht erstellt werden")
    try {
        writeBytesToOpenFile(file, bytes)
    } finally {
        fclose(file)
    }
    if (NSFileManager.defaultManager.fileExistsAtPath(targetPath)) {
        NSFileManager.defaultManager.removeItemAtPath(targetPath, null)
    }
    if (!NSFileManager.defaultManager.moveItemAtPath(srcPath = tmpPath, toPath = targetPath, error = null)) {
        error("Segment konnte nicht gespeichert werden")
    }
}

@OptIn(ExperimentalForeignApi::class)
private fun writeBytesToOpenFile(file: kotlinx.cinterop.CPointer<platform.posix.FILE>, bytes: ByteArray) {
    if (bytes.isEmpty()) return
    val wrote = bytes.usePinned { pinned ->
        fwrite(pinned.addressOf(0), 1.convert(), bytes.size.convert(), file).toLong()
    }
    if (wrote != bytes.size.toLong()) {
        error("Schreibfehler bei HLS-Segment")
    }
}

@OptIn(ExperimentalForeignApi::class)
private fun readBytesIos(path: String): ByteArray? {
    val file = fopen(path, "rb") ?: return null
    return try {
        if (fseek(file, 0L, SEEK_END) != 0) return null
        val size = ftell(file)
        if (size < 0L || size > Int.MAX_VALUE.toLong()) return null
        rewind(file)
        val result = ByteArray(size.toInt())
        if (result.isNotEmpty()) {
            val read = result.usePinned { pinned ->
                fread(pinned.addressOf(0), 1.convert(), result.size.convert(), file)
            }
            if (read.toLong() != result.size.toLong()) return null
        }
        result
    } finally {
        fclose(file)
    }
}

@OptIn(ExperimentalForeignApi::class)
private fun iosFileSize(path: String): Long? {
    val attrs = NSFileManager.defaultManager.attributesOfItemAtPath(path, error = null)
    val value = attrs?.get("NSFileSize")
    return when (value) {
        is Long -> value
        is Number -> value.toLong()
        else -> null
    }
}
