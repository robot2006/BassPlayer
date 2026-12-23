package com.bassplayer

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray

data class SavedPlayback(
    val queueIds: List<Long>,
    val order: List<Int>,
    val orderPosition: Int,
    val positionMs: Long,
    val shuffle: Boolean,
    val repeatMode: Int
)

class PlaybackStateStore(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(context.getSharedPreferences(SettingsStore.PREFS, Context.MODE_PRIVATE))

    fun save(state: SavedPlayback) {
        prefs.edit()
            .putString("saved_queue_ids", JSONArray(state.queueIds).toString())
            .putString("saved_order", JSONArray(state.order).toString())
            .putInt("saved_order_position", state.orderPosition)
            .putLong("saved_position_ms", state.positionMs)
            .putBoolean("saved_shuffle", state.shuffle)
            .putInt("saved_repeat", state.repeatMode)
            .apply()
    }

    /** Cheap mode-only save for shuffle/repeat toggles. */
    fun saveModes(shuffle: Boolean, repeatMode: Int) {
        prefs.edit().putBoolean("saved_shuffle", shuffle).putInt("saved_repeat", repeatMode).apply()
    }

    fun load(): SavedPlayback? {
        fun longs(key: String): List<Long> {
            val raw = prefs.getString(key, null) ?: return emptyList()
            return try {
                val array = JSONArray(raw)
                (0 until array.length()).map { array.optLong(it) }
            } catch (_: Exception) { emptyList() }
        }
        val queueIds = longs("saved_queue_ids").filter { it > 0 }
        if (queueIds.isEmpty()) return null
        val order = longs("saved_order").map { it.toInt() }.filter { it in queueIds.indices }
        return SavedPlayback(
            queueIds = queueIds,
            order = if (order.size == queueIds.size && order.distinct().size == order.size) order else queueIds.indices.toList(),
            orderPosition = prefs.getInt("saved_order_position", 0),
            positionMs = prefs.getLong("saved_position_ms", 0L),
            shuffle = prefs.getBoolean("saved_shuffle", false),
            repeatMode = prefs.getInt("saved_repeat", 0)
        )
    }

    fun clear() {
        prefs.edit().remove("saved_queue_ids").remove("saved_order")
            .remove("saved_order_position").remove("saved_position_ms").apply()
    }
}
