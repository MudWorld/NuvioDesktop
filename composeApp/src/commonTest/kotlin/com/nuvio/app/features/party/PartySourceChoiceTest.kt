package com.nuvio.app.features.party

import com.nuvio.app.features.streams.AddonStreamGroup
import com.nuvio.app.features.streams.StreamItem
import kotlin.test.Test
import kotlin.test.assertEquals

class PartySourceChoiceTest {
    private val serienstream = "plugin:repo:serienstream"
    private val source = PartySource(addonId = serienstream, name = "Serienstream · Deutsch · voe.sx")

    private fun stream(label: String, addonId: String = serienstream) =
        StreamItem(name = label, url = "https://example.com/${label.hashCode()}", addonName = "x", addonId = addonId)

    private fun group(addonId: String, vararg streams: StreamItem, loading: Boolean = false) =
        AddonStreamGroup(addonName = addonId, addonId = addonId, streams = streams.toList(), isLoading = loading)

    private fun choose(
        groups: List<AddonStreamGroup>,
        elapsedMs: Long = 0L,
        source: PartySource? = this.source,
        shared: StreamItem? = null,
        loading: Boolean = groups.any { it.isLoading },
    ) = choosePartySource(source, groups, loading, elapsedMs, shared) { it }

    @Test
    fun takesTheHostsSourceAtOnceEvenIfOthersCameFirst() {
        val host = stream("Serienstream · Deutsch · voe.sx")
        val groups = listOf(
            group("plugin:repo:huhu", stream("Huhu · Deutsch · voe.sx", "plugin:repo:huhu")),
            group(serienstream, stream("Serienstream · Deutsch · vidoza.net"), host),
            group("plugin:repo:slow", loading = true),
        )
        assertEquals(PartySourceChoice.Pick(host), choose(groups))
    }

    @Test
    fun waitsForTheHostsProvider() {
        val huhu = stream("Huhu · Deutsch · voe.sx", "plugin:repo:huhu")
        val groups = listOf(group("plugin:repo:huhu", huhu), group(serienstream, loading = true))
        assertEquals(PartySourceChoice.Wait, choose(groups, elapsedMs = 19_000L))
        assertEquals(PartySourceChoice.Pick(huhu), choose(groups, elapsedMs = 20_000L))
    }

    @Test
    fun matchesWhenPluginsAreGroupedDifferently() {
        val host = stream("Serienstream · Deutsch · voe.sx", "plugin:repo")
        assertEquals(PartySourceChoice.Pick(host), choose(listOf(group("plugin:repo", host))))
    }

    @Test
    fun prefersSameProviderAndLanguageWhenTheHosterIsMissing() {
        val other = stream("Huhu · Deutsch · voe.sx", "plugin:repo:huhu")
        val english = stream("Serienstream · Englisch · voe.sx")
        val same = stream("Serienstream · Deutsch · vidoza.net")
        assertEquals(
            PartySourceChoice.Pick(same),
            choose(listOf(group("plugin:repo:huhu", other), group(serienstream, english, same))),
        )
    }

    @Test
    fun partOneIsNotMistakenForPartTwo() {
        val second = PartySource(addonId = serienstream, name = "Serienstream · Teil 2/2 · Deutsch · voe.sx")
        val one = stream("Serienstream · Teil 1/2 · Deutsch · voe.sx")
        val two = stream("Serienstream · Teil 2/2 · Deutsch · vidoza.net")
        assertEquals(PartySourceChoice.Pick(two), choose(listOf(group(serienstream, one, two)), source = second))
    }

    @Test
    fun usesTheSharedLinkOnlyWhenTheOwnSearchHasNoMatch() {
        val shared = stream("geteilt", "addon:x")
        val host = stream("Serienstream · Deutsch · voe.sx")
        assertEquals(PartySourceChoice.Pick(host), choose(listOf(group(serienstream, host)), shared = shared))
        assertEquals(PartySourceChoice.Pick(shared), choose(listOf(group(serienstream)), shared = shared))
    }

    @Test
    fun showsTheListOnlyWhenNothingWasFound() {
        assertEquals(PartySourceChoice.Nothing, choose(listOf(group(serienstream))))
        assertEquals(PartySourceChoice.Wait, choose(emptyList(), loading = true))
        assertEquals(PartySourceChoice.Nothing, choose(emptyList(), elapsedMs = 30_000L, loading = true))
    }

    @Test
    fun withoutAKnownHostSourceTheBestLinkStarts() {
        val best = stream("Huhu · Deutsch · voe.sx", "plugin:repo:huhu")
        assertEquals(PartySourceChoice.Pick(best), choose(listOf(group("plugin:repo:huhu", best)), source = null))
    }
}
