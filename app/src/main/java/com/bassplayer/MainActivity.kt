package com.bassplayer

import android.Manifest
import android.content.ComponentName
import android.content.ContentUris
import android.content.Context
import android.content.ContentValues
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.MediaStore
import android.text.Editable
import android.text.TextWatcher
import android.view.MotionEvent
import android.view.View
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.IntentSenderRequest
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.util.Locale

class MainActivity : AppCompatActivity(), PlaybackService.Listener {

    private lateinit var songList: RecyclerView
    private lateinit var mainContent: View
    private lateinit var countText: TextView
    private lateinit var subtitleText: TextView
    private lateinit var searchInput: EditText
    private lateinit var filterBtn: ImageButton
    private lateinit var favoritesFilterBtn: ImageButton
    private lateinit var emptyState: View
    private lateinit var emptyText: TextView
    private lateinit var loading: ProgressBar

    private lateinit var playerPanel: View
    private lateinit var nowCover: ImageView
    private lateinit var nowTitle: TextView
    private lateinit var nowArtist: TextView
    private lateinit var playBtn: ImageButton
    private lateinit var compactNextBtn: ImageButton

    private lateinit var expandedPlayer: View
    private lateinit var bigCover: ImageView
    private lateinit var bigTitle: TextView
    private lateinit var bigArtist: TextView
    private lateinit var favBtn: ImageButton
    private lateinit var shuffleBtn: ImageButton
    private lateinit var repeatBtn: ImageButton
    private lateinit var playBtnExpanded: ImageButton
    private lateinit var visualizerView: VisualizerView
    private lateinit var hzText: TextView
    private lateinit var noteText: TextView
    private lateinit var genreText: TextView
    private lateinit var bassHistoryText: TextView
    private lateinit var queueBtn: TextView
    private val bassHistory = BassHistory()
    private lateinit var seekBar: SeekBar
    private lateinit var currentTime: TextView
    private lateinit var totalTime: TextView

    private val masterSongs = mutableListOf<Song>()
    private val displayedSongs = mutableListOf<Song>()
    private val searchTextCache = HashMap<Long, String>()
    private var adapter: SongAdapter? = null

    private var binder: PlaybackService.LocalBinder? = null
    private var bound = false
    private var currentSongId = -1L
    private var lastSnapshot: PlaybackService.PlaybackSnapshot? = null
    private var lastPlayIcon: Int? = null
    private var lastShuffleMode: Boolean? = null
    private var lastRepeatMode: Int? = null
    private var lastFavoriteUiKey: String? = null

    private var analyzer: SpectrumAnalyzer? = null
    private var analyzerGeneration = 0

