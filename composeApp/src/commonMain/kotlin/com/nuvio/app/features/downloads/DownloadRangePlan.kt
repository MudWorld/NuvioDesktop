package com.nuvio.app.features.downloads

import com.nuvio.app.features.streams.StreamItem

internal const val DOWNLOAD_PARALLEL_RANGE_COUNT = 8
internal const val DOWNLOAD_FALLBACK_RANGE_COUNT = 4
internal const val DOWNLOAD_MIN_MULTI_RANGE_BYTES = 8L * 1024L * 1024L
internal const val DOWNLOAD_WORK_BLOCK_TARGET_BYTES = 8L * 1024L * 1024L
internal const val DOWNLOAD_WORK_BLOCK_MAX_COUNT = 32
internal const val DOWNLOAD_HLS_CONCURRENCY = 8
internal const val DOWNLOAD_QUEUE_CONCURRENCY = 2
internal const val DOWNLOAD_STALL_TIMEOUT_MS = 8_000L
internal const val DOWNLOAD_SLOW_MP4_THRESHOLD_BPS = 1_800_000.0
internal const val DOWNLOAD_HLS_CLEARLY_FASTER = 1.25

internal data class DownloadByteRange(
    val index: Int,
    val start: Long,
    val endInclusive: Long,
) {
    val length: Long get() = (endInclusive - start + 1L).coerceAtLeast(0L)
}

internal data class ByteRangeProbeResult(
    val supportsRanges: Boolean,
    val totalBytes: Long?,
)

internal data class DownloadSpeedChoice(
    val stream: StreamItem,
    val bytesPerSecond: Double?,
)

internal fun isMultiRangeCandidateFile(fileName: String): Boolean {
    val ext = fileName.substringAfterLast('.', missingDelimiterValue = "").trim().lowercase()
    return ext !in setOf("jpg", "jpeg", "png", "webp", "gif", "srt", "vtt", "ass", "ssa")
}

/**
 * Splits large files into dynamic work blocks (~8 MB each, between [concurrency] and 32 blocks total)
 * so fast parallel workers keep picking remaining blocks (IDM / NeatDM work-stealing style).
 */
internal fun computeDownloadWorkBlocks(
    totalBytes: Long,
    concurrency: Int = DOWNLOAD_PARALLEL_RANGE_COUNT,
    minTotalBytes: Long = DOWNLOAD_MIN_MULTI_RANGE_BYTES,
): List<DownloadByteRange> {
    if (totalBytes < minTotalBytes || concurrency <= 1) return emptyList()
    val maxAffordableBlocks = (totalBytes / (2L * 1024L * 1024L)).toInt().coerceAtLeast(1)
    val byTargetSize = ((totalBytes + DOWNLOAD_WORK_BLOCK_TARGET_BYTES - 1L) / DOWNLOAD_WORK_BLOCK_TARGET_BYTES).toInt()
    val blockCount = byTargetSize
        .coerceAtLeast(concurrency)
        .coerceAtMost(DOWNLOAD_WORK_BLOCK_MAX_COUNT)
        .coerceAtMost(maxAffordableBlocks)
    if (blockCount <= 1) return emptyList()

    val chunkSize = totalBytes / blockCount
    val ranges = ArrayList<DownloadByteRange>(blockCount)
    var cursor = 0L
    for (index in 0 until blockCount) {
        val isLast = index == blockCount - 1
        val end = if (isLast) totalBytes - 1L else (cursor + chunkSize - 1L)
        ranges += DownloadByteRange(index = index, start = cursor, endInclusive = end)
        cursor = end + 1L
    }
    return ranges
}

internal fun computeDownloadRangeSplits(
    totalBytes: Long,
    parts: Int = DOWNLOAD_PARALLEL_RANGE_COUNT,
    minTotalBytes: Long = DOWNLOAD_MIN_MULTI_RANGE_BYTES,
): List<DownloadByteRange> {
    if (totalBytes < minTotalBytes || parts <= 1) return emptyList()
    val effectiveParts = parts.coerceAtMost((totalBytes / (1024L * 1024L)).toInt().coerceAtLeast(1))
    if (effectiveParts <= 1) return emptyList()

    val chunkSize = totalBytes / effectiveParts
    val ranges = ArrayList<DownloadByteRange>(effectiveParts)
    var cursor = 0L
    for (index in 0 until effectiveParts) {
        val isLast = index == effectiveParts - 1
        val end = if (isLast) totalBytes - 1L else (cursor + chunkSize - 1L)
        ranges += DownloadByteRange(index = index, start = cursor, endInclusive = end)
        cursor = end + 1L
    }
    return ranges
}

