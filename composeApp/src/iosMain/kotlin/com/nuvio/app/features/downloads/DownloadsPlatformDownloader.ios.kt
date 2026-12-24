package com.nuvio.app.features.downloads

import com.nuvio.app.features.profiles.MAX_PROFILES
import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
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
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.download_failed
import nuvio.composeapp.generated.resources.downloads_error_finalize_file_failed
import nuvio.composeapp.generated.resources.downloads_error_open_partial_file_failed
import nuvio.composeapp.generated.resources.downloads_error_partial_file_not_open
import nuvio.composeapp.generated.resources.downloads_error_write_partial_file_failed
import nuvio.composeapp.generated.resources.network_request_failed_http
import org.jetbrains.compose.resources.getString
import platform.Foundation.NSError
import platform.Foundation.NSDate
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSHomeDirectory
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
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationWillEnterForegroundNotification
import platform.UIKit.UIBackgroundTaskIdentifier
import platform.UIKit.UIBackgroundTaskInvalid
import platform.Foundation.NSNotificationCenter
import platform.Foundation.timeIntervalSince1970
import platform.darwin.NSObject
import platform.posix.FILE
import platform.posix.SEEK_END
import platform.posix.fclose
import platform.posix.fflush
import platform.posix.fopen
import platform.posix.fread
import platform.posix.fseek
import platform.posix.ftell
import platform.posix.fwrite
import platform.posix.rewind
import platform.posix.rmdir

private const val DOWNLOAD_REQUEST_TIMEOUT_SECONDS = 60.0
private const val DOWNLOAD_RESOURCE_TIMEOUT_SECONDS = 24.0 * 60.0 * 60.0
private const val PROGRESS_MIN_INTERVAL_SECONDS = 0.5
private const val PROGRESS_MIN_BYTE_DELTA = 512L * 1024L

private val backgroundSessionCompletionHandlers = mutableMapOf<String, () -> Unit>()

fun handleDownloadsBackgroundEvents(
    identifier: String,
    completionHandler: () -> Unit,
) {
    backgroundSessionCompletionHandlers[identifier] = completionHandler
}

/**
 * WatchParty: when the app goes to the background, iOS keeps it running for a while (background task) so the
 * running download can go on; when that time is up the download goes back to the queue. Coming back to the
 * app continues the queue where it stopped (the partial file is resumed with a Range request).
 */
fun pauseDownloadsForAppBackground() {
    keepDownloadsRunningInBackground()
}

private var downloadsBackgroundTask: UIBackgroundTaskIdentifier = UIBackgroundTaskInvalid
private var downloadsLifecycleObserversInstalled = false

fun installDownloadsLifecycleObservers() {
    if (downloadsLifecycleObserversInstalled) return
    downloadsLifecycleObserversInstalled = true
    val center = NSNotificationCenter.defaultCenter
    center.addObserverForName(UIApplicationDidEnterBackgroundNotification, null, NSOperationQueue.mainQueue) { _ ->
        keepDownloadsRunningInBackground()
    }
    center.addObserverForName(UIApplicationWillEnterForegroundNotification, null, NSOperationQueue.mainQueue) { _ ->
        resumeDownloadsForAppForeground()
    }
}

fun resumeDownloadsForAppForeground() {
    endDownloadsBackgroundTask()
    DownloadsRepository.resumeQueue()
}

private val bgBridgeLock = NSLock()
private var activeBgBridgeTransfers = 0
private var allProfilesLegacyMigrationDone = false
private val activeHostDownloads = HashMap<String, Int>()

private fun retainHostDownload(url: String): Int {
    val host = urlHost(url).lowercase()
    if (host.isBlank()) return 1
    bgBridgeLock.lock()
    val count = (activeHostDownloads[host] ?: 0) + 1
    activeHostDownloads[host] = count
    bgBridgeLock.unlock()
    return count
}

private fun releaseHostDownload(url: String) {
    val host = urlHost(url).lowercase()
    if (host.isBlank()) return
    bgBridgeLock.lock()
    val remaining = (activeHostDownloads[host] ?: 0) - 1
    if (remaining <= 0) {
        activeHostDownloads.remove(host)
    } else {
        activeHostDownloads[host] = remaining
    }
    bgBridgeLock.unlock()
}

private fun currentHostConcurrencyLimit(url: String): Int {
    val host = urlHost(url).lowercase()
    if (host.isBlank()) return DOWNLOAD_PARALLEL_RANGE_COUNT
    bgBridgeLock.lock()
    val count = activeHostDownloads[host] ?: 1
    bgBridgeLock.unlock()
    return if (count > 1) DOWNLOAD_FALLBACK_RANGE_COUNT else DOWNLOAD_PARALLEL_RANGE_COUNT
}

private fun retainBgBridgeTransfer() {
    bgBridgeLock.lock()
    activeBgBridgeTransfers += 1
    bgBridgeLock.unlock()
}

private fun releaseBgBridgeTransfer() {
    bgBridgeLock.lock()
    activeBgBridgeTransfers = (activeBgBridgeTransfers - 1).coerceAtLeast(0)
    bgBridgeLock.unlock()
}

private fun hasActiveBgBridgeTransfers(): Boolean {
    bgBridgeLock.lock()
    val active = activeBgBridgeTransfers > 0
    bgBridgeLock.unlock()
    return active
}

private fun keepDownloadsRunningInBackground() {
    if (!DownloadsRepository.hasRunningDownload()) return
    if (downloadsBackgroundTask != UIBackgroundTaskInvalid) return
    downloadsBackgroundTask = UIApplication.sharedApplication.beginBackgroundTaskWithName("WatchPartyDownloads") {
        // Keep nsurlsessiond-backed MP4 transfers running when screen locks; only requeue foreground-only transfers.
        if (!hasActiveBgBridgeTransfers()) {
            DownloadsRepository.requeueActiveDownloads()
        }
        endDownloadsBackgroundTask()
    }
}

private fun endDownloadsBackgroundTask() {
    val task = downloadsBackgroundTask
    if (task == UIBackgroundTaskInvalid) return
    downloadsBackgroundTask = UIBackgroundTaskInvalid
    UIApplication.sharedApplication.endBackgroundTask(task)
}