    private var isSeeking = false
    private var showBassMeter = true
    private var showVisualizer = true
    private var appLanguage = "hu"
    private var sortMode = SortMode.TITLE
    private var artistFilter: String? = null
    private var favoritesOnly = false
    private var playbackScope = "all"
    private var playbackArtist: String? = null
    private lateinit var playbackScopeBtn: TextView
    private lateinit var playlistsBtn: TextView
    private lateinit var shufflePlayBtn: TextView
    private val playlistStore by lazy { PlaylistStore(prefs) }
    private val featureDialogs by lazy {
        FeatureDialogs(
            activity = this,
            prefs = prefs,
            isEnglish = { isEnglish },
            binder = { binder },
            songs = { masterSongs.toList() },
            favorites = { favorites.toSet() },
            onPlaySongs = { selected -> if (selected.isNotEmpty()) binder?.playQueue(selected, 0) },
            onExportPlaylist = { playlist -> exportPlaylist(playlist) },
            onImportPlaylist = { importPlaylistLauncher.launch(arrayOf("audio/x-mpegurl", "application/vnd.apple.mpegurl", "text/plain", "*/*")) },
            onExportBackup = { exportBackupLauncher.launch("bassplayer-backup.json") },
            onImportBackup = { importBackupLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) }
        )
    }
    private var pendingExportPlaylist: LocalPlaylist? = null
    private val exportPlaylistLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("audio/x-mpegurl")) { uri ->
        val playlist = pendingExportPlaylist
        pendingExportPlaylist = null
        if (uri != null && playlist != null) {
            try {
                val songs = playlist.songIds.mapNotNull { id -> masterSongs.find { it.id == id } }
                contentResolver.openOutputStream(uri)?.use { it.write(M3u.generate(playlist.name, songs).toByteArray()) }
                Toast.makeText(this, s("Lejátszási lista exportálva.", "Playlist exported."), Toast.LENGTH_SHORT).show()
            } catch (_: Exception) {
                Toast.makeText(this, s("Az exportálás nem sikerült.", "Export failed."), Toast.LENGTH_LONG).show()
            }
        }
    }
    private val importPlaylistLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importPlaylist(uri)
    }
    private val exportBackupLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) exportBackup(uri)
    }
    private val importBackupLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importBackup(uri)
    }
    private var isExpanded = false

    private val favorites = mutableSetOf<Long>()
    private val prefs by lazy {
        getSharedPreferences("bass_player_prefs", Context.MODE_PRIVATE)
    }

    private val handler = Handler(Looper.getMainLooper())
    private val metadataController by lazy {
        MetadataController(this, { isEnglish }, { masterSongs.toList() }) { loadSongs() }
    }
    private val audioManager by lazy { getSystemService(AUDIO_SERVICE) as AudioManager }

    private enum class SortMode {
        TITLE, ARTIST, ALBUM, NEWEST, LONGEST, SHORTEST;
        fun label(english: Boolean) = when (this) {
            TITLE -> if (english) "Title (A–Z)" else "Cím (A–Z)"
            ARTIST -> if (english) "Artist (A–Z)" else "Előadó (A–Z)"
            ALBUM -> if (english) "Album (A–Z)" else "Album (A–Z)"
            NEWEST -> if (english) "Newest first" else "Legújabb elöl"
            LONGEST -> if (english) "Longest first" else "Leghosszabb elöl"
            SHORTEST -> if (english) "Shortest first" else "Legrövidebb elöl"
        }
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val localBinder = service as? PlaybackService.LocalBinder ?: return
            binder = localBinder
            bound = true
            localBinder.setListener(this@MainActivity)
            applySnapshot(localBinder.snapshot())
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            binder = null
            bound = false
        }
    }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { _ ->
            if (hasMediaPermission()) {
                loadSongs()
            } else {
                loading.visibility = View.GONE
                emptyState.visibility = View.VISIBLE
                emptyText.text = s("Engedélyezd a zenei fájlokhoz való hozzáférést a rendszer beállításaiban.", "Allow access to audio files in system settings.")
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Register the metadata consent launcher before the activity starts.
        metadataController
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_main)

        val root = findViewById<View>(R.id.root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(0, bars.top, 0, bars.bottom)
            insets
        }
        WindowInsetsControllerCompat(window, root).isAppearanceLightStatusBars = false

        loadFavorites()
        showBassMeter = prefs.getBoolean("show_bass_meter", true)
        showVisualizer = prefs.getBoolean("show_visualizer", true)
        appLanguage = prefs.getString("app_language", null)
            ?: if (Locale.getDefault().language.equals("hu", true)) "hu" else "en"
        bindViews()
        applyLocalizedUi()

        songList.layoutManager = LinearLayoutManager(this)
        adapter = SongAdapter(
            onClick = { index -> playSong(index) },
            onFavoriteClick = { song -> if (!isExpanded) toggleFavorite(song) },
            onMoreClick = { song -> showSongActions(song) }
        )
        adapter?.setEnglish(isEnglish)
        songList.adapter = adapter

        playBtn.setOnClickListener { binder?.toggle() ?: startPlaybackFromList() }
        compactNextBtn.setOnClickListener { binder?.next() }
        playBtnExpanded.setOnClickListener { binder?.toggle() ?: startPlaybackFromList() }
        findViewById<ImageButton>(R.id.prevBtn).setOnClickListener { binder?.previous() }
        findViewById<ImageButton>(R.id.nextBtn).setOnClickListener { binder?.next() }

        playerPanel.setOnClickListener { expandPlayer() }
        nowCover.setOnClickListener { expandPlayer() }
        findViewById<View>(R.id.collapseBtn).setOnClickListener { collapsePlayer() }
        bigCover.setOnClickListener { collapsePlayer() }

        attachSwipe(playerPanel, expand = true)
        attachSwipe(nowCover, expand = true)
        attachSwipe(bigCover, expand = false)

        shuffleBtn.setOnClickListener {
            val snapshot = lastSnapshot ?: binder?.snapshot() ?: return@setOnClickListener
            binder?.setShuffle(!snapshot.shuffle)
        }
        repeatBtn.setOnClickListener {
            binder?.cycleRepeat()
        }
        favBtn.setOnClickListener {
            val song = lastSnapshot?.song ?: return@setOnClickListener
            toggleFavorite(song)
        }
        findViewById<ImageButton>(R.id.analyzerSettingsBtn).setOnClickListener {
            showSettingsDialog()
        }

        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) currentTime.text = formatTime(progress.toLong())
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                isSeeking = true
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                val target = (seekBar?.progress ?: 0).toLong()
                binder?.seekTo(target)
                currentTime.text = formatTime(target)
                handler.postDelayed({ isSeeking = false }, 700)
            }
        })

        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) = applyFilters()
        })

        findViewById<ImageButton>(R.id.sortBtn).setOnClickListener { showSortDialog() }
        filterBtn.setOnClickListener { showArtistFilterDialog() }
        playbackScopeBtn.setOnClickListener { showPlaybackScopeDialog() }
        playlistsBtn.setOnClickListener { showPlaylistsDialog() }
        shufflePlayBtn.setOnClickListener { startShufflePlay() }
        favoritesFilterBtn.setOnClickListener {
            favoritesOnly = !favoritesOnly
            applyFilters()
            updateFavoritesFilterButton()
        }

        updateFavoritesFilterButton()
        requestPermissions()
    }

    override fun onStart() {
        super.onStart()
        try {
            bindService(
                Intent(this, PlaybackService::class.java),
                serviceConnection,
                Context.BIND_AUTO_CREATE
            )
        } catch (_: Exception) {
        }
    }

    override fun onRestoreInstanceState(savedInstanceState: Bundle) {
        super.onRestoreInstanceState(savedInstanceState)
        // Library filters are session-only. Android may restore view state when
        // reopening a task, so explicitly start again with the full song list.
        favoritesOnly = false
        artistFilter = null
        if (::searchInput.isInitialized && searchInput.text.isNotEmpty()) searchInput.text.clear()
        if (::favoritesFilterBtn.isInitialized) updateFavoritesFilterButton()
        if (::songList.isInitialized) applyFilters()
    }

    override fun onResume() {
        super.onResume()
        if (::searchInput.isInitialized) {
            searchInput.post { clearSearchFocus() }
        }
        if (isExpanded) startAnalyzer()
    }

    override fun onPause() {
        if (::searchInput.isInitialized) clearSearchFocus()
        super.onPause()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN &&
            ::searchInput.isInitialized && searchInput.hasFocus() &&
            !touchIsInside(event.rawX, event.rawY, searchInput)
        ) {
            clearSearchFocus()
        }
        return super.dispatchTouchEvent(event)
    }

    private fun touchIsInside(rawX: Float, rawY: Float, view: View): Boolean {
        val location = IntArray(2)
        view.getLocationOnScreen(location)
        return rawX >= location[0] && rawX < location[0] + view.width &&
            rawY >= location[1] && rawY < location[1] + view.height
    }

    private fun clearSearchFocus() {
        if (!::searchInput.isInitialized) return
        searchInput.clearFocus()
        val inputMethod = getSystemService(INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
        inputMethod?.hideSoftInputFromWindow(searchInput.windowToken, 0)
    }

    override fun onStop() {
        stopAnalyzer()
        binder?.setListener(null)
        if (bound) {
            try {
                unbindService(serviceConnection)
            } catch (_: Exception) {
            }
        }
        bound = false
        binder = null
        super.onStop()
    }

    override fun onDestroy() {
        favoritesOnly = false
        handler.removeCallbacksAndMessages(null)
        stopAnalyzer()
        super.onDestroy()
    }

    override fun onBackPressed() {
        if (isExpanded) {
            collapsePlayer()
        } else if (::searchInput.isInitialized && searchInput.text.isNotEmpty()) {
            searchInput.text.clear()
            searchInput.clearFocus()
            (getSystemService(INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager)
                ?.hideSoftInputFromWindow(searchInput.windowToken, 0)
        } else {
            favoritesOnly = false
            updateFavoritesFilterButton()
            applyFilters()
            super.onBackPressed()
        }
    }

    private fun bindViews() {
        songList = findViewById(R.id.songList)
        mainContent = findViewById(R.id.mainContent)
        countText = findViewById(R.id.countText)
        subtitleText = findViewById(R.id.subtitleText)
        searchInput = findViewById(R.id.searchInput)
        filterBtn = findViewById(R.id.filterBtn)
        favoritesFilterBtn = findViewById(R.id.favoritesFilterBtn)
        emptyState = findViewById(R.id.emptyState)
        emptyText = findViewById(R.id.emptyText)
        loading = findViewById(R.id.loading)
        playbackScopeBtn = findViewById(R.id.playbackScopeBtn)
        playlistsBtn = findViewById(R.id.playlistsBtn)
        shufflePlayBtn = findViewById(R.id.shufflePlayBtn)

        playerPanel = findViewById(R.id.playerPanel)
        nowCover = findViewById(R.id.nowCover)
        nowTitle = findViewById(R.id.nowTitle)
        nowArtist = findViewById(R.id.nowArtist)
        playBtn = findViewById(R.id.playBtn)
        compactNextBtn = findViewById(R.id.compactNextBtn)

        expandedPlayer = findViewById(R.id.expandedPlayer)
        bigCover = findViewById(R.id.bigCover)
        bigTitle = findViewById(R.id.bigTitle)
        bigArtist = findViewById(R.id.bigArtist)
        favBtn = findViewById(R.id.favBtn)
        shuffleBtn = findViewById(R.id.shuffleBtn)
        repeatBtn = findViewById(R.id.repeatBtn)
        playBtnExpanded = findViewById(R.id.playBtnExpanded)
        visualizerView = findViewById(R.id.visualizerView)
        hzText = findViewById(R.id.hzText)
        noteText = findViewById(R.id.noteText)
        genreText = findViewById(R.id.genreText)
        bassHistoryText = findViewById(R.id.bassHistoryText)
        queueBtn = findViewById(R.id.queueBtn)
        queueBtn.setOnClickListener { featureDialogs.showQueue() }
        seekBar = findViewById(R.id.seekBar)
        currentTime = findViewById(R.id.currentTime)
        totalTime = findViewById(R.id.totalTime)
        updateAnalyzerVisibility()
    }

    private fun requestPermissions() {
        val missing = mutableListOf<String>()
        if (!hasMediaPermission()) missing.add(mediaPermission())

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            missing.add(Manifest.permission.POST_NOTIFICATIONS)
        }

        if (missing.isEmpty()) {
            loadSongs()
        } else {
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    private fun mediaPermission(): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }

    private fun hasMediaPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, mediaPermission()) ==
            PackageManager.PERMISSION_GRANTED

    private fun loadSongs() {
        loading.visibility = View.VISIBLE
        emptyState.visibility = View.GONE

        Thread {
            var loaded = querySongs()
            runOnUiThread {
                masterSongs.clear()
                masterSongs.addAll(loaded)
                applyFilters()
                loading.visibility = View.GONE
                val snapshot = binder?.snapshot()
                if (snapshot?.song != null) {
                    applySnapshot(snapshot)
                } else {
                    PlaybackStateStore(prefs).load()?.let { saved ->
                        binder?.restoreQueue(masterSongs.toList(), saved)
                    }
                }
                if (prefs.getBoolean("filename_auto_fill", false)) requestFilenameAutofill(masterSongs.toList())
            }
        }.start()
    }

    private fun querySongs(): List<Song> = LibraryRepository.querySongs(this)

    private fun applyFilters() {
        val query = searchInput.text.toString().trim().lowercase(Locale.getDefault())
        val filtered = masterSongs.filter { song ->
            val matchesArtist = artistFilter == null || artistNames(song.artist).any {
                it.equals(artistFilter, ignoreCase = true)
            }
            val matchesFavorite = !favoritesOnly || favorites.contains(song.id)
            val matchesQuery = query.isEmpty() ||
                searchTextCache.getOrPut(song.id) {
                    (song.title + " " + song.artist + " " + song.album).lowercase(Locale.getDefault())
                }.contains(query)
            matchesArtist && matchesFavorite && matchesQuery && matchesPlaybackScope(song)
        }

        val sorted = sortSongs(filtered)

        displayedSongs.clear()
        displayedSongs.addAll(sorted)
        adapter?.submit(displayedSongs.toList(), favorites)

        updateSummary()

        if (displayedSongs.isEmpty()) {
            emptyState.visibility = View.VISIBLE
            emptyText.text = when {
                masterSongs.isEmpty() ->
                    s("Nem található zene. Ellenőrizd, hogy vannak-e zenék a készüléken.", "No music found. Check that audio files are stored on this device.")
                favoritesOnly ->
                    s("Még nincs kedvenced. Koppints egy szám melletti csillagra.", "You have no favorites yet. Tap a song’s star to add one.")
                else ->
                    s("Nincs a keresésnek vagy a szűrésnek megfelelő szám.", "No songs match your search or filters.")
            }
        } else {
            emptyState.visibility = View.GONE
        }

        binder?.snapshot()?.song?.let { adapter?.setSelectedId(it.id) }
        updateFilterButton()
        updateFavoritesFilterButton()
    }

    private fun sortSongs(list: List<Song>): List<Song> {
        // Decorate-sort-undecorate: lowercase keys are computed once per song,
        // not on every comparison.
        fun byKeys(primary: (Song) -> String, secondary: (Song) -> String): List<Song> =
            list.map { Triple(primary(it).lowercase(Locale.getDefault()), secondary(it).lowercase(Locale.getDefault()), it) }
                .sortedWith(compareBy({ it.first }, { it.second }))
                .map { it.third }
        return when (sortMode) {
            SortMode.TITLE -> byKeys({ it.title }, { it.artist })
            SortMode.ARTIST -> byKeys({ it.artist }, { it.title })
            SortMode.ALBUM -> byKeys({ it.album }, { it.title })
            SortMode.NEWEST -> list.sortedByDescending { it.dateAdded }
            SortMode.LONGEST -> list.sortedByDescending { it.durationMs }
            SortMode.SHORTEST -> list.sortedBy { it.durationMs }
        }
    }

    private fun updateSummary() {
        val count = displayedSongs.size
        val totalMs = displayedSongs.sumOf { it.durationMs }
        countText.text = if (isEnglish) "$count songs" else "$count szám"
        subtitleText.text = if (isEnglish) "All $count songs · ${formatTotalDuration(totalMs)}" else "Összesen $count szám · ${formatTotalDuration(totalMs)}"
    }

    private fun matchesPlaybackScope(song: Song): Boolean = when (playbackScope) {
        "favorites" -> favorites.contains(song.id)
        "artist" -> playbackArtist?.let { selected -> artistNames(song.artist).any { it.equals(selected, true) } } == true
        else -> true
    }

    private fun showPlaybackScopeDialog() {
        val choices = listOf(s("Minden szám", "All songs"), s("Csak kedvencek", "Favorites only"), s("Egy előadó", "One artist"))
        val selected = when (playbackScope) { "favorites" -> 1; "artist" -> 2; else -> 0 }
        showModernChoiceDialog(s("Lejátszási mód", "Playback scope"), choices, selected) { which ->
            if (which == 2) {
                val artists = masterSongs.flatMap { artistNames(it.artist) }.distinctBy { it.lowercase(Locale.ROOT) }.sorted()
                if (artists.isEmpty()) return@showModernChoiceDialog
                showSearchableArtistDialog(s("Előadó kiválasztása", "Choose artist"), artists, artists.indexOfFirst { it.equals(playbackArtist, true) }) { index ->
                    playbackArtist = artists.getOrNull(index)
                    playbackScope = "artist"
                    persistPlaybackScope()
                }
            } else {
                playbackScope = if (which == 1) "favorites" else "all"
                playbackArtist = null
                persistPlaybackScope()
            }
        }
    }

    private fun persistPlaybackScope() {
        updatePlaybackScopeButton()
        applyFilters()
    }

    private fun updatePlaybackScopeButton() {
        playbackScopeBtn.text = when (playbackScope) {
            "favorites" -> s("Lejátszás: kedvencek", "Play: favorites")
            "artist" -> s("Lejátszás: ${playbackArtist.orEmpty()}", "Play: ${playbackArtist.orEmpty()}")
            else -> s("Lejátszás: Minden szám", "Play: All songs")
        }
    }

    private fun showPlaylistsDialog() {
        val lists = playlistStore.all()
        val options = mutableListOf(s("＋ Új lejátszási lista", "＋ New playlist"))
        options += lists.map { it.name }
        options += s("Okos listák, import/export, mentés…", "Smart lists, import/export, backup…")
        showModernChoiceDialog(s("Lejátszási listák", "Playlists"), options, -1) { index ->
            when {
                index == 0 -> createPlaylist()
                index == options.lastIndex -> featureDialogs.showLibraryTools(lists)
                else -> showPlaylistActions(lists[index - 1])
            }
        }
    }

    private fun exportPlaylist(playlist: LocalPlaylist) {
        pendingExportPlaylist = playlist
        exportPlaylistLauncher.launch(playlist.name.replace(Regex("[^\\p{L}\\p{N} _-]"), "").ifBlank { "playlist" } + ".m3u")
    }

    private fun importPlaylist(uri: android.net.Uri) {
        Thread {
            try {
                val text = contentResolver.openInputStream(uri)?.bufferedReader()?.readText().orEmpty()
                val matched = M3u.match(M3u.parse(text), masterSongs.toList())
                runOnUiThread {
                    if (matched.isEmpty()) {
                        Toast.makeText(this, s("Nem találtam egyező számot az M3U fájlban.", "No matching songs were found in the M3U file."), Toast.LENGTH_LONG).show()
                    } else {
                        val name = s("Importált lista", "Imported playlist") + " " + (playlistStore.all().size + 1)
                        playlistStore.save(playlistStore.all() + LocalPlaylist(name, matched.map { it.id }))
                        Toast.makeText(this, s("Importálva: ${matched.size} szám.", "Imported: ${matched.size} songs."), Toast.LENGTH_LONG).show()
                    }
                }
            } catch (_: Exception) {
                runOnUiThread { Toast.makeText(this, s("Az importálás nem sikerült.", "Import failed."), Toast.LENGTH_LONG).show() }
            }
        }.start()
    }

    private fun exportBackup(uri: android.net.Uri) {
        try {
            val extra = prefs.all.filterKeys { it !in setOf("favorite_ids", "user_playlists_v1", "play_history_v1", "loudness_normalization") && !it.startsWith("track_analysis") && !it.startsWith(LoudnessGainCache.KEY_PREFIX) }
            val text = BackupCodec.encode(
                favorites.toSet(), playlistStore.all(), PlayHistoryStore(prefs).load(),
                SettingsStore(prefs).load(), extra
            )
            contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) }
            Toast.makeText(this, s("Mentés exportálva.", "Backup exported."), Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
            Toast.makeText(this, s("A mentés exportálása nem sikerült.", "Backup export failed."), Toast.LENGTH_LONG).show()
        }
    }

    private fun importBackup(uri: android.net.Uri) {
        Thread {
            try {
                val text = contentResolver.openInputStream(uri)?.bufferedReader()?.readText().orEmpty()
                val decoded = BackupCodec.decode(text)
                runOnUiThread {
                    favorites.clear(); favorites.addAll(decoded.favorites); saveFavorites()
                    playlistStore.save(decoded.playlists)
                    PlayHistoryStore(prefs).replace(decoded.history)
                    SettingsStore(prefs).save(decoded.settings)
                    binder?.applySettings(decoded.settings)
                    val editor = prefs.edit()
                    decoded.preferences.keys().forEach { key ->
                        when (val value = decoded.preferences.opt(key)) {
                            is Boolean -> editor.putBoolean(key, value)
                            is Int -> editor.putInt(key, value)
                            is Long -> editor.putLong(key, value)
                            is Double -> editor.putFloat(key, value.toFloat())
                            is String -> editor.putString(key, value)
                            is org.json.JSONArray -> editor.putStringSet(key, (0 until value.length()).map { value.optString(it) }.toSet())
                        }
                    }
                    editor.apply()
                    applyFilters()
                    Toast.makeText(this, s("Mentés visszaállítva.", "Backup restored."), Toast.LENGTH_LONG).show()
                }
            } catch (_: Exception) {
                runOnUiThread { Toast.makeText(this, s("A mentés visszaállítása nem sikerült.", "Backup restore failed."), Toast.LENGTH_LONG).show() }
            }
        }.start()
    }

    private fun createPlaylist() {
        val input = EditText(this).apply { hint = s("Lista neve", "Playlist name") }
        AlertDialog.Builder(this).setTitle(s("Új lejátszási lista", "New playlist")).setView(input)
            .setNegativeButton(s("Mégse", "Cancel"), null)
            .setPositiveButton(s("Létrehozás", "Create")) { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) {
                    playlistStore.save(playlistStore.all() + LocalPlaylist(name, emptyList()))
                    showPlaylistActions(LocalPlaylist(name, emptyList()))
                }
            }.show().also(::styleDialog)
    }

    private fun showPlaylistActions(list: LocalPlaylist) {
        val options = listOf(s("Lejátszás", "Play"), s("Dalok szerkesztése", "Edit songs"), s("Átnevezés", "Rename"), s("Lista törlése", "Delete playlist"))
        showModernChoiceDialog(list.name, options, -1) { index -> when (index) {
            0 -> { val songs = list.songIds.mapNotNull { id -> masterSongs.find { it.id == id } }; if (songs.isNotEmpty()) binder?.playQueue(songs, 0) }
            1 -> editPlaylistSongs(list)
            2 -> renamePlaylist(list)
            3 -> AlertDialog.Builder(this).setMessage(s("Törlöd ezt a lejátszási listát? A zenefájlok megmaradnak.", "Delete this playlist? Audio files will remain untouched."))
                .setNegativeButton(s("Mégse", "Cancel"), null).setPositiveButton(s("Törlés", "Delete")) { _, _ -> playlistStore.save(playlistStore.all().filterNot { it.name == list.name }); showPlaylistsDialog() }.show()
        } }
    }

    private fun editPlaylistSongs(list: LocalPlaylist) {
        val selected = list.songIds.toMutableSet()
        val panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), dp(8)) }
        val scroll = ScrollView(this).apply { addView(panel) }
        val boxes = mutableMapOf<Long, CheckBox>()
        masterSongs.forEach { song ->
            val box = CheckBox(this).apply { text = "${song.title} — ${song.artist}"; isChecked = song.id in selected; setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text)); buttonTintList = android.content.res.ColorStateList.valueOf(ContextCompat.getColor(this@MainActivity, R.color.green_bright)) }
            boxes[song.id] = box; panel.addView(box)
        }
        AlertDialog.Builder(this).setTitle(list.name).setView(scroll).setNegativeButton(s("Mégse", "Cancel"), null)
            .setPositiveButton(s("Mentés", "Save")) { _, _ ->
                val ids = boxes.filterValues { it.isChecked }.keys.toList()
                playlistStore.save(playlistStore.all().map { if (it.name == list.name) it.copy(songIds = ids) else it })
            }.show().also(::styleDialog)
    }

    private fun renamePlaylist(list: LocalPlaylist) {
        val input = EditText(this).apply { setText(list.name) }
        AlertDialog.Builder(this).setTitle(s("Átnevezés", "Rename")).setView(input).setNegativeButton(s("Mégse", "Cancel"), null)
            .setPositiveButton(s("Mentés", "Save")) { _, _ -> val name = input.text.toString().trim(); if (name.isNotEmpty()) playlistStore.save(playlistStore.all().map { if (it.name == list.name) it.copy(name = name) else it }) }.show()
    }

    private fun showSongActions(song: Song) {
        showModernChoiceDialog(song.title, listOf(s("Metaadatok szerkesztése", "Edit metadata"), s("Lejátszás következőként", "Play next"), s("Hozzáadás lejátszási listához", "Add to playlist")), -1) { choice ->
            when (choice) {
                0 -> editMetadata(song)
                1 -> {
                    val localBinder = binder
                    if (localBinder != null) {
                        localBinder.playNext(song)
                        Toast.makeText(this, s("Következőként lejátszandó", "Queued to play next"), Toast.LENGTH_SHORT).show()
                    } else Toast.makeText(this, s("A lejátszó még nem áll készen.", "The player is not ready yet."), Toast.LENGTH_SHORT).show()
                }
                else -> addSongToPlaylist(song)
            }
        }
    }

    private fun addSongToPlaylist(song: Song) {
        val lists = playlistStore.all()
        if (lists.isEmpty()) { createPlaylist(); return }
        showModernChoiceDialog(s("Hozzáadás listához", "Add to playlist"), lists.map { it.name }, -1) { index ->
            val target = lists[index]
            playlistStore.save(lists.map { if (it.name == target.name) it.copy(songIds = it.songIds + song.id) else it })
            Toast.makeText(this, s("Hozzáadva", "Added"), Toast.LENGTH_SHORT).show()
        }
    }

    private fun editMetadata(song: Song) {
        val fields = listOf(
            s("Cím", "Title") to EditText(this).apply { setText(song.title) },
            s("Előadók (; elválasztva)", "Artists (separate with ;)") to EditText(this).apply { setText(if (song.artistMissing) "" else song.artist) },
            s("Album előadója", "Album artist") to EditText(this).apply { setText(song.albumArtist) },
            s("Album", "Album") to EditText(this).apply { setText(song.album) }
        )
        val panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), dp(8)) }
        fields.forEach { (label, input) ->
            panel.addView(TextView(this).apply {
                text = label
                textSize = 13f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.subtext))
                setPadding(dp(2), dp(10), dp(2), dp(2))
            })
            input.hint = label
            panel.addView(input)
        }
        AlertDialog.Builder(this).setTitle(s("Metaadatok", "Metadata")).setView(panel)
            .setNegativeButton(s("Mégse", "Cancel"), null)
            .setPositiveButton(s("Mentés", "Save")) { _, _ ->
                val values = ContentValues().apply {
                    put(MediaStore.Audio.Media.TITLE, fields[0].second.text.toString().trim())
                    put(MediaStore.Audio.Media.ARTIST, fields[1].second.text.toString().trim())
                    put("album_artist", fields[2].second.text.toString().trim())
                    put(MediaStore.Audio.Media.ALBUM, fields[3].second.text.toString().trim())
                }
                requestMetadataWrite(listOf(song.uri to values))
            }.show().also(::styleDialog)
    }

    private fun updateFilterButton() {
        val color = if (artistFilter != null) {
            ContextCompat.getColor(this, R.color.green_bright)
        } else {
            ContextCompat.getColor(this, R.color.text)
        }
        filterBtn.setColorFilter(color)
    }

    private fun updateFavoritesFilterButton() {
        favoritesFilterBtn.setImageResource(
            if (favoritesOnly) R.drawable.ic_star_filled else R.drawable.ic_star
        )
        favoritesFilterBtn.setColorFilter(
            ContextCompat.getColor(
                this,
                if (favoritesOnly) R.color.green_bright else R.color.text
            )
        )
    }

    private fun showSortDialog() {
        val modes = SortMode.entries.toTypedArray()
        showModernChoiceDialog(s("Rendezés", "Sort by"), modes.map { it.label(isEnglish) }, sortMode.ordinal) { which ->
            sortMode = modes[which]
            applyFilters()
        }
    }

    private fun showArtistFilterDialog() {
        val artists = masterSongs.flatMap { artistNames(it.artist) }.distinctBy { it.lowercase(Locale.ROOT) }.sorted()
        if (artists.isEmpty()) return

        val options = ArrayList<String>(artists.size + 1)
        options.add(s("Minden előadó", "All artists"))
        options.addAll(artists)
        val selectedIndex = artistFilter?.let { selected -> artists.indexOfFirst { it.equals(selected, true) } + 1 } ?: 0

        showSearchableArtistDialog(s("Előadó szűrése", "Filter by artist"), options, selectedIndex) { which ->
            artistFilter = if (which == 0) null else artists[which - 1]
            applyFilters()
        }
    }

    private fun showSearchableArtistDialog(title: String, choices: List<String>, selected: Int, onChoose: (Int) -> Unit) {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(8), dp(18), dp(10))
        }
        val search = EditText(this).apply {
            hint = s("Előadó keresése…", "Search artists…")
            setSingleLine(true)
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text))
            setHintTextColor(ContextCompat.getColor(this@MainActivity, R.color.subtext))
            background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_search)
            setPadding(dp(14), dp(8), dp(14), dp(8))
        }
        panel.addView(search, LinearLayout.LayoutParams(-1, dp(44)).apply { bottomMargin = dp(8) })
        val rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply { addView(rows) }
        panel.addView(scroll, LinearLayout.LayoutParams(-1, dp(360)))
        val dialog = AlertDialog.Builder(this).setTitle(title).setView(panel)
            .setNegativeButton(s("Bezárás", "Close"), null).create()

        fun render(filter: String = "") {
            rows.removeAllViews()
            choices.forEachIndexed { index, label ->
                if (filter.isNotBlank() && !label.contains(filter, ignoreCase = true)) return@forEachIndexed
                val row = TextView(this).apply {
                    text = if (index == selected) "✓   $label" else "     $label"
                    textSize = 15f
                    setTextColor(ContextCompat.getColor(this@MainActivity, if (index == selected) R.color.green_bright else R.color.text))
                    setPadding(dp(14), dp(13), dp(14), dp(13))
                    background = android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = dp(14).toFloat()
                        setColor(ContextCompat.getColor(this@MainActivity, if (index == selected) R.color.card else R.color.bg))
                    }
                    isClickable = true
                    isFocusable = true
                    setOnClickListener { dialog.dismiss(); onChoose(index) }
                }
                rows.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) })
            }
        }
        render()
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = render(s?.toString().orEmpty())
            override fun afterTextChanged(s: Editable?) = Unit
        })
        dialog.show()
        styleDialog(dialog)
    }

    private fun showModernChoiceDialog(title: String, choices: List<String>, selected: Int, onChoose: (Int) -> Unit) {
        val panel = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(dp(18), dp(10), dp(18), dp(10))
        }
        val scroll = android.widget.ScrollView(this).apply { addView(panel) }
        val dialog = AlertDialog.Builder(this).setTitle(title).setView(scroll)
            .setNegativeButton(s("Bezárás", "Close"), null).create()
        choices.forEachIndexed { index, label ->
            val chosen = index == selected
            val row = android.widget.TextView(this).apply {
                text = if (chosen) "✓   $label" else "     $label"
                textSize = 15f
                setTextColor(ContextCompat.getColor(this@MainActivity, if (chosen) R.color.green_bright else R.color.text))
                setPadding(dp(14), dp(14), dp(14), dp(14))
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = dp(14).toFloat()
                    setColor(ContextCompat.getColor(this@MainActivity, if (chosen) R.color.card else R.color.bg))
                }
                isClickable = true
                isFocusable = true
                setOnClickListener { dialog.dismiss(); onChoose(index) }
            }
            val params = android.widget.LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(7) }
            panel.addView(row, params)
        }
        dialog.show()
        styleDialog(dialog)
    }

    private val isEnglish get() = appLanguage == "en"
    private fun s(hungarian: String, english: String) = if (isEnglish) english else hungarian

    private fun showSettingsDialog() {
        featureDialogs.showPlayerSettings(
            showBassMeter = showBassMeter,
            showVisualizer = showVisualizer,
            filenameFill = prefs.getBoolean("filename_auto_fill", false),
            onSave = { meter, visual, filename, _ ->
                showBassMeter = meter
                showVisualizer = visual
                prefs.edit().putBoolean("show_bass_meter", showBassMeter)
                    .putBoolean("show_visualizer", showVisualizer)
                    .putBoolean("filename_auto_fill", filename).apply()
                updateAnalyzerVisibility()
                if (filename) requestFilenameAutofill(masterSongs.toList())
            },
            onLanguage = {
                showModernChoiceDialog(s("Nyelv kiválasztása", "Choose language"), listOf("Magyar", "English"), if (isEnglish) 1 else 0) { index ->
                    appLanguage = if (index == 0) "hu" else "en"
                    prefs.edit().putString("app_language", appLanguage).apply()
                    recreate()
                }
            },
            onMetadataFill = { showMetadataFillPreview() }
        )
    }

    private fun styleDialog(dialog: AlertDialog) {
        dialog.window?.setBackgroundDrawable(android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = dp(24).toFloat()
            setColor(ContextCompat.getColor(this@MainActivity, R.color.bg))
        })
    }

    private fun showMetadataFillPreview() = metadataController.showMetadataFillPreview()
    private fun requestFilenameAutofill(songs: List<Song>) = metadataController.requestFilenameAutofill(songs)
    private fun requestMetadataWrite(writes: List<Pair<android.net.Uri, ContentValues>>) =
        metadataController.requestMetadataWrite(writes)

    private fun applyLocalizedUi() {
        if (!::searchInput.isInitialized) return
        searchInput.hint = s("Keresés...", "Search...")
        findViewById<TextView>(R.id.subtitleText).text = s("Betöltés...", "Loading...")
        findViewById<TextView>(R.id.emptyText).text = s("Nem található zene a készüléken.", "No music found on this device.")
        findViewById<TextView>(R.id.nowPlayingLabel).text = s("MOST JÁTSZIK", "NOW PLAYING")
        findViewById<TextView>(R.id.bassCaption).text = s("ÉLŐ SZUBFREKVENCIA", "LIVE SUB FREQUENCY")
        findViewById<ImageButton>(R.id.sortBtn).contentDescription = s("Rendezés", "Sort")
        findViewById<ImageButton>(R.id.filterBtn).contentDescription = s("Előadó szűrése", "Filter artists")
        findViewById<ImageButton>(R.id.favoritesFilterBtn).contentDescription = s("Csak kedvencek", "Favorites only")
        if (::playbackScopeBtn.isInitialized) updatePlaybackScopeButton()
        if (::playlistsBtn.isInitialized) playlistsBtn.text = s("Lejátszási listák", "Playlists")
        if (::queueBtn.isInitialized) queueBtn.text = s("Sor", "Queue")
        if (::shufflePlayBtn.isInitialized) shufflePlayBtn.text = s("Véletlen lejátszás", "Shuffle play")
        updateAnalyzerVisibility()
    }

    private fun updateAnalyzerVisibility() {
        if (!::hzText.isInitialized) return
        val meterVisibility = if (showBassMeter) View.VISIBLE else View.GONE
        hzText.visibility = meterVisibility
        noteText.visibility = meterVisibility
        if (::bassHistoryText.isInitialized) bassHistoryText.visibility = meterVisibility
        findViewById<View>(R.id.bassCaption)?.visibility = meterVisibility
        visualizerView.visibility = if (showVisualizer) View.VISIBLE else View.GONE
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun artistNames(raw: String): List<String> = ArtistNames.split(raw)

    private fun startPlaybackFromList() {
        if (binder == null || masterSongs.isEmpty()) return
        // A teljes könyvtár megy sorban, nem csak a szűrt találatok.
        val queue = sortSongs(masterSongs.filter(::matchesPlaybackScope))
        if (queue.isEmpty()) { Toast.makeText(this, s("Nincs lejátszható szám ebben a módban.", "No songs are available in this playback mode."), Toast.LENGTH_SHORT).show(); return }
        val target = queue.indexOfFirst { it.id == currentSongId }
            .takeIf { it >= 0 } ?: 0
        binder?.playQueue(queue, target)
    }

    private fun startShufflePlay() {
        val localBinder = binder
        if (localBinder == null) {
            Toast.makeText(this, s("A lejátszó még indul, próbáld újra.", "Player is starting. Try again in a moment."), Toast.LENGTH_SHORT).show()
            return
        }
        // Respect the current search/filter/favorites/playback-scope context.
        val contextSongs = displayedSongs.toList().ifEmpty {
            sortSongs(masterSongs.filter(::matchesPlaybackScope))
        }
        if (contextSongs.isEmpty()) {
            Toast.makeText(this, s("Nincs lejátszható szám ebben a nézetben.", "No songs are available in this view."), Toast.LENGTH_SHORT).show()
            return
        }
        localBinder.playShuffle(contextSongs)
    }

    private fun playSong(index: Int) {
        // Nagy (now playing) nézetben a lista nem kaphat kattintást.
        if (isExpanded) return
        val song = displayedSongs.getOrNull(index) ?: return
        val localBinder = binder
        if (localBinder == null) {
            Toast.makeText(this, s("A lejátszó még indul, próbáld újra.", "Player is starting. Try again in a moment."), Toast.LENGTH_SHORT).show()
            return
        }
        // Keresés/szűrés után is a teljes könyvtár legyen a lejátszási sor,
        // a kiválasztott szám pozíciójától, hogy a "következő" vigye tovább.
        val queue = sortSongs(masterSongs.filter(::matchesPlaybackScope))
        if (queue.isEmpty()) { Toast.makeText(this, s("Nincs lejátszható szám ebben a módban.", "No songs are available in this playback mode."), Toast.LENGTH_SHORT).show(); return }
        val target = queue.indexOfFirst { it.id == song.id }.takeIf { it >= 0 } ?: 0
        localBinder.playQueue(queue, target)
    }

    override fun onStateChanged(state: PlaybackService.PlaybackSnapshot) {
        applySnapshot(state)
    }

    override fun onProgress(positionMs: Long, durationMs: Long) {
        if (isSeeking) return
        if (!::seekBar.isInitialized) return
        val max = durationMs.toInt().coerceAtLeast(1)
        if (seekBar.max != max) seekBar.max = max
        val progress = positionMs.toInt().coerceIn(0, max)
        if (seekBar.progress != progress) seekBar.progress = progress
        val currentLabel = formatTime(positionMs)
        if (currentTime.text != currentLabel) currentTime.text = currentLabel
        val totalLabel = formatTime(durationMs)
        if (totalTime.text != totalLabel) totalTime.text = totalLabel
    }

    override fun onError(message: String) {
        val displayMessage = if (isEnglish) when (message) {
            "Nem sikerült lejátszani ezt a számot." -> "Couldn't play this song."
            "Nem sikerült megnyitni a zenét." -> "Couldn't open this audio file."
            else -> message
        } else message
        Toast.makeText(this, displayMessage, Toast.LENGTH_SHORT).show()
    }

    private fun applySnapshot(state: PlaybackService.PlaybackSnapshot) {
        lastSnapshot = state
        updatePlayIcon(state.isPlaying)
        updatePlaybackModes(state)

        val song = state.song
        if (song == null) {
            playerPanel.visibility = View.GONE
            if (isExpanded) collapsePlayer()
            return
        }

        if (playerPanel.visibility != View.VISIBLE) playerPanel.visibility = View.VISIBLE
        val subtitle = if (song.album.isNotBlank()) {
            "${song.artist} · ${song.album}"
        } else {
            song.artist
        }
        if (nowTitle.text != song.title) nowTitle.text = song.title
        if (nowArtist.text != subtitle) nowArtist.text = subtitle
        if (genreText.text != song.genre) genreText.text = song.genre
        if (bigTitle.text != song.title) bigTitle.text = song.title
        if (bigArtist.text != subtitle) bigArtist.text = subtitle
        updateFavoriteUi(song)

        val duration = if (state.durationMs > 0) state.durationMs else song.durationMs
        val totalLabel = formatTime(duration)
        if (totalTime.text != totalLabel) totalTime.text = totalLabel
        if (!isSeeking) {
            val max = duration.toInt().coerceAtLeast(1)
            if (seekBar.max != max) seekBar.max = max
            val progress = state.positionMs.toInt().coerceIn(0, max)
            if (seekBar.progress != progress) seekBar.progress = progress
            val currentLabel = formatTime(state.positionMs)
            if (currentTime.text != currentLabel) currentTime.text = currentLabel
        }

        if (currentSongId != song.id) {
            currentSongId = song.id
            AlbumArtLoader.bind(nowCover, song, 320)
            AlbumArtLoader.bind(bigCover, song, 1024, preserveAspectRatio = true)
            hzText.text = "--.-- Hz"
            bassHistory.reset()
            bassHistoryText.text = ""
            noteText.text = if (state.isPlaying) s("Mérés...", "Measuring...") else s("Megállítva", "Paused")
            visualizerView.reset()
            analyzer?.reset()
            adapter?.setSelectedId(song.id)
            val position = displayedSongs.indexOfFirst { it.id == song.id }
            if (position >= 0) songList.scrollToPosition(position)
        }

        if (isExpanded) {
            startAnalyzer()
            if (!state.isPlaying && state.isPrepared && hzText.text != "--.-- Hz") {
                analyzer?.reset()
                hzText.text = "--.-- Hz"
                noteText.text = s("Megállítva", "Paused")
            }
        }
    }

    private fun updatePlayIcon(isPlaying: Boolean) {
        val icon = if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play
        if (lastPlayIcon == icon) return
        lastPlayIcon = icon
        playBtn.setImageResource(icon)
        playBtnExpanded.setImageResource(icon)
        playBtn.contentDescription = if (isPlaying) s("Szünet", "Pause") else s("Lejátszás", "Play")
        playBtnExpanded.contentDescription = playBtn.contentDescription
    }

    private fun updatePlaybackModes(state: PlaybackService.PlaybackSnapshot) {
        if (lastShuffleMode != state.shuffle) {
            lastShuffleMode = state.shuffle
            shuffleBtn.setColorFilter(
                ContextCompat.getColor(this, if (state.shuffle) R.color.green_bright else R.color.subtext)
            )
        }
        if (lastRepeatMode != state.repeatMode) {
            lastRepeatMode = state.repeatMode
            repeatBtn.setImageResource(
                if (state.repeatMode == PlaybackService.REPEAT_ONE) R.drawable.ic_repeat_one else R.drawable.ic_repeat
            )
            repeatBtn.setColorFilter(
                ContextCompat.getColor(
                    this,
                    if (state.repeatMode == PlaybackService.REPEAT_OFF) R.color.subtext else R.color.green_bright
                )
            )
        }
    }

    private fun updateFavoriteUi(song: Song?) {
        val favorite = song != null && favorites.contains(song.id)
        val key = "${song?.id}|$favorite"
        if (lastFavoriteUiKey == key) return
        lastFavoriteUiKey = key
        favBtn.setImageResource(if (favorite) R.drawable.ic_star_filled else R.drawable.ic_star)
        favBtn.setColorFilter(
            ContextCompat.getColor(this, if (favorite) R.color.green_bright else R.color.text)
        )
    }

    private fun toggleFavorite(song: Song) {
        if (!favorites.add(song.id)) {
            favorites.remove(song.id)
        }
        saveFavorites()
        adapter?.notifyFavoriteChanged(song.id)
        updateFavoriteUi(lastSnapshot?.song)
        if (favoritesOnly) applyFilters()
    }

    private fun loadFavorites() {
        prefs.getStringSet(KEY_FAVORITES, emptySet())?.forEach { value ->
            value.toLongOrNull()?.let { favorites.add(it) }
        }
    }

    private fun saveFavorites() {
        prefs.edit()
            .putStringSet(KEY_FAVORITES, favorites.map { it.toString() }.toSet())
            .apply()
    }

    private fun expandPlayer() {
        val snapshot = binder?.snapshot() ?: lastSnapshot ?: return
        if (snapshot.song == null) return
        isExpanded = true
        // A lista ne kaphasson érintést a nagy nézet alatt.
        mainContent.visibility = View.INVISIBLE
        expandedPlayer.visibility = View.VISIBLE
        applySnapshot(snapshot)
        startAnalyzer()
    }

    private fun collapsePlayer() {
        isExpanded = false
        expandedPlayer.visibility = View.GONE
        mainContent.visibility = View.VISIBLE
        stopAnalyzer()
    }

    private fun attachSwipe(view: View, expand: Boolean) {
        val threshold = 56f * resources.displayMetrics.density
        var startY = 0f
        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> startY = event.y
                MotionEvent.ACTION_UP -> {
                    val delta = event.y - startY
                    if (expand && delta < -threshold) {
                        expandPlayer()
                    } else if (!expand && delta > threshold) {
                        collapsePlayer()
                    }
                }
            }
            false
        }
    }

    private fun startAnalyzer() {
        if (analyzer != null) return
        val generation = ++analyzerGeneration
        try {
            visualizerView.reset()
            val newAnalyzer = SpectrumAnalyzer(outputSampleRate()) { spectrum, hz, note ->
                runOnUiThread {
                    if (generation != analyzerGeneration) return@runOnUiThread
                    if (visualizerView.visibility == View.VISIBLE) {
                        visualizerView.updateSpectrum(spectrum)
                    }
                    if (showBassMeter) {
                        val hzLabel = if (hz > 0f) String.format(Locale.US, "%.1f Hz", hz) else "--.-- Hz"
                        if (hzText.text != hzLabel) hzText.text = hzLabel
                        val noteLabel = if (hz > 0f) note else if (lastSnapshot?.isPlaying == true) s("Nincs szubfrekvencia", "No sub frequency") else s("Megállítva", "Paused")
                        if (noteText.text != noteLabel) noteText.text = noteLabel
                        bassHistory.add(hz, spectrum, analyzer?.sampleRate ?: outputSampleRate())
                        val historyLabel = if (bassHistory.peakHz > 0f) {
                            s(
                                "Domináns ${String.format(Locale.US, "%.1f", bassHistory.dominantHz())} Hz · Csúcs ${String.format(Locale.US, "%.1f", bassHistory.peakHz)} Hz",
                                "Dominant ${String.format(Locale.US, "%.1f", bassHistory.dominantHz())} Hz · Peak ${String.format(Locale.US, "%.1f", bassHistory.peakHz)} Hz"
                            )
                        } else ""
                        if (bassHistoryText.text != historyLabel) bassHistoryText.text = historyLabel
                    }
                }
            }
            analyzer = newAnalyzer
            AudioTap.sink = AudioTap.Sink(newAnalyzer::pushSamples)
            newAnalyzer.start()
        } catch (_: Exception) {
            AudioTap.sink = null
            analyzer = null
        }
    }

    private fun stopAnalyzer() {
        analyzerGeneration++
        AudioTap.sink = null
        analyzer?.stop()
        analyzer?.reset()
        analyzer = null
        if (::visualizerView.isInitialized) visualizerView.reset()
    }
    private fun outputSampleRate(): Int {
        val value = audioManager.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)
        return value?.toIntOrNull()?.takeIf { it in 8000..192000 } ?: 48000
    }

    private fun formatTime(ms: Long): String {
        val totalSeconds = ms / 1000
        val hours = totalSeconds / 3600
        val minutes = (totalSeconds % 3600) / 60
        val seconds = totalSeconds % 60
        return if (hours > 0) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%d:%02d", minutes, seconds)
        }
    }

    private fun formatTotalDuration(ms: Long): String {
        val totalSeconds = ms / 1000
        val hours = totalSeconds / 3600
        val minutes = (totalSeconds % 3600) / 60
        val seconds = totalSeconds % 60
        return when {
            hours > 0 -> if (isEnglish) "$hours hr $minutes min $seconds sec" else "$hours óra $minutes perc $seconds másodperc"
            minutes > 0 -> if (isEnglish) "$minutes min $seconds sec" else "$minutes perc $seconds másodperc"
            else -> if (isEnglish) "$seconds sec" else "$seconds másodperc"
        }
    }

    private companion object {
        const val KEY_FAVORITES = "favorite_ids"
    }
}


