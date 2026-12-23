package com.bassplayer

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.support.v4.media.MediaBrowserCompat
import android.support.v4.media.MediaDescriptionCompat
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.media.MediaBrowserServiceCompat
import androidx.media3.common.AudioAttributes as ExoAudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import kotlin.math.cos
import kotlin.math.sin
import java.util.concurrent.Executors

class PlaybackService : MediaBrowserServiceCompat(), AudioManager.OnAudioFocusChangeListener {

    interface Listener {
        fun onStateChanged(state: PlaybackSnapshot)
        fun onProgress(positionMs: Long, durationMs: Long)
        fun onError(message: String)
    }

    data class PlaybackSnapshot(
        val song: Song?,
        val index: Int,
        val queueSize: Int,
        val isPlaying: Boolean,
        val isPrepared: Boolean,
        val positionMs: Long,
        val durationMs: Long,
        val audioSessionId: Int,
        val shuffle: Boolean,
        val repeatMode: Int,
        val queue: List<Song> = emptyList(),
        val order: List<Int> = emptyList(),
        val orderPosition: Int = -1,
        val settings: PlayerSettings = PlayerSettings(),
        val sleepRemainingMs: Long = 0L
    )

    inner class LocalBinder : android.os.Binder() {
        fun setListener(listener: Listener?) { this@PlaybackService.listener = listener }
        fun playQueue(items: List<Song>, startIndex: Int) = this@PlaybackService.playQueue(items, startIndex)
        fun playShuffle(items: List<Song>) = this@PlaybackService.playShuffle(items)
        fun restoreQueue(items: List<Song>, saved: SavedPlayback) = this@PlaybackService.restoreQueue(items, saved)
        fun playNext(song: Song) = this@PlaybackService.playNext(song)
        fun toggle() = this@PlaybackService.toggle()
        fun next() = this@PlaybackService.skip(1)
        fun previous() = this@PlaybackService.skip(-1)
        fun seekTo(positionMs: Long) = this@PlaybackService.seekTo(positionMs)
        fun setShuffle(enabled: Boolean) = this@PlaybackService.setShuffle(enabled)
        fun cycleRepeat() = this@PlaybackService.cycleRepeat()
        fun snapshot(): PlaybackSnapshot = this@PlaybackService.snapshot()
        fun applySettings(settings: PlayerSettings) = this@PlaybackService.applySettings(settings)
        fun moveQueueItem(fromPosition: Int, toPosition: Int) = this@PlaybackService.moveQueueItem(fromPosition, toPosition)
        fun reorderQueue(newOrder: List<Int>) = this@PlaybackService.reorderQueue(newOrder)
        fun removeQueueItem(position: Int) = this@PlaybackService.removeQueueItem(position)
        fun playQueuePosition(position: Int) = this@PlaybackService.playQueuePosition(position)
        fun setSleepTimer(minutes: Int) = this@PlaybackService.setSleepTimer(minutes)
    }

    companion object {
        const val REPEAT_OFF = 0
        const val REPEAT_ALL = 1
        const val REPEAT_ONE = 2
        const val ACTION_TOGGLE = "com.bassplayer.action.TOGGLE"
        const val ACTION_NEXT = "com.bassplayer.action.NEXT"
        const val ACTION_PREV = "com.bassplayer.action.PREV"
        const val ACTION_STOP = "com.bassplayer.action.STOP"
        const val ACTION_RESTORE_AND_TOGGLE = "com.bassplayer.action.RESTORE_AND_TOGGLE"
        private const val ROOT_ID = "root"
        private const val ALL_ID = "all"
        private const val FAVORITES_ID = "favorites"
        private const val RECENT_ID = "recent"
        private const val PLAYLISTS_ID = "playlists"
        private const val SESSION_ACTIONS =
            PlaybackStateCompat.ACTION_PLAY or PlaybackStateCompat.ACTION_PAUSE or
                PlaybackStateCompat.ACTION_PLAY_PAUSE or PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
                PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or PlaybackStateCompat.ACTION_SEEK_TO or
                PlaybackStateCompat.ACTION_STOP or PlaybackStateCompat.ACTION_PLAY_FROM_MEDIA_ID or
                PlaybackStateCompat.ACTION_PLAY_FROM_SEARCH
    }

    private val binder = LocalBinder()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val audioManager by lazy { getSystemService(AUDIO_SERVICE) as AudioManager }
    private val prefs by lazy { getSharedPreferences(SettingsStore.PREFS, MODE_PRIVATE) }
    private val settingsStore by lazy { SettingsStore(prefs) }
    private val stateStore by lazy { PlaybackStateStore(prefs) }
    private val historyStore by lazy { PlayHistoryStore(prefs) }
    private val loudnessCache by lazy { LoudnessGainCache(prefs) }
    private var normalizationGainDb = 0f
    private val loudnessMeter = LoudnessMeter { songId, gainDb ->
        loudnessCache.put(songId, gainDb)
        mainHandler.post {
            if (currentSong?.id == songId) {
                normalizationGainDb = gainDb
                if (settings.normalization) {
                    effects.apply(settings, gainDb)
                    applyVolume()
                }
            }
        }
    }
    private val notificationHelper by lazy { PlaybackNotification(this) }
    private val effects = AudioEffectsController()
    private val isEnglish: Boolean
        get() = prefs.getString("app_language", null)?.equals("en", true) == true