@OptIn(ExperimentalForeignApi::class)
internal actual object DownloadsPlatformDownloader {
    actual fun start(
        request: DownloadPlatformRequest,
        onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
        onSuccess: (localFileUri: String, totalBytes: Long?) -> Unit,
        onFailure: (message: String) -> Unit,
        onPaused: () -> Unit,
    ): DownloadsTaskHandle {
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.Default)
        val handle = IosDownloadsTaskHandle(job)

        scope.launch {
            val isArtwork = IosDownloadFilesLayout.isArtworkDownloadFile(request.destinationFileName)
            val stagingDir = downloadStagingDirectoryPath()
            val stagingKey = IosDownloadFilesLayout.stagingKeyFor(request.destinationFileName)
            val tempRelPath = "$stagingKey.part"
            val tempPath = "$stagingDir/$tempRelPath"
            val hlsPartsPath = "$stagingDir/$stagingKey.hls_parts"
            val mp4PartsRelDir = "$stagingKey.mp4_parts"
            val mp4PartsPath = "$stagingDir/$mp4PartsRelDir"
            val plannedExtension = request.destinationFileName.substringAfterLast('.', missingDelimiterValue = "mp4")

            try {
                if (!isArtwork) {
                    migrateLegacyPartialFilesIfNeeded(request.destinationFileName)
                }
                if (!isArtwork && HlsPlaylistParser.isHlsUrl(request.sourceUrl)) {
                    val hlsResult = downloadHlsParallelIos(
                        sourceUrl = request.sourceUrl,
                        sourceHeaders = request.sourceHeaders,
                        partsDir = hlsPartsPath,
                        tempPath = tempPath,
                        finalizeTempFile = { readyTempPath, defaultExtension ->
                            val finalized = finalizeVideoToFilesApp(
                                item = request.item,
                                tempPath = readyTempPath,
                                fallbackExtension = defaultExtension,
                            )
                            finalized.path to finalized.sizeBytes
                        },
                        onAttachCleanup = { cleanup -> handle.attachCleanup(cleanup) },
                        onProgress = onProgress,
                    )
                    val localFileUri = fileUriForPath(hlsResult.finalDestinationPath)
                    prepareSubtitlesSafely(request.item, localFileUri)
                    onSuccess(localFileUri, hlsResult.totalBytes)
                    return@launch
                }
                if (!isArtwork && isMultiRangeCandidateFile(request.destinationFileName) && fileSizeOrNull(tempPath) == null) {
                    val probe = probeByteRangeSupportIos(request)
                    if (probe.supportsRanges && probe.totalBytes != null) {
                        val blocks = computeDownloadWorkBlocks(probe.totalBytes)
                        if (blocks.size > 1) {
                            retainHostDownload(request.sourceUrl)
                            val multiResult = try {
                                downloadMp4MultiRangeIos(
                                    request = request,
                                    totalBytes = probe.totalBytes,
                                    blocks = blocks,
                                    partsRelDir = mp4PartsRelDir,
                                    partsDir = mp4PartsPath,
                                    tempPath = tempPath,
                                    fallbackExtension = plannedExtension,
                                    handle = handle,
                                    onProgress = onProgress,
                                )
                            } catch (_: RangesUnsupportedOnUrlException) {
                                // Only wipe segmented cache when the hoster actually rejects Range before any part succeeded.
                                removePathIfExists(mp4PartsPath)
                                null
                            } finally {
                                releaseHostDownload(request.sourceUrl)
                            }
                            if (multiResult != null) {
                                prepareSubtitlesSafely(request.item, multiResult.localFileUri)
                                onSuccess(multiResult.localFileUri, multiResult.sizeBytes)
                                return@launch
                            }
                        }
                    } else if (BackgroundDownloadBridge.host != null) {
                        val singleBgReady = downloadSingleViaBgHostIos(
                            request = request,
                            tempRelPath = tempRelPath,
                            expectedTotalBytes = probe.totalBytes,
                            handle = handle,
                            onProgress = onProgress,
                        )
                        if (singleBgReady) {
                            val finalized = finalizeVideoToFilesApp(
                                item = request.item,
                                tempPath = tempPath,
                                fallbackExtension = plannedExtension,
                            )
                            prepareSubtitlesSafely(request.item, finalized.localFileUri)
                            onSuccess(finalized.localFileUri, finalized.sizeBytes ?: probe.totalBytes)
                            return@launch
                        }
                    }
                }
                var resumeFromBytes = fileSizeOrNull(tempPath)?.coerceAtLeast(0L) ?: 0L

                var attemptedRangeRequest = resumeFromBytes > 0L
                var result = performDownloadRequest(
                    request = request,
                    rangeStart = if (attemptedRangeRequest) resumeFromBytes else null,
                    resumeFromBytes = resumeFromBytes,
                    tempPath = tempPath,
                    handle = handle,
                    onProgress = onProgress,
                )

                if (attemptedRangeRequest && result.statusCode == 416) {
                    removePathIfExists(tempPath)
                    resumeFromBytes = 0L
                    attemptedRangeRequest = false
                    result = performDownloadRequest(
                        request = request,
                        rangeStart = null,
                        resumeFromBytes = 0L,
                        tempPath = tempPath,
                        handle = handle,
                        onProgress = onProgress,
                    )
                }

                if (result.statusCode !in 200..299) {
                    error(runBlocking { getString(Res.string.network_request_failed_http, result.statusCode) })
                }

                val isPartialResume = attemptedRangeRequest && result.statusCode == 206 && resumeFromBytes > 0L
                val startingBytes = if (isPartialResume) resumeFromBytes else 0L
                val totalBytes = resolveTotalBytesFromHeaders(
                    startingBytes = startingBytes,
                    isPartialResume = isPartialResume,
                    contentRangeHeader = result.contentRange,
                    contentLength = result.contentLength,
                )

                val finalized = if (isArtwork) {
                    finalizeArtworkFile(
                        destinationFileName = request.destinationFileName,
                        tempPath = tempPath,
                    )
                } else {
                    finalizeVideoToFilesApp(
                        item = request.item,
                        tempPath = tempPath,
                        fallbackExtension = plannedExtension,
                    )
                }
                if (!isArtwork) {
                    prepareSubtitlesSafely(request.item, finalized.localFileUri)
                }
                onSuccess(finalized.localFileUri, totalBytes ?: finalized.sizeBytes)
            } catch (_: CancellationException) {
                handle.cancelNativeTask()
            } catch (error: Throwable) {
                onFailure(error.message ?: runBlocking { getString(Res.string.download_failed) })
            }
        }

        return handle
    }

    actual fun restoreItem(item: DownloadItem): DownloadItem {
        migrateArtworkFilesIfNeeded(item)
        if (item.status == DownloadStatus.Downloading) {
            migrateLegacyPartialFilesIfNeeded(item.fileName)
            return item.copy(status = DownloadStatus.Paused, errorMessage = null)
        }
        if (item.status != DownloadStatus.Completed) {
            migrateLegacyPartialFilesIfNeeded(item.fileName)
            return item
        }

        val existingPath = resolveExistingFilePath(item.localFileUri, item.fileName) ?: return item
        val currentExt = existingPath.substringAfterLast('.', missingDelimiterValue = "mp4")
        val detectedExt = IosDownloadFilesLayout.detectVideoContainerExtension(
            firstBytes = readHeadBytesIos(existingPath, 256),
            fallbackExtension = currentExt,
        )
        val targetRelPath = IosDownloadFilesLayout.buildFilesAppRelativePath(
            item = item,
            extensionOverride = detectedExt,
        )
        if (!IosDownloadFilesLayout.shouldMigrateCompletedDownload(existingPath, targetRelPath)) {
            BackgroundDownloadBridge.host?.setExcludedFromBackup(existingPath)
            migrateSubtitlesForVideoPath(oldVideoPath = existingPath, newVideoPath = existingPath)
            val rebasedUri = fileUriForPath(existingPath)
            return if (rebasedUri != item.localFileUri) item.copy(localFileUri = rebasedUri) else item
        }

        val targetPath = "${documentsDirectoryPath()}/$targetRelPath"
        ensureParentDirectoryForFilesApp(targetPath)
        if (!existingPath.equals(targetPath, ignoreCase = true)) {
            removePathIfExists(targetPath)
            val moved = NSFileManager.defaultManager.moveItemAtPath(
                srcPath = existingPath,
                toPath = targetPath,
                error = null,
            )
            if (!moved) {
                val rebasedUri = fileUriForPath(existingPath)
                return if (rebasedUri != item.localFileUri) item.copy(localFileUri = rebasedUri) else item
            }
        }
        BackgroundDownloadBridge.host?.setExcludedFromBackup(targetPath)
        migrateSubtitlesForVideoPath(oldVideoPath = existingPath, newVideoPath = targetPath)
        pruneEmptyParentDirsWithinDocuments(existingPath)
        return item.copy(localFileUri = fileUriForPath(targetPath))
    }

    actual fun onAllItemsRestored() {
        bgBridgeLock.lock()
        val alreadyRan = allProfilesLegacyMigrationDone
        allProfilesLegacyMigrationDone = true
        bgBridgeLock.unlock()
        if (alreadyRan) return

        val fm = NSFileManager.defaultManager
        val legacyDir = legacyDownloadsDirectoryPath()
        if (!fm.fileExistsAtPath(legacyDir)) return

        val activeProfileId = ProfileRepository.activeProfileId
        for (profileId in 1..MAX_PROFILES) {
            if (profileId == activeProfileId) continue
            val payload = DownloadsStorage.loadPayloadForProfile(profileId).orEmpty().trim()
            if (payload.isEmpty()) continue
            val decoded = DownloadsCodec.decodeItems(payload)
            if (decoded.isEmpty()) continue
            var changed = false
            val migrated = decoded.map { item ->
                val updated = if (item.status == DownloadStatus.Downloading) {
                    migrateArtworkFilesIfNeeded(item)
                    migrateLegacyPartialFilesIfNeeded(item.fileName)
                    item
                } else {
                    restoreItem(item)
                }
                if (updated != item) changed = true
                updated
            }
            if (changed) {
                DownloadsStorage.savePayloadForProfile(profileId, DownloadsCodec.encodeItems(migrated))
            }
        }
        cleanupOrphanedLegacyTechFiles()
    }

    actual fun removeFile(localFileUri: String?): Boolean {
        if (localFileUri.isNullOrBlank()) return false
        val path = resolveExistingFilePath(localFileUri, "")
            ?: localFileUri.toLocalPath()
            ?: return false
        val isArtwork = IosDownloadFilesLayout.isArtworkDownloadFile(path.substringAfterLast('/'))
        if (!isArtwork) {
            DownloadSubtitleStorage(fileUriForPath(path)).remove()
        }
        val removed = removePathIfExists(path)
        pruneEmptyParentDirsWithinDocuments(path)
        return removed
    }

    actual fun removePartialFile(destinationFileName: String): Boolean {
        val stagingDir = downloadStagingDirectoryPath()
        val stagingKey = IosDownloadFilesLayout.stagingKeyFor(destinationFileName)
        val stagingBase = "$stagingDir/$stagingKey"
        val partRemoved = removePathIfExists("$stagingBase.part")
        val hlsRemoved = removePathIfExists("$stagingBase.hls_parts")
        val mp4PartsRemoved = removePathIfExists("$stagingBase.mp4_parts")

        val legacyBase = "${legacyDownloadsDirectoryPath()}/$destinationFileName"
        removePathIfExists("$legacyBase.subtitles")
        val legacyPartRemoved = removePathIfExists("$legacyBase.part")
        val legacyHlsRemoved = removePathIfExists("$legacyBase.hls_parts")
        val legacyMp4Removed = removePathIfExists("$legacyBase.mp4_parts")
        pruneEmptyParentDirsWithinDocuments(legacyBase)
        return partRemoved && hlsRemoved && mp4PartsRemoved && legacyPartRemoved && legacyHlsRemoved && legacyMp4Removed
    }

    actual fun resolveLocalFileUri(localFileUri: String?, destinationFileName: String): String? {
        val existingPath = resolveExistingFilePath(localFileUri, destinationFileName) ?: return null
        return fileUriForPath(existingPath)
    }

    actual fun openDownloadsDirectory(): Boolean {
        val docsFileUrl = NSURL.fileURLWithPath(documentsDirectoryPath()).absoluteString ?: return false
        val sharedDocsUrlString = if (docsFileUrl.startsWith("file://")) {
            "shareddocuments://" + docsFileUrl.removePrefix("file://")
        } else {
            docsFileUrl
        }
        val targetUrl = NSURL.URLWithString(sharedDocsUrlString)
            ?: NSURL.fileURLWithPath(documentsDirectoryPath())
        UIApplication.sharedApplication.openURL(
            url = targetUrl,
            options = emptyMap<Any?, Any>(),
            completionHandler = null,
        )
        return true
    }
}

