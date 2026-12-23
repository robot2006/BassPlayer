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
     * Returns queue indices with [currentIndex] first. Artist names are parsed
     * once and remaining tracks are bucketed, so toggling shuffle on a large
     * library does not repeatedly run regexes or rescan every remaining track.
     */
    fun order(artists: List<String>, currentIndex: Int, smart: Boolean, random: Random = Random.Default): List<Int> {
        if (artists.isEmpty()) return emptyList()
        val current = currentIndex.coerceIn(artists.indices)
        val remaining = artists.indices.filter { it != current }
        return listOf(current) + orderFuture(artists, remaining, artists[current], smart, random)
    }

    /** Orders only [futureIndices]; the audible track is not part of the result. */
    fun orderFuture(
        artists: List<String>,
        futureIndices: List<Int>,
        previousArtist: String?,
        smart: Boolean,
        random: Random = Random.Default
    ): List<Int> {
        if (futureIndices.size <= 1) return futureIndices.toList()
        if (!smart) return futureIndices.shuffled(random)

        val buckets = LinkedHashMap<String, ArrayDeque<Int>>()
        for (index in futureIndices.shuffled(random)) {
            val artist = ArtistNames.primary(artists.getOrElse(index) { "" })
            buckets.getOrPut(artist) { ArrayDeque() }.addLast(index)
        }
        val result = ArrayList<Int>(futureIndices.size)
        var lastArtist = previousArtist?.let { ArtistNames.primary(it) }
        while (result.size < futureIndices.size) {
            var bestArtist: String? = null
            var bestSize = -1
            var fallbackArtist: String? = null
            var fallbackSize = -1
            for ((artist, bucket) in buckets) {
                if (bucket.isEmpty()) continue
                if (bucket.size > fallbackSize) {
                    fallbackArtist = artist
                    fallbackSize = bucket.size
                }
                if (artist != lastArtist && bucket.size > bestSize) {
                    bestArtist = artist
                    bestSize = bucket.size
                }
            }
            val chosen = bestArtist ?: fallbackArtist ?: break
            result += buckets.getValue(chosen).removeFirst()
            lastArtist = chosen
        }
        return result
    }

    fun reshuffled(artists: List<String>, previousLastIndex: Int, smart: Boolean, random: Random = Random.Default): List<Int> {
        if (artists.size <= 1) return artists.indices.toList()
        // Guarantee: a new round never starts with the track that just ended.
        val starters = artists.indices.filter { it != previousLastIndex }
        val preferred = if (smart && previousLastIndex in artists.indices) {
            val previousArtist = ArtistNames.primary(artists[previousLastIndex])
            starters.filter { ArtistNames.primary(artists[it]) != previousArtist }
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
     * Shuffle toggle order: played tracks and the current track keep their
     * exact positions. Only future tracks change, so ExoPlayer never needs
     * its current MediaItem reset or re-prepared.
     */
    fun toggleShuffleOrder(
        artists: List<String>,
        order: List<Int>,
        orderPosition: Int,
        enabled: Boolean,
        smart: Boolean,
        random: Random = Random.Default
    ): List<Int> {
        if (order.isEmpty() || orderPosition !in order.indices) return order
        val prefix = order.subList(0, orderPosition + 1).toList()
        val future = order.subList(orderPosition + 1, order.size).toList()
        if (future.size <= 1) return order
        val reorderedFuture = if (enabled) {
            SmartShuffle.orderFuture(artists, future, artists.getOrNull(order[orderPosition]), smart, random)
        } else {
            future.sorted()
        }
        return prefix + reorderedFuture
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
