package com.cutbypham.localplay

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import java.io.File

object TrackScanner {
    private const val CACHE_FILE = "tracks_cache.tsv"

    fun loadCache(context: Context): List<Track> {
        val file = File(context.filesDir, CACHE_FILE)
        if (!file.exists() || file.length() == 0L) return emptyList()
        return try {
            val out = ArrayList<Track>(256)
            file.bufferedReader().useLines { lines ->
                for (line in lines) {
                    val parts = line.split('\t')
                    if (parts.size < 9) continue
                    val id = parts[0].toLongOrNull() ?: continue
                    val uri = Uri.parse(parts[1])
                    val added = parts[7].toLongOrNull() ?: 0L
                    val dur = parts[8].toLongOrNull() ?: 0L
                    out.add(
                        Track(
                            id = id,
                            uri = uri,
                            displayName = parts[2],
                            title = parts[3],
                            artist = parts[4],
                            folder = parts[5],
                            path = parts[6],
                            dateAddedSec = added,
                            durationMs = dur
                        )
                    )
                }
            }
            out
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun saveCache(context: Context, tracks: List<Track>) {
        try {
            val file = File(context.filesDir, CACHE_FILE)
            file.bufferedWriter().use { w ->
                for (t in tracks) {
                    w.write(t.id.toString()); w.write("\t")
                    w.write(clean(t.uri.toString())); w.write("\t")
                    w.write(clean(t.displayName)); w.write("\t")
                    w.write(clean(t.title)); w.write("\t")
                    w.write(clean(t.artist)); w.write("\t")
                    w.write(clean(t.folder)); w.write("\t")
                    w.write(clean(t.path)); w.write("\t")
                    w.write(t.dateAddedSec.toString()); w.write("\t")
                    w.write(t.durationMs.toString())
                    w.newLine()
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun clean(s: String): String = s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')

    fun scanMusicFolder(context: Context): List<Track> {
        val tracks = ArrayList<Track>()
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI

        val pathCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Audio.Media.RELATIVE_PATH
        } else {
            @Suppress("DEPRECATION")
            MediaStore.Audio.Media.DATA
        }

        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            pathCol,
            MediaStore.Audio.Media.DATE_ADDED,
            MediaStore.Audio.Media.DATE_MODIFIED,
            MediaStore.Audio.Media.DURATION
        )

        val selection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            "${MediaStore.Audio.Media.IS_PENDING} = 0 AND " +
                "(${MediaStore.Audio.Media.RELATIVE_PATH} LIKE ? OR ${MediaStore.Audio.Media.RELATIVE_PATH} LIKE ?)"
        } else {
            @Suppress("DEPRECATION")
            "${MediaStore.Audio.Media.DATA} LIKE ?"
        }

        val selectionArgs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            arrayOf("Music/%", "music/%")
        } else {
            arrayOf("%/Music/%")
        }

        val sortOrder = "${MediaStore.Audio.Media.DATE_ADDED} DESC"

        context.contentResolver.query(
            collection,
            projection,
            selection,
            selectionArgs,
            sortOrder
        )?.use { cursor ->
            val idIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val nameIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
            val titleIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val artistIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            val pathIdx = cursor.getColumnIndexOrThrow(pathCol)
            val addedIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)
            val modifiedIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_MODIFIED)
            val durIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)

            while (cursor.moveToNext()) {
                val id = cursor.getLong(idIdx)
                val displayName = cursor.getString(nameIdx) ?: continue
                if (!isAudioFile(displayName)) continue

                val durationMs = cursor.getLong(durIdx)
                val rawPath = cursor.getString(pathIdx) ?: ""
                val title = cursor.getString(titleIdx)?.takeIf { it.isNotBlank() }
                    ?: displayName.substringBeforeLast('.')
                val artistRaw = cursor.getString(artistIdx) ?: ""
                val artist = if (artistRaw == "<unknown>") "" else artistRaw
                val dateAdded = cursor.getLong(addedIdx).let {
                    if (it > 0L) it else cursor.getLong(modifiedIdx)
                }

                val folder = extractFolder(rawPath)
                val uri = ContentUris.withAppendedId(collection, id)

                tracks.add(
                    Track(
                        id = id,
                        uri = uri,
                        displayName = displayName,
                        title = title,
                        artist = artist,
                        folder = folder,
                        path = rawPath,
                        dateAddedSec = dateAdded,
                        durationMs = durationMs
                    )
                )
            }
        }

        return tracks
    }

    private fun isAudioFile(name: String): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase()
        return ext in setOf("mp3", "flac", "m4a", "wav", "ogg", "opus", "aac", "wma", "alac")
    }

    private fun extractFolder(rawPath: String): String {
        val normalized = rawPath.replace('\\', '/').trim('/')
        if (normalized.isEmpty()) return "Music"
        val lower = normalized.lowercase()
        val idx = lower.indexOf("music/")
        val after = if (idx >= 0) normalized.substring(idx + 6) else normalized
        val clean = if (after.contains('.')) File(after).parent ?: "" else after
        return clean.trim('/').ifEmpty { "Music" }
    }
}
