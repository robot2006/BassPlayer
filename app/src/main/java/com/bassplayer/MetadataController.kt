package com.bassplayer

import android.app.Activity
import android.content.ContentValues
import android.os.Build
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.IntentSenderRequest
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat

/** Metadata preview/write flow extracted from MainActivity. */
class MetadataController(
    private val activity: ComponentActivity,
    private val isEnglish: () -> Boolean,
    private val songsProvider: () -> List<Song>,
    private val onReload: () -> Unit
) {
    private fun s(hu: String, en: String) = if (isEnglish()) en else hu
    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density).toInt()
    private fun styleDialog(dialog: AlertDialog) {
        dialog.window?.setBackgroundDrawable(android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = dp(24).toFloat()
            setColor(ContextCompat.getColor(activity, R.color.bg))
        })
    }
    private var pendingMetadataWrites: List<Pair<android.net.Uri, ContentValues>> = emptyList()
    private val mediaWriteConsent = activity.registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) applyPendingMetadataWrites()
        else Toast.makeText(activity, s("A módosítási engedélyt elutasítottad.", "The edit permission was denied."), Toast.LENGTH_LONG).show()
        pendingMetadataWrites = emptyList()
    }

    fun showMetadataFillPreview() {
        val candidates = songsProvider().mapNotNull { song ->
            val parsed = FilenameMetadataParser.parse(song.fileName) ?: return@mapNotNull null
            val artist = parsed.artist.takeIf { song.artistMissing }
            val albumArtist = parsed.albumArtist.takeIf { song.albumArtistMissing }
            if (artist == null && albumArtist == null) null else Triple(song, artist, albumArtist)
        }
        if (candidates.isEmpty()) {
            Toast.makeText(activity, s("Nincs hiányzó, felismerhető előadómező.", "No missing artist fields could be inferred."), Toast.LENGTH_SHORT).show()
            return
        }
        val preview = candidates.joinToString("\n\n") { (song, artist, albumArtist) ->
            "${song.title}\n${artist?.let { "${s("Előadók", "Artists")}: $it" } ?: ""}${if (artist != null && albumArtist != null) "\n" else ""}${albumArtist?.let { "${s("Album előadója", "Album artist")}: $it" } ?: ""}"
        }
        AlertDialog.Builder(activity).setTitle(s("Előnézet · ${candidates.size} szám", "Preview · ${candidates.size} songs"))
            .setMessage(preview).setNegativeButton(s("Mégse", "Cancel"), null)
            .setPositiveButton(s("Üresek kitöltése", "Fill empty fields")) { _, _ ->
                val writes = candidates.map { (song, artist, albumArtist) ->
                    song.uri to ContentValues().apply {
                        artist?.let { put(MediaStore.Audio.Media.ARTIST, it) }
                        albumArtist?.let { put(MediaStore.Audio.Media.ALBUM_ARTIST, it) }
                    }
                }
                requestMetadataWrite(writes)
            }.show().also { styleDialog(it) }
    }

    fun requestFilenameAutofill(songs: List<Song>) {
        val writes = songs.mapNotNull { song ->
            val parsed = FilenameMetadataParser.parse(song.fileName) ?: return@mapNotNull null
            if (!song.artistMissing && !song.albumArtistMissing) return@mapNotNull null
            song.uri to ContentValues().apply {
                if (song.artistMissing) put(MediaStore.Audio.Media.ARTIST, parsed.artist)
                if (song.albumArtistMissing) put(MediaStore.Audio.Media.ALBUM_ARTIST, parsed.albumArtist)
            }
        }
        if (writes.isNotEmpty()) requestMetadataWrite(writes)
    }

    fun requestMetadataWrite(writes: List<Pair<android.net.Uri, ContentValues>>) {
        if (writes.isEmpty()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                pendingMetadataWrites = writes
                val request = MediaStore.createWriteRequest(activity.contentResolver, writes.map { it.first })
                mediaWriteConsent.launch(IntentSenderRequest.Builder(request.intentSender).build())
            } catch (_: Exception) {
                pendingMetadataWrites = emptyList()
                Toast.makeText(activity, s("Nem sikerült engedélyt kérni a metaadatok módosításához.", "Could not request permission to edit metadata."), Toast.LENGTH_LONG).show()
            }
        } else {
            pendingMetadataWrites = writes
            applyPendingMetadataWrites()
        }
    }

    fun applyPendingMetadataWrites() {
        var updated = 0
        var failed = 0
        pendingMetadataWrites.forEach { (uri, values) ->
            try {
                val writtenToFile = if (isMp3(uri)) writeMp3Tags(uri, values) else false
                if (writtenToFile) {
                    updated++
                    activity.contentResolver.notifyChange(uri, null)
                    requestMediaRescan(uri)
                } else {
                    val id = uri.lastPathSegment
                    val count = activity.contentResolver.update(uri, values, "${MediaStore.Audio.Media._ID} = ?", arrayOf(id))
                    if (count > 0 || metadataMatches(uri, values)) updated++ else failed++
                }
            } catch (_: Exception) { failed++ }
        }
        if (updated > 0) android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ onReload() }, 1200)
        Toast.makeText(activity, if (failed == 0) s("Metaadatok frissítve: $updated", "Metadata updated: $updated") else s("Frissítve: $updated · nem módosult: $failed", "Updated: $updated · unchanged: $failed"), Toast.LENGTH_LONG).show()
    }

    fun isMp3(uri: android.net.Uri): Boolean = try {
        activity.contentResolver.query(uri, arrayOf(MediaStore.Audio.Media.DISPLAY_NAME, MediaStore.Audio.Media.MIME_TYPE), null, null, null)?.use { cursor ->
            cursor.moveToFirst() && (
                cursor.getString(0)?.endsWith(".mp3", ignoreCase = true) == true ||
                    cursor.getString(1)?.equals("audio/mpeg", ignoreCase = true) == true
                )
        } == true
    } catch (_: Exception) { false }

    fun writeMp3Tags(uri: android.net.Uri, values: ContentValues): Boolean {
        val fields = buildMap {
            values.getAsString(MediaStore.Audio.Media.ARTIST)?.let { put("artist", it) }
            values.getAsString(MediaStore.Audio.Media.ALBUM_ARTIST)?.let { put("album_artist", it) }
            values.getAsString(MediaStore.Audio.Media.TITLE)?.let { put("title", it) }
            values.getAsString(MediaStore.Audio.Media.ALBUM)?.let { put("album", it) }
        }
        if (fields.isEmpty()) return false
        val original = activity.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return false
        val updatedBytes = Mp3Id3Editor.update(original, Mp3Id3Editor.fields(fields)) ?: return false
        activity.contentResolver.openOutputStream(uri, "wt")?.use { output -> output.write(updatedBytes); output.flush() } ?: return false
        return true
    }

    fun requestMediaRescan(uri: android.net.Uri) {
        try {
            val path = activity.contentResolver.query(uri, arrayOf(MediaStore.Audio.Media.DATA), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
            if (!path.isNullOrBlank()) android.media.MediaScannerConnection.scanFile(activity, arrayOf(path), null, null)
        } catch (_: Exception) { }
    }

    fun metadataMatches(uri: android.net.Uri, values: ContentValues): Boolean {
        val columns = values.keySet().toTypedArray()
        return try {
            activity.contentResolver.query(uri, columns, null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst()) return false
                columns.all { column ->
                    val index = cursor.getColumnIndex(column)
                    index >= 0 && cursor.getString(index) == values.getAsString(column)
                }
            } == true
        } catch (_: Exception) { false }
    }

}
