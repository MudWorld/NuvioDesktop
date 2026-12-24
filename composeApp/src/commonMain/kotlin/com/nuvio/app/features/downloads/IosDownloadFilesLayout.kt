package com.nuvio.app.features.downloads

/**
 * Pure Kotlin layout helpers for exposing completed iPad/iOS downloads in the Apple Files app
 * under "Auf meinem iPad" -> "WatchParty":
 * - Series: `Serien/<Serienname>/Staffel <NN>/<Serienname> - S<NN>E<NN> - <Folgenname>.<ext>`
 * - Movies: `Filme/<Filmname> (<Jahr>).<ext>` (year omitted when unknown or already in title)
 * - Artwork, subtitles, and active transfer temp files live outside `Documents/` so the Files app
 *   only shows clean, playable video files.
 */
internal object IosDownloadFilesLayout {
    const val SERIES_ROOT_FOLDER = "Serien"
    const val MOVIES_ROOT_FOLDER = "Filme"
    const val LEGACY_NUVIO_DOWNLOADS_FOLDER = "nuvio_downloads"
    const val APP_SUPPORT_ROOT_NAME = "WatchPartyDownloads"
    const val ARTWORK_SUBDIR = "artwork"
    const val STAGING_SUBDIR = "staging"
    const val SUBTITLES_SUBDIR = "subtitles"

    private const val MAX_FOLDER_UTF8_BYTES = 100
    private const val MAX_FILE_NAME_UTF8_BYTES = 200
    private val artworkExtensions = setOf("jpg", "jpeg", "png", "webp", "gif")
    private val knownVideoExtensions = setOf("mp4", "m4v", "mov", "mkv", "webm", "ts")
    private val releaseYearPattern = Regex("""\b((?:19|20)\d{2})\b""")
    private val multiWhitespacePattern = Regex("""\s+""")
    private val repeatedDashSeparatorPattern = Regex("""(?:\s*-\s*){2,}""")
    private val forbiddenCharsPattern = Regex("""[*?"<>|]""")

    // Plain Long constants (Rule 11: never use `const val` with ULong on Kotlin/Native iOS).
    private val fnvOffsetBasis1: Long = -3750763034362895579L // 0xcbf29ce484222325
    private val fnvOffsetBasis2: Long = -5808610467380258115L // 0xaf63dc4c8601ec8d
    private val fnvPrime: Long = 1099511628211L // 0x100000001b3

    fun isArtworkDownloadFile(fileName: String): Boolean {
        val ext = fileName.substringAfterLast('.', missingDelimiterValue = "").trim().lowercase()
        return ext in artworkExtensions
    }

    /**
     * Inspects the leading bytes of a completed video file so fragmented MP4 streams downloaded via
     * HLS (such as VOE merged via [Fmp4TrackMerger] or `#EXT-X-MAP` streams) get a `.mp4` extension
     * and play natively in iPadOS QuickLook / the Files app instead of being saved as `.ts`.
     */
    fun detectVideoContainerExtension(firstBytes: ByteArray, fallbackExtension: String): String {
        val normalizedFallback = normalizeVideoExtension(fallbackExtension)
        if (
            firstBytes.size >= 8 &&
            firstBytes[4] == 'f'.code.toByte() &&
            firstBytes[5] == 't'.code.toByte() &&
            firstBytes[6] == 'y'.code.toByte() &&
            firstBytes[7] == 'p'.code.toByte()
        ) {
            return if (normalizedFallback in setOf("mp4", "m4v", "mov")) normalizedFallback else "mp4"
        }
        if (
            firstBytes.size >= 4 &&
            firstBytes[0] == 0x1A.toByte() &&
            firstBytes[1] == 0x45.toByte() &&
            firstBytes[2] == 0xDF.toByte() &&
            firstBytes[3] == 0xA3.toByte()
        ) {
            return if (normalizedFallback == "webm") "webm" else "mkv"
        }
        if (
            firstBytes.isNotEmpty() &&
            firstBytes[0] == 0x47.toByte() &&
            (firstBytes.size < 189 || firstBytes[188] == 0x47.toByte())
        ) {
            return "ts"
        }
        return normalizedFallback
    }

