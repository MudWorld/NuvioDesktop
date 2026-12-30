package com.nuvio.app.features.downloads

import com.nuvio.app.features.player.addonSubtitleRequests
import com.nuvio.app.features.streams.StreamItem
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.getString

object DownloadsRepository {
    private const val MaxDownloadAttempts = 3

    private val _uiState = MutableStateFlow(DownloadsUiState())
    val uiState: StateFlow<DownloadsUiState> = _uiState.asStateFlow()

    private val _hasUnseenCompleted = MutableStateFlow(false)
    val hasUnseenCompleted: StateFlow<Boolean> = _hasUnseenCompleted.asStateFlow()

    private val activeHandles = mutableMapOf<String, DownloadsTaskHandle>()
    private val smartScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
    private const val SmartDownloadsKey = "watchparty_smart_downloads_v2"
    private val _smartDownloads = MutableStateFlow(false)
    /** Netflix-style Smart Downloads: opt-in so offline downloads are never silently deleted unless enabled. */
    val smartDownloads: StateFlow<Boolean> = _smartDownloads.asStateFlow()
    private var hasLoaded = false
    private var nextDownloadOrdinal = 0L
    private var lastEnqueuedAtEpochMs = 0L

    fun ensureLoaded() {
        if (hasLoaded) return
        loadFromDisk()
        _smartDownloads.value = runCatching {
            com.nuvio.app.features.streams.StreamLinkCacheStorage.loadEntry(SmartDownloadsKey)
        }.getOrNull() == "1"
        if (_smartDownloads.value) {
            removeWatchedDownloads()
        } else {
            clearAllWatchedMarks()
        }
    }

    fun setSmartDownloads(enabled: Boolean) {
        _smartDownloads.value = enabled
        runCatching {
            com.nuvio.app.features.streams.StreamLinkCacheStorage.saveEntry(SmartDownloadsKey, if (enabled) "1" else "0")
        }
        if (!enabled) {
            clearAllWatchedMarks()
        }
    }

    /** Clears a pending watched mark when the user opens a download to watch or rewatch it. */
    fun clearWatchedMark(downloadId: String) {
        ensureLoaded()
        val item = _uiState.value.items.firstOrNull { it.id == downloadId } ?: return
        if (item.watchedAtEpochMs != null) {
            mutateItem(downloadId) { it.copy(watchedAtEpochMs = null) }
        }
    }

    private fun clearAllWatchedMarks() {
        if (_uiState.value.items.none { it.watchedAtEpochMs != null }) return
        publish { items ->
            items.map { item ->
                if (item.watchedAtEpochMs != null) item.copy(watchedAtEpochMs = null) else item
            }
        }
        persist()
    }

    /** Smart Downloads: removes episode downloads that were genuinely watched to the end (never movies, never active playback). */
    fun removeWatchedDownloads(exceptVideoId: String? = null) {
        if (!_smartDownloads.value) return
        _uiState.value.items
            .filter {
                it.isEpisode &&
                    it.watchedAtEpochMs != null &&
                    it.status == DownloadStatus.Completed &&
                    it.videoId != exceptVideoId
            }
            .forEach { cancelDownload(it.id) }
    }

    /**
     * Smart Downloads, called by the player when a downloaded episode was genuinely watched to the end:
     * marks it for removal and downloads the next episode (best downloadable link by the learned provider preference).
     */
    fun onDownloadedEpisodeWatched(item: DownloadItem, next: com.nuvio.app.features.details.MetaVideo?) {
        ensureLoaded()
        if (!_smartDownloads.value || !item.isEpisode) return
        if (item.watchedAtEpochMs == null) mutateItem(item.id) { it.copy(watchedAtEpochMs = DownloadsClock.nowEpochMs()) }
        // part 1 of a split episode: the episode is only done after its last part
        val totalParts = item.partLabel?.let { splitPartLabelPattern.find(it)?.groupValues?.get(2)?.toIntOrNull() } ?: 1
        if (item.partIndex < totalParts) return
        if (next == null || next.season == null || next.episode == null) return
        val alreadyThere = _uiState.value.items.any {
            it.parentMetaId == item.parentMetaId && it.seasonNumber == next.season && it.episodeNumber == next.episode
        }
        if (alreadyThere) return
        downloadAutomatically(
            AutoDownloadRequest(
                contentType = item.contentType,
                videoId = next.id,
                parentMetaId = item.parentMetaId,
                parentMetaType = item.parentMetaType,
                title = item.title,
                logo = item.logo,
                poster = item.poster,
                background = item.background,
                seasonNumber = next.season,
                episodeNumber = next.episode,
                episodeTitle = next.title,
                episodeThumbnail = next.thumbnail,
            ),
            showToasts = false,
        )
    }

    // ---- WatchParty: one-tap downloads ---------------------------------------------------------------------------

    /** Titles whose best link is being searched right now (logical key -> request), shown as a spinning ring. */
    private val _resolving = MutableStateFlow<Map<String, AutoDownloadRequest>>(emptyMap())
    val resolving: StateFlow<Map<String, AutoDownloadRequest>> = _resolving.asStateFlow()
    private val resolveMutex = kotlinx.coroutines.sync.Mutex()

    fun logicalKeyFor(parentMetaId: String, seasonNumber: Int?, episodeNumber: Int?): String =
        buildLogicalKey(parentMetaId, seasonNumber, episodeNumber)

    /** The download of one episode (or film), by its video id or by series + season + episode. */
    fun downloadFor(parentMetaId: String, seasonNumber: Int?, episodeNumber: Int?, videoId: String? = null): DownloadItem? {
        return downloadsForEpisode(parentMetaId, seasonNumber, episodeNumber, videoId).episodeAggregate()
    }

    /** Every part of one episode (one item unless German TV split it). */
    fun downloadsForEpisode(parentMetaId: String, seasonNumber: Int?, episodeNumber: Int?, videoId: String? = null): List<DownloadItem> {
        val items = _uiState.value.items
        val key = buildLogicalKey(parentMetaId, seasonNumber, episodeNumber)
        return items.filter { it.episodeContentKey == key }.ifEmpty {
            videoId?.takeIf { it.isNotBlank() }?.let { id -> items.filter { it.videoId == id } }.orEmpty()
        }
    }

