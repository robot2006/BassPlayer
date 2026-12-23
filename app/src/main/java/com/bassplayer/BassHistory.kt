package com.bassplayer

/** Peak and dominant-frequency history for the live bass meter. */
class BassHistory(private val capacity: Int = 60) {
    private val values = ArrayDeque<Float>()
    private val bucketCounts = IntArray(64)
    private val bucketSums = FloatArray(64)
    var peakHz: Float = 0f
        private set
    var peakDb: Float = -200f
        private set

    private fun bucket(hz: Float): Int = (hz / 2f).toInt().coerceIn(0, bucketCounts.lastIndex)

    fun add(hz: Float, spectrumDb: FloatArray, sampleRate: Int) {
        if (hz > 0f) {
            values.addLast(hz)
            val b = bucket(hz); bucketCounts[b]++; bucketSums[b] += hz
            while (values.size > capacity) {
                val old = values.removeFirst()
                val ob = bucket(old); bucketCounts[ob]--; bucketSums[ob] -= old
            }
            if (hz > peakHz) peakHz = hz
        }
        if (spectrumDb.isNotEmpty() && sampleRate > 0) {
            val maxBin = (100.0 * spectrumDb.size * 2 / sampleRate).toInt().coerceIn(1, spectrumDb.lastIndex)
            var currentPeak = -200f
            for (i in 0..maxBin) if (spectrumDb[i] > currentPeak) currentPeak = spectrumDb[i]
            if (currentPeak > peakDb) peakDb = currentPeak
        }
    }

    fun dominantHz(): Float {
        var best = -1; var bestCount = 0
        for (i in bucketCounts.indices) {
            if (bucketCounts[i] > bestCount) { bestCount = bucketCounts[i]; best = i }
        }
        return if (best < 0 || bestCount == 0) 0f else bucketSums[best] / bestCount
    }

    fun reset() {
        values.clear(); bucketCounts.fill(0); bucketSums.fill(0f)
        peakHz = 0f; peakDb = -200f
    }
}
