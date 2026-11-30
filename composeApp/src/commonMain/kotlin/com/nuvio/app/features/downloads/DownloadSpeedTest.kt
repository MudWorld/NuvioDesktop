package com.nuvio.app.features.downloads

import co.touchlab.kermit.Logger
import com.nuvio.app.core.network.createApiHttpClient
import com.nuvio.app.features.streams.StreamItem
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.TimeSource

/**
 * WatchParty: before a download starts, the best few links (different hosts) each load the first 2 MB for at most
 * 6 seconds at the same time. The preferred link (learned provider, MP4) is kept unless another host is clearly
 * faster (more than 1.6 times); a link that does not answer at all is skipped.
 */
internal object DownloadSpeedTest {
    private val log = Logger.withTag("DownloadSpeedTest")
    private const val SAMPLE_BYTES = 2L * 1024L * 1024L
    private const val TIME_LIMIT_MS = 6_000L
    private const val MAX_CANDIDATES = 4
    private const val CLEARLY_FASTER = 1.6

    private val client by lazy { createApiHttpClient().config { followRedirects = true } }

    suspend fun pickFastest(ranked: List<StreamItem>): StreamItem {
        val preferred = ranked.first()
        val candidates = ranked
            .distinctBy { urlHost(it.playableDirectUrl) }
            .take(MAX_CANDIDATES)
        if (candidates.size < 2) return preferred
        val speeds = coroutineScope {
            candidates.map { stream -> async { stream to measure(stream) } }.awaitAll()
        }
        log.d { "speeds: " + speeds.joinToString { (s, v) -> "${urlHost(s.playableDirectUrl)}=${v?.let { (it / 1024).toLong() }}KB/s" } }
        val fastest = speeds.filter { it.second != null }.maxByOrNull { it.second!! } ?: return preferred
        val preferredSpeed = speeds.firstOrNull { it.first == preferred }?.second
        return when {
            preferredSpeed == null -> fastest.first
            fastest.second!! > preferredSpeed * CLEARLY_FASTER -> fastest.first
            else -> preferred
        }
    }

    /** Bytes per second for the first [SAMPLE_BYTES] of the link, null when it does not deliver video data. */
    private suspend fun measure(stream: StreamItem): Double? {
        val url = stream.playableDirectUrl ?: return null
        val started = TimeSource.Monotonic.markNow()
        var bytes = 0L
        var ok = false
        withTimeoutOrNull(TIME_LIMIT_MS) {
            runCatching {
                client.prepareGet(url) {
                    header("Range", "bytes=0-${SAMPLE_BYTES - 1}")
                    stream.behaviorHints.proxyHeaders?.request.orEmpty().forEach { (key, value) ->
                        if (!key.equals("Range", ignoreCase = true) && !key.equals("Accept-Encoding", ignoreCase = true)) {
                            header(key, value)
                        }
                    }
                }.execute { response ->
                    val type = response.headers["Content-Type"].orEmpty().lowercase()
                    if (response.status.value !in 200..299 || type.startsWith("text/") || type.contains("json")) {
                        return@execute
                    }
                    ok = true
                    val channel = response.bodyAsChannel()
                    val buffer = ByteArray(32 * 1024)
                    while (bytes < SAMPLE_BYTES) {
                        val read = channel.readAvailable(buffer, 0, buffer.size)
                        if (read <= 0) break
                        bytes += read
                    }
                }
            }
        }
        val seconds = started.elapsedNow().inWholeMilliseconds.coerceAtLeast(1L) / 1000.0
        return if (ok && bytes >= 128L * 1024L) bytes / seconds else null
    }
}
