package com.bassplayer

import android.content.SharedPreferences
import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import kotlin.random.Random

class FeatureLogicTest {
    private fun song(id: Long, title: String, artist: String, genre: String = "", fileName: String = "$artist - $title.mp3") = Song(
        id = id, title = title, artist = artist, album = "Album", durationMs = 180_000,
        albumId = 1, dateAdded = id, uri = mock(Uri::class.java), fileName = fileName, genre = genre
    )

    @Test fun smartShuffleAvoidsSameArtistBackToBack() {
        val artists = listOf("A", "A", "A", "B", "B", "C", "D", "E")
        repeat(30) { seed ->
            val order = SmartShuffle.order(artists, 0, smart = true, random = Random(seed))
            assertEquals(artists.indices.toSet(), order.toSet())
            assertEquals(0, order.first())
            for (i in 1 until order.size) {
                assertFalse("seed $seed order $order", artists[order[i]] == artists[order[i - 1]])
            }
        }
    }

    @Test fun reshuffleAvoidsImmediateRepeat() {
        val artists = listOf("A", "B", "C", "D")
        repeat(200) { seed ->
            for (smart in listOf(true, false)) {
                val order = SmartShuffle.reshuffled(artists, previousLastIndex = 0, smart = smart, random = Random(seed))
                assertEquals(artists.indices.toSet(), order.toSet())
                assertFalse("seed $seed smart $smart order $order", order.first() == 0)
            }
        }
        // Two tracks must strictly alternate across rounds.
        repeat(50) { seed ->
            assertEquals(1, SmartShuffle.reshuffled(listOf("A", "B"), 0, smart = false, random = Random(seed)).first())
            assertEquals(0, SmartShuffle.reshuffled(listOf("A", "B"), 1, smart = false, random = Random(seed)).first())
        }
    }

    @Test fun shuffleDefaultsSmartOffReshuffleOn() {
        assertFalse(PlayerSettings().smartShuffle)
        assertTrue(PlayerSettings().reshuffleEachRound)
        val fresh = SettingsStore(FakePreferences()).load()
        assertFalse(fresh.smartShuffle)
        assertTrue(fresh.reshuffleEachRound)
    }

    @Test fun shuffleTogglePreservesPlayedAndCurrentPrefix() {
        val artists = listOf("A", "B", "C", "D", "E", "F")
        val order = listOf(2, 0, 4, 1, 5, 3)
        repeat(50) { seed ->
            val shuffled = QueueLogic.toggleShuffleOrder(artists, order, orderPosition = 2, enabled = true, smart = true, random = Random(seed))
            assertEquals(order.take(3), shuffled.take(3))
            assertEquals(order.toSet(), shuffled.toSet())
            val unshuffled = QueueLogic.toggleShuffleOrder(artists, shuffled, orderPosition = 2, enabled = false, smart = false, random = Random(seed))
            assertEquals(order.take(3), unshuffled.take(3))
            assertEquals(listOf(1, 3, 5), unshuffled.drop(3))
        }
    }

    @Test fun queueMoveAndRemoveRespectCurrent() {
        val order = listOf(0, 1, 2, 3)
        assertEquals(listOf(0, 3, 1, 2), QueueLogic.move(order, 3, 1, lockedThroughPosition = 0))
        assertEquals(order, QueueLogic.move(order, 0, 2, lockedThroughPosition = 0))
        assertEquals(listOf(0, 1, 3), QueueLogic.removeAt(order, 2, lockedThroughPosition = 0))
        assertEquals(order, QueueLogic.removeAt(order, 0, lockedThroughPosition = 0))
        assertTrue(QueueLogic.isValidReorder(order, listOf(0, 3, 1, 2), lockedThroughPosition = 0))
        assertFalse(QueueLogic.isValidReorder(order, listOf(1, 0, 2, 3), lockedThroughPosition = 0))
        assertFalse(QueueLogic.isValidReorder(order, listOf(0, 1, 2, 2), lockedThroughPosition = 0))
        assertFalse(QueueLogic.isValidReorder(order, listOf(0, 1, 2), lockedThroughPosition = 0))
    }

    @Test fun playlistStoreRoundTrip() {
        val prefs = FakePreferences()
        val store = PlaylistStore(prefs)
        store.save(listOf(LocalPlaylist("Bass", listOf(3, 1, 3)), LocalPlaylist("Techno", listOf(2))))
        assertEquals(listOf(LocalPlaylist("Bass", listOf(3, 1)), LocalPlaylist("Techno", listOf(2))), store.all())
    }

    @Test fun filenameMetadataExtractsArtistsAndRemixer() {
        val parsed = FilenameMetadataParser.parse("Gentlemens Club - Run Dem (VIP Mix).mp3")
        assertEquals("Gentlemens Club", parsed?.albumArtist)
        assertTrue(parsed?.artist?.contains("Gentlemens Club") == true)
        val remix = FilenameMetadataParser.parse("Artist One & Artist Two - Track (Remixer Remix).mp3")
        assertTrue(remix?.artist?.contains("Remixer") == true)
    }

    @Test fun m3uGenerateParseAndMatch() {
        val songs = listOf(song(1, "Run Dem", "Gentlemens Club"), song(2, "Animal", "Miike Snow"))
        val text = M3u.generate("Test", songs)
        val entries = M3u.parse(text)
        assertEquals(2, entries.size)
        assertEquals(listOf(1L, 2L), M3u.match(entries, songs).map { it.id })
        val external = M3u.parse("#EXTM3U\n#EXTINF:180,Miike Snow - Animal\n/music/whatever.mp3\n")
        assertEquals(listOf(2L), M3u.match(external, songs).map { it.id })
    }