    private var listener: Listener? = null
    private var session: MediaSessionCompat? = null
    private var player: ExoPlayer? = null
    private var fadePlayer: ExoPlayer? = null
    private var focusRequest: AudioFocusRequest? = null

    private var queue: List<Song> = emptyList()
    private var order: List<Int> = emptyList()
    private var orderPosition = -1
    private var playerOrderOffset = 0
    private var prepared = false
    private var playing = false
    private var wantsPlay = false
    private var resumeOnFocusGain = false
    private var durationMs = 0L
    private var artBitmap: Bitmap? = null
    private var foregroundStarted = false
    private var releasing = false
    private var shuffleEnabled = false
    private var repeatMode = REPEAT_OFF
    private var settings = PlayerSettings()
    private var sleepEndsAt = 0L
    private var lastPersistAt = 0L
    private var lastSessionStateAt = 0L
    private var lastNotificationKey: String? = null
    private var lastWidgetKey: String? = null
    private var lastHistorySongId = -1L
    private var fadeStartedAt = 0L
    private var fadeDurationMs = 0L
    private var fadeTargetOrderPosition = -1
    private var restorePendingToggle = false
    private var pendingFutureSync = false
    private var notifyScheduled = false
    private var persistScheduled = false
    private var pendingPersistPosition = 0L
    private val persistExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "BassPlayerPersist").apply { isDaemon = true }
    }

    private val index: Int get() = order.getOrNull(orderPosition) ?: -1
    private val currentSong: Song? get() = queue.getOrNull(index)

    private val ticker = object : Runnable {
        override fun run() {
            val current = player ?: return
            val position = currentPosition()
            listener?.onProgress(position, durationMs)
            val nowMs = System.currentTimeMillis()
            if (nowMs - lastSessionStateAt >= 1000L) {
                lastSessionStateAt = nowMs
                updateSessionState(position)
            }
            maybeStartCrossfade(position)
            updateFade()
            checkSleepTimer()
            val now = System.currentTimeMillis()
            if (now - lastPersistAt > 5000L) {
                lastPersistAt = now
                persistState(position)
            }
            if (current.isPlaying || current.playbackState == Player.STATE_BUFFERING || fadePlayer != null) {
                // 500 ms is plenty for progress; tighten only around a crossfade.
                val fadeWindow = settings.crossfadeSeconds > 0 &&
                    durationMs > 0 && durationMs - position <= settings.crossfadeSeconds * 1000L + 2000L
                mainHandler.postDelayed(this, if (fadePlayer != null || fadeWindow) 100L else 500L)
            }
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            if (player == null) return
            when (playbackState) {
                Player.STATE_READY -> {
                    prepared = true
                    player?.duration?.takeIf { it > 0 }?.let { durationMs = it }
                    attachEffects()
                    updateMetadata(); updateSessionState(); ensureForeground(); notifyState(); startTicker()
                }
                Player.STATE_BUFFERING -> { prepared = false; updateSessionState(); notifyState() }
                Player.STATE_ENDED -> handleEnded()
            }
        }
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            // The fading-out deck also reports changes; only the primary matters.
            playing = player?.isPlaying == true
            if (playing) { prepared = true; startTicker() }
            updateSessionState(); ensureForeground(); notifyState(); persistState(currentPosition())
        }
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val current = player ?: return
            if (mediaItem == null) return
            val newOrderPosition = playerOrderOffset + current.currentMediaItemIndex
            if (newOrderPosition in order.indices) orderPosition = newOrderPosition
            onSongChanged()
        }
        @SuppressLint("UnsafeOptInUsageError")
        override fun onMetadata(metadata: androidx.media3.common.Metadata) {
            val song = currentSong ?: return
            if (loudnessCache.get(song.id) != null) return
            val text = buildString {
                for (i in 0 until metadata.length()) append(metadata.get(i).toString()).append(' ')
            }
            val gain = LoudnessMath.parseReplayGainDb(text) ?: return
            loudnessCache.put(song.id, gain)
            normalizationGainDb = gain
            if (settings.normalization) {
                effects.apply(settings, gain)
                applyVolume()
            }
        }
        override fun onPlayerError(error: PlaybackException) {
            android.util.Log.e("BassPlayer", "player error ${error.errorCodeName}", error)
            prepared = false; playing = false; notifyState()
            mainHandler.post { listener?.onError("Nem sikerült lejátszani ezt a számot.") }
        }
    }

    override fun onCreate() {
        super.onCreate()
        settings = settingsStore.load()
        notificationHelper.createChannel(isEnglish)
        val mediaSession = MediaSessionCompat(this, "BassPlayer")
        mediaSession.setFlags(MediaSessionCompat.FLAG_HANDLES_MEDIA_BUTTONS or MediaSessionCompat.FLAG_HANDLES_TRANSPORT_CONTROLS)
        mediaSession.setSessionActivity(openAppIntent())
        mediaSession.setCallback(object : MediaSessionCompat.Callback() {
            override fun onPlay() = startPlayback()
            override fun onPause() = pausePlayback(keepWantsPlay = false)
            override fun onSkipToNext() = skip(1)
            override fun onSkipToPrevious() = skip(-1)
            override fun onSeekTo(pos: Long) = seekTo(pos)
            override fun onStop() = stopAndCleanup()
            override fun onPlayFromMediaId(mediaId: String?, extras: Bundle?) {
                val id = mediaId?.removePrefix("song:")?.toLongOrNull() ?: return
                playSongById(id)
            }
            override fun onPlayFromSearch(query: String?, extras: Bundle?) {
                Thread {
                    val songs = LibraryRepository.querySongs(this@PlaybackService)
                    val match = songs.firstOrNull { song ->
                        query.isNullOrBlank() || song.title.contains(query, true) || song.artist.contains(query, true)
                    }
                    if (match != null) mainHandler.post { playQueue(songs, songs.indexOf(match)) }
                }.start()
            }
        })
        mediaSession.isActive = true
        session = mediaSession
        sessionToken = mediaSession.sessionToken
    }

    override fun onBind(intent: Intent?): IBinder? {
        return if (intent?.action == MediaBrowserServiceCompat.SERVICE_INTERFACE) {
            super.onBind(intent)
        } else binder
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TOGGLE -> toggle()
            ACTION_NEXT -> skip(1)
            ACTION_PREV -> skip(-1)
            ACTION_STOP -> stopAndCleanup()
            ACTION_RESTORE_AND_TOGGLE -> {
                if (queue.isEmpty()) {
                    restorePendingToggle = true
                    Thread {
                        val songs = LibraryRepository.querySongs(this)
                        val saved = stateStore.load()
                        mainHandler.post {
                            if (saved != null && songs.isNotEmpty()) restoreQueue(songs, saved)
                            if (restorePendingToggle) { restorePendingToggle = false; toggle() }
                        }
                    }.start()
                } else toggle()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        persistNow(currentPosition())
        mainHandler.removeCallbacksAndMessages(null)
        releasePlayers()
        effects.release()
        session?.release(); session = null
        abandonFocus()
        super.onDestroy()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        persistNow(currentPosition())
        if (!playing) stopAndCleanup()
        super.onTaskRemoved(rootIntent)
    }

    // Android Auto / media browser tree
    override fun onGetRoot(clientPackageName: String, clientUid: Int, rootHints: Bundle?): BrowserRoot =
        BrowserRoot(ROOT_ID, null)

    override fun onLoadChildren(parentId: String, result: Result<MutableList<MediaBrowserCompat.MediaItem>>) {
        result.detach()
        Thread {
            val items = mutableListOf<MediaBrowserCompat.MediaItem>()
            try {
                when {
                    parentId == ROOT_ID -> {
                        items += browsable(ALL_ID, if (isEnglish) "All songs" else "Minden szám")
                        items += browsable(FAVORITES_ID, if (isEnglish) "Favorites" else "Kedvencek")
                        items += browsable(RECENT_ID, if (isEnglish) "Recently played" else "Legutóbb játszott")
                        items += browsable(PLAYLISTS_ID, if (isEnglish) "Playlists" else "Lejátszási listák")
                    }
                    parentId == PLAYLISTS_ID -> {
                        PlaylistStore(prefs).all().forEach { playlist ->
                            items += browsable("playlist:${playlist.name}", playlist.name)
                        }
                    }
                    else -> {
                        val songs = LibraryRepository.querySongs(this)
                        val selected = when {
                            parentId == FAVORITES_ID -> {
                                val favorites = prefs.getStringSet("favorite_ids", emptySet())
                                    ?.mapNotNull { it.toLongOrNull() }?.toSet().orEmpty()
                                songs.filter { it.id in favorites }
                            }
                            parentId == RECENT_ID -> {
                                val history = historyStore.load()
                                songs.filter { (history[it.id]?.lastPlayedAt ?: 0L) > 0L }
                                    .sortedByDescending { history[it.id]?.lastPlayedAt ?: 0L }
                            }
                            parentId.startsWith("playlist:") -> {
                                val name = parentId.removePrefix("playlist:")
                                val ids = PlaylistStore(prefs).all().firstOrNull { it.name == name }?.songIds.orEmpty()
                                ids.mapNotNull { id -> songs.firstOrNull { it.id == id } }
                            }
                            else -> songs
                        }
                        selected.forEach { song ->
                            val description = MediaDescriptionCompat.Builder()
                                .setMediaId("song:${song.id}")
                                .setTitle(song.title)
                                .setSubtitle(song.artist)
                                .setDescription(song.album)
                                .build()
                            items += MediaBrowserCompat.MediaItem(description, MediaBrowserCompat.MediaItem.FLAG_PLAYABLE)
                        }
                    }
                }
            } catch (_: Exception) { }
            result.sendResult(items)
        }.start()
    }

    private fun browsable(id: String, title: String): MediaBrowserCompat.MediaItem {
        val description = MediaDescriptionCompat.Builder().setMediaId(id).setTitle(title).build()
        return MediaBrowserCompat.MediaItem(description, MediaBrowserCompat.MediaItem.FLAG_BROWSABLE)
    }

    private fun playSongById(id: Long) {
        Thread {
            val songs = LibraryRepository.querySongs(this)
            val position = songs.indexOfFirst { it.id == id }
            if (position >= 0) mainHandler.post { playQueue(songs, position) }
        }.start()
    }

    fun playQueue(items: List<Song>, startIndex: Int) {
        if (items.isEmpty()) return
        startServiceIfNeeded()
        queue = items.toList()
        val start = startIndex.coerceIn(items.indices)
        order = if (shuffleEnabled) {
            SmartShuffle.order(queue.map { it.artist }, start, settings.smartShuffle)
        } else queue.indices.toList()
        orderPosition = order.indexOf(start).coerceAtLeast(0)
        prepareQueue(positionMs = 0L, autoplay = true)
    }

    fun playShuffle(items: List<Song>) {
        if (items.isEmpty()) return
        shuffleEnabled = true
        playQueue(items, items.indices.random())
    }

    fun restoreQueue(allSongs: List<Song>, saved: SavedPlayback) {
        val byId = allSongs.associateBy { it.id }
        val restored = saved.queueIds.mapNotNull { byId[it] }
        if (restored.isEmpty()) return
        startServiceIfNeeded()
        queue = restored
        // Saved order refers to saved queue positions; filter to songs that still exist.
        val survivingSavedPositions = saved.queueIds.indices.filter { byId.containsKey(saved.queueIds[it]) }
        val positionMap = survivingSavedPositions.withIndex().associate { it.value to it.index }
        val restoredOrder = saved.order.mapNotNull { positionMap[it] }
        order = if (restoredOrder.size == queue.size && restoredOrder.distinct().size == queue.size) {
            restoredOrder
        } else queue.indices.toList()
        orderPosition = saved.orderPosition.coerceIn(0, order.lastIndex.coerceAtLeast(0))
        shuffleEnabled = saved.shuffle
        repeatMode = saved.repeatMode.coerceIn(REPEAT_OFF, REPEAT_ONE)
        prepareQueue(positionMs = saved.positionMs, autoplay = false)
    }

    fun playNext(song: Song) {
        if (queue.isEmpty()) { playQueue(listOf(song), 0); return }
        val insertQueueIndex = queue.size
        queue = queue + song
        val insertOrderPosition = (orderPosition + 1).coerceIn(0, order.size)
        order = order.toMutableList().apply { add(insertOrderPosition, insertQueueIndex) }
        val current = player
        if (current == null) {
            prepareQueue(currentPosition(), wantsPlay)
        } else {
            val relative = insertOrderPosition - playerOrderOffset
            if (relative in 0..current.mediaItemCount) {
                current.addMediaItem(relative, mediaItem(song))
            } else {
                rebuildPlayerItems(currentPosition(), wantsPlay)
            }
        }
        persistState(currentPosition()); notifyState()
    }

    fun moveQueueItem(fromPosition: Int, toPosition: Int) {
        val newOrder = QueueLogic.move(order, fromPosition, toPosition, orderPosition)
        if (newOrder == order) return
        order = newOrder
        syncFuturePlayerItems()
        persistState(currentPosition())
    }

    fun reorderQueue(newOrder: List<Int>) {
        if (!QueueLogic.isValidReorder(order, newOrder, orderPosition)) return
        if (newOrder == order) return
        order = newOrder
        syncFuturePlayerItems()
        persistState(currentPosition())
    }

    fun removeQueueItem(position: Int) {
        val newOrder = QueueLogic.removeAt(order, position, orderPosition)
        if (newOrder == order) return
        order = newOrder
        syncFuturePlayerItems()
        persistState(currentPosition()); notifyState()
    }

    /**
     * Replace only the items after the currently playing track. The current
     * MediaItem is never reset or re-prepared, so reordering cannot make the
     * audible track stutter. Falls back to a rebuild only if the player
     * timeline no longer matches the queue state.
     */
    private fun syncFuturePlayerItems() {
        val current = player ?: return
        if (fadePlayer != null) {
            // Do not cancel an audible crossfade for a queue-only change.
            // The promoted deck gets the new future order immediately after.
            pendingFutureSync = true
            return
        }
        val expectedCurrentIndex = orderPosition - playerOrderOffset
        val currentId = currentSong?.id?.toString()
        val timelineMatches = expectedCurrentIndex in 0 until current.mediaItemCount &&
            current.currentMediaItemIndex == expectedCurrentIndex &&
            current.currentMediaItem?.mediaId == currentId
        if (!timelineMatches) {
            rebuildPlayerItems(currentPosition(), wantsPlay)
            return
        }
        val desiredFuture = order.drop(orderPosition + 1)
        val existingCount = current.mediaItemCount - expectedCurrentIndex - 1
        var commonPrefix = 0
        while (commonPrefix < minOf(existingCount, desiredFuture.size)) {
            val existingId = current.getMediaItemAt(expectedCurrentIndex + 1 + commonPrefix).mediaId
            val desiredId = queue.getOrNull(desiredFuture[commonPrefix])?.id?.toString()
            if (existingId != desiredId) break
            commonPrefix++
        }
        var commonSuffix = 0
        while (commonSuffix < minOf(existingCount, desiredFuture.size) - commonPrefix) {
            val existingId = current.getMediaItemAt(current.mediaItemCount - 1 - commonSuffix).mediaId
            val desiredId = queue.getOrNull(desiredFuture[desiredFuture.lastIndex - commonSuffix])?.id?.toString()
            if (existingId != desiredId) break
            commonSuffix++
        }
        val replaceFrom = expectedCurrentIndex + 1 + commonPrefix
        val replaceTo = current.mediaItemCount - commonSuffix
        val replacement = desiredFuture
            .subList(commonPrefix, desiredFuture.size - commonSuffix)
            .mapNotNull { queueIndex -> queue.getOrNull(queueIndex)?.let { mediaItem(it) } }
        if (replaceFrom == replaceTo && replacement.isEmpty()) return
        try {
            current.replaceMediaItems(replaceFrom, replaceTo, replacement)
        } catch (_: Exception) {
            rebuildPlayerItems(currentPosition(), wantsPlay)
        }
    }

    fun playQueuePosition(position: Int) {
        if (position !in order.indices) return
        if (seekWithinTimeline(position)) return
        cancelFade()
        orderPosition = position
        prepareQueue(0L, autoplay = true)
    }

    /** Next/previous/queue jumps reuse the prepared timeline when possible. */
    private fun seekWithinTimeline(targetOrderPosition: Int): Boolean {
        val current = player ?: return false
        if (fadePlayer != null) return false
        val relative = targetOrderPosition - playerOrderOffset
        val targetSong = queue.getOrNull(order.getOrNull(targetOrderPosition) ?: -1) ?: return false
        if (relative !in 0 until current.mediaItemCount) return false
        if (current.getMediaItemAt(relative).mediaId != targetSong.id.toString()) return false
        orderPosition = targetOrderPosition
        wantsPlay = true
        current.seekTo(relative, 0L)
        if (requestFocus()) current.play()
        return true
    }

    fun toggle() {
        if (player == null) {
            if (queue.isNotEmpty()) prepareQueue(currentPosition(), autoplay = true)
            return
        }
        if (playing || wantsPlay && player?.playbackState == Player.STATE_BUFFERING) {
            pausePlayback(keepWantsPlay = false)
        } else startPlayback()
    }

    fun seekTo(positionMs: Long) {
        val current = player ?: return
        try {
            current.seekTo(positionMs.coerceAtLeast(0L))
            updateSessionState(positionMs)
            listener?.onProgress(positionMs, durationMs)
            persistState(positionMs)
        } catch (_: Exception) { }
    }

    fun skip(delta: Int) {
        if (queue.isEmpty() || order.isEmpty()) return
        if (delta < 0 && currentPosition() > 3000L) {
            cancelFade()
            seekTo(0L); return
        }
        var target = orderPosition + delta
        if (target > order.lastIndex) {
            if (repeatMode == REPEAT_ALL) {
                if (shuffleEnabled && settings.reshuffleEachRound) {
                    order = SmartShuffle.reshuffled(queue.map { it.artist }, index, settings.smartShuffle)
                }
                target = 0
            } else return
        }
        if (target < 0) target = if (repeatMode == REPEAT_ALL) order.lastIndex else 0
        if (seekWithinTimeline(target)) return
        cancelFade()
        orderPosition = target
        prepareQueue(0L, autoplay = true)
    }

    fun setShuffle(enabled: Boolean) {
        if (shuffleEnabled == enabled) return
        shuffleEnabled = enabled
        if (queue.isNotEmpty() && orderPosition in order.indices) {
            // Critical: keep played/current prefix and orderPosition unchanged.
            // Previously SmartShuffle put current first, timeline matching
            // failed, and sync fell back to setMediaItems()+prepare(), which
            // audibly stuttered. Now only future items are replaced.
            order = QueueLogic.toggleShuffleOrder(
                artists = queue.map { it.artist },
                order = order,
                orderPosition = orderPosition,
                enabled = enabled,
                smart = settings.smartShuffle
            )
            syncFuturePlayerItems()
        }
        stateStore.saveModes(shuffleEnabled, repeatMode)
        persistState(currentPosition())
        notifyState()
    }

    fun cycleRepeat() {
        repeatMode = when (repeatMode) {
            REPEAT_OFF -> REPEAT_ALL
            REPEAT_ALL -> REPEAT_ONE
            else -> REPEAT_OFF
        }
        // Repeat is only a player mode flag; never touch shuffle/timeline.
        val target = if (repeatMode == REPEAT_ONE) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        player?.let { if (it.repeatMode != target) it.repeatMode = target }
        fadePlayer?.let { if (it.repeatMode != target) it.repeatMode = target }
        stateStore.saveModes(shuffleEnabled, repeatMode)
        notifyState()
    }

    fun applySettings(newSettings: PlayerSettings) {
        if (newSettings == settings) return
        val old = settings
        settings = newSettings
        settingsStore.save(newSettings)
        val audioChanged = old.eqPreset != newSettings.eqPreset ||
            old.subBoost != newSettings.subBoost ||
            old.normalization != newSettings.normalization
        if (audioChanged) {
            effects.apply(settings, normalizationGainDb)
            applyVolume()
        }
        if (newSettings.sleepTimerMinutes != old.sleepTimerMinutes) {
            setSleepTimer(newSettings.sleepTimerMinutes)
        } else {
            notifyState()
        }
    }

    fun setSleepTimer(minutes: Int) {
        sleepEndsAt = if (minutes > 0) System.currentTimeMillis() + minutes * 60_000L else 0L
        if (settings.sleepTimerMinutes != minutes) {
            settings = settings.copy(sleepTimerMinutes = minutes)
            settingsStore.save(settings)
        }
        if (minutes > 0) startTicker()
        notifyState()
    }

    @SuppressLint("UnsafeOptInUsageError")
    fun snapshot(): PlaybackSnapshot {
        val sessionId = try { player?.audioSessionId ?: 0 } catch (_: Exception) { 0 }
        return PlaybackSnapshot(
            song = currentSong,
            index = index,
            queueSize = queue.size,
            isPlaying = playing,
            isPrepared = prepared,
            positionMs = currentPosition(),
            durationMs = durationMs,
            audioSessionId = sessionId,
            shuffle = shuffleEnabled,
            repeatMode = repeatMode,
            queue = queue,
            order = order,
            orderPosition = orderPosition,
            settings = settings,
            sleepRemainingMs = if (sleepEndsAt > 0) (sleepEndsAt - System.currentTimeMillis()).coerceAtLeast(0L) else 0L
        )
    }

    private fun prepareQueue(positionMs: Long, autoplay: Boolean) {
        val song = currentSong ?: return
        releasePlayers()
        prepared = false; playing = false; wantsPlay = autoplay
        durationMs = song.durationMs
        artBitmap = AlbumArtLoader.peek(song, 512)
        ensureForeground(); updateMetadata(); notifyState(); startArtworkLoad(song)
        try {
            val exo = buildPlayer()
            player = exo
            playerOrderOffset = 0
            exo.addListener(playerListener)
            exo.setMediaItems(order.map { mediaItem(queue[it]) }, orderPosition, positionMs)
            applyRepeatMode(exo)
            exo.prepare()
            attachEffects()
            applyVolume()
            if (autoplay && requestFocus()) exo.play()
            onSongChanged(recordHistory = autoplay)
        } catch (e: Exception) {
            releasePlayers()
            mainHandler.post { listener?.onError("Nem sikerült megnyitni a zenét.") }
        }
    }

    private fun rebuildPlayerItems(positionMs: Long, autoplay: Boolean) {
        val current = player ?: run { prepareQueue(positionMs, autoplay); return }
        cancelFade()
        playerOrderOffset = orderPosition
        val items = order.drop(orderPosition).map { mediaItem(queue[it]) }
        current.setMediaItems(items, 0, positionMs)
        applyRepeatMode(current)
        current.prepare()
        if (autoplay && requestFocus()) current.play() else if (!autoplay) current.pause()
    }

    @SuppressLint("UnsafeOptInUsageError")
    private fun buildPlayer(): ExoPlayer {
        val tapSink = MonoTapSink { AudioTap.sink }
        val renderersFactory = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): AudioSink = DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(enableFloatOutput)
                .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                .setAudioProcessorChain(DefaultAudioSink.DefaultAudioProcessorChain(TeeAudioProcessor(tapSink)))
                .build()
        }
        return ExoPlayer.Builder(this, renderersFactory).build().apply {
            setAudioAttributes(
                ExoAudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), false
            )
            setHandleAudioBecomingNoisy(true)
            setWakeMode(C.WAKE_MODE_LOCAL)
        }
    }

    private fun mediaItem(song: Song): MediaItem = MediaItem.Builder()
        .setUri(song.uri).setMediaId(song.id.toString()).build()

    private fun applyRepeatMode(exo: ExoPlayer?) {
        if (exo == null) return
        // Repeat-all is handled explicitly so reshuffle and crossfade can run.
        val target = if (repeatMode == REPEAT_ONE) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        if (exo.repeatMode != target) exo.repeatMode = target
    }

    private fun onSongChanged(recordHistory: Boolean = true) {
        val song = currentSong ?: return
        durationMs = song.durationMs
        artBitmap = AlbumArtLoader.peek(song, 512)
        prepared = player?.playbackState == Player.STATE_READY
        if (recordHistory && lastHistorySongId != song.id) {
            lastHistorySongId = song.id
            historyStore.record(song.id)
        }
        startArtworkLoad(song)
        updateMetadata(); updateSessionState(); ensureForeground(); notifyState()
        persistState(currentPosition())
        updateWidget()
        normalizationGainDb = loudnessCache.get(song.id) ?: 0f
        loudnessMeter.start(song.id)
        AudioTap.loudnessSink = AudioTap.Sink(loudnessMeter::pushSamples)
        effects.apply(settings, normalizationGainDb)
        applyVolume()
    }

    private fun handleEnded() {
        prepared = false; playing = false
        if (fadePlayer != null) return
        when {
            repeatMode == REPEAT_ONE -> {
                player?.seekTo(0L); player?.prepare(); if (wantsPlay) player?.play()
            }
            orderPosition < order.lastIndex -> {
                orderPosition++
                prepareQueue(0L, autoplay = wantsPlay)
            }
            repeatMode == REPEAT_ALL && order.isNotEmpty() -> {
                if (shuffleEnabled && settings.reshuffleEachRound) {
                    order = SmartShuffle.reshuffled(queue.map { it.artist }, index, settings.smartShuffle)
                }
                orderPosition = 0
                prepareQueue(0L, autoplay = wantsPlay)
            }
            else -> { wantsPlay = false; persistState(durationMs); notifyState(); updateWidget() }
        }
    }

    private fun maybeStartCrossfade(position: Long) {
        if (settings.crossfadeSeconds <= 0 || fadePlayer != null || !playing) return
        if (repeatMode == REPEAT_ONE || durationMs <= 0) return
        val remaining = durationMs - position
        val fadeMs = settings.crossfadeSeconds * 1000L
        if (remaining !in 1..fadeMs) return
        var target = orderPosition + 1
        var targetOrder = order
        if (target > order.lastIndex) {
            if (repeatMode != REPEAT_ALL) return
            if (shuffleEnabled && settings.reshuffleEachRound) {
                targetOrder = SmartShuffle.reshuffled(queue.map { it.artist }, index, settings.smartShuffle)
            }
            target = 0
        }
        val nextSong = queue.getOrNull(targetOrder.getOrNull(target) ?: -1) ?: return
        try {
            val nextPlayer = buildPlayer()
            fadePlayer = nextPlayer
            fadeTargetOrderPosition = target
            fadeDurationMs = remaining.coerceAtLeast(250L)
            fadeStartedAt = System.currentTimeMillis()
            // Keep the reshuffled order ready for promotion.
            pendingOrder = targetOrder
            nextPlayer.setMediaItem(mediaItem(nextSong))
            nextPlayer.volume = 0f
            nextPlayer.prepare()
            if (requestFocus()) nextPlayer.play()
        } catch (_: Exception) {
            cancelFade()
        }
    }

    private var pendingOrder: List<Int>? = null

    private fun updateFade() {
        val nextPlayer = fadePlayer ?: return
        val elapsed = System.currentTimeMillis() - fadeStartedAt
        val progress = (elapsed.toFloat() / fadeDurationMs.coerceAtLeast(1L)).coerceIn(0f, 1f)
        // Equal-power crossfade.
        val angle = progress * Math.PI / 2.0
        player?.volume = (effects.playerVolume() * cos(angle)).toFloat()
        nextPlayer.volume = (effects.playerVolume() * sin(angle)).toFloat()
        if (progress >= 1f) promoteFadePlayer()
    }

    private fun promoteFadePlayer() {
        val nextPlayer = fadePlayer ?: return
        val oldPlayer = player
        pendingOrder?.let { order = it }
        pendingOrder = null
        orderPosition = fadeTargetOrderPosition.coerceIn(0, order.lastIndex.coerceAtLeast(0))
        player = nextPlayer
        fadePlayer = null
        playerOrderOffset = orderPosition
        nextPlayer.addListener(playerListener)
        // Append the rest of the order for gapless playback after the fade.
        val remainingItems = order.drop(orderPosition + 1).map { mediaItem(queue[it]) }
        if (remainingItems.isNotEmpty()) nextPlayer.addMediaItems(remainingItems)
        applyRepeatMode(nextPlayer)
        nextPlayer.volume = effects.playerVolume()
        oldPlayer?.let {
            try { it.removeListener(playerListener); it.stop(); it.release() } catch (_: Exception) { }
        }
        playing = nextPlayer.isPlaying
        prepared = true
        attachEffects()
        onSongChanged()
        if (pendingFutureSync) {
            pendingFutureSync = false
            syncFuturePlayerItems()
        }
        startTicker()
    }

    private fun cancelFade() {
        fadePlayer?.let {
            try { it.stop(); it.release() } catch (_: Exception) { }
        }
        fadePlayer = null
        pendingOrder = null
        pendingFutureSync = false
        fadeTargetOrderPosition = -1
        applyVolume()
    }

    private fun checkSleepTimer() {
        if (sleepEndsAt > 0 && System.currentTimeMillis() >= sleepEndsAt) {
            sleepEndsAt = 0L
            settings = settings.copy(sleepTimerMinutes = 0)
            settingsStore.save(settings)
            pausePlayback(keepWantsPlay = false)
            notifyState()
        }
    }

    private fun startPlayback() {
        val current = player ?: run {
            if (queue.isNotEmpty()) prepareQueue(currentPosition(), autoplay = true)
            return
        }
        if (!requestFocus()) return
        wantsPlay = true
        if (current.playbackState == Player.STATE_ENDED) {
            current.seekTo(current.currentMediaItemIndex, 0L)
            current.prepare()
        }
        current.play()
        playing = current.isPlaying
        updateSessionState(); ensureForeground(); notifyState(); startTicker(); updateWidget()
    }

    private fun pausePlayback(keepWantsPlay: Boolean) {
        cancelFade()
        try { player?.pause() } catch (_: Exception) { }
        playing = false
        if (!keepWantsPlay) wantsPlay = false
        updateSessionState(); ensureForeground(); notifyState()
        persistState(currentPosition()); updateWidget()
    }

    private fun startTicker() {
        mainHandler.removeCallbacks(ticker)
        mainHandler.post(ticker)
    }

    private fun stopAndCleanup() {
        persistState(currentPosition())
        mainHandler.removeCallbacksAndMessages(null)
        releasePlayers()
        effects.release()
        playing = false; prepared = false; wantsPlay = false
        durationMs = 0L; queue = emptyList(); order = emptyList(); orderPosition = -1
        artBitmap = null
        session?.isActive = false
        notifyState(); updateWidget()
        if (foregroundStarted) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            foregroundStarted = false
        }
        stopSelf()
    }

    private fun releasePlayers() {
        mainHandler.removeCallbacks(ticker)
        cancelFade()
        val current = player
        player = null
        if (current != null) {
            releasing = true
            try { current.removeListener(playerListener); current.stop(); current.release() } catch (_: Exception) { }
            releasing = false
        }
    }

    @SuppressLint("UnsafeOptInUsageError")
    private fun attachEffects() {
        val sessionId = try { player?.audioSessionId ?: 0 } catch (_: Exception) { 0 }
        if (sessionId != 0) {
            effects.attach(sessionId, settings)
            effects.apply(settings, normalizationGainDb)
        }
    }

    private fun applyVolume() {
        if (fadePlayer == null) player?.volume = effects.playerVolume()
    }

    private fun requestFocus(): Boolean {
        var request = focusRequest
        if (request == null) {
            request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    android.media.AudioAttributes.Builder()
                        .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC).build()
                )
                .setOnAudioFocusChangeListener(this)
                .setWillPauseWhenDucked(false)
                .build()
            focusRequest = request
        }
        return audioManager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    private fun abandonFocus() {
        focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        focusRequest = null
    }

    override fun onAudioFocusChange(change: Int) {
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                wantsPlay = false; resumeOnFocusGain = false
                pausePlayback(keepWantsPlay = false)
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                resumeOnFocusGain = playing
                pausePlayback(keepWantsPlay = true)
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                effects.setDuckFactor(0.2f); applyVolume()
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                effects.setDuckFactor(1f); applyVolume()
                if (resumeOnFocusGain && prepared && !playing && wantsPlay) {
                    resumeOnFocusGain = false; startPlayback()
                }
            }
        }
    }

    private fun updateSessionState(position: Long = currentPosition()) {
        val mediaSession = session ?: return
        val buffering = player == null || player?.playbackState == Player.STATE_BUFFERING
        val state = when {
            buffering && wantsPlay -> PlaybackStateCompat.STATE_BUFFERING
            playing -> PlaybackStateCompat.STATE_PLAYING
            else -> PlaybackStateCompat.STATE_PAUSED
        }
        mediaSession.setPlaybackState(
            PlaybackStateCompat.Builder().setActions(SESSION_ACTIONS)
                .setState(state, position, if (playing) 1f else 0f).build()
        )
    }

    private fun currentPosition(): Long = try {
        player?.currentPosition?.coerceAtLeast(0L) ?: 0L
    } catch (_: Exception) { 0L }

    private fun startArtworkLoad(song: Song) {
        AlbumArtLoader.load(this, song, 512) { bitmap ->
            if (currentSong?.id != song.id) return@load
            artBitmap = bitmap
            updateMetadata(); updateNotification()
        }
    }

    private fun updateMetadata() {
        val mediaSession = session ?: return
        val song = currentSong ?: return
        val builder = MediaMetadataCompat.Builder()
            .putString(MediaMetadataCompat.METADATA_KEY_TITLE, song.title)
            .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, song.artist)
            .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, song.album)
            .putString(MediaMetadataCompat.METADATA_KEY_GENRE, song.genre)
            .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, durationMs)
        artBitmap?.let { builder.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, it) }
        mediaSession.setMetadata(builder.build())
    }

    private fun notifyState() {
        if (releasing || notifyScheduled) return
        notifyScheduled = true
        mainHandler.post {
            notifyScheduled = false
            if (!releasing) listener?.onStateChanged(snapshot())
        }
    }

    private fun ensureForeground() {
        if (queue.isEmpty()) return
        val key = "${currentSong?.id}|$playing|${artBitmap?.generationId}|$isEnglish"
        if (foregroundStarted && key == lastNotificationKey) return
        lastNotificationKey = key
        try {
            val notification = notificationHelper.build(currentSong, playing, isEnglish, artBitmap, session) { action, code ->
                serviceIntent(action, code)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(PlaybackNotification.NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            } else {
                startForeground(PlaybackNotification.NOTIFICATION_ID, notification)
            }
            foregroundStarted = true
        } catch (_: Exception) { }
    }

    private fun updateNotification() {
        if (!foregroundStarted) return
        lastNotificationKey = "${currentSong?.id}|$playing|${artBitmap?.generationId}|$isEnglish"
        try {
            val manager = getSystemService(android.app.NotificationManager::class.java)
            manager.notify(
                PlaybackNotification.NOTIFICATION_ID,
                notificationHelper.build(currentSong, playing, isEnglish, artBitmap, session) { action, code -> serviceIntent(action, code) }
            )
        } catch (_: Exception) { }
    }

    private fun serviceIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, PlaybackService::class.java).setAction(action)
        return PendingIntent.getService(this, requestCode, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun openAppIntent(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun startServiceIfNeeded() {
        if (!foregroundStarted) {
            try { startService(Intent(this, PlaybackService::class.java)) } catch (_: Exception) { }
        }
        session?.isActive = true
    }

    private fun persistState(position: Long) {
        if (queue.isEmpty() || order.isEmpty()) return
        pendingPersistPosition = position
        if (persistScheduled) return
        persistScheduled = true
        // Coalesce bursts and read the latest state when the delay expires.
        // JSON serialization then runs off the main thread, so shuffle,
        // repeat, seek and progress ticks cannot block audio/UI work.
        mainHandler.postDelayed({
            persistScheduled = false
            persistNow(pendingPersistPosition)
        }, 350L)
    }

    private fun persistNow(position: Long) {
        if (queue.isEmpty() || order.isEmpty()) return
        val saved = SavedPlayback(queue.map { it.id }, order.toList(), orderPosition, position, shuffleEnabled, repeatMode)
        val title = currentSong?.title.orEmpty()
        val artist = currentSong?.artist.orEmpty()
        val isPlaying = playing
        persistExecutor.execute {
            stateStore.save(saved)
            prefs.edit()
                .putString("widget_title", title)
                .putString("widget_artist", artist)
                .putBoolean("widget_playing", isPlaying)
                .apply()
        }
    }

    private fun updateWidget() {
        val key = "${currentSong?.id}|$playing"
        if (key == lastWidgetKey) return
        lastWidgetKey = key
        persistState(currentPosition())
        BassPlayerWidget.updateAll(this)
    }
}