private class IosDownloadsTaskHandle(
    private val job: Job,
) : DownloadsTaskHandle {
    private var task: NSURLSessionTask? = null
    private var session: NSURLSession? = null
    private var cleanupCallback: (() -> Unit)? = null

    fun attach(task: NSURLSessionTask, session: NSURLSession) {
        this.task = task
        this.session = session
    }

    fun attachCleanup(cleanup: () -> Unit) {
        this.cleanupCallback = cleanup
    }

    override fun cancel() {
        cancelNativeTask()
        job.cancel()
    }

    fun cancelNativeTask() {
        cleanupCallback?.invoke()
        cleanupCallback = null
        task?.cancel()
        session?.invalidateAndCancel()
        task = null
        session = null
    }
}

private data class IosDownloadResult(
    val statusCode: Int,
    val contentRange: String?,
    val contentLength: Long?,
)

@OptIn(ExperimentalForeignApi::class)
private class IosDownloadDelegate(
    private val attemptedRangeRequest: Boolean,
    private val resumeFromBytes: Long,
    private val tempPath: String,
    private val onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
) : NSObject(), NSURLSessionDataDelegateProtocol {
    private val completion = CompletableDeferred<IosDownloadResult>()
    private var result: IosDownloadResult? = null
    private var fileError: Throwable? = null
    private var outputFile: CPointer<FILE>? = null
    private var startingBytesForResponse = 0L
    private var bytesWrittenForResponse = 0L
    private var totalBytesForResponse: Long? = null
    private var lastProgressBytes = -1L
    private var lastProgressTimestampSeconds = 0.0

    suspend fun awaitCompletion(): IosDownloadResult = completion.await()

    override fun URLSession(
        session: NSURLSession,
        dataTask: NSURLSessionDataTask,
        didReceiveResponse: NSURLResponse,
        completionHandler: (Long) -> Unit,
    ) {
        val httpResponse = didReceiveResponse as? NSHTTPURLResponse
        val statusCode = httpResponse?.statusCode?.toInt() ?: 200
        val nextResult = IosDownloadResult(
            statusCode = statusCode,
            contentRange = httpResponse?.valueForHTTPHeaderField("Content-Range"),
            contentLength = httpResponse
                ?.valueForHTTPHeaderField("Content-Length")
                ?.toLongOrNull()
                ?.takeIf { it > 0L },
        )
        result = nextResult

        if (statusCode in 200..299) {
            val isPartialResume = attemptedRangeRequest && statusCode == 206 && resumeFromBytes > 0L
            startingBytesForResponse = if (isPartialResume) resumeFromBytes else 0L
            bytesWrittenForResponse = 0L
            totalBytesForResponse = resolveTotalBytesFromHeaders(
                startingBytes = startingBytesForResponse,
                isPartialResume = isPartialResume,
                contentRangeHeader = nextResult.contentRange,
                contentLength = nextResult.contentLength,
            )

            outputFile = fopen(tempPath, if (isPartialResume) "ab" else "wb") ?: run {
                fileError = IllegalStateException(runBlocking { getString(Res.string.downloads_error_open_partial_file_failed) })
                null
            }

            reportProgress(startingBytesForResponse, totalBytesForResponse)
        }

        completionHandler(1L)
    }

    override fun URLSession(
        session: NSURLSession,
        dataTask: NSURLSessionDataTask,
        didReceiveData: NSData,
    ) {
        if (fileError != null) return

        val file = outputFile ?: run {
            fileError = IllegalStateException(runBlocking { getString(Res.string.downloads_error_partial_file_not_open) })
            return
        }

        val bytesToWrite = didReceiveData.length.toLong()
        val wrote = fwrite(
            didReceiveData.bytes,
            1.convert(),
            bytesToWrite.convert(),
            file,
        ).toLong()
        if (wrote != bytesToWrite) {
            fileError = IllegalStateException(runBlocking { getString(Res.string.downloads_error_write_partial_file_failed) })
            return
        }

        bytesWrittenForResponse += bytesToWrite
        reportProgress(
            downloadedBytes = startingBytesForResponse + bytesWrittenForResponse,
            totalBytes = totalBytesForResponse,
        )
    }

    override fun URLSession(
        session: NSURLSession,
        task: NSURLSessionTask,
        didCompleteWithError: NSError?,
    ) {
        closeOutputFile()

        if (didCompleteWithError != null) {
            completion.completeExceptionally(
                IllegalStateException(didCompleteWithError.localizedDescription),
            )
            return
        }

        val error = fileError
        if (error != null) {
            completion.completeExceptionally(error)
            return
        }

        completion.complete(result ?: task.response.toDownloadResult())
    }

    override fun URLSessionDidFinishEventsForBackgroundURLSession(session: NSURLSession) {
        val identifier = session.configuration.identifier ?: return
        backgroundSessionCompletionHandlers.remove(identifier)?.invoke()
    }

    private fun closeOutputFile() {
        outputFile?.let { file ->
            fflush(file)
            fclose(file)
        }
        outputFile = null
    }

    private fun reportProgress(
        downloadedBytes: Long,
        totalBytes: Long?,
    ) {
        val normalizedDownloadedBytes = downloadedBytes.coerceAtLeast(0L)
        val now = NSDate().timeIntervalSince1970
        val byteDelta = normalizedDownloadedBytes - lastProgressBytes
        val timeDelta = now - lastProgressTimestampSeconds
        val reachedEnd = totalBytes != null && normalizedDownloadedBytes >= totalBytes

        if (
            lastProgressBytes >= 0L &&
            !reachedEnd &&
            byteDelta < PROGRESS_MIN_BYTE_DELTA &&
            timeDelta < PROGRESS_MIN_INTERVAL_SECONDS
        ) {
            return
        }

        lastProgressBytes = normalizedDownloadedBytes
        lastProgressTimestampSeconds = now
        onProgress(normalizedDownloadedBytes, totalBytes)
    }
}

private fun NSURLResponse?.toDownloadResult(): IosDownloadResult {
    val httpResponse = this as? NSHTTPURLResponse
    return IosDownloadResult(
        statusCode = httpResponse?.statusCode?.toInt() ?: 200,
        contentRange = httpResponse?.valueForHTTPHeaderField("Content-Range"),
        contentLength = httpResponse
            ?.valueForHTTPHeaderField("Content-Length")
            ?.toLongOrNull()
            ?.takeIf { it > 0L },
    )
}

private data class IosFinalizedFile(
    val path: String,
    val localFileUri: String,
    val sizeBytes: Long?,
)

@OptIn(ExperimentalForeignApi::class)
private fun documentsDirectoryPath(): String {
    val root = NSHomeDirectory().trimEnd('/')
    val path = "$root/Documents"
    NSFileManager.defaultManager.createDirectoryAtPath(
        path = path,
        withIntermediateDirectories = true,
        attributes = null,
        error = null,
    )
    return path
}

private fun legacyDownloadsDirectoryPath(): String =
    "${documentsDirectoryPath()}/${IosDownloadFilesLayout.LEGACY_NUVIO_DOWNLOADS_FOLDER}"

@OptIn(ExperimentalForeignApi::class)
private fun appSupportDownloadsRootPath(): String {
    val root = NSHomeDirectory().trimEnd('/')
    val path = "$root/Library/Application Support/${IosDownloadFilesLayout.APP_SUPPORT_ROOT_NAME}"
    NSFileManager.defaultManager.createDirectoryAtPath(
        path = path,
        withIntermediateDirectories = true,
        attributes = null,
        error = null,
    )
    BackgroundDownloadBridge.host?.setExcludedFromBackup(path)
    return path
}

