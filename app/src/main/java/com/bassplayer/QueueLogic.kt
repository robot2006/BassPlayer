package com.bassplayer

import kotlin.random.Random

object ArtistNames {
    fun split(raw: String): List<String> = raw
        .split(Regex("\\s*[;,/&]\\s*|\\s+X\\s+|\\s+feat\\.?\\s+|\\s+ft\\.?\\s+", RegexOption.IGNORE_CASE))
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.equals("Unknown artist", true) && !it.equals("Ismeretlen előadó", true) }
    fun primary(raw: String): String = split(raw).firstOrNull()?.lowercase() ?: raw.trim().lowercase()
}

object SmartShuffle {
    /**
     * Returns queue indices with [currentIndex] first. When smart mode is on,
     * greedily avoids the same primary artist back-to-back whenever possible.
     */
    fun order(artists: List<String>, currentIndex: Int, smart: Boolean, random: Random = Random.Default): List<Int> {
        if (artists.isEmpty()) return emptyList()
        val current = currentIndex.coerceIn(artists.indices)
        val remaining = artists.indices.filter { it != current }.shuffled(random).toMutableList()
        if (!smart) return listOf(current) + remaining
        val result = mutableListOf(current)
        var lastArtist = ArtistNames.primary(artists[current])
        while (remaining.isNotEmpty()) {
            val preferred = remaining.filter { ArtistNames.primary(artists[it]) != lastArtist }
            val pool = if (preferred.isNotEmpty()) preferred else remaining
            // Prefer artists with more remaining tracks early; this makes a
            // no-adjacent-artist ordering much more likely for uneven libraries.
            val counts = pool.groupingBy { ArtistNames.primary(artists[it]) }.eachCount()
            val maxCount = counts.values.maxOrNull() ?: 0
            val best = pool.filter { counts[ArtistNames.primary(artists[it])] == maxCount }
            val next = best.random(random)
            remaining.remove(next)
            result += next
            lastArtist = ArtistNames.primary(artists[next])
        }
        return result
    }

    fun reshuffled(artists: List<String>, previousLastIndex: Int, smart: Boolean, random: Random = Random.Default): List<Int> {
        if (artists.size <= 1) return artists.indices.toList()
        // Guarantee: a new round never starts with the track that just ended.
        val starters = artists.indices.filter { it != previousLastIndex }
        val preferred = if (smart && previousLastIndex in artists.indices) {
            starters.filter { ArtistNames.primary(artists[it]) != ArtistNames.primary(artists[previousLastIndex]) }
        } else starters
        val start = (preferred.ifEmpty { starters }).random(random)
        return order(artists, start, smart, random)
    }
}

object QueueLogic {
    fun move(order: List<Int>, fromPosition: Int, toPosition: Int, lockedThroughPosition: Int): List<Int> {
        if (fromPosition !in order.indices || toPosition !in order.indices) return order
        if (fromPosition <= lockedThroughPosition || toPosition <= lockedThroughPosition) return order
        return order.toMutableList().apply { add(toPosition, removeAt(fromPosition)) }
    }
    fun removeAt(order: List<Int>, position: Int, lockedThroughPosition: Int): List<Int> {
        if (position !in order.indices || position <= lockedThroughPosition) return order
        return order.filterIndexed { index, _ -> index != position }
    }

    /**
     * A drag reorder is valid only as a permutation of the existing order and
     * only when the already played/current prefix stays exactly in place.
     */
    fun isValidReorder(
        order: List<Int>,
        newOrder: List<Int>,
        lockedThroughPosition: Int
    ): Boolean {
        if (order.size != newOrder.size) return false
        if (order.toSet() != newOrder.toSet()) return false
        val lockedCount = (lockedThroughPosition + 1).coerceIn(0, order.size)
        return order.take(lockedCount) == newOrder.take(lockedCount)
    }
}
