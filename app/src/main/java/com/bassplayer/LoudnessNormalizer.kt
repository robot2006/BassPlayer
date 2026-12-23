package com.bassplayer

import android.content.SharedPreferences
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Loudness normalization without library analysis.
 *
 * Gain comes from ReplayGain metadata when present, otherwise from the
 * source PCM measured during playback (before EQ/volume effects) and
 * cached per track, so later plays start at the measured gain. The first
 * play of an unknown track starts at 0 dB and the gain is applied after
 * about ten seconds of measured audio. Independent of the EQ preset:
 * EQ Off still normalizes.
 */
object LoudnessMath {
    /** Safe gain toward -14 dBFS RMS, capped and peak-aware. */
    fun gainDb(rmsDb: Float, peakDb: Float): Float {
        if (rmsDb <= -50f) return 0f
        val desired = (-14f - rmsDb).coerceIn(-12f, 8f)
        val peakHeadroom = -1f - peakDb
        return min(desired, peakHeadroom).coerceIn(-12f, 8f)
    }

    fun parseReplayGainDb(text: String): Float? {
        val match = Regex(
            """replaygain_track_gain[^0-9+\-.]*([+-]?[0-9]+(?:\.[0-9]+)?)""",
            RegexOption.IGNORE_CASE
        ).find(text) ?: return null
        return match.groupValues[1].toFloatOrNull()?.coerceIn(-12f, 8f)
    }
}

class LoudnessGainCache(private val prefs: SharedPreferences) {
    fun get(songId: Long): Float? =
        if (prefs.contains(KEY_PREFIX + songId)) prefs.getFloat(KEY_PREFIX + songId, 0f) else null

    fun put(songId: Long, gainDb: Float) {
        prefs.edit().putFloat(KEY_PREFIX + songId, gainDb.coerceIn(-12f, 8f)).apply()
    }

    companion object { const val KEY_PREFIX = "loudness_gain_v1_" }
}

/** Accumulates source PCM level for one track and reports a gain once. */
class LoudnessMeter(private val onMeasured: (Long, Float) -> Unit) {
    @Volatile private var songId: Long = -1L
    private var sumSquares = 0.0
    private var count = 0L
    private var peak = 0f
    private var reported = false

    @Synchronized
    fun start(newSongId: Long) {
        songId = newSongId
        sumSquares = 0.0; count = 0L; peak = 0f; reported = false
    }

    @Synchronized
    fun pushSamples(samples: FloatArray, sampleCount: Int, sampleRate: Int) {
        if (reported || songId < 0 || sampleRate <= 0) return
        val n = minOf(sampleCount, samples.size)
        for (i in 0 until n) {
            val v = samples[i]
            sumSquares += v.toDouble() * v.toDouble()
            val a = abs(v)
            if (a > peak) peak = a
        }
        count += n
        if (count < sampleRate * MEASURE_SECONDS) return
        reported = true
        if (count == 0L || peak <= 0f) return
        val rms = sqrt(sumSquares / count)
        if (rms <= 0.0) return
        val rmsDb = (20.0 * log10(rms)).toFloat()
        val peakDb = (20.0 * log10(peak.toDouble())).toFloat()
        onMeasured(songId, LoudnessMath.gainDb(rmsDb, peakDb))
    }

    companion object { const val MEASURE_SECONDS = 10L }
}