    fun normalizeVideoExtension(rawExtension: String?): String {
        val clean = rawExtension.orEmpty()
            .trim()
            .trimStart('.')
            .lowercase()
        return if (clean in knownVideoExtensions) clean else "mp4"
    }

    /**
     * Builds the user-visible relative path inside `Documents/`:
     * - Series: `Serien/<Serie>/Staffel 01/<Serie> - S01E03 - <Folgenname>.mp4`
     * - Split episode: `Serien/<Serie>/Staffel 01/<Serie> - S01E05 - <Folgenname> (Teil 1 von 2).mp4`
     * - Movie: `Filme/<Filmname> (2010).mp4`
     */
    fun buildFilesAppRelativePath(
        item: DownloadItem,
        extensionOverride: String? = null,
    ): String {
        val fallbackExt = item.fileName.substringAfterLast('.', missingDelimiterValue = "mp4")
        val extension = normalizeVideoExtension(extensionOverride ?: fallbackExt)

        if (item.isEpisode) {
            val season = (item.seasonNumber ?: 0).coerceAtLeast(0)
            val episode = (item.episodeNumber ?: 0).coerceAtLeast(0)
            val seasonPadded = season.toString().padStart(2, '0')
            val episodePadded = episode.toString().padStart(2, '0')
            val episodeCode = "S${seasonPadded}E${episodePadded}"

            val seriesFolder = sanitizeSegment(
                raw = item.title,
                fallback = "Unbekannte Serie",
                maxUtf8Bytes = MAX_FOLDER_UTF8_BYTES,
            )
            val seasonFolder = "Staffel $seasonPadded"
            val partSuffix = formatPartLabel(item.partLabel)
            val rawEpisodeTitle = item.episodeTitle?.trim()?.takeIf { it.isNotBlank() }
            val cleanEpisodeTitle = rawEpisodeTitle?.let {
                sanitizeSegment(raw = it, fallback = "", maxUtf8Bytes = 100)
            }.orEmpty()

            val fileName = buildEpisodeFileName(
                seriesName = seriesFolder,
                episodeCode = episodeCode,
                episodeTitle = cleanEpisodeTitle,
                partSuffix = partSuffix,
                extension = extension,
            )
            return "$SERIES_ROOT_FOLDER/$seriesFolder/$seasonFolder/$fileName"
        }

        val rawMovieTitle = item.title.trim().ifBlank { item.streamTitle.trim() }
        val baseMovieTitle = sanitizeSegment(
            raw = rawMovieTitle,
            fallback = "Film",
            maxUtf8Bytes = 150,
        )
        val year = extractReleaseYear(item.releaseInfo)
        val movieNameWithYear = if (
            year != null &&
            !baseMovieTitle.contains("($year)") &&
            !baseMovieTitle.endsWith(year)
        ) {
            "$baseMovieTitle ($year)"
        } else {
            baseMovieTitle
        }
        val trimmedMovieBase = truncateUtf8(
            movieNameWithYear,
            MAX_FILE_NAME_UTF8_BYTES - extension.length - 1,
        ).trimEnd(' ', '.', '-').ifBlank { "Film" }
        return "$MOVIES_ROOT_FOLDER/$trimmedMovieBase.$extension"
    }

    /**
     * Deterministic, flat filename-safe key for active transfer staging files (`.part`, `.mp4_parts`,
     * `.hls_parts`) derived solely from [destinationFileName] so `start()` and `removePartialFile()`
     * always agree on the exact staging path.
     */
    fun stagingKeyFor(destinationFileName: String): String {
        val trimmed = destinationFileName.trim().ifBlank { "download" }
        val hash = stableHexHash128(trimmed).take(16)
        val safePrefix = trimmed
            .substringAfterLast('/')
            .substringBeforeLast('.')
            .replace(Regex("[^A-Za-z0-9_-]"), "_")
            .replace(Regex("_+"), "_")
            .trim('_')
            .take(36)
            .ifBlank { "dl" }
        return "${safePrefix}_$hash"
    }

