package com.nuvio.app.features.shuffle

import kotlin.random.Random

/**
 * WatchParty point 14: "What do we watch tonight?" – one random movie plus a few more ideas from
 * the library. Unwatched movies are preferred; watched ones only fill up when nothing else is
 * left. Titles already shown in this session come last, so rolling again gives something new.
 */
internal class RandomTitlePicker<T>(
    items: List<T>,
    private val idOf: (T) -> String,
    private val isWatched: (T) -> Boolean,
    private val random: Random = Random.Default,
) {
    data class Pick<T>(val main: T, val more: List<T>)

    private val candidates: List<T> = items.distinctBy(idOf)
    private val shownIds = mutableSetOf<String>()

    val isEmpty: Boolean get() = candidates.isEmpty()

    fun pick(moreCount: Int = 3): Pick<T>? {
        if (candidates.isEmpty()) return null
        val (unwatched, watched) = candidates.partition { !isWatched(it) }
        val ordered = buildList {
            addAll(unwatched.shuffledFreshFirst())
            addAll(watched.shuffledFreshFirst())
        }
        if (ordered.all { idOf(it) in shownIds }) shownIds.clear()
        val main = ordered.first()
        val more = ordered.drop(1).take(moreCount.coerceAtLeast(0))
        shownIds += idOf(main)
        more.forEach { shownIds += idOf(it) }
        return Pick(main, more)
    }

    private fun List<T>.shuffledFreshFirst(): List<T> {
        val (fresh, shown) = shuffled(random).partition { idOf(it) !in shownIds }
        return fresh + shown
    }
}
