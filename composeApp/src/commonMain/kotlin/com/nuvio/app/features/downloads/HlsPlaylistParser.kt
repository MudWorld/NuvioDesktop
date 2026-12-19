package com.nuvio.app.features.downloads

internal data class HlsVariant(
    val url: String,
    val bandwidth: Long,
    val resolution: String? = null,
    /** Set when the sound comes as a stream of its own; [url] then has no sound at all. */
    val audioUrl: String? = null,
)

private data class HlsAudioRendition(
    val url: String?,
    val isDefault: Boolean,
)

internal data class HlsKey(
    val method: String,
    val uri: String? = null,
    val ivHex: String? = null,
)

internal data class HlsByteRange(
    val length: Long,
    val offset: Long?,
)

internal data class HlsSegment(
    val index: Int,
    val url: String,
    val durationSec: Double,
    val mediaSequence: Long,
    val byteRange: HlsByteRange? = null,
    val key: HlsKey? = null,
)

internal data class HlsMediaPlaylist(
    val initSegmentUrl: String? = null,
    val initSegmentByteRange: HlsByteRange? = null,
    val segments: List<HlsSegment>,
)

internal object HlsPlaylistParser {
    private val hlsUrlPattern = Regex("""\.m3u8(\?|#|$)|/hls[0-9]?/|/master\.txt|manifest\.m3u""", RegexOption.IGNORE_CASE)

