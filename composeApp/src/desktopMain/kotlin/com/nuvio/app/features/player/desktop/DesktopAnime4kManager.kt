package com.nuvio.app.features.player.desktop

import co.touchlab.kermit.Logger
import com.nuvio.app.core.storage.DesktopStorage
import com.nuvio.app.features.player.DesktopAnime4kMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.zip.ZipInputStream
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

sealed interface Anime4kStatus {
    data object Idle : Anime4kStatus
    data object Downloading : Anime4kStatus
    data object Ready : Anime4kStatus
    data class Error(val message: String) : Anime4kStatus
}

object DesktopAnime4kManager {
    private const val RELEASE_BASE = "https://github.com/Tama47/Anime4K/releases/download/v4.0.1/"
    private val log = Logger.withTag("Anime4K")
    private val downloadMutex = Mutex()
    private val httpClient: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(30))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build()

    private val _status = MutableStateFlow<Anime4kStatus>(Anime4kStatus.Idle)
    val status: StateFlow<Anime4kStatus> = _status.asStateFlow()

    private val rootDir: Path
        get() = DesktopStorage.rootDir.resolve("shaders").resolve("anime4k").also { it.createDirectories() }

    private fun isWindows(): Boolean = DesktopHostOs.current == DesktopHostOs.WINDOWS

    private fun assetName(mode: DesktopAnime4kMode): String? = when (mode) {
        DesktopAnime4kMode.OFF -> null
        DesktopAnime4kMode.LOW -> if (isWindows()) "GLSL_Windows_Low-end.zip" else "GLSL_Mac_Linux_Low-end.zip"
        DesktopAnime4kMode.HIGH -> if (isWindows()) "GLSL_Windows_High-end.zip" else "GLSL_Mac_Linux_High-end.zip"
    }

    suspend fun resolveShaderList(mode: DesktopAnime4kMode): String {
        if (mode == DesktopAnime4kMode.OFF) {
            _status.value = Anime4kStatus.Idle
            return ""
        }
        val asset = assetName(mode) ?: return ""
        return downloadMutex.withLock {
            try {
                withContext(Dispatchers.IO) {
                    val presetDir = rootDir.resolve(mode.storageValue)
                    val mpvConf = presetDir.resolve("mpv.conf")
                    val existingGlsl = findGlslFiles(presetDir)
                    if (!mpvConf.exists() && existingGlsl.isEmpty()) {
                        _status.value = Anime4kStatus.Downloading
                        downloadAndExtract(RELEASE_BASE + asset, presetDir)
                    }
                    val separator = if (isWindows()) ";" else ":"
                    val parsed = if (mpvConf.exists()) {
                        parseMpvConfShaderList(mpvConf.readText(), presetDir, separator)
                    } else {
                        ""
                    }
                    val resolved = parsed.ifBlank {
                        fallbackShaderList(presetDir, separator)
                    }
                    if (resolved.isNotBlank()) {
                        _status.value = Anime4kStatus.Ready
                    } else {
                        _status.value = Anime4kStatus.Error("Keine Shader gefunden")
                    }
                    resolved
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                log.w(error) { "Failed to prepare Anime4K preset=${mode.storageValue}" }
                _status.value = Anime4kStatus.Error(error.message ?: "Download fehlgeschlagen")
                ""
            }
        }
    }

    private fun downloadAndExtract(url: String, targetDir: Path) {
        targetDir.createDirectories()
        val zipPath = Files.createTempFile("anime4k-", ".zip")
        try {
            val request = HttpRequest.newBuilder()
                .uri(URI(url))
                .timeout(Duration.ofSeconds(60))
                .header("User-Agent", "WatchParty-Desktop")
                .GET()
                .build()
            val response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream())
            if (response.statusCode() !in 200..299) {
                error("HTTP ${response.statusCode()}")
            }
            response.body().use { input ->
                Files.newOutputStream(zipPath).use { output ->
                    input.copyTo(output)
                }
            }

            val canonicalTarget = targetDir.toAbsolutePath().normalize()
            ZipInputStream(Files.newInputStream(zipPath)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val name = entry.name.replace('\\', '/').trimStart('/')
                    if (entry.isDirectory || name.startsWith("__MACOSX/") || name.isBlank()) {
                        zip.closeEntry()
                        continue
                    }
                    val fileName = name.substringAfterLast('/')
                    val shouldExtract = fileName.equals("mpv.conf", ignoreCase = true) ||
                        fileName.endsWith(".glsl", ignoreCase = true)
                    if (!shouldExtract) {
                        zip.closeEntry()
                        continue
                    }
                    val dest = canonicalTarget.resolve(fileName).normalize()
                    if (!dest.startsWith(canonicalTarget)) {
                        error("Ungültiger ZIP-Pfad: $name")
                    }
                    Files.newOutputStream(dest).use { out ->
                        zip.copyTo(out)
                    }
                    zip.closeEntry()
                }
            }
        } finally {
            runCatching { Files.deleteIfExists(zipPath) }
        }
    }

    private fun findGlslFiles(dir: Path): List<Path> {
        if (!dir.exists()) return emptyList()
        return Files.list(dir).use { stream ->
            stream.filter { it.isRegularFile() && it.fileName.toString().endsWith(".glsl", ignoreCase = true) }
                .sorted()
                .toList()
        }
    }

    internal fun parseMpvConfShaderList(
        mpvConfText: String,
        shaderDir: Path,
        separator: String,
    ): String {
        val rawValue = mpvConfText
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith('#') }
            .mapNotNull { line ->
                val match = Regex("""^glsl-shaders\s*=\s*(.+)$""").find(line) ?: return@mapNotNull null
                match.groupValues[1].trim().trim('"', '\'')
            }
            .lastOrNull()
            ?: return ""

        val resolvedPaths = rawValue
            .split(';', ':')
            .mapNotNull { rawEntry ->
                val clean = rawEntry.trim().trim('"', '\'')
                if (clean.isBlank()) return@mapNotNull null
                val fileName = clean
                    .replace('\\', '/')
                    .substringAfterLast('/')
                    .takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                val candidate = shaderDir.resolve(fileName).toAbsolutePath().normalize()
                if (Files.exists(candidate)) candidate.toString() else null
            }

        return resolvedPaths.joinToString(separator)
    }

    private fun fallbackShaderList(shaderDir: Path, separator: String): String {
        val preferredOrder = listOf(
            "Anime4K_Clamp_Highlights.glsl",
            "Anime4K_Restore_CNN_VL.glsl",
            "Anime4K_Restore_CNN_M.glsl",
            "Anime4K_Upscale_CNN_x2_VL.glsl",
            "Anime4K_Upscale_CNN_x2_M.glsl",
            "Anime4K_AutoDownscalePre_x2.glsl",
            "Anime4K_AutoDownscalePre_x4.glsl",
            "Anime4K_Upscale_CNN_x2_M.glsl",
            "Anime4K_Upscale_CNN_x2_S.glsl",
        )
        val existingByName = findGlslFiles(shaderDir)
            .associateBy { it.fileName.toString() }
        val chosen = preferredOrder.mapNotNull { name -> existingByName[name]?.toAbsolutePath()?.normalize()?.toString() }
        return if (chosen.isNotEmpty()) {
            chosen.joinToString(separator)
        } else {
            findGlslFiles(shaderDir).joinToString(separator) { it.toAbsolutePath().normalize().toString() }
        }
    }
}