    /**
     * Extracts the container-independent relative path inside `Documents/` (e.g.
     * `Serien/From/Staffel 01/From - S01E03 - Der Tag der Wahl.mp4`) so files survive iOS container
     * UUID changes when re-signing with Sideloadly.
     */
    fun extractDocumentsRelativePath(localPath: String): String? =
        extractRelativeAfterMarker(localPath, "/Documents/")

    /**
     * Extracts the container-independent relative path inside
     * `Library/Application Support/WatchPartyDownloads/`.
     */
    fun extractAppSupportRelativePath(localPath: String): String? =
        extractRelativeAfterMarker(localPath, "/Library/Application Support/$APP_SUPPORT_ROOT_NAME/")

    /**
     * Computes a container-UUID-independent and file-extension-independent key for offline subtitle
     * storage under `Library/Application Support/WatchPartyDownloads/subtitles/<key>/`.
     */
    fun subtitleStorageKeyForVideoPath(localVideoPath: String): String {
        val relative = extractDocumentsRelativePath(localVideoPath)
            ?: extractAppSupportRelativePath(localVideoPath)
            ?: localVideoPath.trim().substringAfterLast('/')
        val normalized = relative.trim().trim('/')
        val withoutExt = stripKnownVideoExtension(normalized)
        return stableHexHash128(withoutExt.lowercase())
    }

    fun isLegacyNuvioDownloadsPath(localPath: String): Boolean {
        val rel = extractDocumentsRelativePath(localPath) ?: return false
        return rel == LEGACY_NUVIO_DOWNLOADS_FOLDER ||
            rel.startsWith("$LEGACY_NUVIO_DOWNLOADS_FOLDER/")
    }

    fun shouldMigrateCompletedDownload(localPath: String, targetRelativePath: String): Boolean {
        if (isLegacyNuvioDownloadsPath(localPath)) return true
        val currentRel = extractDocumentsRelativePath(localPath) ?: return true
        return !currentRel.equals(targetRelativePath, ignoreCase = true)
    }

    fun formatPartLabel(partLabel: String?): String {
        val raw = partLabel?.trim()?.takeIf { it.isNotBlank() } ?: return ""
        val match = splitPartLabelPattern.find(raw)
        if (match != null) {
            return "(Teil ${match.groupValues[1]} von ${match.groupValues[2]})"
        }
        val clean = sanitizeSegment(raw, fallback = "", maxUtf8Bytes = 40)
        return if (clean.isNotBlank()) "($clean)" else ""
    }

    fun sanitizeSegment(raw: String, fallback: String, maxUtf8Bytes: Int = MAX_FOLDER_UTF8_BYTES): String {
        val withoutControl = buildString(raw.length) {
            for (ch in raw) {
                if (ch.code < 0x20 || ch.code == 0x7F) append(' ') else append(ch)
            }
        }
        var cleaned = withoutControl
            .replace(" : ", " - ")
            .replace(": ", " - ")
            .replace(':', '-')
            .replace(" / ", " - ")
            .replace(" \\ ", " - ")
            .replace('/', '-')
            .replace('\\', '-')
        cleaned = forbiddenCharsPattern.replace(cleaned, " ")
        cleaned = multiWhitespacePattern.replace(cleaned, " ")
        cleaned = repeatedDashSeparatorPattern.replace(cleaned, " - ")
        cleaned = cleaned.trim().trimStart('.').trimEnd('.', ' ', '-')
        if (cleaned.isBlank() || cleaned == "." || cleaned == "..") {
            return fallback
        }
        val truncated = truncateUtf8(cleaned, maxUtf8Bytes).trimEnd('.', ' ', '-')
        return if (truncated.isBlank() || truncated == "." || truncated == "..") fallback else truncated
    }

