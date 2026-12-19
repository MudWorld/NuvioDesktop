package com.nuvio.app.features.downloads

import com.nuvio.app.features.streams.StreamItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DownloadRangePlanTest {
    @Test
    fun splitsLargeFileIntoContiguousNonOverlappingRanges() {
        val total = 100_000_003L // not evenly divisible by 4
        val ranges = computeDownloadRangeSplits(totalBytes = total, parts = 4)
        assertEquals(4, ranges.size)
        assertEquals(0L, ranges.first().start)
        assertEquals(total - 1L, ranges.last().endInclusive)
        assertEquals(total, ranges.sumOf { it.length })
        for (i in 1 until ranges.size) {
            assertEquals(ranges[i - 1].endInclusive + 1L, ranges[i].start)
        }
    }

    @Test
    fun skipsRangeSplitBelowThreshold() {
        assertTrue(computeDownloadRangeSplits(totalBytes = 4L * 1024L * 1024L, parts = 4).isEmpty())
    }

    @Test
    fun probeEvaluatesHeadAndPartialGetResponsesCorrectly() {
        val headOk = evaluateByteRangeProbe(
            statusCode = 200,
            acceptRangesHeader = "bytes",
            contentRangeHeader = null,
            contentLength = 50_000_000L,
        )
        assertTrue(headOk.supportsRanges)
        assertEquals(50_000_000L, headOk.totalBytes)

        val partialOk = evaluateByteRangeProbe(
            statusCode = 206,
            acceptRangesHeader = null,
            contentRangeHeader = "bytes 0-0/75000000",
            contentLength = 1L,
        )
        assertTrue(partialOk.supportsRanges)
        assertEquals(75_000_000L, partialOk.totalBytes)

        val explicitNone = evaluateByteRangeProbe(
            statusCode = 200,
            acceptRangesHeader = "none",
            contentRangeHeader = null,
            contentLength = 50_000_000L,
        )
        assertFalse(explicitNone.supportsRanges)

        val smallFile = evaluateByteRangeProbe(
            statusCode = 200,
            acceptRangesHeader = "bytes",
            contentRangeHeader = null,
            contentLength = 250_000L,
        )
        assertFalse(smallFile.supportsRanges)
    }

    @Test
    fun resolvesTotalBytesAcrossResumeModes() {
        assertEquals(
            120_000L,
            resolveTotalBytesFromHeaders(
                startingBytes = 20_000L,
                isPartialResume = true,
                contentRangeHeader = "bytes 20000-119999/120000",
                contentLength = 100_000L,
            ),
        )
        assertEquals(
            120_000L,
            resolveTotalBytesFromHeaders(
                startingBytes = 20_000L,
                isPartialResume = true,
                contentRangeHeader = null,
                contentLength = 100_000L,
            ),
        )
        assertNull(resolveTotalBytesFromHeaders(0L, false, null, null))
    }

    @Test
    fun downgradesOnlyOnThrottleOrRangeErrors() {
        assertTrue(shouldDowngradeRangeConcurrency(429))
        assertTrue(shouldDowngradeRangeConcurrency(503))
        assertTrue(shouldDowngradeRangeConcurrency(416))
        assertFalse(shouldDowngradeRangeConcurrency(206))
        assertFalse(shouldDowngradeRangeConcurrency(404))
    }

    @Test
    fun createsWorkStealingBlocksBetween8And32CoveringEveryByte() {
        val blocks200Mb = computeDownloadWorkBlocks(totalBytes = 200L * 1024L * 1024L, concurrency = 8)
        assertEquals(25, blocks200Mb.size)
        assertEquals(0L, blocks200Mb.first().start)
        assertEquals(200L * 1024L * 1024L - 1L, blocks200Mb.last().endInclusive)
        assertEquals(200L * 1024L * 1024L, blocks200Mb.sumOf { it.length })

        val blocks2Gb = computeDownloadWorkBlocks(totalBytes = 2000L * 1024L * 1024L, concurrency = 8)
        assertEquals(32, blocks2Gb.size)
        assertEquals(2000L * 1024L * 1024L, blocks2Gb.sumOf { it.length })
    }

    @Test
    fun adaptiveConcurrencyStepsDownCleanlyFrom8To4ToSingleStream() {
        assertEquals(4, nextConcurrencyTier(8))
        assertNull(nextConcurrencyTier(4))
        assertNull(nextConcurrencyTier(1))
    }

    @Test
    fun comparesSlowMp4AgainstHlsAndPicksClearlyFaster() {
        val mp4 = StreamItem(name = "MP4", url = "https://cdn.test/video.mp4", addonName = "Test", addonId = "test")
        val hls = StreamItem(name = "HLS", url = "https://cdn.test/master.m3u8", addonName = "Test", addonId = "test")

        assertTrue(shouldCompareWithHls(bestMp4BytesPerSec = 900_000.0, hasHlsCandidates = true))
        assertFalse(shouldCompareWithHls(bestMp4BytesPerSec = 3_500_000.0, hasHlsCandidates = true))
        assertFalse(shouldCompareWithHls(bestMp4BytesPerSec = 500_000.0, hasHlsCandidates = false))

        val pickedHls = chooseFastestBetweenMp4AndHls(
            mp4 = DownloadSpeedChoice(mp4, 900_000.0),
            hls = DownloadSpeedChoice(hls, 2_500_000.0),
        )
        assertEquals(hls, pickedHls?.stream)

        // Keeps MP4 if HLS isn't clearly (>1.25x) faster
        val keptMp4 = chooseFastestBetweenMp4AndHls(
            mp4 = DownloadSpeedChoice(mp4, 1_500_000.0),
            hls = DownloadSpeedChoice(hls, 1_700_000.0),
        )
        assertEquals(mp4, keptMp4?.stream)
    }

    @Test
    fun filtersArtworkAndSubtitleFilesOutOfMultiRangeProbe() {
        assertTrue(isMultiRangeCandidateFile("Conan_E01.mp4"))
        assertTrue(isMultiRangeCandidateFile("Film.mkv"))
        assertFalse(isMultiRangeCandidateFile("poster.jpg"))
        assertFalse(isMultiRangeCandidateFile("sub_de.srt"))
    }
}
