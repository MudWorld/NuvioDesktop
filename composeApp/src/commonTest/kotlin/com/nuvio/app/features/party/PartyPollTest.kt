package com.nuvio.app.features.party

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PartyPollTest {
    private val dune = PartyMedia(type = "movie", metaId = "tt1", metaType = "movie", title = "Dune", description = "lang")
    private val conan = PartyMedia(type = "series", metaId = "tt2", metaType = "series", title = "Conan")
    private val poll = PartyPoll(id = "p", hostId = "host", options = listOf(dune, conan))

    @Test
    fun `everybody has one vote and may change it`() {
        val voted = poll.withVote("tom", dune.key).withVote("alex", conan.key).withVote("tom", conan.key)
        assertEquals(0, voted.count(dune))
        assertEquals(2, voted.count(conan))
        assertEquals(conan, voted.leader)
    }

    @Test
    fun `unknown titles are ignored and a draw takes the first title`() {
        assertNull(poll.leader)
        assertEquals(poll, poll.withVote("tom", "movie|other||"))
        assertEquals(dune, poll.withVote("tom", conan.key).withVote("alex", dune.key).leader)
    }

    @Test
    fun `poll survives the way to the other devices`() {
        val sent = poll.copy(options = poll.options.map { it.forPoll() }).withVote("tom", dune.key)
        val json = PartyApi.json.encodeToString(PartyPoll.serializer(), sent)
        assertEquals(sent, PartyApi.json.decodeFromString(PartyPoll.serializer(), json))
        assertNull(sent.options.first().description)
    }
}
