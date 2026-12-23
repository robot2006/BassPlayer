package com.bassplayer

import android.content.ContentUris
import android.content.Context
import android.os.Build
import android.provider.MediaStore

/** MediaStore access extracted from MainActivity and reused by Android Auto. */
object LibraryRepository {
    fun querySongs(context: Context): List<Song> {
        val result = mutableListOf<Song>()
        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        } else MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.DATE_ADDED,
            MediaStore.Audio.Media.DISPLAY_NAME,
            "album_artist",
            "genre"
        )
        val selection = buildString {
            append("${MediaStore.Audio.Media.DURATION} > 3000")
            append(" AND ${MediaStore.Audio.Media.DURATION} <= 10800000")
            append(" AND ${MediaStore.Audio.Media.IS_RINGTONE} = 0")
            append(" AND ${MediaStore.Audio.Media.IS_ALARM} = 0")
            append(" AND ${MediaStore.Audio.Media.IS_NOTIFICATION} = 0")
            append(" AND (${MediaStore.Audio.Media.IS_MUSIC} != 0")
            append(" OR ${MediaStore.Audio.Media.MIME_TYPE} LIKE 'audio/%'")
            append(" OR ${MediaStore.Audio.Media.MIME_TYPE} LIKE 'application/ogg%')")
        }
        try {
            context.contentResolver.query(
                collection, projection, selection, null,
                "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val albumCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
                val albumIdCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
                val durationCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)
                val fileCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
                val albumArtistCol = cursor.getColumnIndex("album_artist")
                val genreCol = cursor.getColumnIndex("genre")
                while (cursor.moveToNext()) {
                    val duration = cursor.getLong(durationCol)
                    if (duration <= 3000 || duration > 10800000) continue
                    val id = cursor.getLong(idCol)
                    val title = cursor.getString(titleCol)?.trim()?.takeIf { it.isNotEmpty() } ?: "Névtelen szám"
                    val rawArtist = cursor.getString(artistCol)?.trim()
                    val artistMissing = rawArtist.isNullOrEmpty() || rawArtist == "<unknown>"
                    val artist = if (artistMissing) "Ismeretlen előadó" else rawArtist
                    val rawAlbumArtist = if (albumArtistCol >= 0) cursor.getString(albumArtistCol)?.trim() else null
                    val albumArtistMissing = rawAlbumArtist.isNullOrEmpty() || rawAlbumArtist == "<unknown>"
                    val album = cursor.getString(albumCol)?.trim()
                        ?.takeIf { it.isNotEmpty() && it != "<unknown>" } ?: ""
                    val genre = if (genreCol >= 0) cursor.getString(genreCol)?.trim()
                        ?.takeIf { it.isNotEmpty() && it != "<unknown>" } ?: "" else ""
                    result += Song(
                        id = id, title = title, artist = artist, album = album,
                        durationMs = duration, albumId = cursor.getLong(albumIdCol),
                        dateAdded = cursor.getLong(dateCol),
                        uri = ContentUris.withAppendedId(collection, id),
                        albumArtist = if (albumArtistMissing) artist else rawAlbumArtist.orEmpty(),
                        artistMissing = artistMissing,
                        fileName = cursor.getString(fileCol) ?: title,
                        albumArtistMissing = albumArtistMissing,
                        genre = genre
                    )
                }
            }
        } catch (_: Exception) {
            // Some OEM MediaStore providers reject optional columns. Retry with
            // the original projection by temporarily clearing genre support.
            if (result.isEmpty()) return querySongsLegacy(context, collection)
        }
        return result
    }

    private fun querySongsLegacy(context: Context, collection: android.net.Uri): List<Song> {
        // The genre column is optional; if the provider rejected the query,
        // a minimal projection still returns the library.
        val projection = arrayOf(
            MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST, MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.ALBUM_ID, MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.DATE_ADDED, MediaStore.Audio.Media.DISPLAY_NAME
        )
        val result = mutableListOf<Song>()
        try {
        context.contentResolver.query(collection, projection, "${MediaStore.Audio.Media.DURATION} > 3000", null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.getLong(0)
                val artist = cursor.getString(2)?.takeIf { it.isNotBlank() && it != "<unknown>" } ?: "Ismeretlen előadó"
                result += Song(id, cursor.getString(1) ?: "Névtelen szám", artist,
                    cursor.getString(3) ?: "", cursor.getLong(5), cursor.getLong(4),
                    cursor.getLong(6), ContentUris.withAppendedId(collection, id),
                    artist, artist == "Ismeretlen előadó", cursor.getString(7) ?: "", true, "")
            }
        }
        } catch (_: Exception) {
            return emptyList()
        }
        return result
    }
}