    fun isHlsUrl(url: String?): Boolean {
        val normalized = url?.trim()?.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }
            ?: return false
        return hlsUrlPattern.containsMatchIn(normalized)
    }

    fun isMasterPlaylist(content: String): Boolean =
        content.lineSequence().any { it.trimStart().startsWith("#EXT-X-STREAM-INF", ignoreCase = true) }

    fun parseMasterPlaylist(content: String, baseUrl: String): List<HlsVariant> {
        val audioGroups = parseAudioGroups(content, baseUrl)
        var pendingAudioUrl: String? = null
        val variants = mutableListOf<HlsVariant>()
        var pendingBandwidth: Long? = null
        var pendingResolution: String? = null

        for (rawLine in content.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#EXT-X-STREAM-INF:", ignoreCase = true)) {
                val attrs = parseAttributes(line.substringAfter(':'))
                pendingBandwidth = attrs["AVERAGE-BANDWIDTH"]?.toLongOrNull()
                    ?: attrs["BANDWIDTH"]?.toLongOrNull()
                    ?: 0L
                pendingResolution = attrs["RESOLUTION"]
                val sounds = attrs["AUDIO"]?.let(audioGroups::get).orEmpty()
                pendingAudioUrl = (sounds.firstOrNull { it.isDefault } ?: sounds.firstOrNull())?.url
                continue
            }
            if (line.startsWith("#")) {
                pendingBandwidth = null
                pendingResolution = null
                continue
            }
            if (pendingBandwidth != null) {
                variants += HlsVariant(
                    url = resolveUrl(baseUrl, line),
                    bandwidth = pendingBandwidth,
                    resolution = pendingResolution,
                    audioUrl = pendingAudioUrl,
                )
                pendingBandwidth = null
                pendingResolution = null
            }
        }
        return variants.sortedByDescending { it.bandwidth }
    }

    /** A rendition without its own address is already part of the picture stream. */
    private fun parseAudioGroups(content: String, baseUrl: String): Map<String, List<HlsAudioRendition>> =
        content.lineSequence()
            .map { it.trim() }
            .filter { it.startsWith("#EXT-X-MEDIA:", ignoreCase = true) }
            .map { parseAttributes(it.substringAfter(':')) }
            .filter { it["TYPE"].equals("AUDIO", ignoreCase = true) }
            .groupBy(
                keySelector = { it["GROUP-ID"].orEmpty() },
                valueTransform = { attrs ->
                    HlsAudioRendition(
                        url = attrs["URI"]?.takeIf { it.isNotBlank() }?.let { resolveUrl(baseUrl, it) },
                        isDefault = attrs["DEFAULT"].equals("YES", ignoreCase = true),
                    )
                },
            )

    fun parseMediaPlaylist(content: String, baseUrl: String): HlsMediaPlaylist {
        val segments = mutableListOf<HlsSegment>()
        var mediaSequence = 0L
        var currentKey: HlsKey? = null
        var initUrl: String? = null
        var initRange: HlsByteRange? = null
        var pendingDuration = 0.0
        var pendingByteRange: HlsByteRange? = null
        var lastRangeEnd = 0L

        for (rawLine in content.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            when {
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:", ignoreCase = true) -> {
                    mediaSequence = line.substringAfter(':').trim().toLongOrNull() ?: 0L
                }
                line.startsWith("#EXT-X-KEY:", ignoreCase = true) -> {
                    val attrs = parseAttributes(line.substringAfter(':'))
                    val method = attrs["METHOD"]?.uppercase() ?: "NONE"
                    if (method == "NONE") {
                        currentKey = null
                    } else if (method == "AES-128") {
                        val uri = attrs["URI"]?.let { resolveUrl(baseUrl, it) }
                        currentKey = HlsKey(method = method, uri = uri, ivHex = attrs["IV"])
                    } else {
                        error("HLS-Verschlüsselung $method wird nicht unterstützt")
                    }
                }
                line.startsWith("#EXT-X-MAP:", ignoreCase = true) -> {
                    val attrs = parseAttributes(line.substringAfter(':'))
                    val uri = attrs["URI"]
                    if (!uri.isNullOrBlank()) {
                        initUrl = resolveUrl(baseUrl, uri)
                        initRange = attrs["BYTERANGE"]?.let { parseByteRange(it, 0L)?.first }
                    }
                }
                line.startsWith("#EXTINF:", ignoreCase = true) -> {
                    pendingDuration = line.substringAfter(':').substringBefore(',').trim().toDoubleOrNull() ?: 0.0
                }
                line.startsWith("#EXT-X-BYTERANGE:", ignoreCase = true) -> {
                    val parsed = parseByteRange(line.substringAfter(':').trim(), lastRangeEnd)
                    if (parsed != null) {
                        pendingByteRange = parsed.first
                        lastRangeEnd = parsed.second
                    }
                }
                line.startsWith("#") -> Unit
                else -> {
                    val index = segments.size
                    val seq = mediaSequence + index.toLong()
                    segments += HlsSegment(
                        index = index,
                        url = resolveUrl(baseUrl, line),
                        durationSec = pendingDuration,
                        mediaSequence = seq,
                        byteRange = pendingByteRange,
                        key = currentKey,
                    )
                    pendingDuration = 0.0
                    pendingByteRange = null
                }
            }
        }

        return HlsMediaPlaylist(
            initSegmentUrl = initUrl,
            initSegmentByteRange = initRange,
            segments = segments,
        )
    }

    fun deriveAesIv(key: HlsKey, mediaSequence: Long): ByteArray {
        val rawHex = key.ivHex?.trim()?.removePrefix("0x")?.removePrefix("0X")
        if (!rawHex.isNullOrEmpty()) {
            val padded = rawHex.padStart(32, '0').takeLast(32)
            return ByteArray(16) { idx ->
                padded.substring(idx * 2, idx * 2 + 2).toInt(16).toByte()
            }
        }
        val iv = ByteArray(16)
        var v = mediaSequence
        for (i in 15 downTo 8) {
            iv[i] = (v and 0xFFL).toByte()
            v = v ushr 8
        }
        return iv
    }

    fun resolveUrl(baseUrl: String, reference: String): String {
        val ref = reference.trim()
        if (ref.startsWith("http://", ignoreCase = true) || ref.startsWith("https://", ignoreCase = true)) {
            return ref
        }
        val scheme = baseUrl.substringBefore("://", "https")
        if (ref.startsWith("//")) {
            return "$scheme:$ref"
        }
        val schemeEnd = baseUrl.indexOf("://").let { if (it >= 0) it + 3 else 0 }
        val authorityEnd = baseUrl.indexOf('/', schemeEnd).let { if (it >= 0) it else baseUrl.length }
        val origin = baseUrl.substring(0, authorityEnd)
        if (ref.startsWith("/")) {
            return origin + ref
        }
        val cleanBase = baseUrl.substringBefore('?').substringBefore('#')
        val baseDir = cleanBase.substringBeforeLast('/', origin)
        val mergedPath = ("$baseDir/$ref")
        return normalizeDotSegments(origin, mergedPath.removePrefix(origin))
    }

    private fun normalizeDotSegments(origin: String, pathAndQuery: String): String {
        val qIdx = pathAndQuery.indexOfAny(charArrayOf('?', '#'))
        val rawPath = if (qIdx >= 0) pathAndQuery.substring(0, qIdx) else pathAndQuery
        val suffix = if (qIdx >= 0) pathAndQuery.substring(qIdx) else ""
        val stack = ArrayDeque<String>()
        for (part in rawPath.split('/')) {
            when (part) {
                "", "." -> Unit
                ".." -> if (stack.isNotEmpty()) stack.removeLast()
                else -> stack.addLast(part)
            }
        }
        return origin + "/" + stack.joinToString("/") + suffix
    }

    private fun parseByteRange(raw: String, fallbackOffset: Long): Pair<HlsByteRange, Long>? {
        val clean = raw.trim()
        val length = clean.substringBefore('@').toLongOrNull()?.takeIf { it > 0L } ?: return null
        val offset = if ('@' in clean) {
            clean.substringAfter('@').toLongOrNull() ?: fallbackOffset
        } else {
            fallbackOffset
        }
        return HlsByteRange(length = length, offset = offset) to (offset + length)
    }

    private fun parseAttributes(text: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        var i = 0
        while (i < text.length) {
            while (i < text.length && (text[i] == ',' || text[i].isWhitespace())) i++
            if (i >= text.length) break
            val eq = text.indexOf('=', i)
            if (eq < 0) break
            val key = text.substring(i, eq).trim().uppercase()
            var valStart = eq + 1
            val value = if (valStart < text.length && text[valStart] == '"') {
                valStart++
                val close = text.indexOf('"', valStart).let { if (it >= 0) it else text.length }
                i = close + 1
                text.substring(valStart, close)
            } else {
                val comma = text.indexOf(',', valStart).let { if (it >= 0) it else text.length }
                i = comma + 1
                text.substring(valStart, comma).trim()
            }
            out[key] = value
        }
        return out
    }
}