@OptIn(ExperimentalForeignApi::class)
private fun downloadArtworkDirectoryPath(): String {
    val path = "${appSupportDownloadsRootPath()}/${IosDownloadFilesLayout.ARTWORK_SUBDIR}"
    NSFileManager.defaultManager.createDirectoryAtPath(
        path = path,
        withIntermediateDirectories = true,
        attributes = null,
        error = null,
    )
    return path
}

@OptIn(ExperimentalForeignApi::class)
private fun downloadStagingDirectoryPath(): String {
    val path = "${appSupportDownloadsRootPath()}/${IosDownloadFilesLayout.STAGING_SUBDIR}"
    NSFileManager.defaultManager.createDirectoryAtPath(
        path = path,
        withIntermediateDirectories = true,
        attributes = null,
        error = null,
    )
    return path
}

@OptIn(ExperimentalForeignApi::class)
private fun fileUriForPath(path: String): String =
    NSURL.fileURLWithPath(path).absoluteString ?: "file://$path"

@OptIn(ExperimentalForeignApi::class)
private fun ensureParentDirectoryForFilesApp(filePath: String) {
    val parent = filePath.substringBeforeLast('/', "")
    if (parent.isBlank()) return
    NSFileManager.defaultManager.createDirectoryAtPath(
        path = parent,
        withIntermediateDirectories = true,
        attributes = null,
        error = null,
    )
    // Mark every created folder inside Documents/ as excluded from iCloud Backup while staying visible in Files.
    val docsRoot = documentsDirectoryPath().trimEnd('/')
    var dir = parent.trimEnd('/')
    while (dir.length > docsRoot.length && dir.startsWith("$docsRoot/")) {
        BackgroundDownloadBridge.host?.setExcludedFromBackup(dir)
        dir = dir.substringBeforeLast('/', "")
    }
}

@OptIn(ExperimentalForeignApi::class)
private fun finalizeVideoToFilesApp(
    item: DownloadItem,
    tempPath: String,
    fallbackExtension: String,
): IosFinalizedFile {
    val detectedExt = IosDownloadFilesLayout.detectVideoContainerExtension(
        firstBytes = readHeadBytesIos(tempPath, 256),
        fallbackExtension = fallbackExtension,
    )
    val relPath = IosDownloadFilesLayout.buildFilesAppRelativePath(
        item = item,
        extensionOverride = detectedExt,
    )
    val destinationPath = "${documentsDirectoryPath()}/$relPath"
    ensureParentDirectoryForFilesApp(destinationPath)
    removePathIfExists(destinationPath)
    val moved = NSFileManager.defaultManager.moveItemAtPath(
        srcPath = tempPath,
        toPath = destinationPath,
        error = null,
    )
    if (!moved) {
        error(runBlocking { getString(Res.string.downloads_error_finalize_file_failed) })
    }
    BackgroundDownloadBridge.host?.setExcludedFromBackup(destinationPath)
    return IosFinalizedFile(
        path = destinationPath,
        localFileUri = fileUriForPath(destinationPath),
        sizeBytes = fileSizeOrNull(destinationPath),
    )
}

@OptIn(ExperimentalForeignApi::class)
private fun finalizeArtworkFile(
    destinationFileName: String,
    tempPath: String,
): IosFinalizedFile {
    val destinationPath = "${downloadArtworkDirectoryPath()}/$destinationFileName"
    removePathIfExists(destinationPath)
    val moved = NSFileManager.defaultManager.moveItemAtPath(
        srcPath = tempPath,
        toPath = destinationPath,
        error = null,
    )
    if (!moved) {
        error(runBlocking { getString(Res.string.downloads_error_finalize_file_failed) })
    }
    BackgroundDownloadBridge.host?.setExcludedFromBackup(destinationPath)
    return IosFinalizedFile(
        path = destinationPath,
        localFileUri = fileUriForPath(destinationPath),
        sizeBytes = fileSizeOrNull(destinationPath),
    )
}

private suspend fun prepareSubtitlesSafely(item: DownloadItem, localVideoUri: String) {
    try {
        DownloadSubtitles.prepare(item, localVideoUri)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Throwable) {
        // Keep the finished video playable even if fetching subtitles fails.
    }
}

@OptIn(ExperimentalForeignApi::class)
private fun resolveExistingFilePath(localFileUri: String?, destinationFileName: String): String? {
    val fm = NSFileManager.defaultManager
    val directPath = localFileUri?.toLocalPath()
    if (directPath != null && fm.fileExistsAtPath(directPath)) {
        return directPath
    }
    if (directPath != null) {
        IosDownloadFilesLayout.extractDocumentsRelativePath(directPath)?.let { rel ->
            val rebased = "${documentsDirectoryPath()}/$rel"
            if (fm.fileExistsAtPath(rebased)) return rebased
        }
        IosDownloadFilesLayout.extractAppSupportRelativePath(directPath)?.let { rel ->
            val rebased = "${appSupportDownloadsRootPath()}/$rel"
            if (fm.fileExistsAtPath(rebased)) return rebased
        }
    }

    val fileName = destinationFileName.trim().takeIf { it.isNotBlank() }
        ?: directPath?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
        ?: return null
    if (IosDownloadFilesLayout.isArtworkDownloadFile(fileName)) {
        val artworkPath = "${downloadArtworkDirectoryPath()}/$fileName"
        if (fm.fileExistsAtPath(artworkPath)) return artworkPath
    }
    val legacyPath = "${legacyDownloadsDirectoryPath()}/$fileName"
    if (fm.fileExistsAtPath(legacyPath)) return legacyPath
    val docsDirectPath = "${documentsDirectoryPath()}/$fileName"
    if (fm.fileExistsAtPath(docsDirectPath)) return docsDirectPath
    return null
}

@OptIn(ExperimentalForeignApi::class)
private fun migrateArtworkFilesIfNeeded(item: DownloadItem) {
    val fm = NSFileManager.defaultManager
    val legacyDir = legacyDownloadsDirectoryPath()
    if (!fm.fileExistsAtPath(legacyDir)) return
    val names = listOfNotNull(
        item.posterFileName,
        item.thumbnailFileName,
        item.logoFileName,
        item.backgroundFileName,
    ).distinct()
    for (name in names) {
        if (name.isBlank() || '/' in name) continue
        val oldPath = "$legacyDir/$name"
        if (!fm.fileExistsAtPath(oldPath)) continue
        val newPath = "${downloadArtworkDirectoryPath()}/$name"
        if (fm.fileExistsAtPath(newPath)) {
            removePathIfExists(oldPath)
        } else {
            fm.moveItemAtPath(srcPath = oldPath, toPath = newPath, error = null)
        }
        removePathIfExists("$oldPath.subtitles")
        pruneEmptyParentDirsWithinDocuments(oldPath)
    }
}

@OptIn(ExperimentalForeignApi::class)
private fun migrateLegacyPartialFilesIfNeeded(destinationFileName: String) {
    if (destinationFileName.isBlank()) return
    val fm = NSFileManager.defaultManager
    val legacyDir = legacyDownloadsDirectoryPath()
    if (!fm.fileExistsAtPath(legacyDir)) return
    val stagingDir = downloadStagingDirectoryPath()
    val stagingKey = IosDownloadFilesLayout.stagingKeyFor(destinationFileName)
    val pairs = listOf(
        "$legacyDir/$destinationFileName.part" to "$stagingDir/$stagingKey.part",
        "$legacyDir/$destinationFileName.hls_parts" to "$stagingDir/$stagingKey.hls_parts",
        "$legacyDir/$destinationFileName.mp4_parts" to "$stagingDir/$stagingKey.mp4_parts",
    )
    for ((oldPath, newPath) in pairs) {
        if (!fm.fileExistsAtPath(oldPath)) continue
        if (fm.fileExistsAtPath(newPath)) {
            removePathIfExists(oldPath)
        } else {
            fm.moveItemAtPath(srcPath = oldPath, toPath = newPath, error = null)
        }
        pruneEmptyParentDirsWithinDocuments(oldPath)
    }
}

@OptIn(ExperimentalForeignApi::class)
private fun migrateSubtitlesForVideoPath(oldVideoPath: String, newVideoPath: String) {
    val fm = NSFileManager.defaultManager
    val targetDir = iosSubtitleStorageDirectoryForVideoPath(newVideoPath)
    val candidates = listOf(
        "$oldVideoPath.subtitles",
        iosSubtitleStorageDirectoryForVideoPath(oldVideoPath),
    ).distinct().filter { it != targetDir }
    for (srcDir in candidates) {
        if (!fm.fileExistsAtPath(srcDir)) continue
        if (fm.fileExistsAtPath(targetDir)) {
            removePathIfExists(srcDir)
        } else {
            val parent = targetDir.substringBeforeLast('/', "")
            if (parent.isNotBlank()) {
                fm.createDirectoryAtPath(
                    path = parent,
                    withIntermediateDirectories = true,
                    attributes = null,
                    error = null,
                )
            }
            fm.moveItemAtPath(srcPath = srcDir, toPath = targetDir, error = null)
            BackgroundDownloadBridge.host?.setExcludedFromBackup(targetDir)
        }
    }
}