    @Test fun smartPlaylistsSelectByHistoryFavoritesAndGenre() {
        val songs = listOf(
            song(1, "One", "A", "Dubstep"), song(2, "Two", "B", "Techno"), song(3, "Three", "C", "Dubstep")
        )
        val history = mapOf(1L to PlayStats(2, 100), 2L to PlayStats(5, 50))
        assertEquals(listOf(1L, 2L), SmartPlaylists.select(songs, SmartPlaylistRule(SmartPlaylistKind.RECENT), emptySet(), history).map { it.id })
        assertEquals(listOf(2L, 1L), SmartPlaylists.select(songs, SmartPlaylistRule(SmartPlaylistKind.MOST_PLAYED), emptySet(), history).map { it.id })
        assertEquals(listOf(2L), SmartPlaylists.select(songs, SmartPlaylistRule(SmartPlaylistKind.FAVORITES), setOf(2L), history).map { it.id })
        assertEquals(listOf(1L, 3L), SmartPlaylists.select(songs, SmartPlaylistRule(SmartPlaylistKind.GENRE, "Dubstep"), emptySet(), history).map { it.id })
    }

    @Test fun backupRoundTrip() {
        val settings = PlayerSettings(EqPreset.PARTYBOX, 650, true, 6, true, true, 30)
        val text = BackupCodec.encode(
            setOf(1L, 2L), listOf(LocalPlaylist("Bass", listOf(1L))),
            mapOf(1L to PlayStats(3, 123L)), settings, mapOf("app_language" to "hu")
        )
        val decoded = BackupCodec.decode(text)
        assertEquals(setOf(1L, 2L), decoded.favorites)
        assertEquals(settings, decoded.settings)
        assertEquals(3, decoded.history[1L]?.playCount)
        assertEquals("hu", decoded.preferences.optString("app_language"))
    }

    @Test fun loudnessGainIsPeakSafeAndReplayGainParses() {
        assertEquals(8f, LoudnessMath.gainDb(-24f, -12f), 0.01f)
        assertEquals(1f, LoudnessMath.gainDb(-24f, -2f), 0.01f)
        assertEquals(-8f, LoudnessMath.gainDb(-6f, -1f), 0.01f)
        assertEquals(-6.5f, LoudnessMath.parseReplayGainDb("replaygain_track_gain=-6.50 dB")!!, 0.01f)
        assertEquals(null, LoudnessMath.parseReplayGainDb("no tag here"))
    }

    @Test fun loudnessMeterReportsAfterMeasurement() {
        var measured: Pair<Long, Float>? = null
        val meter = LoudnessMeter { id, gain -> measured = id to gain }
        meter.start(7L)
        val sampleRate = 8000
        val quiet = FloatArray(sampleRate * 10) { 0.05f }
        meter.pushSamples(quiet, quiet.size, sampleRate)
        assertEquals(7L, measured?.first)
        assertTrue((measured?.second ?: 0f) > 0f)
    }

    @Test fun bassHistoryTracksPeakAndDominant() {
        val history = BassHistory()
        val spectrum = FloatArray(4096) { -80f }
        spectrum[10] = -20f
        listOf(40f, 41f, 42f, 80f).forEach { history.add(it, spectrum, 48000) }
        assertEquals(80f, history.peakHz, 0.01f)
        assertTrue(history.dominantHz() in 39f..43f)
    }

    private class FakePreferences : SharedPreferences {
        private val values = mutableMapOf<String, Any?>()
        override fun getAll(): MutableMap<String, *> = values.toMutableMap()
        override fun getString(key: String, defValue: String?): String? = values[key] as? String ?: defValue
        override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? =
            (values[key] as? Set<*>)?.map { it.toString() }?.toMutableSet() ?: defValues
        override fun getInt(key: String, defValue: Int): Int = values[key] as? Int ?: defValue
        override fun getLong(key: String, defValue: Long): Long = values[key] as? Long ?: defValue
        override fun getFloat(key: String, defValue: Float): Float = values[key] as? Float ?: defValue
        override fun getBoolean(key: String, defValue: Boolean): Boolean = values[key] as? Boolean ?: defValue
        override fun contains(key: String): Boolean = values.containsKey(key)
        override fun edit(): SharedPreferences.Editor = Editor()
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        private inner class Editor : SharedPreferences.Editor {
            private val pending = mutableMapOf<String, Any?>()
            private var clear = false
            override fun putString(key: String, value: String?): SharedPreferences.Editor = apply { pending[key] = value }
            override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor = apply { pending[key] = values }
            override fun putInt(key: String, value: Int): SharedPreferences.Editor = apply { pending[key] = value }
            override fun putLong(key: String, value: Long): SharedPreferences.Editor = apply { pending[key] = value }
            override fun putFloat(key: String, value: Float): SharedPreferences.Editor = apply { pending[key] = value }
            override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor = apply { pending[key] = value }
            override fun remove(key: String): SharedPreferences.Editor = apply { pending[key] = null }
            override fun clear(): SharedPreferences.Editor = apply { clear = true }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() {
                if (clear) values.clear()
                pending.forEach { (key, value) -> if (value == null) values.remove(key) else values[key] = value }
            }
        }
    }
}
