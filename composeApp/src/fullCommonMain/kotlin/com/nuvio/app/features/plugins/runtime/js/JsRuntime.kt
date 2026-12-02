package com.nuvio.app.features.plugins.runtime.js

import com.dokar.quickjs.QuickJs
import com.nuvio.app.features.plugins.runtime.configurePluginRuntime
import com.nuvio.app.features.plugins.runtime.pluginDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlin.concurrent.Volatile

internal class JsRuntime {
    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun <T> use(
        beforeClose: suspend () -> Unit = {},
        block: suspend QuickJs.() -> T,
    ): T {
        val jsDispatcher = pluginDispatcher.limitedParallelism(1)
        val runtime = QuickJs.create(jsDispatcher)
        return try {
            runtime.configurePluginRuntime()
            runtime.block()
        } finally {
            withContext(NonCancellable) {
                runCatching { runtime.interruptEvaluation() }
                runCatching { beforeClose() }
                withContext(jsDispatcher) { runtime.close() }
            }
        }
    }

    companion object {
        @Volatile
        private var cachedPolyfillBytecode: ByteArray? = null

        @Volatile
        private var cachedCallBytecode: ByteArray? = null

        @Volatile
        private var cachedSettingsCallBytecode: ByteArray? = null

        fun polyfillBytecode(runtime: QuickJs): ByteArray =
            cachedPolyfillBytecode ?: runtime.compile(JsBindings.staticPolyfillCode, "polyfill.js", false).also {
                cachedPolyfillBytecode = it
            }

        fun callBytecode(runtime: QuickJs): ByteArray =
            cachedCallBytecode ?: runtime.compile(JsBindings.staticCallCode, "call.js", false).also {
                cachedCallBytecode = it
            }

        fun settingsCallBytecode(runtime: QuickJs): ByteArray =
            cachedSettingsCallBytecode
                ?: runtime.compile(JsBindings.staticSettingsCallCode, "settings-call.js", false).also {
                    cachedSettingsCallBytecode = it
                }
    }
}