    private fun buildEpisodeFileName(
        seriesName: String,
        episodeCode: String,
        episodeTitle: String,
        partSuffix: String,
        extension: String,
    ): String {
        val suffix = buildString {
            if (partSuffix.isNotBlank()) {
                append(' ')
                append(partSuffix)
            }
            append('.')
            append(extension)
        }
        val maxBaseBytes = (MAX_FILE_NAME_UTF8_BYTES - suffix.encodeToByteArray().size).coerceAtLeast(32)
        val fullBase = buildString {
            append(seriesName)
            append(" - ")
            append(episodeCode)
            if (episodeTitle.isNotBlank()) {
                append(" - ")
                append(episodeTitle)
            }
        }
        if (fullBase.encodeToByteArray().size <= maxBaseBytes) {
            return fullBase + suffix
        }

        // Preserve episodeCode and partSuffix intact; shorten episodeTitle first, then seriesName if still needed.
        val fixedPrefix = "$seriesName - $episodeCode"
        val prefixBytes = fixedPrefix.encodeToByteArray().size
        if (episodeTitle.isNotBlank() && prefixBytes + 12 <= maxBaseBytes) {
            val allowedTitleBytes = maxBaseBytes - prefixBytes - 3 // " - "
            val shortTitle = truncateUtf8(episodeTitle, allowedTitleBytes).trimEnd(' ', '.', '-')
            if (shortTitle.isNotBlank()) {
                return "$fixedPrefix - $shortTitle$suffix"
            }
        }
        val allowedSeriesBytes = (maxBaseBytes - episodeCode.length - 3).coerceAtLeast(12)
        val shortSeries = truncateUtf8(seriesName, allowedSeriesBytes).trimEnd(' ', '.', '-').ifBlank { "Serie" }
        return "$shortSeries - $episodeCode$suffix"
    }

    private fun extractReleaseYear(releaseInfo: String?): String? {
        val raw = releaseInfo?.trim()?.takeIf { it.isNotBlank() } ?: return null
        return releaseYearPattern.find(raw)?.groupValues?.get(1)
    }

    private fun extractRelativeAfterMarker(localPath: String, marker: String): String? {
        val normalized = localPath.trim().replace('\\', '/')
        val idx = normalized.indexOf(marker)
        if (idx < 0) return null
        val rel = normalized.substring(idx + marker.length).trim('/')
        if (rel.isEmpty()) return null
        val segments = rel.split('/')
        if (segments.any { it.isEmpty() || it == "." || it == ".." }) return null
        return rel
    }

    private fun stripKnownVideoExtension(path: String): String {
        val dot = path.lastIndexOf('.')
        val slash = path.lastIndexOf('/')
        if (dot <= slash + 1 || dot == path.lastIndex) return path
        val ext = path.substring(dot + 1).lowercase()
        return if (ext in knownVideoExtensions) path.substring(0, dot) else path
    }

    private fun truncateUtf8(text: String, maxBytes: Int): String {
        if (maxBytes <= 0) return ""
        if (text.encodeToByteArray().size <= maxBytes) return text
        val out = StringBuilder(text.length)
        var usedBytes = 0
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            val unit = if (ch.isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()) {
                i += 2
                charArrayOf(ch, text[i - 1]).concatToString()
            } else {
                i += 1
                ch.toString()
            }
            val unitBytes = unit.encodeToByteArray().size
            if (usedBytes + unitBytes > maxBytes) break
            out.append(unit)
            usedBytes += unitBytes
        }
        return out.toString()
    }

    private fun stableHexHash128(input: String): String {
        val bytes = input.encodeToByteArray()
        var h1 = fnvOffsetBasis1
        var h2 = fnvOffsetBasis2
        for (b in bytes) {
            val v = (b.toInt() and 0xFF).toLong()
            h1 = (h1 xor v) * fnvPrime
            h2 = (h2 xor (v xor 0x5AL)) * fnvPrime
        }
        return longToHex16(h1) + longToHex16(h2)
    }

    private fun longToHex16(value: Long): String {
        val digits = "0123456789abcdef"
        val chars = CharArray(16)
        for (i in 0 until 16) {
            val shift = (15 - i) * 4
            chars[i] = digits[((value ushr shift) and 0xFL).toInt()]
        }
        return chars.concatToString()
    }
}