@OptIn(ExperimentalForeignApi::class)
private fun cleanupOrphanedLegacyTechFiles() {
    val fm = NSFileManager.defaultManager
    val legacyDir = legacyDownloadsDirectoryPath()
    if (!fm.fileExistsAtPath(legacyDir)) return
    val entries = fm.contentsOfDirectoryAtPath(legacyDir, error = null) ?: return
    for (raw in entries) {
        val name = raw as? String ?: continue
        if (name.isBlank() || name == "." || name == "..") continue
        val oldPath = "$legacyDir/$name"
        when {
            IosDownloadFilesLayout.isArtworkDownloadFile(name) -> {
                val newPath = "${downloadArtworkDirectoryPath()}/$name"
                if (fm.fileExistsAtPath(newPath)) {
                    removePathIfExists(oldPath)
                } else {
                    fm.moveItemAtPath(srcPath = oldPath, toPath = newPath, error = null)
                }
            }
            name.endsWith(".part") || name.endsWith(".hls_parts") || name.endsWith(".mp4_parts") -> {
                val baseName = name.substringBeforeLast('.')
                val suffix = name.substringAfterLast('.')
                val stagingKey = IosDownloadFilesLayout.stagingKeyFor(baseName)
                val newPath = "${downloadStagingDirectoryPath()}/$stagingKey.$suffix"
                if (fm.fileExistsAtPath(newPath)) {
                    removePathIfExists(oldPath)
                } else {
                    fm.moveItemAtPath(srcPath = oldPath, toPath = newPath, error = null)
                }
            }
            name.endsWith(".subtitles") -> {
                val videoSibling = "$legacyDir/${name.removeSuffix(".subtitles")}"
                if (!fm.fileExistsAtPath(videoSibling)) {
                    removePathIfExists(oldPath)
                }
            }
        }
    }
    rmdir(legacyDir)
}

@OptIn(ExperimentalForeignApi::class)
private fun pruneEmptyParentDirsWithinDocuments(filePath: String) {
    val docsRoot = documentsDirectoryPath().trimEnd('/')
    var current = filePath.trimEnd('/').substringBeforeLast('/', "")
    while (current.length > docsRoot.length && current.startsWith("$docsRoot/")) {
        if (rmdir(current) != 0) break
        current = current.substringBeforeLast('/', "")
    }
}

@OptIn(ExperimentalForeignApi::class)
private fun readHeadBytesIos(path: String, maxBytes: Int): ByteArray {
    if (maxBytes <= 0) return ByteArray(0)
    val file = fopen(path, "rb") ?: return ByteArray(0)
    return try {
        val buf = ByteArray(maxBytes)
        val read = buf.usePinned { pinned ->
            fread(pinned.addressOf(0), 1.convert(), maxBytes.convert(), file).toInt()
        }
        if (read <= 0) ByteArray(0) else buf.copyOf(read)
    } finally {
        fclose(file)
    }
}

@OptIn(ExperimentalForeignApi::class)
private fun removePathIfExists(path: String): Boolean {
    if (!NSFileManager.defaultManager.fileExistsAtPath(path)) return true
    return NSFileManager.defaultManager.removeItemAtPath(path, null)
}

@OptIn(ExperimentalForeignApi::class)
private suspend fun performDownloadRequest(
    request: DownloadPlatformRequest,
    rangeStart: Long?,
    resumeFromBytes: Long,
    tempPath: String,
    handle: IosDownloadsTaskHandle,
    onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
): IosDownloadResult {
    val url = NSURL(string = request.sourceUrl)
    val nativeRequest = NSMutableURLRequest(
        uRL = url,
        cachePolicy = NSURLRequestReloadIgnoringLocalCacheData,
        timeoutInterval = DOWNLOAD_REQUEST_TIMEOUT_SECONDS,
    )
    nativeRequest.setHTTPMethod("GET")
    nativeRequest.setAllowsCellularAccess(true)
    nativeRequest.setAllowsExpensiveNetworkAccess(true)
    nativeRequest.setAllowsConstrainedNetworkAccess(true)
    request.sourceHeaders.forEach { (key, value) ->
        nativeRequest.setValue(value, forHTTPHeaderField = key)
    }
    if (rangeStart != null && rangeStart > 0L) {
        nativeRequest.setValue("bytes=$rangeStart-", forHTTPHeaderField = "Range")
    }

    val delegate = IosDownloadDelegate(
        attemptedRangeRequest = rangeStart != null && rangeStart > 0L,
        resumeFromBytes = resumeFromBytes,
        tempPath = tempPath,
        onProgress = onProgress,
    )
    val configuration = NSURLSessionConfiguration.defaultSessionConfiguration().apply {
        timeoutIntervalForRequest = DOWNLOAD_REQUEST_TIMEOUT_SECONDS
        timeoutIntervalForResource = DOWNLOAD_RESOURCE_TIMEOUT_SECONDS
        waitsForConnectivity = true
        allowsCellularAccess = true
        allowsExpensiveNetworkAccess = true
        allowsConstrainedNetworkAccess = true
    }
    val session = NSURLSession.sessionWithConfiguration(
        configuration = configuration,
        delegate = delegate,
        delegateQueue = NSOperationQueue().apply {
            maxConcurrentOperationCount = 1
        },
    )
    val task = session.dataTaskWithRequest(nativeRequest)

    handle.attach(task, session)
    onProgress(resumeFromBytes.coerceAtLeast(0L), null)
    task.resume()

    return try {
        delegate.awaitCompletion()
    } finally {
        session.finishTasksAndInvalidate()
    }
}

@OptIn(ExperimentalForeignApi::class)
private fun fileSizeOrNull(path: String): Long? {
    val attrs = NSFileManager.defaultManager.attributesOfItemAtPath(path, error = null)
    val value = attrs?.get("NSFileSize")
    return when (value) {
        is Long -> value
        is Number -> value.toLong()
        else -> null
    }
}

private fun String.toLocalPath(): String? {
    val value = trim()
    if (value.startsWith("file:")) {
        return NSURL.URLWithString(value)?.path ?: value.removePrefix("file://")
    }
    return value.takeIf { it.isNotBlank() }
}

private typealias RefusalException = RangeRefusalException

private class IosNsCoordinatorLock : RangeCoordinatorLock {
    private val nsLock = NSLock()
    override fun lock() = nsLock.lock()
    override fun unlock() = nsLock.unlock()
}

private fun createIosRangeCoordinator(
    requestUrl: String,
    initialRanges: List<DownloadByteRange>,
    initiallyCompletedCount: Int,
): RangeWorkCoordinator = RangeWorkCoordinator(
    lock = IosNsCoordinatorLock(),
    hostConcurrencyLimit = { currentHostConcurrencyLimit(requestUrl) },
    nowSeconds = { NSDate().timeIntervalSince1970 },
    initialRanges = initialRanges,
    initiallyCompletedCount = initiallyCompletedCount,
)

@OptIn(ExperimentalForeignApi::class)
private suspend fun probeByteRangeSupportIos(
    request: DownloadPlatformRequest,
): ByteRangeProbeResult {
    // Try HEAD first (0 body bytes), fall back to 1-byte Range GET if HEAD is blocked or omits Accept-Ranges.
    val headResult = runCatching { executeIosProbe(request, method = "HEAD", rangeHeader = null) }.getOrNull()
    if (headResult != null && headResult.statusCode in 200..299) {
        val evaluated = evaluateByteRangeProbe(
            statusCode = headResult.statusCode,
            acceptRangesHeader = headResult.acceptRanges,
            contentRangeHeader = headResult.contentRange,
            contentLength = headResult.contentLength,
        )
        if (evaluated.supportsRanges || headResult.acceptRanges?.lowercase() == "none" ||
            (evaluated.totalBytes != null && evaluated.totalBytes < DOWNLOAD_MIN_MULTI_RANGE_BYTES)
        ) {
            return evaluated
        }
    }

    val rangeGetResult = runCatching {
        executeIosProbe(request, method = "GET", rangeHeader = "bytes=0-0")
    }.getOrNull() ?: return ByteRangeProbeResult(supportsRanges = false, totalBytes = headResult?.contentLength)

    return evaluateByteRangeProbe(
        statusCode = rangeGetResult.statusCode,
        acceptRangesHeader = rangeGetResult.acceptRanges,
        contentRangeHeader = rangeGetResult.contentRange,
        contentLength = rangeGetResult.contentLength,
    )
}

