package com.bassplayer

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

data class PlayStats(val playCount: Int = 0, val lastPlayedAt: Long = 0L)

class PlayHistoryStore(private val prefs: SharedPreferences) {
    fun record(songId: Long, now: Long = System.currentTimeMillis()) {
        val all = load().toMutableMap()
        val old = all[songId] ?: PlayStats()
        all[songId] = PlayStats(old.playCount + 1, now)
        save(all)
    }
    fun load(): Map<Long, PlayStats> {
        val raw = prefs.getString(KEY, null) ?: return emptyMap()
        return try {
            val obj = JSONObject(raw)
            buildMap {
                obj.keys().forEach { key ->
                    val id = key.toLongOrNull() ?: return@forEach
                    val value = obj.optJSONObject(key) ?: return@forEach
                    put(id, PlayStats(value.optInt("count"), value.optLong("last")))
                }
            }
        } catch (_: Exception) { emptyMap() }
    }
    fun replace(stats: Map<Long, PlayStats>) = save(stats)
    private fun save(stats: Map<Long, PlayStats>) {
        val obj = JSONObject()
        stats.forEach { (id, value) -> obj.put(id.toString(), JSONObject().put("count", value.playCount).put("last", value.lastPlayedAt)) }
        prefs.edit().putString(KEY, obj.toString()).apply()
    }
    companion object { const val KEY = "play_history_v1" }
}

enum class SmartPlaylistKind { RECENT, MOST_PLAYED, FAVORITES, BASS_HEAVY, FAST, SLOW, GENRE }
data class SmartPlaylistRule(val kind: SmartPlaylistKind, val genre: String = "", val limit: Int = 100)

object SmartPlaylists {
    fun select(
        songs: List<Song>,
        rule: SmartPlaylistRule,
        favorites: Set<Long>,
        history: Map<Long, PlayStats>,
        analyses: Map<Long, TrackAnalysis>
    ): List<Song> {
        val selected = when (rule.kind) {
            SmartPlaylistKind.RECENT -> songs.filter { (history[it.id]?.lastPlayedAt ?: 0L) > 0L }
                .sortedByDescending { history[it.id]?.lastPlayedAt ?: 0L }
            SmartPlaylistKind.MOST_PLAYED -> songs.filter { (history[it.id]?.playCount ?: 0) > 0 }
                .sortedWith(compareByDescending<Song> { history[it.id]?.playCount ?: 0 }
                    .thenByDescending { history[it.id]?.lastPlayedAt ?: 0L })
            SmartPlaylistKind.FAVORITES -> songs.filter { it.id in favorites }
            SmartPlaylistKind.BASS_HEAVY -> songs.filter { (analyses[it.id]?.bassIntensity ?: 0f) >= 0.55f }
                .sortedByDescending { analyses[it.id]?.bassIntensity ?: 0f }
            SmartPlaylistKind.FAST -> songs.filter { (analyses[it.id]?.bpm ?: 0f) >= 140f }
                .sortedByDescending { analyses[it.id]?.bpm ?: 0f }
            SmartPlaylistKind.SLOW -> songs.filter { val bpm = analyses[it.id]?.bpm ?: 0f; bpm in 40f..110f }
                .sortedBy { analyses[it.id]?.bpm ?: Float.MAX_VALUE }
            SmartPlaylistKind.GENRE -> songs.filter { it.genre.equals(rule.genre, true) }
        }
        return selected.take(rule.limit.coerceAtLeast(1))
    }
}

object M3u {
    data class Entry(val title: String, val artist: String, val durationSeconds: Long, val location: String)
    fun generate(name: String, songs: List<Song>): String = buildString {
        appendLine("#EXTM3U")
        appendLine("#PLAYLIST:${name.replace('\n', ' ')}")
        songs.forEach { song ->
            appendLine("#EXTINF:${song.durationMs / 1000},${song.artist} - ${song.title}")
            appendLine(song.fileName)
        }
    }
    fun parse(text: String): List<Entry> {
        val entries = mutableListOf<Entry>()
        var pending: Entry? = null
        text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.forEach { line ->
            when {
                line.startsWith("#EXTINF:", true) -> {
                    val body = line.substringAfter(':')
                    val duration = body.substringBefore(',').trim().toLongOrNull() ?: -1L
                    val label = body.substringAfter(',', "").trim()
                    val artist = label.substringBefore(" - ", "").trim()
                    val title = label.substringAfter(" - ", label).trim()
                    pending = Entry(title, artist, duration, "")
                }
                line.startsWith("#") -> Unit
                else -> {
                    val base = pending ?: Entry(line.substringAfterLast('/').substringBeforeLast('.'), "", -1L, "")
                    entries += base.copy(location = line)
                    pending = null
                }
            }
        }
        return entries
    }
    fun match(entries: List<Entry>, songs: List<Song>): List<Song> {
        fun norm(value: String) = value.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
        return entries.mapNotNull { entry ->
            val file = entry.location.substringAfterLast('/').substringAfterLast('\\')
            songs.firstOrNull { it.fileName.equals(file, true) }
                ?: songs.firstOrNull { norm(it.title) == norm(entry.title) && (entry.artist.isBlank() || norm(it.artist).contains(norm(entry.artist))) }
                ?: songs.firstOrNull { norm(it.title) == norm(entry.title) }
        }.distinctBy { it.id }
    }
}

