package com.nuvio.app.features.downloads

import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

private class JvmTestCoordinatorLock : RangeCoordinatorLock {
    private val reentrantLock = ReentrantLock()
    override fun lock() = reentrantLock.lock()
    override fun unlock() = reentrantLock.unlock()
}

class RangeWorkCoordinatorTest {

    private fun blocks(count: Int): List<DownloadByteRange> =
        (0 until count).map { idx ->
            DownloadByteRange(index = idx, start = idx * 1024L, endInclusive = (idx + 1) * 1024L - 1L)
        }

    @Test
    fun point8EmptyQueueDecrementsUnderLockSoRefusedWorkerDoesNotRetire() = runBlocking {
        var clock = 100.0
        val coordinator = RangeWorkCoordinator(
            lock = JvmTestCoordinatorLock(),
            hostConcurrencyLimit = { 8 },
            nowSeconds = { clock },
            initialRanges = blocks(1),
            initiallyCompletedCount = 0,
        )

        // Worker A and Worker B both register; Worker B takes the sole remaining block.
        assertTrue(coordinator.registerWorker()) // A
        assertTrue(coordinator.registerWorker()) // B
        assertEquals(2, coordinator.activeWorkerCount())

        val blockB = coordinator.takeNextOrWait()
        assertEquals(0, blockB?.index)
        assertEquals(0, coordinator.remainingBlockCount())

        // Point 8 race: Worker A polls the empty queue and gets null BEFORE calling any separate unregister.
        // runningWorkers MUST already be decremented under the same lock.
        assertNull(coordinator.takeNextOrWait())
        assertEquals(1, coordinator.activeWorkerCount())

        // Immediately afterwards Worker B hits a 429 refusal. Because A was already removed under the lock,
        // B is the sole active worker and MUST NOT retire; instead it re-queues its block and waits.
        val shouldRetire = coordinator.noteRefusalAndShouldRetire(blockB!!, statusCode = 429, retryAfterSeconds = 0)
        assertFalse(shouldRetire)
        assertEquals(1, coordinator.activeWorkerCount())
        assertEquals(1, coordinator.remainingBlockCount())

        // Before backoff expires, nextStep reports Wait; after clock advances, B gets its block back.
        val waitStep = coordinator.nextStep()
        assertTrue(waitStep is RangeNextStep.Wait)
        assertEquals(1_000L, waitStep.sleepMs)

        clock += 1.5
        val retried = coordinator.takeNextOrWait()
        assertEquals(0, retried?.index)
        coordinator.markSuccess()

        // Normal completion: B receives null and decrements to 0 cleanly.
        assertNull(coordinator.takeNextOrWait())
        assertEquals(0, coordinator.activeWorkerCount())
        assertEquals(0, coordinator.remainingBlockCount())
    }

    @Test
    fun refusedWorkerRetiresWhenAnotherWorkerIsStillActiveAndHandsOffBlock() = runBlocking {
        val coordinator = RangeWorkCoordinator(
            lock = JvmTestCoordinatorLock(),
            hostConcurrencyLimit = { 8 },
            nowSeconds = { 100.0 },
            initialRanges = blocks(2),
            initiallyCompletedCount = 0,
        )

        assertTrue(coordinator.registerWorker()) // A
        assertTrue(coordinator.registerWorker()) // B
        val blockA = coordinator.takeNextOrWait()!!
        val blockB = coordinator.takeNextOrWait()!!
        assertEquals(2, coordinator.activeWorkerCount())

        // B is refused while A is still actively loading blockA -> B re-queues blockB and retires.
        val shouldRetireB = coordinator.noteRefusalAndShouldRetire(blockB, statusCode = 429, retryAfterSeconds = 0)
        assertTrue(shouldRetireB)
        assertEquals(1, coordinator.activeWorkerCount())
        assertEquals(1, coordinator.remainingBlockCount())

        // A finishes blockA and picks up blockB that B handed back.
        coordinator.markSuccess()
        val pickedUpByA = coordinator.takeNextOrWait()
        assertEquals(blockB.index, pickedUpByA?.index)
        coordinator.markSuccess()

        // Now queue is empty: A exits and active count drops to 0.
        assertNull(coordinator.takeNextOrWait())
        assertEquals(0, coordinator.activeWorkerCount())
        assertEquals(0, blockA.index)
    }

    @Test
    fun workerExitPathsNeverDoubleDecrementIncludingCancellationDuringBackoff() = runBlocking {
        val coordinator = RangeWorkCoordinator(
            lock = JvmTestCoordinatorLock(),
            hostConcurrencyLimit = { 4 },
            nowSeconds = { 100.0 },
            initialRanges = blocks(1),
            initiallyCompletedCount = 0,
        )

        assertTrue(coordinator.registerWorker())
        val block = coordinator.takeNextOrWait()!!
        assertFalse(coordinator.noteRefusalAndShouldRetire(block, statusCode = 503, retryAfterSeconds = 5))
        assertEquals(1, coordinator.activeWorkerCount())

        // Simulate the exact iOS worker pattern when cancelled while waiting in takeNextOrWait().
        var cancelledCaught = false
        val job = launch {
            var retired = false
            try {
                val next = coordinator.takeNextOrWait()
                if (next == null) retired = true
            } catch (c: CancellationException) {
                cancelledCaught = true
                throw c
            } finally {
                if (!retired) coordinator.unregisterWorker()
            }
        }
        // Let the coroutine enter delay() inside takeNextOrWait(), then cancel it.
        kotlinx.coroutines.delay(50L)
        job.cancel()
        job.join()

        assertTrue(cancelledCaught)
        assertEquals(0, coordinator.activeWorkerCount())
    }

