package com.nuvio.app.features.plugins.runtime

import com.dokar.quickjs.QuickJs
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.autoreleasepool
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import platform.Foundation.NSCondition
import platform.Foundation.NSThread
import kotlin.coroutines.CoroutineContext

private const val IOS_PLUGIN_WORKER_THREADS = 4
// iOS secondary threads default to a 512 KB stack, which QuickJS + Kotlin/Native coroutine frames
// can overflow with SIGBUS (Thread stack size exceeded). Give each plugin worker a 4 MB stack.
private val IOS_PLUGIN_THREAD_STACK_BYTES: ULong = 4uL * 1024uL * 1024uL
// Keep QuickJS's own JS call stack capped well below the 4 MB native stack so runaway recursion
// throws a catchable JS RangeError instead of crashing the app.
private const val IOS_QUICKJS_MAX_STACK_BYTES = 1024L * 1024L

private class IosLargeStackPluginDispatcher(
    workerCount: Int = IOS_PLUGIN_WORKER_THREADS,
    stackSizeBytes: ULong = IOS_PLUGIN_THREAD_STACK_BYTES,
) : CoroutineDispatcher() {
    private val condition = NSCondition()
    private val queue = ArrayDeque<Runnable>()

    @Suppress("unused")
    private val workers: List<NSThread> = List(workerCount) { index ->
        NSThread { workerLoop() }.apply {
            name = "watchparty-plugin-worker-$index"
            stackSize = stackSizeBytes
            start()
        }
    }

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        condition.lock()
        try {
            queue.addLast(block)
            condition.signal()
        } finally {
            condition.unlock()
        }
    }

    @OptIn(ExperimentalForeignApi::class)
    private fun workerLoop() {
        while (true) {
            val task = takeNextTask()
            autoreleasepool {
                try {
                    task.run()
                } catch (_: Throwable) {
                    // Never allow an uncaught exception to terminate a pooled worker thread.
                }
            }
        }
    }

    private fun takeNextTask(): Runnable {
        condition.lock()
        try {
            while (queue.isEmpty()) {
                condition.wait()
            }
            return queue.removeFirst()
        } finally {
            condition.unlock()
        }
    }
}

internal val pluginDispatcher: CoroutineDispatcher = IosLargeStackPluginDispatcher()

internal fun QuickJs.configurePluginRuntime() {
    evaluationTimeoutMillis = PLUGIN_TIMEOUT_MS
    maxStackSize = IOS_QUICKJS_MAX_STACK_BYTES
}