object BackupCodec {
    fun encode(
        favorites: Set<Long>,
        playlists: List<LocalPlaylist>,
        history: Map<Long, PlayStats>,
        settings: PlayerSettings,
        extraPrefs: Map<String, Any?>
    ): String {
        val root = JSONObject()
        root.put("format", "bassplayer-backup-v1")
        root.put("favorites", JSONArray(favorites.toList()))
        root.put("playlists", JSONArray().apply {
            playlists.forEach { put(JSONObject().put("name", it.name).put("ids", JSONArray(it.songIds))) }
        })
        root.put("history", JSONObject().apply {
            history.forEach { (id, stats) -> put(id.toString(), JSONObject().put("count", stats.playCount).put("last", stats.lastPlayedAt)) }
        })
        root.put("settings", JSONObject()
            .put("eqPreset", settings.eqPreset.id)
            .put("subBoost", settings.subBoost)
            .put("normalization", settings.normalization)
            .put("crossfadeSeconds", settings.crossfadeSeconds)
            .put("smartShuffle", settings.smartShuffle)
            .put("reshuffleEachRound", settings.reshuffleEachRound)
            .put("sleepTimerMinutes", settings.sleepTimerMinutes))
        root.put("preferences", JSONObject().apply {
            extraPrefs.forEach { (key, value) ->
                when (value) {
                    is Boolean, is Int, is Long, is Float, is String -> put(key, value)
                    is Set<*> -> put(key, JSONArray(value.map { it.toString() }))
                }
            }
        })
        return root.toString(2)
    }

    data class Decoded(
        val favorites: Set<Long>,
        val playlists: List<LocalPlaylist>,
        val history: Map<Long, PlayStats>,
        val settings: PlayerSettings,
        val preferences: JSONObject
    )

    fun decode(text: String): Decoded {
        val root = JSONObject(text)
        require(root.optString("format") == "bassplayer-backup-v1") { "Unsupported backup" }
        val favoritesArray = root.optJSONArray("favorites") ?: JSONArray()
        val favorites = (0 until favoritesArray.length()).mapNotNull { favoritesArray.optLong(it).takeIf { id -> id > 0 } }.toSet()
        val playlistArray = root.optJSONArray("playlists") ?: JSONArray()
        val playlists = (0 until playlistArray.length()).mapNotNull { index ->
            val item = playlistArray.optJSONObject(index) ?: return@mapNotNull null
            val name = item.optString("name").trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val ids = item.optJSONArray("ids") ?: JSONArray()
            LocalPlaylist(name, (0 until ids.length()).mapNotNull { ids.optLong(it).takeIf { id -> id > 0 } })
        }
        val historyObj = root.optJSONObject("history") ?: JSONObject()
        val history = buildMap {
            historyObj.keys().forEach { key ->
                val id = key.toLongOrNull() ?: return@forEach
                val value = historyObj.optJSONObject(key) ?: return@forEach
                put(id, PlayStats(value.optInt("count"), value.optLong("last")))
            }
        }
        val s = root.optJSONObject("settings") ?: JSONObject()
        val settings = PlayerSettings(
            eqPreset = EqPreset.fromId(s.optString("eqPreset")),
            subBoost = s.optInt("subBoost"),
            normalization = s.optBoolean("normalization"),
            crossfadeSeconds = s.optInt("crossfadeSeconds"),
            smartShuffle = s.optBoolean("smartShuffle", true),
            reshuffleEachRound = s.optBoolean("reshuffleEachRound", true),
            sleepTimerMinutes = s.optInt("sleepTimerMinutes")
        )
        return Decoded(favorites, playlists, history, settings, root.optJSONObject("preferences") ?: JSONObject())
    }
}
