package com.bassplayer

import android.app.Activity
import android.content.SharedPreferences
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * Settings, queue and smart-library dialogs extracted from MainActivity.
 * All strings are provided in Hungarian and English.
 */
class FeatureDialogs(
    private val activity: Activity,
    private val prefs: SharedPreferences,
    private val isEnglish: () -> Boolean,
    private val binder: () -> PlaybackService.LocalBinder?,
    private val songs: () -> List<Song>,
    private val favorites: () -> Set<Long>,
    private val onPlaySongs: (List<Song>) -> Unit,
    private val onAnalyzeLibrary: () -> Unit,
    private val onExportPlaylist: (LocalPlaylist) -> Unit,
    private val onImportPlaylist: () -> Unit,
    private val onExportBackup: () -> Unit,
    private val onImportBackup: () -> Unit
) {
    private fun s(hu: String, en: String) = if (isEnglish()) en else hu
    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density).toInt()
    private fun style(dialog: AlertDialog) {
        dialog.window?.setBackgroundDrawable(android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = dp(24).toFloat()
            setColor(ContextCompat.getColor(activity, R.color.bg))
        })
    }
    private fun text(value: String, size: Float = 15f, bold: Boolean = false) = TextView(activity).apply {
        text = value
        textSize = size
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        setTextColor(ContextCompat.getColor(activity, R.color.text))
        setPadding(dp(6), dp(10), dp(6), dp(4))
    }
    private fun check(label: String, checked: Boolean) = CheckBox(activity).apply {
        text = label
        isChecked = checked
        textSize = 15f
        setTextColor(ContextCompat.getColor(activity, R.color.text))
        buttonTintList = android.content.res.ColorStateList.valueOf(
            ContextCompat.getColor(activity, R.color.green_bright)
        )
        setPadding(dp(8), dp(10), dp(8), dp(10))
    }
    private fun actionButton(label: String, action: () -> Unit) = Button(activity).apply {
        text = label
        setOnClickListener { action() }
    }

    fun showPlayerSettings(
        showBassMeter: Boolean,
        showVisualizer: Boolean,
        filenameFill: Boolean,
        onSave: (Boolean, Boolean, Boolean, PlayerSettings) -> Unit,
        onLanguage: () -> Unit,
        onMetadataFill: () -> Unit
    ) {
        val current = binder()?.snapshot()?.settings ?: SettingsStore(prefs).load()
        var preset = current.eqPreset
        var sleepMinutes = current.sleepTimerMinutes
        val panel = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(12))
        }
        val scroll = ScrollView(activity).apply { addView(panel) }

        panel.addView(text(s("Hangzás", "Sound"), 17f, true))
        val presetLabel = text("", 15f)
        fun updatePresetLabel() {
            presetLabel.text = s("Equalizer preset: ", "Equalizer preset: ") + when (preset) {
                EqPreset.FLAT -> s("Lapos", "Flat")
                EqPreset.PARTYBOX -> "PartyBox"
                EqPreset.HEADPHONES -> s("Fejhallgató", "Headphones")
                EqPreset.CAR -> s("Autó", "Car")
                EqPreset.BASS_MAX -> s("Maximális basszus", "Bass max")
            } + "  ›"
        }
        updatePresetLabel()
        presetLabel.setOnClickListener {
            showChoice(s("Equalizer preset", "Equalizer preset"),
                listOf(s("Lapos", "Flat"), "PartyBox", s("Fejhallgató", "Headphones"), s("Autó", "Car"), s("Maximális basszus", "Bass max")),
                preset.ordinal) { index ->
                preset = EqPreset.entries[index]
                updatePresetLabel()
            }
        }
        panel.addView(presetLabel)

        val subLabel = text("", 15f)
        val subSeek = SeekBar(activity).apply { max = 1000; progress = current.subBoost }
        fun updateSubLabel() {
            subLabel.text = s("Sub-bass boost: ${subSeek.progress / 10}% (limiterrel)", "Sub-bass boost: ${subSeek.progress / 10}% (with limiter)")
        }
        updateSubLabel()
        subSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) = updateSubLabel()
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })
        panel.addView(subLabel); panel.addView(subSeek)

        val normalization = check(s("Hangerőkiegyenlítés", "Loudness normalization"), current.normalization)
        panel.addView(normalization)

        panel.addView(text("DJ", 17f, true))
        val crossfadeLabel = text("", 15f)
        val crossfadeSeek = SeekBar(activity).apply { max = 12; progress = current.crossfadeSeconds }
        fun updateCrossfadeLabel() {
            crossfadeLabel.text = if (crossfadeSeek.progress == 0) {
                s("Crossfade: ki (gapless)", "Crossfade: off (gapless)")
            } else {
                s("Crossfade: ${crossfadeSeek.progress} másodperc", "Crossfade: ${crossfadeSeek.progress} seconds")
            }
        }
        updateCrossfadeLabel()
        crossfadeSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) = updateCrossfadeLabel()
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })
        panel.addView(crossfadeLabel); panel.addView(crossfadeSeek)
        val smartShuffle = check(s("Okos shuffle (nincs ugyanaz az előadó egymás után)", "Smart shuffle (avoid same artist back-to-back)"), current.smartShuffle)
        val reshuffle = check(s("Újrakeverés minden kör végén", "Reshuffle at the end of each round"), current.reshuffleEachRound)
        panel.addView(smartShuffle); panel.addView(reshuffle)

        panel.addView(text(s("Kényelem", "Convenience"), 17f, true))
        val sleepLabel = text("", 15f)
        fun updateSleepLabel() {
            sleepLabel.text = s("Alvásidőzítő: ", "Sleep timer: ") +
                if (sleepMinutes == 0) s("ki", "off") else s("$sleepMinutes perc", "$sleepMinutes minutes") + "  ›"
        }
        updateSleepLabel()
        sleepLabel.setOnClickListener {
            val values = listOf(0, 15, 30, 45, 60, 90, 120)
            showChoice(s("Alvásidőzítő", "Sleep timer"),
                values.map { if (it == 0) s("Ki", "Off") else s("$it perc", "$it minutes") },
                values.indexOf(sleepMinutes).coerceAtLeast(0)) { index ->
                sleepMinutes = values[index]
                updateSleepLabel()
            }
        }
        panel.addView(sleepLabel)
        panel.addView(actionButton(s("Könyvtár elemzése (BPM, hangnem, basszus)", "Analyze library (BPM, key, bass)")) {
            onAnalyzeLibrary()
            Toast.makeText(activity, s("Elemzés elindult a háttérben.", "Analysis started in the background."), Toast.LENGTH_LONG).show()
        })

        panel.addView(text(s("Megjelenítés és metaadatok", "Display and metadata"), 17f, true))
        val meter = check(s("Szubfrekvencia-mérő", "Bass frequency meter"), showBassMeter)
        val visual = check(s("Vizualizátor", "Visualizer"), showVisualizer)
        val filename = check(s("Hiányzó előadók felismerése fájlnévből", "Detect missing artists from filenames"), filenameFill)
        panel.addView(meter); panel.addView(visual); panel.addView(filename)
        panel.addView(actionButton(s("Hiányzó metaadatok kitöltése…", "Fill missing metadata…"), onMetadataFill))
        panel.addView(actionButton(s("Nyelv / Language", "Language / Nyelv"), onLanguage))

        val dialog = AlertDialog.Builder(activity)
            .setTitle(s("Beállítások", "Settings"))
            .setView(scroll)
            .setNegativeButton(s("Mégse", "Cancel"), null)
            .setPositiveButton(s("Kész", "Done")) { _, _ ->
                val settings = PlayerSettings(
                    eqPreset = preset,
                    subBoost = subSeek.progress,
                    normalization = normalization.isChecked,
                    crossfadeSeconds = crossfadeSeek.progress,
                    smartShuffle = smartShuffle.isChecked,
                    reshuffleEachRound = reshuffle.isChecked,
                    sleepTimerMinutes = sleepMinutes
                )
                SettingsStore(prefs).save(settings)
                binder()?.applySettings(settings)
                onSave(meter.isChecked, visual.isChecked, filename.isChecked, settings)
            }
            .create()
        dialog.show(); style(dialog)
    }

    fun showQueue() {
        val snapshot = binder()?.snapshot()
        if (snapshot == null || snapshot.queue.isEmpty()) {
            Toast.makeText(activity, s("A lejátszási sor üres.", "The queue is empty."), Toast.LENGTH_SHORT).show()
            return
        }

        val entries = snapshot.order.mapIndexedNotNull { position, queueIndex ->
            snapshot.queue.getOrNull(queueIndex)?.let { song ->
                QueueEntry(
                    queueIndex = queueIndex,
                    song = song,
                    isCurrent = position == snapshot.orderPosition,
                    isPast = position < snapshot.orderPosition
                )
            }
        }
        val lockedThrough = snapshot.orderPosition
        var dragChanged = false
        lateinit var adapter: QueueAdapter
        lateinit var touchHelper: ItemTouchHelper

        val hint = TextView(activity).apply {
            text = s(
                "Húzd a pontozott fogantyúval, vagy nyomd hosszan a számot.",
                "Drag by the dotted handle, or long-press a track."
            )
            textSize = 12f
            setTextColor(ContextCompat.getColor(activity, R.color.subtext))
            setPadding(dp(16), dp(4), dp(16), dp(8))
        }
        val list = RecyclerView(activity).apply {
            layoutManager = LinearLayoutManager(activity)
            setHasFixedSize(true)
            itemAnimator = null
            overScrollMode = RecyclerView.OVER_SCROLL_NEVER
            setPadding(dp(8), 0, dp(8), dp(8))
            clipToPadding = false
        }
        val panel = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(hint)
            addView(list, LinearLayout.LayoutParams(-1, dp(480)))
        }
        val dialog = AlertDialog.Builder(activity)
            .setTitle(s("Következő számok", "Up next"))
            .setView(panel)
            .setNegativeButton(s("Bezárás", "Close"), null)
            .create()

        adapter = QueueAdapter(
            entries = entries,
            english = isEnglish(),
            onPlay = { position ->
                binder()?.playQueuePosition(position)
                dialog.dismiss()
            },
            onRemove = { position ->
                if (position > lockedThrough) {
                    adapter.removeAt(position)
                    binder()?.removeQueueItem(position)
                }
            },
            onStartDrag = { holder -> touchHelper.startDrag(holder) }
        )
        list.adapter = adapter

        touchHelper = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN,
            0
        ) {
            override fun isLongPressDragEnabled(): Boolean = true
            override fun isItemViewSwipeEnabled(): Boolean = false

            override fun getMovementFlags(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder
            ): Int {
                val position = viewHolder.bindingAdapterPosition
                return if (position == RecyclerView.NO_POSITION || position <= lockedThrough) {
                    0
                } else {
                    makeMovementFlags(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0)
                }
            }

            override fun canDropOver(
                recyclerView: RecyclerView,
                current: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ): Boolean = target.bindingAdapterPosition > lockedThrough

            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ): Boolean {
                val from = viewHolder.bindingAdapterPosition
                val to = target.bindingAdapterPosition
                if (from == RecyclerView.NO_POSITION || to == RecyclerView.NO_POSITION) return false
                if (from <= lockedThrough || to <= lockedThrough) return false
                // UI-only during the gesture: no service, player or persistence work here.
                adapter.move(from, to)
                dragChanged = true
                return true
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit

            override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
                super.onSelectedChanged(viewHolder, actionState)
                if (actionState == ItemTouchHelper.ACTION_STATE_DRAG) {
                    viewHolder?.itemView?.apply {
                        alpha = 0.92f
                        elevation = dp(8).toFloat()
                    }
                }
            }

            override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
                super.clearView(recyclerView, viewHolder)
                viewHolder.itemView.alpha = 1f
                viewHolder.itemView.elevation = 0f
                if (dragChanged) {
                    dragChanged = false
                    // One efficient sync after the gesture, current track untouched.
                    binder()?.reorderQueue(adapter.currentOrder())
                }
            }
        })
        touchHelper.attachToRecyclerView(list)

        dialog.show(); style(dialog)
        // Start at the current track without building every row up front.
        if (lockedThrough > 0) {
            list.post { list.scrollToPosition(lockedThrough.coerceAtMost(entries.lastIndex)) }
        }
    }

    fun showSmartPlaylists() {
        val allSongs = songs()
        val genres = allSongs.map { it.genre }.filter { it.isNotBlank() }.distinct().sorted()
        val labels = mutableListOf(
            s("Legutóbb játszott", "Recently played"),
            s("Legtöbbet játszott", "Most played"),
            s("Kedvencek", "Favorites"),
            s("Basszusban erős", "Bass heavy"),
            s("Gyors (140+ BPM)", "Fast (140+ BPM)"),
            s("Lassú (40-110 BPM)", "Slow (40-110 BPM)")
        )
        genres.forEach { labels += s("Műfaj: $it", "Genre: $it") }
        showChoice(s("Okos lejátszási listák", "Smart playlists"), labels, -1) { index ->
            val rule = when (index) {
                0 -> SmartPlaylistRule(SmartPlaylistKind.RECENT)
                1 -> SmartPlaylistRule(SmartPlaylistKind.MOST_PLAYED)
                2 -> SmartPlaylistRule(SmartPlaylistKind.FAVORITES)
                3 -> SmartPlaylistRule(SmartPlaylistKind.BASS_HEAVY)
                4 -> SmartPlaylistRule(SmartPlaylistKind.FAST)
                5 -> SmartPlaylistRule(SmartPlaylistKind.SLOW)
                else -> SmartPlaylistRule(SmartPlaylistKind.GENRE, genres[index - 6])
            }
            val selected = SmartPlaylists.select(
                allSongs, rule, favorites(), PlayHistoryStore(prefs).load(),
                AnalysisCache(prefs).all(allSongs.map { it.id })
            )
            if (selected.isEmpty()) {
                Toast.makeText(
                    activity,
                    s("Ez a lista még üres. A BPM/basszus listákhoz elemezd a könyvtárat a beállításokban.",
                        "This list is empty. Analyze the library in Settings for BPM/bass lists."),
                    Toast.LENGTH_LONG
                ).show()
            } else onPlaySongs(selected)
        }
    }

    fun showLibraryTools(playlists: List<LocalPlaylist>) {
        val labels = listOf(
            s("Okos lejátszási listák", "Smart playlists"),
            s("Lejátszási lista importálása (M3U)", "Import playlist (M3U)"),
            s("Lejátszási lista exportálása (M3U)", "Export playlist (M3U)"),
            s("Kedvencek és beállítások mentése", "Back up favorites and settings"),
            s("Mentés visszaállítása", "Restore backup")
        )
        showChoice(s("Könyvtár eszközök", "Library tools"), labels, -1) { index ->
            when (index) {
                0 -> showSmartPlaylists()
                1 -> onImportPlaylist()
                2 -> {
                    if (playlists.isEmpty()) {
                        Toast.makeText(activity, s("Nincs exportálható lista.", "No playlist to export."), Toast.LENGTH_SHORT).show()
                    } else {
                        showChoice(s("Exportálandó lista", "Playlist to export"), playlists.map { it.name }, -1) { playlistIndex ->
                            onExportPlaylist(playlists[playlistIndex])
                        }
                    }
                }
                3 -> onExportBackup()
                4 -> onImportBackup()
            }
        }
    }

    fun showChoice(title: String, choices: List<String>, selected: Int, onChoose: (Int) -> Unit) {
        val panel = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(10), dp(18), dp(10))
        }
        val scroll = ScrollView(activity).apply { addView(panel) }
        val dialog = AlertDialog.Builder(activity).setTitle(title).setView(scroll)
            .setNegativeButton(s("Bezárás", "Close"), null).create()
        choices.forEachIndexed { index, label ->
            val chosen = index == selected
            val row = TextView(activity).apply {
                text = if (chosen) "✓   $label" else "     $label"
                textSize = 15f
                setTextColor(ContextCompat.getColor(activity, if (chosen) R.color.green_bright else R.color.text))
                setPadding(dp(14), dp(14), dp(14), dp(14))
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = dp(14).toFloat()
                    setColor(ContextCompat.getColor(activity, if (chosen) R.color.card else R.color.bg))
                }
                isClickable = true; isFocusable = true
                setOnClickListener { dialog.dismiss(); onChoose(index) }
            }
            panel.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(7) })
        }
        dialog.show(); style(dialog)
    }
}