    /** Deletes an episode with all its parts. */
    fun deleteEpisode(parentMetaId: String, seasonNumber: Int?, episodeNumber: Int?, videoId: String? = null) {
        ensureLoaded()
        downloadsForEpisode(parentMetaId, seasonNumber, episodeNumber, videoId).forEach { cancelDownload(it.id) }
    }

    /** The finished download of part [partLabel] ("Teil 2/2") of an episode, for the player. */
    fun downloadedSplitPart(parentMetaId: String, seasonNumber: Int?, episodeNumber: Int?, partLabel: String): DownloadItem? {
        ensureLoaded()
        return downloadsForEpisode(parentMetaId, seasonNumber, episodeNumber)
            .firstOrNull { it.partLabel == partLabel && it.hasPlayableLocalFile() }
    }

    /**
     * Netflix-style download: searches the links of this episode (or film) like playback does, takes the best
     * downloadable MP4 by the learned provider preference (SmartStreamSelector) and puts it into the queue.
     */
    fun downloadAutomatically(request: AutoDownloadRequest, showToasts: Boolean = true) {
        ensureLoaded()
        val key = buildLogicalKey(request.parentMetaId, request.seasonNumber, request.episodeNumber)
        val existing = downloadFor(request.parentMetaId, request.seasonNumber, request.episodeNumber, request.videoId)
        if (existing != null && existing.status != DownloadStatus.Failed) {
            if (showToasts) {
                com.nuvio.app.core.ui.NuvioToastController.show(
                    if (existing.status == DownloadStatus.Completed) "Schon heruntergeladen" else "Ist schon in deinen Downloads",
                )
            }
            if (existing.status == DownloadStatus.Paused) resumeDownload(existing.id)
            return
        }
        if (key in _resolving.value) return
        _resolving.update { it + (key to request) }
        if (showToasts) com.nuvio.app.core.ui.NuvioToastController.show("Download wird vorbereitet …")
        smartScope.launch {
            try {
                val parts = resolveMutex.withLock {
                    if (key !in _resolving.value) emptyList() else findBestDownloadStreams(request)
                }
                if (key !in _resolving.value) return@launch
                if (parts.isEmpty()) {
                    if (showToasts) com.nuvio.app.core.ui.NuvioToastController.show("Kein herunterladbarer MP4-Link gefunden")
                    return@launch
                }
                if (showToasts && parts.size > 1) {
                    com.nuvio.app.core.ui.NuvioToastController.show("Folge in ${parts.size} Teilen – alle Teile werden geladen")
                }
                var result = DownloadEnqueueResult.Started
                for (stream in parts) {
                    val partKey = buildLogicalKey(request.parentMetaId, request.seasonNumber, request.episodeNumber) +
                        (splitPartLabelPattern.find(stream.name.orEmpty())?.groupValues?.get(1)?.toIntOrNull()
                            ?.takeIf { it > 1 && request.seasonNumber != null }?.let { "|p$it" } ?: "")
                    // a part that is already on the device stays (only the failed part is loaded again)
                    if (_uiState.value.items.any { it.logicalContentKey == partKey && it.status == DownloadStatus.Completed }) continue
                    result = enqueueFromStream(
                    contentType = request.contentType,
                    videoId = request.videoId,
                    parentMetaId = request.parentMetaId,
                    parentMetaType = request.parentMetaType,
                    title = request.title,
                    logo = request.logo,
                    poster = request.poster,
                    background = request.background,
                    seasonNumber = request.seasonNumber,
                    episodeNumber = request.episodeNumber,
                    episodeTitle = request.episodeTitle,
                    episodeThumbnail = request.episodeThumbnail,
                    stream = stream,
                    autoDownload = true,
                    triedHosts = (request.excludeHosts + urlHost(stream.playableDirectUrl)).filter { it.isNotBlank() }.distinct(),
                    )
                }
                if (showToasts && result != DownloadEnqueueResult.Started && result != DownloadEnqueueResult.Replaced) {
                    com.nuvio.app.core.ui.NuvioToastController.show(result.toastMessage())
                }
            } finally {
                _resolving.update { it - key }
            }
        }
    }

