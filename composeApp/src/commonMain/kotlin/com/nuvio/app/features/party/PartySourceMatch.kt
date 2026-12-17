package com.nuvio.app.features.party

import com.nuvio.app.features.streams.AddonStreamGroup
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.StreamsUiState

internal fun PartySource.matches(stream: StreamItem): Boolean {
    val hash = infoHash?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
    val streamHash = stream.p2pInfoHash?.lowercase()
    if (hash != null && streamHash != null) {
        val index = fileIdx
        val streamIndex = stream.p2pFileIdx
        return hash == streamHash && (index == null || streamIndex == null || index == streamIndex)
    }
    val file = filename?.trim()?.takeIf { it.isNotEmpty() }
    val streamFile = (stream.behaviorHints.filename ?: stream.clientResolve?.filename)?.trim()
    if (file != null && !streamFile.isNullOrEmpty()) return file.equals(streamFile, ignoreCase = true)
    val label = name?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    return stream.addonId == addonId && stream.streamLabel.trim().equals(label, ignoreCase = true)
}

internal sealed interface PartySourceChoice {
    /** The host's source may still show up. */
    data object Wait : PartySourceChoice

    data class Pick(val stream: StreamItem) : PartySourceChoice

    /** Nothing playable at all: show the list. */
    data object Nothing : PartySourceChoice
}

/**
 * Picks a guest's stream in a watch party without asking:
 *  1. the same source the host plays,
 *  2. the link the host shares (only if the host turned sharing on),
 *  3. the same provider and language on another hoster,
 *  4. the best link this device has.
 * [rank] sorts playable streams best first. Steps 2 to 4 wait until the host's provider has answered.
 */
internal fun choosePartySource(
    source: PartySource?,
    groups: List<AddonStreamGroup>,
    loading: Boolean,
    elapsedMs: Long,
    shared: StreamItem? = null,
    rank: (List<StreamItem>) -> List<StreamItem>,
): PartySourceChoice {
    val streams = groups.flatMap { it.streams }
    if (source != null) {
        streams.firstOrNull { source.matches(it) || source.hasSameLabel(it) }
            ?.let { return PartySourceChoice.Pick(it) }
        val hostGroup = source.addonId?.let { id -> groups.firstOrNull { it.addonId == id } }
        val hostPending = hostGroup?.isLoading ?: loading
        if (hostPending && elapsedMs < PARTY_HOST_SOURCE_WAIT_MS) return PartySourceChoice.Wait
    }
    if (shared != null) return PartySourceChoice.Pick(shared)
    val ranked = rank(streams)
    if (source != null) {
        ranked.firstOrNull { source.hasSameProvider(it) }?.let { return PartySourceChoice.Pick(it) }
    }
    if (loading && elapsedMs < PARTY_ANY_SOURCE_WAIT_MS) return PartySourceChoice.Wait
    ranked.firstOrNull()?.let { return PartySourceChoice.Pick(it) }
    return if (loading && elapsedMs < PARTY_SOURCE_GIVE_UP_MS) PartySourceChoice.Wait else PartySourceChoice.Nothing
}

internal fun StreamsUiState.isSearchingPartySource(): Boolean =
    isAnyLoading || groups.any { it.isLoading } || (groups.isEmpty() && emptyStateReason == null)

// Plugin labels say it all ("Serienstream · Deutsch · voe.sx"), so they also match when the
// guest groups plugins differently and the ids therefore differ.
private fun labelParts(label: String?): List<String> =
    label.orEmpty().split(LABEL_SEPARATOR).map { it.trim().lowercase() }.filter { it.isNotEmpty() }

private fun PartySource.hasSameLabel(stream: StreamItem): Boolean {
    val own = labelParts(name)
    return own.size >= 3 && own == labelParts(stream.streamLabel)
}

/** "Serienstream · Deutsch · voe.sx" and "Serienstream · Deutsch · vidoza.net": all but the hoster. */
private fun PartySource.hasSameProvider(stream: StreamItem): Boolean {
    val own = labelParts(name)
    return own.size >= 3 && own.dropLast(1) == labelParts(stream.streamLabel).dropLast(1)
}

private const val LABEL_SEPARATOR = "\u00B7"
private const val PARTY_ANY_SOURCE_WAIT_MS = 12_000L
private const val PARTY_HOST_SOURCE_WAIT_MS = 20_000L
private const val PARTY_SOURCE_GIVE_UP_MS = 30_000L
internal const val PARTY_SOURCE_POLL_MS = 300L