    @Test
    fun http200BeforeFirstSuccessThrowsRangesUnsupportedButAfterSuccessRetries() = runBlocking {
        var clock = 10.0
        val fresh = RangeWorkCoordinator(
            lock = JvmTestCoordinatorLock(),
            hostConcurrencyLimit = { 4 },
            nowSeconds = { clock },
            initialRanges = blocks(2),
            initiallyCompletedCount = 0,
        )
        assertTrue(fresh.registerWorker())
        val first = fresh.takeNextOrWait()!!
        assertFailsWith<RangesUnsupportedOnUrlException> {
            fresh.noteRefusalAndShouldRetire(first, statusCode = 200, retryAfterSeconds = 0)
        }
        // Subsequent callers observe the stored fatal error rather than silently returning null.
        assertFailsWith<RangesUnsupportedOnUrlException> {
            fresh.takeNextOrWait()
        }

        val resumed = RangeWorkCoordinator(
            lock = JvmTestCoordinatorLock(),
            hostConcurrencyLimit = { 4 },
            nowSeconds = { clock },
            initialRanges = blocks(1),
            initiallyCompletedCount = 1,
        )
        assertTrue(resumed.registerWorker())
        val second = resumed.takeNextOrWait()!!
        assertFalse(resumed.noteRefusalAndShouldRetire(second, statusCode = 200, retryAfterSeconds = 0))
        clock += 2.0
        assertEquals(0, resumed.takeNextOrWait()?.index)
    }

    @Test
    fun exponentialBackoffRespectsRetryAfterAndFailsAfterMaxRounds() {
        var clock = 1_000.0
        val coordinator = RangeWorkCoordinator(
            lock = JvmTestCoordinatorLock(),
            hostConcurrencyLimit = { 1 },
            nowSeconds = { clock },
            initialRanges = blocks(1),
            initiallyCompletedCount = 1,
        )
        assertTrue(coordinator.registerWorker())
        val block = (coordinator.nextStep() as RangeNextStep.Take).block

        // Round 1: 1s base, Retry-After 5s -> 5s pause.
        assertFalse(coordinator.noteRefusalAndShouldRetire(block, statusCode = 429, retryAfterSeconds = 5))
        assertEquals(5_000L, (coordinator.nextStep() as RangeNextStep.Wait).sleepMs)
        clock += 5.0
        assertEquals(block, (coordinator.nextStep() as RangeNextStep.Take).block)

        // Rounds 2..5: 2s, 4s, 8s, 16s base pauses.
        val expectedPauses = listOf(2_000L, 4_000L, 8_000L, 16_000L)
        for (expected in expectedPauses) {
            assertFalse(coordinator.noteRefusalAndShouldRetire(block, statusCode = 429, retryAfterSeconds = 0))
            assertEquals(expected, (coordinator.nextStep() as RangeNextStep.Wait).sleepMs)
            clock += (expected / 1000.0)
            assertEquals(block, (coordinator.nextStep() as RangeNextStep.Take).block)
        }

        // Round 6 for 429 reaches maxRounds (6) and throws.
        assertFailsWith<IllegalStateException> {
            coordinator.noteRefusalAndShouldRetire(block, statusCode = 429, retryAfterSeconds = 0)
        }
    }

    @Test
    fun concurrentWorkersWithLastBlockRefusalsNeverDropAnyBlock() = runBlocking {
        repeat(100) { round ->
            val blockCount = 12
            val allBlocks = blocks(blockCount)
            // Keep fake time advancing fast on each read so backoff does not slow down the race test.
            val fakeClockTicks = AtomicInteger(0)
            val coordinator = RangeWorkCoordinator(
                lock = JvmTestCoordinatorLock(),
                hostConcurrencyLimit = { 8 },
                nowSeconds = { fakeClockTicks.addAndGet(5).toDouble() },
                initialRanges = allBlocks,
                initiallyCompletedCount = 0,
            )

            val completed = Collections.synchronizedSet(HashSet<Int>())
            val refusalsLeftPerBlock = Array(blockCount) { idx ->
                // Trigger refusals heavily on the final blocks where Point 8 races happen.
                AtomicInteger(if (idx >= blockCount - 3) 2 else if ((idx + round) % 3 == 0) 1 else 0)
            }

            (0 until 8).map {
                async(Dispatchers.Default) {
                    if (!coordinator.registerWorker()) return@async
                    var retired = false
                    try {
                        while (true) {
                            val block = coordinator.takeNextOrWait()
                            if (block == null) {
                                retired = true
                                break
                            }
                            if (refusalsLeftPerBlock[block.index].getAndDecrement() > 0) {
                                val shouldRetire = coordinator.noteRefusalAndShouldRetire(
                                    block = block,
                                    statusCode = 429,
                                    retryAfterSeconds = 0,
                                )
                                if (shouldRetire) {
                                    retired = true
                                    break
                                }
                            } else {
                                completed += block.index
                                coordinator.markSuccess()
                            }
                        }
                    } finally {
                        if (!retired) coordinator.unregisterWorker()
                    }
                }
            }.awaitAll()

            assertEquals(
                (0 until blockCount).toSet(),
                completed,
                "Round $round dropped a block during concurrent refusal/exit race",
            )
            assertEquals(0, coordinator.activeWorkerCount(), "Round $round leaked activeWorkerCount")
            assertEquals(0, coordinator.remainingBlockCount(), "Round $round left blocks in queue")
        }
    }
}