    /**
     * WatchParty: batch one-tap downloads (multi-selected episodes or full season).
     * Registers all episodes immediately in [resolving] so badges and the queue badge appear right away,
     * then resolves stream links strictly in episode order while already-found episodes start downloading.
     */
    fun downloadBatchAutomatically(requests: List<AutoDownloadRequest>) {
        ensureLoaded()
        if (requests.isEmpty()) return
        val plan = planBatchAutoDownloads(
            requests = requests,
            existingItems = _uiState.value.items,
            resolvingKeys = _resolving.value.keys,
        )
        plan.pausedDownloadIdsToResume.forEach(::resumeDownload)

        if (plan.requestsToResolve.isEmpty()) {
            val message = when {
                plan.pausedDownloadIdsToResume.size == 1 -> "Download wird fortgesetzt"
                plan.pausedDownloadIdsToResume.size > 1 -> "${plan.pausedDownloadIdsToResume.size} Downloads werden fortgesetzt"
                else -> "Alle ausgewählten Folgen sind schon heruntergeladen"
            }
            com.nuvio.app.core.ui.NuvioToastController.show(message)
            return
        }

        val entries = plan.requestsToResolve.map { req ->
            buildLogicalKey(req.parentMetaId, req.seasonNumber, req.episodeNumber) to req
        }
        _resolving.update { current -> current + entries }

        val totalStarted = entries.size + plan.pausedDownloadIdsToResume.size
        com.nuvio.app.core.ui.NuvioToastController.show(
            if (totalStarted == 1) "Download wird vorbereitet …" else "$totalStarted Folgen werden vorbereitet …",
        )

        smartScope.launch {
            var missingLinks = 0
            for ((key, request) in entries) {
                try {
                    if (key !in _resolving.value) continue
                    val parts = resolveMutex.withLock {
                        if (key !in _resolving.value) emptyList() else findBestDownloadStreams(request)
                    }
                    if (key !in _resolving.value) continue
                    if (parts.isEmpty()) {
                        missingLinks += 1
                        continue
                    }
                    for (stream in parts) {
                        val partKey = buildLogicalKey(request.parentMetaId, request.seasonNumber, request.episodeNumber) +
                            (splitPartLabelPattern.find(stream.name.orEmpty())?.groupValues?.get(1)?.toIntOrNull()
                                ?.takeIf { it > 1 && request.seasonNumber != null }?.let { "|p$it" } ?: "")
                        if (_uiState.value.items.any { it.logicalContentKey == partKey && it.status == DownloadStatus.Completed }) continue
                        enqueueFromStream(
                            contentType = request.contentType,
                            videoId = request.videoId,
                            parentMetaId = request.parentMetaId,
                            parentMetaType = request.parentMetaType,
                            title = request.title,
                            logo = request.logo,
                            poster = request.poster,
                            background = request.background,
                            seasonNumber = request.seasonNumber,
                            episodeNumber = request.episodeNumber,
                            episodeTitle = request.episodeTitle,
                            episodeThumbnail = request.episodeThumbnail,
                            stream = stream,
                            autoDownload = true,
                            triedHosts = (request.excludeHosts + urlHost(stream.playableDirectUrl)).filter { it.isNotBlank() }.distinct(),
                        )
                    }
                } finally {
                    _resolving.update { it - key }
                }
            }
            if (missingLinks > 0) {
                com.nuvio.app.core.ui.NuvioToastController.show(
                    if (missingLinks == 1) {
                        "Bei 1 Folge wurde kein herunterladbarer Link gefunden"
                    } else {
                        "Bei $missingLinks Folgen wurde kein herunterladbarer Link gefunden"
                    },
                )
            }
        }
    }

    /**
     * WatchParty: a one-tap download whose source failed (three attempts) is searched again without the hosts that
     * failed, up to four hosts; a part that is already on the device stays.
     */
    private fun switchToNextSource(downloadId: String) {
        val item = _uiState.value.items.firstOrNull { it.id == downloadId } ?: return
        if (item.status != DownloadStatus.Failed || !item.autoDownload) return
        val tried = (item.triedHosts + urlHost(item.sourceUrl)).filter { it.isNotBlank() }.distinct()
        if (tried.size >= 4) return
        downloadAutomatically(
            AutoDownloadRequest(
                excludeHosts = tried,
                contentType = item.contentType,
                videoId = item.videoId,
                parentMetaId = item.parentMetaId,
                parentMetaType = item.parentMetaType,
                title = item.title,
                logo = item.logo,
                poster = item.poster,
                background = item.background,
                seasonNumber = item.seasonNumber,
                episodeNumber = item.episodeNumber,
                episodeTitle = item.episodeTitle,
                episodeThumbnail = item.episodeThumbnail,
            ),
            showToasts = false,
        )
    }

    /** Stops a link search that has not found a link yet. */
    fun cancelResolving(key: String) {
        _resolving.update { it - key }
    }

    /**
     * The best link, plus the other parts when German TV split the episode ("Teil 1/2", "Teil 2/2"): same hoster
     * as part 1 when possible.
     */
    private suspend fun findBestDownloadStreams(request: AutoDownloadRequest): List<StreamItem> {
        val best = findBestDownloadStream(request) ?: return emptyList()
        val match = splitPartLabelPattern.find(best.name.orEmpty()) ?: return listOf(best)
        val total = match.groupValues[2].toIntOrNull() ?: return listOf(best)
        if (total < 2) return listOf(best)
        val host = urlHost(best.playableDirectUrl)
        val candidates = lastDownloadCandidates
        val parts = (1..total).map { part ->
            val label = "Teil $part/$total"
            if (best.name?.contains(label) == true) best else {
                val withLabel = candidates.filter { it.name?.contains(label) == true }
                withLabel.firstOrNull { urlHost(it.playableDirectUrl) == host } ?: withLabel.firstOrNull()
            }
        }
        return parts.filterNotNull()
    }

    /** Downloadable links seen by the last link search, best first (used to find the other parts). */
    private var lastDownloadCandidates: List<StreamItem> = emptyList()

    private suspend fun findBestDownloadStream(request: AutoDownloadRequest): StreamItem? {
        val streams = com.nuvio.app.features.player.PlayerStreamsRepository
        val selector = com.nuvio.app.features.streams.SmartStreamSelector
        val seriesKey = request.parentMetaId.takeIf { request.seasonNumber != null }
        streams.loadDownloadStreams(
            type = request.contentType,
            videoId = request.videoId,
            season = request.seasonNumber,
            episode = request.episodeNumber,
        )
        try {
            // up to 60 s, like playback: take the best link once every provider answered, or after 20 s
            for (attempt in 0 until 120) {
                val state = streams.downloadStreamsState.value
                val loading = state.isAnyLoading || state.groups.any { it.isLoading }
                val downloadable = state.groups.flatMap { it.streams }
                    .filter { it.playableDirectUrl?.isSupportedDownloadUrl() == true }
                val ranked = selector.rank(downloadable, seriesKey)
                    .filter { urlHost(it.playableDirectUrl) !in request.excludeHosts }
                if (ranked.isNotEmpty() && (!loading || attempt >= 40)) {
                    val mp4Candidates = ranked.filter {
                        selector.format(it) != com.nuvio.app.features.streams.SmartStreamSelector.Format.HLS
                    }
                    val hlsCandidates = ranked.filter {
                        selector.format(it) == com.nuvio.app.features.streams.SmartStreamSelector.Format.HLS
                    }
                    if (mp4Candidates.isNotEmpty()) {
                        val mp4Choice = DownloadSpeedTest.pickFastestMeasured(mp4Candidates)
                        if (shouldCompareWithHls(mp4Choice.bytesPerSecond, hlsCandidates.isNotEmpty())) {
                            val hlsChoice = DownloadSpeedTest.pickFastestMeasured(hlsCandidates.take(2))
                            val chosen = chooseFastestBetweenMp4AndHls(mp4Choice, hlsChoice)
                            if (chosen != null && chosen.stream == hlsChoice.stream) {
                                lastDownloadCandidates = hlsCandidates + mp4Candidates
                                return chosen.stream
                            }
                        }
                        lastDownloadCandidates = mp4Candidates
                        return mp4Choice.stream
                    }
                    lastDownloadCandidates = ranked
                    return DownloadSpeedTest.pickFastest(hlsCandidates.ifEmpty { ranked })
                }
                if (!loading && attempt > 10) return null
                if (_resolving.value.none { it.value == request }) return null
                kotlinx.coroutines.delay(500L)
            }
            return null
        } finally {
            streams.stopDownloadStreams()
        }
    }

