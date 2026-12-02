package com.nuvio.app.features.plugins.runtime

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * WatchParty: tracks every async bridge call (network fetches and JS timers) for one QuickJs
 * plugin execution so they can be cancelled and drained BEFORE QuickJs.close() frees the
 * native JSContext/JSRuntime. On iOS (Kotlin/Native), closing QuickJs while asyncFunction jobs
 * are still running aborts the process.
 */
internal class PluginAsyncTracker(
    ioDispatcher: CoroutineDispatcher = pluginDispatcher,
) {
    private val lock = SynchronizedObject()
    private val parentJob = SupervisorJob()
    private val scope = CoroutineScope(parentJob + ioDispatcher)
    private val activeCalls = MutableStateFlow(0)
    private val timers = mutableMapOf<Int, CompletableDeferred<Boolean>>()
    private val cancelledTimers = mutableSetOf<Int>()
    private var shutdown = false

    suspend fun <T> runNetwork(block: suspend () -> T): T {
        val started = synchronized(lock) {
            if (shutdown) {
                false
            } else {
                activeCalls.value += 1
                true
            }
        }
        if (!started) throw CancellationException("Plugin runtime shutting down")
        return try {
            val deferred = scope.async { block() }
            try {
                deferred.await()
            } catch (cancelled: CancellationException) {
                deferred.cancel()
                throw cancelled
            }
        } finally {
            synchronized(lock) {
                activeCalls.value = (activeCalls.value - 1).coerceAtLeast(0)
            }
        }
    }

    suspend fun sleepTimer(timerId: Int, durationMs: Long): Boolean {
        val gate = CompletableDeferred<Boolean>()
        val registered = synchronized(lock) {
            if (shutdown || cancelledTimers.remove(timerId)) {
                false
            } else {
                activeCalls.value += 1
                timers.put(timerId, gate)?.complete(false)
                true
            }
        }
        if (!registered) return false
        return try {
            val wakeJob = scope.launch {
                delay(durationMs)
                gate.complete(true)
            }
            try {
                gate.await()
            } finally {
                wakeJob.cancel()
            }
        } finally {
            synchronized(lock) {
                if (timers[timerId] === gate) {
                    timers.remove(timerId)
                }
                activeCalls.value = (activeCalls.value - 1).coerceAtLeast(0)
            }
        }
    }

    fun cancelTimer(timerId: Int) {
        val gate = synchronized(lock) {
            val existing = timers.remove(timerId)
            if (existing == null && !shutdown) {
                cancelledTimers.add(timerId)
            }
            existing
        }
        gate?.complete(false)
    }

    suspend fun shutdownAndDrain(timeoutMs: Long = 3_000L) {
        val pendingTimers = synchronized(lock) {
            shutdown = true
            cancelledTimers.clear()
            val copy = timers.values.toList()
            timers.clear()
            copy
        }
        pendingTimers.forEach { it.complete(false) }
        parentJob.cancel()
        withTimeoutOrNull(timeoutMs) {
            parentJob.join()
            activeCalls.first { it == 0 }
        }
    }
}
