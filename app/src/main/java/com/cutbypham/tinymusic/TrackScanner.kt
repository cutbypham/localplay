package com.cutbypham.tinymusic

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
                    val mood = if (parts.size >= 10) parts[9] else ""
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
                            durationMs = dur,
                            mood = mood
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
                    w.write(t.durationMs.toString()); w.write("\t")
                    w.write(clean(t.mood))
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
                val mood = readId3Mood(context, uri, displayName)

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
                        durationMs = durationMs,
                        mood = mood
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

    /**
     * Lightweight ID3v2.3 / v2.4 mood reader (no external dependencies).
     * Reads TMOO, TIT1 (grouping), or TXXX frames named "mood" / "grouping".
     * Skips APIC cover-art frames without loading them into memory.
     */
    private fun readId3Mood(context: Context, uri: Uri, displayName: String): String {
        if (!displayName.endsWith(".mp3", ignoreCase = true)) return ""
        return try {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                val hdr = ByteArray(10)
                if (readFully(stream, hdr, 0, 10) < 10) return ""
                if (hdr[0] != 'I'.code.toByte() || hdr[1] != 'D'.code.toByte() || hdr[2] != '3'.code.toByte()) {
                    return ""
                }
                val version = hdr[3].toInt() and 0xFF
                if (version != 3 && version != 4) return ""
                val tagSize = ((hdr[6].toInt() and 0x7F) shl 21) or
                    ((hdr[7].toInt() and 0x7F) shl 14) or
                    ((hdr[8].toInt() and 0x7F) shl 7) or
                    (hdr[9].toInt() and 0x7F)

                var remaining = tagSize
                val frameHdr = ByteArray(10)
                var fallbackGrouping = ""

                while (remaining >= 10) {
                    if (readFully(stream, frameHdr, 0, 10) < 10) break
                    remaining -= 10
                    val id = String(frameHdr, 0, 4, Charsets.ISO_8859_1)
                    if (id[0] == '\u0000' || !id.all { it in 'A'..'Z' || it in '0'..'9' }) break

                    val fSize = if (version == 4) {
                        ((frameHdr[4].toInt() and 0x7F) shl 21) or
                            ((frameHdr[5].toInt() and 0x7F) shl 14) or
                            ((frameHdr[6].toInt() and 0x7F) shl 7) or
                            (frameHdr[7].toInt() and 0x7F)
                    } else {
                        ((frameHdr[4].toInt() and 0xFF) shl 24) or
                            ((frameHdr[5].toInt() and 0xFF) shl 16) or
                            ((frameHdr[6].toInt() and 0xFF) shl 8) or
                            (frameHdr[7].toInt() and 0xFF)
                    }
                    if (fSize <= 0 || fSize > remaining) break

                    if (id == "TMOO" || id == "TIT1" || (id == "TXXX" && fSize <= 128)) {
                        val data = ByteArray(fSize)
                        val read = readFully(stream, data, 0, fSize)
                        remaining -= fSize
                        if (read >= 2) {
                            val value = parseId3TextFrame(id, data, read)
                            if (value.isNotEmpty()) {
                                val norm = normalizeMood(value)
                                if (id == "TMOO" && norm.isNotEmpty()) return norm
                                if (id == "TXXX") {
                                    val pair = parseTxxx(data, read)
                                    if (pair != null) {
                                        val k = pair.first.lowercase()
                                        val v = normalizeMood(pair.second)
                                        if (k == "mood" && v.isNotEmpty()) return v
                                        if (k == "grouping" && v.isNotEmpty() && fallbackGrouping.isEmpty()) {
                                            fallbackGrouping = v
                                        }
                                    }
                                } else if (id == "TIT1" && norm.isNotEmpty() && fallbackGrouping.isEmpty()) {
                                    fallbackGrouping = norm
                                }
                            }
                        }
                    } else {
                        // Skip large frames (e.g. APIC cover art) quickly
                        skipFully(stream, fSize.toLong())
                        remaining -= fSize
                    }
                }
                fallbackGrouping
            } ?: ""
        } catch (_: Throwable) {
            ""
        }
    }

    private fun readFully(stream: java.io.InputStream, buf: ByteArray, offset: Int, len: Int): Int {
        var total = 0
        while (total < len) {
            val n = stream.read(buf, offset + total, len - total)
            if (n <= 0) break
            total += n
        }
        return total
    }

    private fun skipFully(stream: java.io.InputStream, bytes: Long) {
        var left = bytes
        while (left > 0) {
            val skipped = stream.skip(left)
            if (skipped > 0) {
                left -= skipped
            } else {
                if (stream.read() == -1) break
                left--
            }
        }
    }

    private fun decodeText(data: ByteArray, start: Int, len: Int, encoding: Int): String {
        if (len <= 0) return ""
        val charset = when (encoding) {
            1 -> Charsets.UTF_16
            2 -> Charsets.UTF_16BE
            3 -> Charsets.UTF_8
            else -> Charsets.ISO_8859_1
        }
        return String(data, start, len, charset).trim('\u0000', ' ')
    }

    private fun parseId3TextFrame(id: String, data: ByteArray, len: Int): String {
        if (id == "TXXX") return parseTxxx(data, len)?.second ?: ""
        return decodeText(data, 1, len - 1, data[0].toInt() and 0xFF)
    }

    private fun parseTxxx(data: ByteArray, len: Int): Pair<String, String>? {
        val enc = data[0].toInt() and 0xFF
        val isWide = enc == 1 || enc == 2
        var sep = -1
        var i = 1
        while (i < len) {
            if (isWide) {
                if (i + 1 < len && data[i] == 0.toByte() && data[i + 1] == 0.toByte()) {
                    sep = i
                    break
                }
                i += 2
            } else {
                if (data[i] == 0.toByte()) {
                    sep = i
                    break
                }
                i++
            }
        }
        if (sep < 0) return null
        val key = decodeText(data, 1, sep - 1, enc)
        val valStart = sep + if (isWide) 2 else 1
        val value = decodeText(data, valStart, len - valStart, enc)
        return key to value
    }

    private fun normalizeMood(raw: String): String = when (raw.trim().lowercase()) {
        "high" -> "High"
        "mid", "medium" -> "Mid"
        "low" -> "Low"
        else -> ""
    }
}