    /** Queue size and progress for the top-right download ring. */
    fun queueProgress(state: DownloadsUiState = _uiState.value): Float? {
        val active = state.items.filter { it.isActive || it.status == DownloadStatus.Paused }
        if (active.isEmpty()) return null
        val total = active.sumOf { it.totalBytes ?: 0L }
        if (total <= 0L) return null
        return (active.sumOf { it.downloadedBytes }.toDouble() / total.toDouble()).toFloat().coerceIn(0f, 1f)
    }

    /** Deletes several downloads at once (selection mode of the Downloads page). */
    fun deleteItems(ids: Collection<String>) {
        ensureLoaded()
        ids.toList().forEach(::cancelDownload)
    }

    fun onProfileChanged() {
        loadFromDisk()
    }

    fun markCompletedSeen() {
        _hasUnseenCompleted.value = false
    }

    fun clearLocalState() {
        activeHandles.values.forEach(DownloadsTaskHandle::cancel)
        activeHandles.clear()
        hasLoaded = false
        _hasUnseenCompleted.value = false
        _uiState.value = DownloadsUiState()
        notifyLiveStatusPlatform()
    }

    /** The download whose file is playing right now. */
    fun findDownloadByLocalUri(localFileUri: String?): DownloadItem? {
        val uri = localFileUri?.trim()?.takeIf { it.isNotBlank() && !it.startsWith("http") } ?: return null
        ensureLoaded()
        val name = uri.substringAfterLast('/').replace("%20", " ")
        return _uiState.value.items.firstOrNull { it.localFileUri == uri }
            ?: _uiState.value.items.firstOrNull { it.status == DownloadStatus.Completed && it.fileName == name }
    }

    fun findPlayableDownloadByVideoId(videoId: String?): DownloadItem? {
        ensureLoaded()
        val normalizedVideoId = videoId?.trim().orEmpty()
        if (normalizedVideoId.isBlank()) return null
        return _uiState.value.items.sortedBy { it.partIndex }.firstOrNull { item ->
            item.videoId == normalizedVideoId && item.hasPlayableLocalFile()
        }
    }

    fun findPlayableDownload(
        parentMetaId: String,
        seasonNumber: Int? = null,
        episodeNumber: Int? = null,
        videoId: String? = null,
    ): DownloadItem? {
        ensureLoaded()
        // a split episode always starts with part 1
        val items = _uiState.value.items.sortedBy { it.partIndex }
        val normalizedParentMetaId = parentMetaId.trim()

        findPlayableDownloadByVideoId(videoId)?.let { return it }

        return if (seasonNumber != null && episodeNumber != null) {
            items.firstOrNull { item ->
                item.parentMetaId == normalizedParentMetaId &&
                    item.seasonNumber == seasonNumber &&
                    item.episodeNumber == episodeNumber &&
                    item.hasPlayableLocalFile()
            }
        } else {
            items.firstOrNull { item ->
                item.parentMetaId == normalizedParentMetaId &&
                    item.seasonNumber == null &&
                    item.episodeNumber == null &&
                    item.hasPlayableLocalFile()
            }
        }
    }

    fun playableLocalFileUri(item: DownloadItem): String? {
        ensureLoaded()
        if (item.status != DownloadStatus.Completed) return null
        val resolvedUri = DownloadsPlatformDownloader.resolveLocalFileUri(
            localFileUri = item.localFileUri,
            destinationFileName = item.fileName,
        ) ?: return null

        if (resolvedUri != item.localFileUri) {
            mutateItem(item.id) { current ->
                if (current.fileName == item.fileName) {
                    current.copy(
                        localFileUri = resolvedUri,
                        updatedAtEpochMs = DownloadsClock.nowEpochMs(),
                    )
                } else {
                    current
                }
            }
        }

        return resolvedUri
    }

