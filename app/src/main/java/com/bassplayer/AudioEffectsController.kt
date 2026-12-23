package com.bassplayer

import android.media.audiofx.BassBoost
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.os.Build
import kotlin.math.pow

/**
 * Session audio effects. The limiter is DynamicsProcessing on Android 9+;
 * on older versions the combined boost is capped more conservatively.
 */
class AudioEffectsController {
    private var sessionId = 0
    private var equalizer: Equalizer? = null
    private var bassBoost: BassBoost? = null
    private var loudness: LoudnessEnhancer? = null
    private var dynamics: DynamicsProcessing? = null
    private var settings = PlayerSettings()
    private var normalizationGainDb = 0f
    private var duckFactor = 1f
    private var appliedEqPreset: EqPreset? = null
    private var appliedSubBoost: Int? = null
    private var appliedLoudnessMb: Int? = null
    private var appliedLimiterEnabled: Boolean? = null

    fun attach(audioSessionId: Int, newSettings: PlayerSettings) {
        if (audioSessionId == 0) return
        if (audioSessionId != sessionId) {
            release()
            sessionId = audioSessionId
            appliedEqPreset = null; appliedSubBoost = null
            appliedLoudnessMb = null; appliedLimiterEnabled = null
            try { equalizer = Equalizer(0, audioSessionId) } catch (_: Exception) { }
            try { bassBoost = BassBoost(0, audioSessionId) } catch (_: Exception) { }
            try { loudness = LoudnessEnhancer(audioSessionId) } catch (_: Exception) { }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                try {
                    val config = DynamicsProcessing.Config.Builder(
                        DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                        2, false, 0, false, 0, true, 1, true
                    ).build()
                    dynamics = DynamicsProcessing(0, audioSessionId, config)
                } catch (_: Exception) { dynamics = null }
            }
        }
        apply(newSettings, normalizationGainDb)
    }

    /**
     * Normalization is independent of the EQ preset: with EQ Off the
     * equalizer stays disabled, but the loudness gain still applies.
     */
    fun apply(newSettings: PlayerSettings, gainDb: Float = normalizationGainDb) {
        settings = newSettings
        normalizationGainDb = gainDb.coerceIn(-12f, 8f)
        applyEqualizer()
        applyBassBoost()
        applyLoudness()
        applyLimiter()
    }

    fun setDuckFactor(factor: Float) {
        duckFactor = factor.coerceIn(0f, 1f)
    }

    /** Player volume includes ducking and negative normalization gain. */
    fun playerVolume(): Float {
        val negativeGain = if (settings.normalization && normalizationGainDb < 0f) {
            10.0.pow(normalizationGainDb / 20.0).toFloat()
        } else 1f
        return (duckFactor * negativeGain).coerceIn(0f, 1f)
    }

    private fun applyEqualizer() {
        if (appliedEqPreset == settings.eqPreset) return
        val eq = equalizer ?: return
        try {
            val bands = eq.numberOfBands.toInt()
            val range = eq.bandLevelRange
            val min = range[0].toInt(); val max = range[1].toInt()
            for (band in 0 until bands) {
                val sourceIndex = if (bands == 1) 2 else (band * 4f / (bands - 1)).toInt().coerceIn(0, 4)
                val levelMb = (settings.eqPreset.bandsDb[sourceIndex] * 100f).toInt().coerceIn(min, max)
                eq.setBandLevel(band.toShort(), levelMb.toShort())
            }
            eq.enabled = settings.eqPreset != EqPreset.FLAT
            appliedEqPreset = settings.eqPreset
        } catch (_: Exception) { }
    }

    private fun applyBassBoost() {
        val hasLimiter = dynamics != null
        val safeSubBoost = if (hasLimiter) settings.subBoost else minOf(settings.subBoost, 550)
        if (appliedSubBoost == safeSubBoost) return
        try {
            bassBoost?.setStrength(safeSubBoost.coerceIn(0, 1000).toShort())
            bassBoost?.enabled = safeSubBoost > 0
            appliedSubBoost = safeSubBoost
        } catch (_: Exception) { }
    }

    private fun applyLoudness() {
        try {
            val positiveMb = if (settings.normalization && normalizationGainDb > 0f) {
                (normalizationGainDb * 100f).toInt()
            } else 0
            if (appliedLoudnessMb == positiveMb) return
            loudness?.setTargetGain(positiveMb.coerceIn(0, 800))
            loudness?.enabled = positiveMb > 0
            appliedLoudnessMb = positiveMb
        } catch (_: Exception) { }
    }

    private fun applyLimiter() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        val processor = dynamics ?: return
        try {
            val enabled = settings.subBoost > 0 || settings.eqPreset != EqPreset.FLAT || settings.normalization
            if (appliedLimiterEnabled == enabled) return
            for (channel in 0..1) {
                val limiter = DynamicsProcessing.Limiter(
                    enabled, true, 0, 1f, 60f, 10f, -1f, 0f
                )
                processor.setLimiterByChannelIndex(channel, limiter)
            }
            processor.enabled = enabled
            appliedLimiterEnabled = enabled
        } catch (_: Exception) { }
    }

    fun release() {
        listOf(equalizer, bassBoost, loudness, dynamics).forEach { effect ->
            try { effect?.release() } catch (_: Exception) { }
        }
        equalizer = null; bassBoost = null; loudness = null; dynamics = null; sessionId = 0
        appliedEqPreset = null; appliedSubBoost = null
        appliedLoudnessMb = null; appliedLimiterEnabled = null
    }
}