/** Adaptive IDM/NeatDM step-down when a hoster rate-limits concurrent connections (8 -> 4 -> single stream). */
internal fun nextConcurrencyTier(currentWorkers: Int): Int? = when {
    currentWorkers > DOWNLOAD_FALLBACK_RANGE_COUNT -> DOWNLOAD_FALLBACK_RANGE_COUNT
    else -> null
}

internal fun parseContentRangeTotalBytes(headerValue: String?): Long? {
    val value = headerValue?.trim().orEmpty()
    if (value.isBlank()) return null
    val slashIndex = value.lastIndexOf('/')
    if (slashIndex == -1 || slashIndex == value.lastIndex) return null
    val totalPart = value.substring(slashIndex + 1).trim()
    if (totalPart == "*") return null
    return totalPart.toLongOrNull()?.takeIf { it > 0L }
}

internal fun resolveTotalBytesFromHeaders(
    startingBytes: Long,
    isPartialResume: Boolean,
    contentRangeHeader: String?,
    contentLength: Long?,
): Long? {
    parseContentRangeTotalBytes(contentRangeHeader)?.let { return it }
    val normalizedLength = contentLength?.takeIf { it > 0L } ?: return null
    return if (isPartialResume && startingBytes > 0L) {
        startingBytes + normalizedLength
    } else {
        normalizedLength
    }
}

internal fun evaluateByteRangeProbe(
    statusCode: Int,
    acceptRangesHeader: String?,
    contentRangeHeader: String?,
    contentLength: Long?,
    minTotalBytes: Long = DOWNLOAD_MIN_MULTI_RANGE_BYTES,
): ByteRangeProbeResult {
    if (statusCode !in 200..299) {
        return ByteRangeProbeResult(supportsRanges = false, totalBytes = null)
    }
    val acceptRanges = acceptRangesHeader?.trim().orEmpty().lowercase()
    if (acceptRanges == "none") {
        val len = parseContentRangeTotalBytes(contentRangeHeader) ?: contentLength?.takeIf { it > 0L }
        return ByteRangeProbeResult(supportsRanges = false, totalBytes = len)
    }
    val fromContentRange = parseContentRangeTotalBytes(contentRangeHeader)
    val resolvedTotal = fromContentRange ?: contentLength?.takeIf { it > 0L }
    if (resolvedTotal == null || resolvedTotal < minTotalBytes) {
        return ByteRangeProbeResult(supportsRanges = false, totalBytes = resolvedTotal)
    }
    val supports = (statusCode == 206 && fromContentRange != null) || acceptRanges.contains("bytes")
    return ByteRangeProbeResult(supportsRanges = supports, totalBytes = resolvedTotal)
}

internal fun shouldDowngradeRangeConcurrency(statusCode: Int): Boolean =
    statusCode == 429 || statusCode == 503 || statusCode == 509 || statusCode == 416

internal fun shouldCompareWithHls(
    bestMp4BytesPerSec: Double?,
    hasHlsCandidates: Boolean,
): Boolean {
    if (!hasHlsCandidates) return false
    return bestMp4BytesPerSec == null || bestMp4BytesPerSec < DOWNLOAD_SLOW_MP4_THRESHOLD_BPS
}

internal fun chooseFastestBetweenMp4AndHls(
    mp4: DownloadSpeedChoice?,
    hls: DownloadSpeedChoice?,
): DownloadSpeedChoice? {
    if (mp4 == null) return hls
    if (hls == null) return mp4
    val hlsSpeed = hls.bytesPerSecond ?: return mp4
    val mp4Speed = mp4.bytesPerSecond ?: return hls
    return if (hlsSpeed > mp4Speed * DOWNLOAD_HLS_CLEARLY_FASTER) hls else mp4
}