    fun enqueueFromStream(
        contentType: String,
        videoId: String,
        parentMetaId: String,
        parentMetaType: String,
        title: String,
        logo: String?,
        poster: String?,
        background: String?,
        seasonNumber: Int?,
        episodeNumber: Int?,
        episodeTitle: String?,
        episodeThumbnail: String?,
        stream: StreamItem,
        autoDownload: Boolean = false,
        triedHosts: List<String> = emptyList(),
    ): DownloadEnqueueResult {
        ensureLoaded()

        val sourceUrl = stream.playableDirectUrl
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: return DownloadEnqueueResult.MissingUrl

        if (!sourceUrl.isSupportedDownloadUrl()) {
            return DownloadEnqueueResult.UnsupportedFormat
        }

        // strictly increasing, so the queue keeps the order (part 1 before part 2)
        val now = maxOf(DownloadsClock.nowEpochMs(), lastEnqueuedAtEpochMs + 1).also { lastEnqueuedAtEpochMs = it }
        val partLabel = if (seasonNumber != null && episodeNumber != null) {
            splitPartLabelPattern.find(stream.name.orEmpty())?.value
        } else {
            null
        }
        val partIndex = partLabel?.let { splitPartLabelPattern.find(it)?.groupValues?.get(1)?.toIntOrNull() } ?: 1
        val logicalKey = buildLogicalKey(
            parentMetaId = parentMetaId,
            seasonNumber = seasonNumber,
            episodeNumber = episodeNumber,
        ) + if (partIndex > 1) "|p$partIndex" else ""

        var replacedExisting = false
        val existing = _uiState.value.items.firstOrNull { it.logicalContentKey == logicalKey }
        if (existing != null) {
            replacedExisting = true
            activeHandles.remove(existing.id)?.cancel()
            DownloadsPlatformDownloader.removeFile(playableLocalFileUri(existing) ?: existing.localFileUri)
            DownloadsPlatformDownloader.removePartialFile(existing.fileName)
        }

        val downloadId = nextDownloadId(now)
        // WatchParty: episode text and runtime from the details already loaded, kept for offline viewing
        val cachedMeta = runCatching {
            com.nuvio.app.features.details.MetaDetailsRepository.peek(parentMetaType, parentMetaId)
        }.getOrNull()
        val cachedVideo = cachedMeta?.videos?.firstOrNull { it.id == videoId }
            ?: cachedMeta?.videos?.firstOrNull { it.season == seasonNumber && it.episode == episodeNumber && seasonNumber != null }
        val fileName = buildFileName(
            title = title,
            seasonNumber = seasonNumber,
            episodeNumber = episodeNumber,
            episodeTitle = listOfNotNull(episodeTitle, partLabel).joinToString(" "),
            fallbackTitle = stream.streamLabel,
            sourceUrl = sourceUrl,
            downloadId = downloadId,
        )

        val item = DownloadItem(
            id = downloadId,
            contentType = contentType,
            parentMetaId = parentMetaId,
            parentMetaType = parentMetaType,
            videoId = videoId,
            title = title,
            logo = logo,
            poster = poster,
            background = background,
            seasonNumber = seasonNumber,
            episodeNumber = episodeNumber,
            episodeTitle = episodeTitle,
            episodeThumbnail = episodeThumbnail ?: cachedVideo?.thumbnail,
            episodeOverview = cachedVideo?.overview?.takeIf { it.isNotBlank() },
            episodeRuntimeMinutes = cachedVideo?.runtime,
            showDescription = cachedMeta?.description?.takeIf { it.isNotBlank() },
            partLabel = partLabel,
            releaseInfo = cachedMeta?.releaseInfo?.takeIf { it.isNotBlank() },
            imdbRating = cachedMeta?.imdbRating?.takeIf { it.isNotBlank() },
            ageRating = cachedMeta?.ageRating?.takeIf { it.isNotBlank() },
            metaRuntime = cachedMeta?.runtime?.takeIf { it.isNotBlank() },
            genres = cachedMeta?.genres.orEmpty().take(4),
            director = cachedMeta?.director.orEmpty().take(2),
            autoDownload = autoDownload,
            triedHosts = triedHosts,
            streamTitle = stream.streamLabel,
            streamSubtitle = stream.streamSubtitle,
            providerName = stream.addonName,
            providerAddonId = stream.addonId,
            sourceUrl = sourceUrl,
            sourceHeaders = sanitizeRequestHeaders(stream.behaviorHints.proxyHeaders?.request),
            sourceResponseHeaders = sanitizeResponseHeaders(stream.behaviorHints.proxyHeaders?.response),
            subtitleRequests = addonSubtitleRequests(contentType, videoId),
            sourceSubtitles = stream.externalSubtitles,
            localFileUri = null,
            fileName = fileName,
            // WatchParty: one download at a time, the others wait in the queue
            status = if (hasRunningDownload()) DownloadStatus.Queued else DownloadStatus.Downloading,
            downloadedBytes = 0L,
            totalBytes = null,
            errorMessage = null,
            createdAtEpochMs = now,
            updatedAtEpochMs = now,
        )

        publish { items -> listOf(item) + items.filterNot { it.id == existing?.id } }
        persist()
        if (item.status == DownloadStatus.Downloading) startDownload(item) else pumpQueue()
        downloadArtwork(item)

        return if (replacedExisting) {
            DownloadEnqueueResult.Replaced
        } else {
            DownloadEnqueueResult.Started
        }
    }

    fun pauseDownload(downloadId: String) {
        ensureLoaded()
        val item = _uiState.value.items.firstOrNull { it.id == downloadId } ?: return
        if (item.status != DownloadStatus.Downloading && item.status != DownloadStatus.Queued) return

        activeHandles.remove(downloadId)?.cancel()
        mutateItem(downloadId) { current ->
            current.copy(
                status = DownloadStatus.Paused,
                updatedAtEpochMs = DownloadsClock.nowEpochMs(),
                errorMessage = null,
            )
        }
        pumpQueue()
    }

    fun pauseActiveDownloads() {
        ensureLoaded()
        requeueActiveDownloads()
    }

    fun resumeDownload(downloadId: String) {
        ensureLoaded()
        val item = _uiState.value.items.firstOrNull { it.id == downloadId } ?: return
        if (item.status != DownloadStatus.Paused && item.status != DownloadStatus.Failed) return

        val reset = item.copy(
            status = DownloadStatus.Queued,
            errorMessage = null,
            localFileUri = null,
            updatedAtEpochMs = DownloadsClock.nowEpochMs(),
        )

        replaceItem(reset)
        persist()
        pumpQueue()
    }

    /** True while a download is transferring. */
    fun hasRunningDownload(): Boolean = _uiState.value.items.any { it.status == DownloadStatus.Downloading }

    /**
     * WatchParty: starts up to [DOWNLOAD_QUEUE_CONCURRENCY] queued downloads at a time (oldest first).
     * Called after every change, on app start and when the app comes back to the foreground.
     */
    private val pumping = MutableStateFlow(false)
    private val pumpRequests = MutableStateFlow(0)

    fun pumpQueue() {
        if (!hasLoaded) return
        // two downloads can end at the same moment: the second call is not lost, the first one looks again
        pumpRequests.update { it + 1 }
        while (pumping.compareAndSet(expect = false, update = true)) {
            val seen = pumpRequests.value
            try {
                pumpQueueOnce()
            } finally {
                pumping.value = false
            }
            if (pumpRequests.value == seen) return
        }
    }

