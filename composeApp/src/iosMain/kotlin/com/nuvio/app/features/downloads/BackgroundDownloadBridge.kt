package com.nuvio.app.features.downloads

/**
 * Implemented in Swift (`BackgroundDownloadManager.swift`): runs iOS MP4 block transfers through
 * an NSURLSession background configuration so downloads keep running even when the screen locks.
 */
interface IosBackgroundTransferCallback {
    fun onProgress(bytesWritten: Long)
    fun onComplete(success: Boolean, statusCode: Int, retryAfterSeconds: Int, errorMessage: String?)
}

interface IosBackgroundTransferHost {
    fun startTransfer(
        transferId: String,
        url: String,
        headersJson: String,
        relativeDestinationPath: String,
        expectedBytes: Long,
        callback: IosBackgroundTransferCallback,
    )

    fun cancelTransfer(transferId: String)

    fun setExcludedFromBackup(path: String)
}

object BackgroundDownloadBridge {
    var host: IosBackgroundTransferHost? = null
}
