package com.bassplayer

import android.content.Context
import android.content.SharedPreferences

enum class EqPreset(val id: String, val bandsDb: FloatArray, val subBoost: Int) {
    FLAT("flat", floatArrayOf(0f,0f,0f,0f,0f), 0),
    PARTYBOX("partybox", floatArrayOf(5f,4f,1f,2f,3f), 650),
    HEADPHONES("headphones", floatArrayOf(3f,2f,0f,2f,4f), 350),
    CAR("car", floatArrayOf(4f,3f,2f,1f,2f), 450),
    BASS_MAX("bass_max", floatArrayOf(7f,6f,1f,0f,1f), 850);
    companion object { fun fromId(id: String?) = entries.firstOrNull { it.id == id } ?: FLAT }
}

data class PlayerSettings(
    val eqPreset: EqPreset = EqPreset.FLAT,
    val subBoost: Int = 0,
    val normalization: Boolean = false,
    val crossfadeSeconds: Int = 0,
    val smartShuffle: Boolean = false,
    val reshuffleEachRound: Boolean = true,
    val sleepTimerMinutes: Int = 0
)

class SettingsStore(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE))
    fun load(): PlayerSettings {
        val preset = EqPreset.fromId(prefs.getString("eq_preset", null))
        return PlayerSettings(
            eqPreset = preset,
            subBoost = prefs.getInt("sub_boost", preset.subBoost).coerceIn(0, 1000),
            normalization = prefs.getBoolean("loudness_normalization", false),
            crossfadeSeconds = prefs.getInt("crossfade_seconds", 0).coerceIn(0, 12),
            smartShuffle = prefs.getBoolean("smart_shuffle", false),
            reshuffleEachRound = prefs.getBoolean("reshuffle_each_round", true),
            sleepTimerMinutes = prefs.getInt("sleep_timer_minutes", 0).coerceIn(0, 180)
        )
    }
    fun save(settings: PlayerSettings) {
        prefs.edit()
            .putString("eq_preset", settings.eqPreset.id)
            .putInt("sub_boost", settings.subBoost.coerceIn(0, 1000))
            .putBoolean("loudness_normalization", settings.normalization)
            .putInt("crossfade_seconds", settings.crossfadeSeconds.coerceIn(0, 12))
            .putBoolean("smart_shuffle", settings.smartShuffle)
            .putBoolean("reshuffle_each_round", settings.reshuffleEachRound)
            .putInt("sleep_timer_minutes", settings.sleepTimerMinutes.coerceIn(0, 180))
            .apply()
    }
    companion object { const val PREFS = "bass_player_prefs" }
}