    private fun pumpQueueOnce() {
        run {
            val items = _uiState.value.items
            val running = items.filter { it.status == DownloadStatus.Downloading }
            running.filter { it.id !in activeHandles }.forEach { startDownload(it) }
            var runningCount = running.size
            if (runningCount >= DOWNLOAD_QUEUE_CONCURRENCY) return
            val queued = items
                .filter { it.status == DownloadStatus.Queued }
                .sortedBy { it.createdAtEpochMs }
            for (next in queued) {
                if (runningCount >= DOWNLOAD_QUEUE_CONCURRENCY) break
                val started = next.copy(status = DownloadStatus.Downloading, updatedAtEpochMs = DownloadsClock.nowEpochMs())
                replaceItem(started)
                persist()
                startDownload(started)
                runningCount += 1
            }
        }
    }

    /** App comes back to the foreground: continue the queue where it stopped. */
    fun resumeQueue() {
        ensureLoaded()
        pumpQueue()
    }

    /** iOS stops the app in the background: running downloads go back to the queue and continue later. */
    fun requeueActiveDownloads() {
        if (!hasLoaded) return
        _uiState.value.items.filter { it.status == DownloadStatus.Downloading }.forEach { item ->
            activeHandles.remove(item.id)?.cancel()
            mutateItem(item.id) { it.copy(status = DownloadStatus.Queued, errorMessage = null) }
        }
    }

    fun retryDownload(downloadId: String) {
        resumeDownload(downloadId)
    }

    internal fun reattachBackgroundDownload(downloadId: String) {
        if (!hasLoaded) return
        val item = _uiState.value.items.firstOrNull { it.id == downloadId } ?: return
        activeHandles.remove(downloadId)?.cancel()
        val restored = DownloadsPlatformDownloader.restoreItem(item)
        replaceItem(restored)
        persist()
        if (restored.status == DownloadStatus.Downloading) startDownload(restored)
    }

    fun cancelDownload(downloadId: String) {
        ensureLoaded()
        val item = _uiState.value.items.firstOrNull { it.id == downloadId } ?: return

        activeHandles.remove(downloadId)?.cancel()
        DownloadsPlatformDownloader.removeFile(playableLocalFileUri(item) ?: item.localFileUri)
        DownloadsPlatformDownloader.removePartialFile(item.fileName)
        removeArtwork(item)

        publish { items -> items.filterNot { it.id == downloadId } }
        persist()
        pumpQueue()
    }

    /** Removes every download of a series (or a film) at once. */
    fun deleteShow(parentMetaId: String) {
        ensureLoaded()
        _uiState.value.items.filter { it.parentMetaId == parentMetaId }.forEach { cancelDownload(it.id) }
    }

    /** Removes all downloads. */
    fun deleteAll() {
        ensureLoaded()
        _uiState.value.items.map { it.id }.forEach(::cancelDownload)
    }

    /** Poster for the Downloads screen: the copy stored with the download when there is one (works offline). */
    fun posterUri(item: DownloadItem): String? =
        item.posterFileName?.let { DownloadsPlatformDownloader.resolveLocalFileUri(null, it) } ?: item.poster ?: item.background

    /** Episode still for the Downloads screen, stored with the download when there is one. */
    fun thumbnailUri(item: DownloadItem): String? =
        item.thumbnailFileName?.let { DownloadsPlatformDownloader.resolveLocalFileUri(null, it) }
            ?: item.episodeThumbnail ?: item.background ?: item.poster

    // WatchParty: the poster and the episode still are saved next to the video, so the Downloads screen shows
    // them without internet. Same transfer code as the video, small files.
    private fun downloadArtwork(item: DownloadItem) {
        fun fetch(url: String?, suffix: String, apply: (DownloadItem, String) -> DownloadItem) {
            val source = url?.trim()?.takeIf { it.startsWith("http") } ?: return
            val fileName = "${item.id}-$suffix.jpg"
            DownloadsPlatformDownloader.start(
                request = DownloadPlatformRequest(
                    item.copy(
                        id = "${item.id}-$suffix",
                        sourceUrl = source,
                        sourceHeaders = emptyMap(),
                        sourceResponseHeaders = emptyMap(),
                        subtitleRequests = emptyList(),
                        sourceSubtitles = emptyList(),
                        fileName = fileName,
                    ),
                ),
                onProgress = { _, _ -> },
                onSuccess = { _, _ -> mutateItem(item.id) { current -> apply(current, fileName) } },
                onFailure = { },
                onPaused = { },
            )
        }
        val existingPoster = _uiState.value.items.firstOrNull {
            it.parentMetaId == item.parentMetaId && it.id != item.id && it.posterFileName != null
        }?.posterFileName
        if (existingPoster != null) {
            mutateItem(item.id) { it.copy(posterFileName = existingPoster) }
        } else {
            fetch(item.poster ?: item.background, "poster") { current, name -> current.copy(posterFileName = name) }
        }
        if (item.isEpisode) {
            fetch(item.episodeThumbnail ?: item.background, "thumb") { current, name -> current.copy(thumbnailFileName = name) }
        }
        val existingLogo = _uiState.value.items.firstOrNull {
            it.parentMetaId == item.parentMetaId && it.id != item.id && it.logoFileName != null
        }?.logoFileName
        if (existingLogo != null) {
            mutateItem(item.id) { it.copy(logoFileName = existingLogo) }
        } else {
            fetch(item.logo, "logo") { current, name -> current.copy(logoFileName = name) }
        }
        val existingBackground = _uiState.value.items.firstOrNull {
            it.parentMetaId == item.parentMetaId && it.id != item.id && it.backgroundFileName != null
        }?.backgroundFileName
        if (existingBackground != null) {
            mutateItem(item.id) { it.copy(backgroundFileName = existingBackground) }
        } else {
            fetch(item.background ?: item.episodeThumbnail ?: item.poster, "backdrop") { current, name ->
                current.copy(backgroundFileName = name)
            }
        }
    }

