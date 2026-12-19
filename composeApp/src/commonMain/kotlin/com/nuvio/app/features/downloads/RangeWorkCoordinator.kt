package com.nuvio.app.features.downloads

import kotlinx.coroutines.delay

internal class RangesUnsupportedOnUrlException : IllegalStateException("Server liefert keine Teilstücke")
internal class RangeRefusalException(val statusCode: Int, val retryAfterSeconds: Int) : IllegalStateException("HTTP $statusCode")

internal interface RangeCoordinatorLock {
    fun lock()
    fun unlock()
}

internal sealed interface RangeNextStep {
    data class Take(val block: DownloadByteRange) : RangeNextStep
    data class Wait(val sleepMs: Long) : RangeNextStep
    data object Done : RangeNextStep
}

/**
 * Coordinates parallel byte-range workers with cooperative concurrency step-down and shared backoff.
 *
 * When the queue is empty, [nextStep] / [takeNextOrWait] decrements [runningWorkers] under the same lock
 * before returning [RangeNextStep.Done] / `null`, so another worker handling a concurrent refusal cannot
 * count the exiting worker as still active and retire while re-queueing its block (Point 8).
 */
internal class RangeWorkCoordinator(
    private val lock: RangeCoordinatorLock,
    private val hostConcurrencyLimit: () -> Int,
    private val nowSeconds: () -> Double,
    initialRanges: List<DownloadByteRange>,
    initiallyCompletedCount: Int,
) {
    private val queue = ArrayDeque<DownloadByteRange>(initialRanges)
    private var partsDelivered = initiallyCompletedCount > 0
    private var runningWorkers = 0
    private var connectionLimit = hostConcurrencyLimit().coerceAtLeast(1)
    private var refusedRounds = 0
    private var waitUntilSec = 0.0
    private var fatalError: Throwable? = null

    fun registerWorker(): Boolean {
        lock.lock()
        try {
            if (fatalError != null || queue.isEmpty()) return false
            if (runningWorkers >= connectionLimit) return false
            runningWorkers += 1
            return true
        } finally {
            lock.unlock()
        }
    }

    fun unregisterWorker() {
        lock.lock()
        try {
            runningWorkers = (runningWorkers - 1).coerceAtLeast(0)
        } finally {
            lock.unlock()
        }
    }

    fun activeWorkerCount(): Int {
        lock.lock()
        try {
            return runningWorkers
        } finally {
            lock.unlock()
        }
    }

    fun remainingBlockCount(): Int {
        lock.lock()
        try {
            return queue.size
        } finally {
            lock.unlock()
        }
    }

    fun nextStep(): RangeNextStep {
        lock.lock()
        try {
            fatalError?.let { throw it }
            if (queue.isEmpty()) {
                // Decrement under the same lock so another worker handling a refusal cannot
                // treat this exiting worker as still active and retire while re-queueing a block.
                runningWorkers = (runningWorkers - 1).coerceAtLeast(0)
                return RangeNextStep.Done
            }
            val nowSec = nowSeconds()
            if (nowSec < waitUntilSec) {
                val sleepMs = (((waitUntilSec - nowSec) * 1000.0).toLong()).coerceIn(50L, 60_000L)
                return RangeNextStep.Wait(sleepMs)
            }
            return RangeNextStep.Take(queue.removeFirst())
        } finally {
            lock.unlock()
        }
    }

    suspend fun takeNextOrWait(): DownloadByteRange? {
        while (true) {
            when (val step = nextStep()) {
                is RangeNextStep.Done -> return null
                is RangeNextStep.Take -> return step.block
                is RangeNextStep.Wait -> delay(step.sleepMs)
            }
        }
    }

    fun markSuccess() {
        lock.lock()
        try {
            partsDelivered = true
            refusedRounds = 0
        } finally {
            lock.unlock()
        }
    }

    /**
     * Returns true if this extra worker should retire while surviving workers continue at lower concurrency,
     * false if this worker should wait through the shared exponential backoff and retry.
     */
    fun noteRefusalAndShouldRetire(
        block: DownloadByteRange,
        statusCode: Int,
        retryAfterSeconds: Int,
    ): Boolean {
        lock.lock()
        try {
            queue.addFirst(block)
            if ((statusCode == 200 || statusCode == 416) && !partsDelivered) {
                val err = RangesUnsupportedOnUrlException()
                fatalError = err
                queue.clear()
                throw err
            }

            val othersRunning = (runningWorkers - 1).coerceAtLeast(0)
            val hostCap = hostConcurrencyLimit().coerceAtLeast(1)
            connectionLimit = minOf(connectionLimit, hostCap, maxOf(1, othersRunning)).coerceAtLeast(1)

            if (othersRunning > 0 && runningWorkers > connectionLimit) {
                runningWorkers -= 1
                return true
            }

            val nowSec = nowSeconds()
            if (nowSec >= waitUntilSec) {
                refusedRounds += 1
                val maxRounds = if (shouldDowngradeRangeConcurrency(statusCode)) 6 else 3
                if (refusedRounds >= maxRounds) {
                    val err = IllegalStateException("HTTP $statusCode nach $refusedRounds Versuchen")
                    fatalError = err
                    queue.clear()
                    throw err
                }
                val shift = (refusedRounds - 1).coerceIn(0, 4)
                val basePauseMs = 1_000L shl shift
                val retryAfterMs = retryAfterSeconds.coerceIn(0, 60).toLong() * 1_000L
                val pauseMs = maxOf(basePauseMs, retryAfterMs)
                waitUntilSec = nowSec + (pauseMs / 1000.0)
            }
            return false
        } finally {
            lock.unlock()
        }
    }
}
