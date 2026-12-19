package com.nuvio.app.features.downloads

import co.touchlab.kermit.Logger
import com.nuvio.app.core.network.createApiHttpClient
import com.nuvio.app.features.streams.StreamItem
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.TimeSource

/**
 * WatchParty: before a download starts, the best few links (different hosts) each load up to 1 MB for at most
 * 3.5 seconds at the same time. The preferred link (learned provider, MP4) is kept unless another host is clearly
 * faster (more than 1.6 times); a link that does not answer at all is skipped.
 */
internal object DownloadSpeedTest {
    private val log = Logger.withTag("DownloadSpeedTest")
    private const val SAMPLE_BYTES = 1L * 1024L * 1024L
    private const val TIME_LIMIT_MS = 3_500L
    private const val MAX_CANDIDATES = 4
    private const val CLEARLY_FASTER = 1.6
    private const val MIN_MEASURED_BYTES = 128L * 1024L

    private val client by lazy { createApiHttpClient().config { followRedirects = true } }

    suspend fun pickFastest(ranked: List<StreamItem>): StreamItem =
        pickFastestMeasured(ranked).stream

    suspend fun pickFastestMeasured(ranked: List<StreamItem>): DownloadSpeedChoice {
        val preferred = ranked.first()
        val candidates = ranked
            .distinctBy { urlHost(it.playableDirectUrl) }
            .take(MAX_CANDIDATES)
        if (candidates.size < 2) {
            val measured = measure(preferred)
            return DownloadSpeedChoice(preferred, measured)
        }
        val speeds = coroutineScope {
            candidates.map { stream -> async { stream to measure(stream) } }.awaitAll()
        }
        log.d { "speeds: " + speeds.joinToString { (s, v) -> "${urlHost(s.playableDirectUrl)}=${v?.let { (it / 1024).toLong() }}KB/s" } }
        val fastestPair = speeds.filter { it.second != null }.maxByOrNull { it.second!! }
            ?: return DownloadSpeedChoice(preferred, null)
        val preferredSpeed = speeds.firstOrNull { it.first == preferred }?.second
        return when {
            preferredSpeed == null -> DownloadSpeedChoice(fastestPair.first, fastestPair.second)
            fastestPair.second!! > preferredSpeed * CLEARLY_FASTER -> DownloadSpeedChoice(fastestPair.first, fastestPair.second)
            else -> DownloadSpeedChoice(preferred, preferredSpeed)
        }
    }

    /** Bytes per second for the first [SAMPLE_BYTES] of the link, null when it does not deliver video data. */
    private suspend fun measure(stream: StreamItem): Double? {
        val url = stream.playableDirectUrl ?: return null
        val headers = stream.behaviorHints.proxyHeaders?.request.orEmpty()
        if (HlsPlaylistParser.isHlsUrl(url)) {
            val segTarget = resolveFirstHlsSegment(url, headers) ?: return null
            return measureRawUrl(segTarget.first, headers, segTarget.second)
        }
        return measureRawUrl(url, headers, "bytes=0-${SAMPLE_BYTES - 1}")
    }

    private suspend fun resolveFirstHlsSegment(
        playlistUrl: String,
        headers: Map<String, String>,
    ): Pair<String, String?>? = withTimeoutOrNull(TIME_LIMIT_MS) {
        runCatching {
            suspend fun fetchText(target: String): String? {
                val resp = client.get(target) {
                    headers.forEach { (key, value) ->
                        if (!key.equals("Range", ignoreCase = true) && !key.equals("Accept-Encoding", ignoreCase = true)) {
                            header(key, value)
                        }
                    }
                }
                return if (resp.status.isSuccess()) resp.bodyAsText() else null
            }

            var currentUrl = playlistUrl
            var text = fetchText(currentUrl) ?: return@runCatching null
            if (HlsPlaylistParser.isMasterPlaylist(text)) {
                val chosen = HlsPlaylistParser.parseMasterPlaylist(text, currentUrl).firstOrNull()
                    ?: return@runCatching null
                currentUrl = chosen.url
                text = fetchText(currentUrl) ?: return@runCatching null
            }
            val seg = HlsPlaylistParser.parseMediaPlaylist(text, currentUrl).segments.firstOrNull()
                ?: return@runCatching null
            val rangeHeader = seg.byteRange?.let { br ->
                val start = br.offset ?: 0L
                val end = (start + br.length - 1L).coerceAtMost(start + SAMPLE_BYTES - 1L)
                "bytes=$start-$end"
            }
            seg.url to rangeHeader
        }.getOrNull()
    }

    private suspend fun measureRawUrl(
        url: String,
        headers: Map<String, String>,
        rangeHeader: String?,
    ): Double? {
        val started = TimeSource.Monotonic.markNow()
        var bytes = 0L
        var ok = false
        withTimeoutOrNull(TIME_LIMIT_MS) {
            runCatching {
                client.prepareGet(url) {
                    if (!rangeHeader.isNullOrBlank()) {
                        header("Range", rangeHeader)
                    }
                    headers.forEach { (key, value) ->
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
        return if (ok && bytes >= MIN_MEASURED_BYTES) bytes / seconds else null
    }
}
