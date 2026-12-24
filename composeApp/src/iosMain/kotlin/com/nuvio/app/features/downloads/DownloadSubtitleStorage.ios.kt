package com.nuvio.app.features.downloads

import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSFileManager
import platform.Foundation.NSHomeDirectory
import platform.Foundation.NSString
import platform.Foundation.NSURL
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.Foundation.stringWithContentsOfFile
import platform.Foundation.writeToFile

/**
 * Stores offline subtitle files inside `Library/Application Support/WatchPartyDownloads/subtitles/<key>/`
 * instead of next to the video in `Documents/`, so the Apple Files app shows only clean video files.
 * The directory key is derived from the container-independent relative path without extension, so
 * subtitles keep working across Sideloadly re-signs (container UUID changes) and `.ts` -> `.mp4` upgrades.
 */
@OptIn(ExperimentalForeignApi::class)
internal actual class DownloadSubtitleStorage actual constructor(localVideoUri: String) {
    private val videoPath = iosSubtitleVideoPath(localVideoUri)
    private val directory = iosSubtitleStorageDirectoryForVideoPath(videoPath)
    private val legacyDirectory = "$videoPath.subtitles"

    actual fun read(fileName: String): String? =
        NSString.stringWithContentsOfFile(path(directory, fileName), NSUTF8StringEncoding, null)
            ?: NSString.stringWithContentsOfFile(path(legacyDirectory, fileName), NSUTF8StringEncoding, null)

    actual fun write(fileName: String, text: String) {
        check(NSFileManager.defaultManager.createDirectoryAtPath(directory, true, null, null))
        BackgroundDownloadBridge.host?.setExcludedFromBackup(directory)
        check(NSString.create(string = text).writeToFile(path(directory, fileName), true, NSUTF8StringEncoding, null))
    }

    actual fun localFileUri(fileName: String): String? {
        val current = path(directory, fileName)
        if (NSFileManager.defaultManager.fileExistsAtPath(current)) {
            return NSURL.fileURLWithPath(current).absoluteString
        }
        val legacy = path(legacyDirectory, fileName)
        if (NSFileManager.defaultManager.fileExistsAtPath(legacy)) {
            return NSURL.fileURLWithPath(legacy).absoluteString
        }
        return null
    }

    actual fun remove() {
        NSFileManager.defaultManager.removeItemAtPath(directory, null)
        NSFileManager.defaultManager.removeItemAtPath(legacyDirectory, null)
    }

    private fun path(baseDir: String, fileName: String): String {
        require(fileName.isNotBlank() && '/' !in fileName && fileName != "." && fileName != "..")
        return "$baseDir/$fileName"
    }
}

internal fun iosSubtitleStorageDirectoryForVideoPath(videoPath: String): String {
    val root = NSHomeDirectory().trimEnd('/')
    val key = IosDownloadFilesLayout.subtitleStorageKeyForVideoPath(videoPath)
    return "$root/Library/Application Support/${IosDownloadFilesLayout.APP_SUPPORT_ROOT_NAME}/${IosDownloadFilesLayout.SUBTITLES_SUBDIR}/$key"
}

private fun iosSubtitleVideoPath(localVideoUri: String): String {
    val trimmed = localVideoUri.trim()
    if (trimmed.startsWith("file:")) {
        return NSURL.URLWithString(trimmed)?.path ?: trimmed.removePrefix("file://")
    }
    return trimmed
}