    /** Title logo of a series or film, stored with the download (works offline); null when there is none. */
    fun logoUri(item: DownloadItem): String? =
        item.logoFileName?.let { DownloadsPlatformDownloader.resolveLocalFileUri(null, it) }
            ?: _uiState.value.items.firstNotNullOfOrNull { other ->
                other.logoFileName?.takeIf { other.parentMetaId == item.parentMetaId }
                    ?.let { DownloadsPlatformDownloader.resolveLocalFileUri(null, it) }
            }

    /** Landscape picture of a series or film for the Downloads pages, stored with the download (works offline). */
    fun backgroundUri(item: DownloadItem): String? =
        item.backgroundFileName?.let { DownloadsPlatformDownloader.resolveLocalFileUri(null, it) }
            ?: _uiState.value.items.firstNotNullOfOrNull { other ->
                other.backgroundFileName?.takeIf { other.parentMetaId == item.parentMetaId }
                    ?.let { DownloadsPlatformDownloader.resolveLocalFileUri(null, it) }
            }
            ?: item.background ?: thumbnailUri(item)

    private fun removeArtwork(item: DownloadItem) {
        val others = _uiState.value.items.filter { it.id != item.id }
        item.posterFileName?.takeIf { name -> others.none { it.posterFileName == name } }?.let { name ->
            DownloadsPlatformDownloader.resolveLocalFileUri(null, name)?.let(DownloadsPlatformDownloader::removeFile)
        }
        item.thumbnailFileName?.let { name ->
            DownloadsPlatformDownloader.resolveLocalFileUri(null, name)?.let(DownloadsPlatformDownloader::removeFile)
        }
        item.logoFileName?.takeIf { name -> others.none { it.logoFileName == name } }?.let { name ->
            DownloadsPlatformDownloader.resolveLocalFileUri(null, name)?.let(DownloadsPlatformDownloader::removeFile)
        }
        item.backgroundFileName?.takeIf { name -> others.none { it.backgroundFileName == name } }?.let { name ->
            DownloadsPlatformDownloader.resolveLocalFileUri(null, name)?.let(DownloadsPlatformDownloader::removeFile)
        }
    }

    private fun loadFromDisk() {
        _hasUnseenCompleted.value = false
        hasLoaded = true
        val payload = DownloadsStorage.loadPayload().orEmpty().trim()
        if (payload.isEmpty()) {
            _uiState.value = DownloadsUiState()
            DownloadsPlatformDownloader.onAllItemsRestored()
            notifyLiveStatusPlatform()
            return
        }

        var shouldPersistNormalized = false
        val normalized = DownloadsCodec.decodeItems(payload)
            .map { item ->
                val statusNormalized = if (item.status == DownloadStatus.Downloading) {
                    item.copy(status = DownloadStatus.Queued, errorMessage = null)
                } else {
                    DownloadsPlatformDownloader.restoreItem(item)
                }

                val localUriNormalized = normalizeCompletedLocalFileUri(statusNormalized)
                if (localUriNormalized != item) {
                    shouldPersistNormalized = true
                }
                localUriNormalized
            }

        _uiState.value = DownloadsUiState(normalized)
        notifyLiveStatusPlatform()
        if (shouldPersistNormalized) {
            persist()
        }
        DownloadsPlatformDownloader.onAllItemsRestored()
        pumpQueue()
    }

    private fun startDownload(item: DownloadItem, attempt: Int = 1) {
        val request = DownloadPlatformRequest(item)

        val handle = DownloadsPlatformDownloader.start(
            request = request,
            onProgress = { downloadedBytes, totalBytes ->
                mutateItem(item.id) { current ->
                    if (current.status != DownloadStatus.Downloading) {
                        current
                    } else {
                        current.copy(
                            downloadedBytes = downloadedBytes.coerceAtLeast(0L),
                            totalBytes = totalBytes?.takeIf { it > 0L },
                            updatedAtEpochMs = DownloadsClock.nowEpochMs(),
                            errorMessage = null,
                        )
                    }
                }
            },
            onSuccess = { localFileUri, totalBytes ->
                activeHandles.remove(item.id)
                mutateItem(item.id) { current ->
                    if (current.status != DownloadStatus.Downloading) return@mutateItem current
                    current.copy(
                        status = DownloadStatus.Completed,
                        localFileUri = localFileUri,
                        downloadedBytes = if (totalBytes != null && totalBytes > 0L) {
                            totalBytes
                        } else {
                            current.downloadedBytes
                        },
                        totalBytes = totalBytes?.takeIf { it > 0L } ?: current.totalBytes,
                        errorMessage = null,
                        updatedAtEpochMs = DownloadsClock.nowEpochMs(),
                    )
                }
                pumpQueue()
            },
            onFailure = onFailure@ { message ->
                activeHandles.remove(item.id)
                val current = _uiState.value.items.firstOrNull { it.id == item.id }
                if (current?.status == DownloadStatus.Downloading && attempt < MaxDownloadAttempts) {
                    startDownload(current, attempt + 1)
                    return@onFailure
                }
                mutateItem(item.id) { current ->
                    if (current.status != DownloadStatus.Downloading) {
                        current
                    } else {
                        current.copy(
                            status = DownloadStatus.Failed,
                            errorMessage = message.ifBlank { runBlocking { getString(Res.string.download_failed) } },
                            updatedAtEpochMs = DownloadsClock.nowEpochMs(),
                        )
                    }
                }
                pumpQueue()
                switchToNextSource(item.id)
            },
            onPaused = {
                activeHandles.remove(item.id)
                mutateItem(item.id) { current ->
                    if (current.status != DownloadStatus.Downloading) return@mutateItem current
                    current.copy(status = DownloadStatus.Paused, errorMessage = null)
                }
                pumpQueue()
            },
        )

        activeHandles[item.id] = handle
    }

    private fun mutateItem(downloadId: String, transform: (DownloadItem) -> DownloadItem) {
        if (_uiState.value.items.none { it.id == downloadId }) return
        publish { items -> items.map { if (it.id == downloadId) transform(it) else it } }
        persist()
    }

    private fun replaceItem(item: DownloadItem) {
        publish { items -> items.map { if (it.id == item.id) item else it } }
    }