private data class IosProbeHttpMeta(
    val statusCode: Int,
    val acceptRanges: String?,
    val contentRange: String?,
    val contentLength: Long?,
)

@OptIn(ExperimentalForeignApi::class)
private suspend fun executeIosProbe(
    request: DownloadPlatformRequest,
    method: String,
    rangeHeader: String?,
): IosProbeHttpMeta {
    val nsUrl = NSURL(string = request.sourceUrl)
    val nativeRequest = NSMutableURLRequest(
        uRL = nsUrl,
        cachePolicy = NSURLRequestReloadIgnoringLocalCacheData,
        timeoutInterval = 8.0,
    )
    nativeRequest.setHTTPMethod(method)
    nativeRequest.setAllowsCellularAccess(true)
    nativeRequest.setAllowsExpensiveNetworkAccess(true)
    nativeRequest.setAllowsConstrainedNetworkAccess(true)
    request.sourceHeaders.forEach { (key, value) ->
        if (key.isNotBlank() && value.isNotBlank() && !key.equals("Range", ignoreCase = true)) {
            nativeRequest.setValue(value, forHTTPHeaderField = key)
        }
    }
    if (!rangeHeader.isNullOrBlank()) {
        nativeRequest.setValue(rangeHeader, forHTTPHeaderField = "Range")
    }

    val delegate = IosProbeDelegate()
    val configuration = NSURLSessionConfiguration.defaultSessionConfiguration().apply {
        timeoutIntervalForRequest = 8.0
        timeoutIntervalForResource = 10.0
        allowsCellularAccess = true
        allowsExpensiveNetworkAccess = true
        allowsConstrainedNetworkAccess = true
    }
    val session = NSURLSession.sessionWithConfiguration(
        configuration = configuration,
        delegate = delegate,
        delegateQueue = NSOperationQueue().apply { maxConcurrentOperationCount = 1 },
    )
    val task = session.dataTaskWithRequest(nativeRequest)
    task.resume()
    return try {
        delegate.awaitMeta()
    } finally {
        task.cancel()
        session.invalidateAndCancel()
    }
}

private class IosProbeDelegate : NSObject(), NSURLSessionDataDelegateProtocol {
    private val completion = CompletableDeferred<IosProbeHttpMeta>()

    suspend fun awaitMeta(): IosProbeHttpMeta = completion.await()

    override fun URLSession(
        session: NSURLSession,
        dataTask: NSURLSessionDataTask,
        didReceiveResponse: NSURLResponse,
        completionHandler: (Long) -> Unit,
    ) {
        val http = didReceiveResponse as? NSHTTPURLResponse
        val meta = IosProbeHttpMeta(
            statusCode = http?.statusCode?.toInt() ?: 200,
            acceptRanges = http?.valueForHTTPHeaderField("Accept-Ranges"),
            contentRange = http?.valueForHTTPHeaderField("Content-Range"),
            contentLength = http?.valueForHTTPHeaderField("Content-Length")?.toLongOrNull()?.takeIf { it > 0L },
        )
        completion.complete(meta)
        completionHandler(0L)
    }

    override fun URLSession(
        session: NSURLSession,
        task: NSURLSessionTask,
        didCompleteWithError: NSError?,
    ) {
        if (!completion.isCompleted) {
            if (didCompleteWithError != null) {
                completion.completeExceptionally(IllegalStateException(didCompleteWithError.localizedDescription))
            } else {
                completion.completeExceptionally(IllegalStateException("Probe ended without HTTP response"))
            }
        }
    }
}

@OptIn(ExperimentalForeignApi::class)
private suspend fun downloadMp4MultiRangeIos(
    request: DownloadPlatformRequest,
    totalBytes: Long,
    blocks: List<DownloadByteRange>,
    partsRelDir: String,
    partsDir: String,
    tempPath: String,
    fallbackExtension: String,
    handle: IosDownloadsTaskHandle,
    onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
): IosFinalizedFile? = coroutineScope {
    val fm = NSFileManager.defaultManager
    val metaPath = "$partsDir/meta.txt"
    val existingTotal = readSmallTextIos(metaPath)?.trim()?.toLongOrNull()
    if (existingTotal != null && existingTotal != totalBytes) {
        removePathIfExists(partsDir)
    }
    fm.createDirectoryAtPath(
        path = partsDir,
        withIntermediateDirectories = true,
        attributes = null,
        error = null,
    )
    writeSmallTextIos(metaPath, "$totalBytes\n")

    val chunkBytes = LongArray(blocks.size)
    val pendingRanges = ArrayList<DownloadByteRange>(blocks.size)
    var completedAlready = 0
    for (range in blocks) {
        val partPath = "$partsDir/part_${range.index}.bin"
        val existingSize = fileSizeOrNull(partPath)?.coerceAtLeast(0L) ?: 0L
        if (existingSize == range.length) {
            chunkBytes[range.index] = existingSize
            completedAlready += 1
        } else if (existingSize > range.length) {
            removePathIfExists(partPath)
            chunkBytes[range.index] = 0L
            pendingRanges += range
        } else {
            chunkBytes[range.index] = existingSize
            pendingRanges += range
        }
    }

    val progressLock = NSLock()
    var lastReportTs = 0.0
    var lastReportBytes = -1L
    fun reportCombinedProgress(force: Boolean) {
        progressLock.lock()
        var sum = 0L
        for (value in chunkBytes) sum += value
        val now = NSDate().timeIntervalSince1970
        val shouldEmit = force || (sum >= totalBytes) ||
            ((now - lastReportTs >= PROGRESS_MIN_INTERVAL_SECONDS) && (sum - lastReportBytes >= 256L * 1024L))
        if (shouldEmit) {
            lastReportTs = now
            lastReportBytes = sum
        }
        progressLock.unlock()
        if (shouldEmit) {
            onProgress(sum.coerceAtMost(totalBytes), totalBytes)
        }
    }
    reportCombinedProgress(force = true)

    val coordinator = createIosRangeCoordinator(
        requestUrl = request.sourceUrl,
        initialRanges = pendingRanges,
        initiallyCompletedCount = completedAlready,
    )
    val initialConcurrency = currentHostConcurrencyLimit(request.sourceUrl).coerceAtMost(pendingRanges.size.coerceAtLeast(1))
    val bgHost = BackgroundDownloadBridge.host
    if (bgHost != null && pendingRanges.isNotEmpty()) {
        retainBgBridgeTransfer()
        val activeIdsLock = NSLock()
        val activeTransferIds = HashSet<String>()
        handle.attachCleanup {
            activeIdsLock.lock()
            val ids = activeTransferIds.toList()
            activeIdsLock.unlock()
            ids.forEach { id -> bgHost.cancelTransfer(id) }
        }
        try {
            (0 until initialConcurrency).map {
                async(Dispatchers.Default) {
                    if (!coordinator.registerWorker()) return@async
                    var retired = false
                    try {
                        while (true) {
                            ensureActive()
                            val block = coordinator.takeNextOrWait()
                            if (block == null) {
                                retired = true
                                break
                            }
                            val relPath = "$partsRelDir/part_${block.index}.bin"
                            val partPath = "$partsDir/part_${block.index}.bin"
                            val existing = fileSizeOrNull(partPath)?.coerceAtLeast(0L) ?: 0L
                            if (existing >= block.length) {
                                coordinator.markSuccess()
                                continue
                            }
                            if (existing > 0L) removePathIfExists(partPath)

                            val transferId = "${request.item.id}_blk_${block.index}"
                            var lastErr: Throwable? = null
                            var completedBlock = false
                            var workerRetired = false
                            for (attempt in 0 until 3) {
                                ensureActive()
                                try {
                                    val headers = HashMap<String, String>()
                                    request.sourceHeaders.forEach { (k, v) ->
                                        if (k.isNotBlank() && v.isNotBlank() && !k.equals("Range", ignoreCase = true)) {
                                            headers[k] = v
                                        }
                                    }
                                    headers["Range"] = "bytes=${block.start}-${block.endInclusive}"
                                    activeIdsLock.lock()
                                    activeTransferIds += transferId
                                    activeIdsLock.unlock()
                                    try {
                                        awaitSwiftBgTransfer(
                                            host = bgHost,
                                            transferId = transferId,
                                            url = request.sourceUrl,
                                            headers = headers,
                                            relativeDestinationPath = relPath,
                                            expectedBytes = block.length,
                                            onProgress = { written ->
                                                progressLock.lock()
                                                chunkBytes[block.index] = written
                                                progressLock.unlock()
                                                reportCombinedProgress(force = false)
                                            },
                                        )
                                    } finally {
                                        activeIdsLock.lock()
                                        activeTransferIds -= transferId
                                        activeIdsLock.unlock()
                                    }
                                    progressLock.lock()
                                    chunkBytes[block.index] = block.length
                                    progressLock.unlock()
                                    reportCombinedProgress(force = false)
                                    coordinator.markSuccess()
                                    completedBlock = true
                                    break
                                } catch (refusal: RefusalException) {
                                    removePathIfExists(partPath)
                                    progressLock.lock()
                                    chunkBytes[block.index] = 0L
                                    progressLock.unlock()
                                    val shouldRetire = coordinator.noteRefusalAndShouldRetire(
                                        block = block,
                                        statusCode = refusal.statusCode,
                                        retryAfterSeconds = refusal.retryAfterSeconds,
                                    )
                                    if (shouldRetire) {
                                        retired = true
                                        workerRetired = true
                                    }
                                    completedBlock = true
                                    break
                                } catch (cancelled: CancellationException) {
                                    bgHost.cancelTransfer(transferId)
                                    throw cancelled
                                } catch (err: Throwable) {
                                    lastErr = err
                                    removePathIfExists(partPath)
                                    progressLock.lock()
                                    chunkBytes[block.index] = 0L
                                    progressLock.unlock()
                                    if (attempt < 2) delay(400L * (attempt + 1))
                                }
                            }
                            if (workerRetired) break
                            if (!completedBlock) {
                                throw lastErr ?: IllegalStateException(runBlocking { getString(Res.string.download_failed) })
                            }
                        }
                    } finally {
                        if (!retired) coordinator.unregisterWorker()
                    }
                }
            }.awaitAll()
        } finally {
            handle.attachCleanup { }
            releaseBgBridgeTransfer()
        }
    } else if (pendingRanges.isNotEmpty()) {
        val configuration = NSURLSessionConfiguration.defaultSessionConfiguration().apply {
            timeoutIntervalForRequest = DOWNLOAD_REQUEST_TIMEOUT_SECONDS
            timeoutIntervalForResource = DOWNLOAD_RESOURCE_TIMEOUT_SECONDS
            waitsForConnectivity = true
            allowsCellularAccess = true
            allowsExpensiveNetworkAccess = true
            allowsConstrainedNetworkAccess = true
            HTTPMaximumConnectionsPerHost = (initialConcurrency * 2).convert()
        }
        val delegate = IosMultiRangeSessionDelegate(
            onBytes = { index, totalChunkBytes ->
                progressLock.lock()
                chunkBytes[index] = totalChunkBytes
                progressLock.unlock()
                reportCombinedProgress(force = false)
            },
        )
        val session = NSURLSession.sessionWithConfiguration(
            configuration = configuration,
            delegate = delegate,
            delegateQueue = NSOperationQueue().apply { maxConcurrentOperationCount = 1 },
        )
        handle.attachCleanup {
            delegate.cancelAll()
            session.invalidateAndCancel()
        }

        try {
            (0 until initialConcurrency).map {
                async(Dispatchers.Default) {
                    if (!coordinator.registerWorker()) return@async
                    var retired = false
                    try {
                        while (true) {
                            ensureActive()
                            val block = coordinator.takeNextOrWait()
                            if (block == null) {
                                retired = true
                                break
                            }
                            try {
                                downloadOneRangeChunkWithRetryIos(
                                    session = session,
                                    delegate = delegate,
                                    request = request,
                                    range = block,
                                    partPath = "$partsDir/part_${block.index}.bin",
                                )
                                coordinator.markSuccess()
                            } catch (refusal: RefusalException) {
                                val shouldRetire = coordinator.noteRefusalAndShouldRetire(
                                    block = block,
                                    statusCode = refusal.statusCode,
                                    retryAfterSeconds = refusal.retryAfterSeconds,
                                )
                                if (shouldRetire) {
                                    retired = true
                                    break
                                }
                            }
                        }
                    } finally {
                        if (!retired) coordinator.unregisterWorker()
                    }
                }
            }.awaitAll()
        } finally {
            handle.attachCleanup { }
            delegate.cancelAll()
            session.finishTasksAndInvalidate()
        }
    }

    ensureActive()
    reportCombinedProgress(force = true)

    // Stream chunks sequentially with a reusable 512 KB buffer into tempPath.
    val out = fopen(tempPath, "wb")
        ?: error(runBlocking { getString(Res.string.downloads_error_open_partial_file_failed) })
    val ioBuffer = ByteArray(512 * 1024)
    try {
        for (range in blocks) {
            ensureActive()
            val partPath = "$partsDir/part_${range.index}.bin"
            copyFileStreamedIos(partPath, out, ioBuffer)
        }
        fflush(out)
    } finally {
        fclose(out)
    }

    val finalized = finalizeVideoToFilesApp(
        item = request.item,
        tempPath = tempPath,
        fallbackExtension = fallbackExtension,
    )
    removePathIfExists(partsDir)
    finalized.copy(sizeBytes = finalized.sizeBytes ?: totalBytes)
}

