package com.nuvio.app.features.party

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * "What do we watch?" in the waiting room. The host's device keeps the poll and sends every change to the
 * others; a guest only sends the own vote.
 */
@Serializable
data class PartyPoll(
    val id: String,
    @SerialName("host_id") val hostId: String,
    val options: List<PartyMedia>,
    /** Member id to the key of the chosen title. */
    val votes: Map<String, String> = emptyMap(),
) {
    fun count(option: PartyMedia): Int = votes.values.count { it == option.key }

    /** The title with the most votes, the first one on a draw; null without votes. */
    val leader: PartyMedia?
        get() = options.maxByOrNull(::count)?.takeIf { count(it) > 0 }

    /** Another vote replaces the first one; unknown titles change nothing. */
    fun withVote(memberId: String, key: String): PartyPoll =
        if (options.any { it.key == key }) copy(votes = votes + (memberId to key)) else this

    companion object {
        const val MIN_OPTIONS = 2
        const val MAX_OPTIONS = 6
    }
}

/** Only what the others need to show a title, so that the message stays small. */
internal fun PartyMedia.forPoll(): PartyMedia = copy(description = null, logo = null, source = null)