    /** Several downloads report from their own threads: [transform] always gets the newest list, no change is lost. */
    private fun publish(transform: (List<DownloadItem>) -> List<DownloadItem>) {
        var previous: DownloadsUiState
        var items: List<DownloadItem>
        do {
            previous = _uiState.value
            items = transform(previous.items)
        } while (!_uiState.compareAndSet(previous, DownloadsUiState(items)))
        val previousStatuses = previous.items.associate { it.id to it.status }
        if (items.any { it.status == DownloadStatus.Completed && previousStatuses[it.id].let { status -> status != null && status != DownloadStatus.Completed } }) {
            _hasUnseenCompleted.value = true
        }
        notifyLiveStatusPlatform()
    }

    private fun notifyLiveStatusPlatform() {
        runCatching {
            DownloadsLiveStatusPlatform.onItemsChanged(_uiState.value.items)
        }
    }

    private fun persist() {
        DownloadsStorage.savePayload(
            DownloadsCodec.encodeItems(_uiState.value.items),
        )
    }

    private fun nextDownloadId(nowEpochMs: Long): String {
        nextDownloadOrdinal += 1L
        return buildString {
            append(nowEpochMs.toString(36))
            append('_')
            append(nextDownloadOrdinal.toString(36))
        }
    }

    private fun normalizeCompletedLocalFileUri(item: DownloadItem): DownloadItem {
        if (item.status != DownloadStatus.Completed) return item
        val resolvedUri = DownloadsPlatformDownloader.resolveLocalFileUri(
            localFileUri = item.localFileUri,
            destinationFileName = item.fileName,
        ) ?: return item
        return if (resolvedUri != item.localFileUri) {
            item.copy(localFileUri = resolvedUri)
        } else {
            item
        }
    }

    private fun DownloadItem.hasPlayableLocalFile(): Boolean =
        status == DownloadStatus.Completed &&
            DownloadsPlatformDownloader.resolveLocalFileUri(
                localFileUri = localFileUri,
                destinationFileName = fileName,
            ) != null
}

@Serializable
private data class StoredDownloadsPayload(
    val items: List<DownloadItem> = emptyList(),
)

internal object DownloadsCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun decodeItems(payload: String): List<DownloadItem> =
        runCatching {
            json.decodeFromString<StoredDownloadsPayload>(payload).items
        }.getOrDefault(emptyList())

    fun encodeItems(items: Collection<DownloadItem>): String =
        json.encodeToString(
            StoredDownloadsPayload(
                items = items.toList(),
            ),
        )
}

private fun sanitizeRequestHeaders(headers: Map<String, String>?): Map<String, String> =
    headers
        .orEmpty()
        .mapNotNull { (key, value) ->
            val normalizedKey = key.trim()
            val normalizedValue = value.trim()
            if (
                normalizedKey.isBlank() ||
                normalizedValue.isBlank() ||
                normalizedKey.equals("Accept-Encoding", ignoreCase = true) ||
                normalizedKey.equals("Range", ignoreCase = true)
            ) {
                null
            } else {
                normalizedKey to normalizedValue
            }
        }
        .toMap()

private fun sanitizeResponseHeaders(headers: Map<String, String>?): Map<String, String> =
    headers
        .orEmpty()
        .mapNotNull { (key, value) ->
            val normalizedKey = key.trim()
            val normalizedValue = value.trim()
            if (normalizedKey.isBlank() || normalizedValue.isBlank()) {
                null
            } else {
                normalizedKey to normalizedValue
            }
        }
        .toMap()

private fun buildLogicalKey(
    parentMetaId: String,
    seasonNumber: Int?,
    episodeNumber: Int?,
): String = if (seasonNumber != null && episodeNumber != null) {
    "${parentMetaId.trim()}|$seasonNumber|$episodeNumber"
} else {
    "${parentMetaId.trim()}|movie"
}

private fun buildFileName(
    title: String,
    seasonNumber: Int?,
    episodeNumber: Int?,
    episodeTitle: String?,
    fallbackTitle: String,
    sourceUrl: String,
    downloadId: String,
): String {
    val baseTitle = if (seasonNumber != null && episodeNumber != null) {
        buildString {
            append(title)
            append(" S")
            append(seasonNumber.toString().padStart(2, '0'))
            append('E')
            append(episodeNumber.toString().padStart(2, '0'))
            if (!episodeTitle.isNullOrBlank()) {
                append(' ')
                append(episodeTitle)
            }
        }
    } else {
        title.ifBlank { fallbackTitle }
    }

    val extension = sourceUrl.fileExtensionFromUrl()
    return buildString {
        append(baseTitle.sanitizeFileName().ifBlank { "download" }.take(92))
        append('_')
        append(downloadId)
        append('.')
        append(extension)
    }
}

private fun String.sanitizeFileName(): String =
    trim().replace(Regex("[^A-Za-z0-9._ -]"), "_")

private fun String.fileExtensionFromUrl(): String {
    if (HlsPlaylistParser.isHlsUrl(this)) return "ts"
    val withoutQuery = substringBefore('?').substringBefore('#')
    val suffix = withoutQuery.substringAfterLast('.', missingDelimiterValue = "")
        .lowercase()
        .trim()

    return if (suffix.length in 2..5 && suffix.all { it.isLetterOrDigit() }) {
        suffix
    } else {
        "mp4"
    }
}

private fun String.isSupportedDownloadUrl(): Boolean {
    val normalized = trim().lowercase()
    if (normalized.startsWith("magnet:")) return false
    if (normalized.endsWith(".mpd") || normalized.contains(".mpd?")) return false
    if (normalized.endsWith(".torrent") || normalized.contains(".torrent?")) return false
    return normalized.startsWith("http://") || normalized.startsWith("https://")
}

/** Host of a link ("delivery-node-7.voe.sx"), empty when there is none. */
internal fun urlHost(url: String?): String =
    url?.substringAfter("://", "")?.substringBefore('/')?.substringBefore('?')?.substringBefore(':')?.lowercase().orEmpty()