@OptIn(ExperimentalForeignApi::class)
private suspend fun downloadSingleViaBgHostIos(
    request: DownloadPlatformRequest,
    tempRelPath: String,
    expectedTotalBytes: Long?,
    handle: IosDownloadsTaskHandle,
    onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
): Boolean {
    val bgHost = BackgroundDownloadBridge.host ?: return false
    val transferId = "${request.item.id}_single"
    retainBgBridgeTransfer()
    handle.attachCleanup { bgHost.cancelTransfer(transferId) }
    return try {
        val headers = HashMap<String, String>()
        request.sourceHeaders.forEach { (k, v) ->
            if (k.isNotBlank() && v.isNotBlank() && !k.equals("Range", ignoreCase = true)) {
                headers[k] = v
            }
        }
        awaitSwiftBgTransfer(
            host = bgHost,
            transferId = transferId,
            url = request.sourceUrl,
            headers = headers,
            relativeDestinationPath = tempRelPath,
            expectedBytes = -1L,
            onProgress = { written -> onProgress(written, expectedTotalBytes) },
        )
        true
    } catch (cancelled: CancellationException) {
        bgHost.cancelTransfer(transferId)
        throw cancelled
    } catch (_: Throwable) {
        false
    } finally {
        handle.attachCleanup { }
        releaseBgBridgeTransfer()
    }
}

private suspend fun awaitSwiftBgTransfer(
    host: IosBackgroundTransferHost,
    transferId: String,
    url: String,
    headers: Map<String, String>,
    relativeDestinationPath: String,
    expectedBytes: Long,
    onProgress: (Long) -> Unit,
) {
    val deferred = CompletableDeferred<Unit>()
    val callback = object : IosBackgroundTransferCallback {
        override fun onProgress(bytesWritten: Long) {
            onProgress(bytesWritten)
        }

        override fun onComplete(success: Boolean, statusCode: Int, retryAfterSeconds: Int, errorMessage: String?) {
            if (success) {
                deferred.complete(Unit)
            } else if (expectedBytes > 0L && (statusCode == 200 || shouldDowngradeRangeConcurrency(statusCode))) {
                deferred.completeExceptionally(RefusalException(statusCode, retryAfterSeconds))
            } else {
                deferred.completeExceptionally(
                    IllegalStateException(errorMessage ?: "HTTP $statusCode"),
                )
            }
        }
    }
    val headersJson = Json.encodeToString(headers)
    host.startTransfer(
        transferId = transferId,
        url = url,
        headersJson = headersJson,
        relativeDestinationPath = relativeDestinationPath,
        expectedBytes = expectedBytes,
        callback = callback,
    )
    try {
        deferred.await()
    } catch (cancelled: CancellationException) {
        host.cancelTransfer(transferId)
        throw cancelled
    }
}

@OptIn(ExperimentalForeignApi::class)
private suspend fun downloadOneRangeChunkWithRetryIos(
    session: NSURLSession,
    delegate: IosMultiRangeSessionDelegate,
    request: DownloadPlatformRequest,
    range: DownloadByteRange,
    partPath: String,
) {
    var lastError: Throwable? = null
    for (attempt in 0 until 3) {
        try {
            val existing = fileSizeOrNull(partPath)?.coerceAtLeast(0L) ?: 0L
            if (existing >= range.length) return
            val nsUrl = NSURL(string = request.sourceUrl)
            val req = NSMutableURLRequest(
                uRL = nsUrl,
                cachePolicy = NSURLRequestReloadIgnoringLocalCacheData,
                timeoutInterval = DOWNLOAD_REQUEST_TIMEOUT_SECONDS,
            )
            req.setHTTPMethod("GET")
            req.setAllowsCellularAccess(true)
            req.setAllowsExpensiveNetworkAccess(true)
            req.setAllowsConstrainedNetworkAccess(true)
            request.sourceHeaders.forEach { (key, value) ->
                if (key.isNotBlank() && value.isNotBlank() && !key.equals("Range", ignoreCase = true)) {
                    req.setValue(value, forHTTPHeaderField = key)
                }
            }
            val start = range.start + existing
            req.setValue("bytes=$start-${range.endInclusive}", forHTTPHeaderField = "Range")
            val task = session.dataTaskWithRequest(req)
            val deferred = delegate.register(
                taskId = task.taskIdentifier.toLong(),
                chunkIndex = range.index,
                partPath = partPath,
                existingBytes = existing,
                expectedLength = range.length,
            )
            task.resume()
            try {
                deferred.await()
            } catch (cancelled: CancellationException) {
                task.cancel()
                throw cancelled
            }
            return
        } catch (refusal: RefusalException) {
            throw refusal
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            lastError = error
            if (attempt < 2) delay(450L * (attempt + 1))
        }
    }
    throw lastError ?: IllegalStateException(runBlocking { getString(Res.string.download_failed) })
}

