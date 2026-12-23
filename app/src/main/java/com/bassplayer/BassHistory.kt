package com.bassplayer

/** Peak and dominant-frequency history for the live bass meter. */
class BassHistory(private val capacity: Int = 60) {
    private val values = ArrayDeque<Float>()
    var peakHz: Float = 0f
        private set
    var peakDb: Float = -200f
        private set

    fun add(hz: Float, spectrumDb: FloatArray, sampleRate: Int) {
        if (hz > 0f) {
            values.addLast(hz)
            while (values.size > capacity) values.removeFirst()
            if (hz > peakHz) peakHz = hz
        }
        if (spectrumDb.isNotEmpty() && sampleRate > 0) {
            val maxBin = (100.0 * spectrumDb.size * 2 / sampleRate).toInt().coerceIn(1, spectrumDb.lastIndex)
            val currentPeak = (0..maxBin).maxOfOrNull { spectrumDb[it] } ?: -200f
            if (currentPeak > peakDb) peakDb = currentPeak
        }
    }
    fun dominantHz(): Float {
        if (values.isEmpty()) return 0f
        return values.groupingBy { (it / 2f).toInt() }.eachCount()
            .maxByOrNull { it.value }?.let { entry ->
                values.filter { (it / 2f).toInt() == entry.key }.average().toFloat()
            } ?: 0f
    }
    fun reset() { values.clear(); peakHz = 0f; peakDb = -200f }
}