@OptIn(ExperimentalForeignApi::class)
private class IosMultiRangeChunkTransfer(
    val chunkIndex: Int,
    val partPath: String,
    val existingBytes: Long,
    val expectedLength: Long,
    val completion: CompletableDeferred<Unit> = CompletableDeferred(),
) {
    val fileLock = NSLock()
    var statusCode: Int = 200
    var outputFile: CPointer<FILE>? = null
    var writtenThisRequest: Long = 0L
    var fileError: Throwable? = null
    var cancelled: Boolean = false
    var isFileClosed: Boolean = false
}

@OptIn(ExperimentalForeignApi::class)
private class IosMultiRangeSessionDelegate(
    private val onBytes: (chunkIndex: Int, totalChunkBytes: Long) -> Unit,
) : NSObject(), NSURLSessionDataDelegateProtocol {
    private val lock = NSLock()
    private val transfers = HashMap<Long, IosMultiRangeChunkTransfer>()

    fun register(
        taskId: Long,
        chunkIndex: Int,
        partPath: String,
        existingBytes: Long,
        expectedLength: Long,
    ): CompletableDeferred<Unit> {
        val transfer = IosMultiRangeChunkTransfer(
            chunkIndex = chunkIndex,
            partPath = partPath,
            existingBytes = existingBytes,
            expectedLength = expectedLength,
        )
        lock.lock()
        transfers[taskId] = transfer
        lock.unlock()
        return transfer.completion
    }

    fun cancelAll() {
        lock.lock()
        val snapshot = transfers.values.toList()
        transfers.clear()
        lock.unlock()
        snapshot.forEach { t ->
            t.fileLock.lock()
            t.cancelled = true
            t.fileLock.unlock()
            t.completion.cancel()
        }
    }

    override fun URLSession(
        session: NSURLSession,
        dataTask: NSURLSessionDataTask,
        didReceiveResponse: NSURLResponse,
        completionHandler: (Long) -> Unit,
    ) {
        val taskId = dataTask.taskIdentifier.toLong()
        val http = didReceiveResponse as? NSHTTPURLResponse
        val code = http?.statusCode?.toInt() ?: 200
        val retryAfter = http?.valueForHTTPHeaderField("Retry-After")?.trim()?.toIntOrNull() ?: -1
        lock.lock()
        val transfer = transfers[taskId]
        lock.unlock()
        if (transfer == null) {
            completionHandler(0L)
            return
        }
        transfer.fileLock.lock()
        try {
            if (transfer.cancelled) {
                completionHandler(0L)
                return
            }
            transfer.statusCode = code
            if (code != 206) {
                if (code == 200 || shouldDowngradeRangeConcurrency(code)) {
                    transfer.fileError = RefusalException(code, retryAfter)
                } else {
                    transfer.fileError = IllegalStateException(runBlocking { getString(Res.string.network_request_failed_http, code) })
                }
                completionHandler(0L)
                return
            }
            val mode = if (transfer.existingBytes > 0L) "ab" else "wb"
            val file = fopen(transfer.partPath, mode)
            if (file == null) {
                transfer.fileError = IllegalStateException(runBlocking { getString(Res.string.downloads_error_open_partial_file_failed) })
                completionHandler(0L)
                return
            }
            transfer.outputFile = file
            completionHandler(1L)
        } finally {
            transfer.fileLock.unlock()
        }
    }

    override fun URLSession(
        session: NSURLSession,
        dataTask: NSURLSessionDataTask,
        didReceiveData: NSData,
    ) {
        val taskId = dataTask.taskIdentifier.toLong()
        lock.lock()
        val transfer = transfers[taskId]
        lock.unlock()
        if (transfer == null) return

        var updatedBytes: Long? = null
        transfer.fileLock.lock()
        try {
            if (transfer.cancelled || transfer.isFileClosed || transfer.fileError != null) return
            val file = transfer.outputFile ?: return
            val remainingAllowed = (transfer.expectedLength - (transfer.existingBytes + transfer.writtenThisRequest)).coerceAtLeast(0L)
            val rawLength = didReceiveData.length.toLong()
            val toWrite = minOf(rawLength, remainingAllowed)
            if (toWrite > 0L) {
                val wrote = fwrite(didReceiveData.bytes, 1.convert(), toWrite.convert(), file).toLong()
                if (wrote != toWrite) {
                    transfer.fileError = IllegalStateException(runBlocking { getString(Res.string.downloads_error_write_partial_file_failed) })
                    return
                }
                transfer.writtenThisRequest += wrote
                updatedBytes = transfer.existingBytes + transfer.writtenThisRequest
            }
        } finally {
            transfer.fileLock.unlock()
        }
        if (updatedBytes != null) {
            onBytes(transfer.chunkIndex, updatedBytes)
        }
    }

    override fun URLSession(
        session: NSURLSession,
        task: NSURLSessionTask,
        didCompleteWithError: NSError?,
    ) {
        val taskId = task.taskIdentifier.toLong()
        lock.lock()
        val transfer = transfers.remove(taskId)
        lock.unlock()
        if (transfer == null) return

        val err: Throwable?
        val actualBytes: Long
        transfer.fileLock.lock()
        try {
            if (!transfer.isFileClosed) {
                transfer.outputFile?.let { file ->
                    fflush(file)
                    fclose(file)
                }
                transfer.outputFile = null
                transfer.isFileClosed = true
            }
            err = transfer.fileError
            actualBytes = transfer.existingBytes + transfer.writtenThisRequest
        } finally {
            transfer.fileLock.unlock()
        }

        if (err != null) {
            transfer.completion.completeExceptionally(err)
            return
        }
        if (didCompleteWithError != null) {
            transfer.completion.completeExceptionally(IllegalStateException(didCompleteWithError.localizedDescription))
            return
        }
        if (actualBytes < transfer.expectedLength) {
            transfer.completion.completeExceptionally(
                IllegalStateException("Unvollständiges Teilstück ${transfer.chunkIndex} ($actualBytes/${transfer.expectedLength})"),
            )
            return
        }
        transfer.completion.complete(Unit)
    }
}

@OptIn(ExperimentalForeignApi::class)
private fun copyFileStreamedIos(
    sourcePath: String,
    outFile: CPointer<FILE>,
    buffer: ByteArray,
) {
    val input = fopen(sourcePath, "rb")
        ?: error(runBlocking { getString(Res.string.downloads_error_partial_file_not_open) })
    try {
        while (true) {
            val read = buffer.usePinned { pinned ->
                fread(pinned.addressOf(0), 1.convert(), buffer.size.convert(), input).toLong()
            }
            if (read <= 0L) break
            val wrote = buffer.usePinned { pinned ->
                fwrite(pinned.addressOf(0), 1.convert(), read.convert(), outFile).toLong()
            }
            if (wrote != read) {
                error(runBlocking { getString(Res.string.downloads_error_write_partial_file_failed) })
            }
        }
    } finally {
        fclose(input)
    }
}

@OptIn(ExperimentalForeignApi::class)
private fun writeSmallTextIos(path: String, text: String) {
    val bytes = text.encodeToByteArray()
    val file = fopen(path, "wb") ?: return
    try {
        if (bytes.isNotEmpty()) {
            bytes.usePinned { pinned ->
                fwrite(pinned.addressOf(0), 1.convert(), bytes.size.convert(), file)
            }
        }
    } finally {
        fclose(file)
    }
}

@OptIn(ExperimentalForeignApi::class)
private fun readSmallTextIos(path: String): String? {
    val file = fopen(path, "rb") ?: return null
    return try {
        if (fseek(file, 0L, SEEK_END) != 0) return null
        val size = ftell(file)
        if (size <= 0L || size > 4096L) return null
        rewind(file)
        val bytes = ByteArray(size.toInt())
        val read = bytes.usePinned { pinned ->
            fread(pinned.addressOf(0), 1.convert(), bytes.size.convert(), file).toLong()
        }
        if (read <= 0L) null else bytes.copyOf(read.toInt()).decodeToString()
    } finally {
        fclose(file)
    }
}
