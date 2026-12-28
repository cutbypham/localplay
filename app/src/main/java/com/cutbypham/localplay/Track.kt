package com.cutbypham.localplay

import android.net.Uri
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class Track(
    val id: Long,
    val uri: Uri,
    val displayName: String,
    val title: String,
    val artist: String,
    val folder: String,
    val path: String,
    val dateAddedSec: Long,
    val durationMs: Long,
    val mood: String = ""
) {
    val cleanTitle: String
        get() = displayName.substringBeforeLast('.').ifBlank { title }

    val cleanArtist: String
        get() = if (artist.isBlank() || isMojibake(artist, displayName)) "" else artist

    val shortDate: String
        get() = formatDate(dateAddedSec)

    val formattedDuration: String
        get() = formatDuration(durationMs)

    val searchBlob: String
        get() = "$displayName $folder $title $cleanArtist"

    companion object {
        private val dateFormat = ThreadLocal.withInitial {
            SimpleDateFormat("yyyy-MM-dd", Locale.US)
        }

        private fun hasCjkOrMojibakeSymbol(s: String): Boolean {
            for (ch in s) {
                val code = ch.code
                if (code in 0x4E00..0x9FFF || // CJK Unified Ideographs
                    code in 0x3400..0x4DBF || // CJK Extension A
                    code in 0x3000..0x303F || // CJK Symbols & Punctuation (e.g. 【)
                    code in 0xFF00..0xFFEF || // Fullwidth forms
                    ch == '\uFFFD'
                ) {
                    return true
                }
            }
            return false
        }

        /**
         * Detects classic Android MediaStore GBK/CP936-misdecoded Vietnamese ID3 tags
         * (e.g. "Quang H蠟g MasterD" for a Latin/Vietnamese filename "Chất Gây Hại.mp3").
         */
        fun isMojibake(metaValue: String, fileName: String): Boolean {
            if (!hasCjkOrMojibakeSymbol(metaValue)) return false
            // If the filename itself has CJK characters, assume legitimate CJK metadata.
            return !hasCjkOrMojibakeSymbol(fileName)
        }

        fun formatDate(epochSeconds: Long): String {
            if (epochSeconds <= 0L) return "—"
            return dateFormat.get()?.format(Date(epochSeconds * 1000L)) ?: "—"
        }

        fun formatDuration(ms: Long): String {
            val totalSec = (ms / 1000L).coerceAtLeast(0L)
            val m = totalSec / 60L
            val s = totalSec % 60L
            return "$m:${s.toString().padStart(2, '0')}"
        }
    }
}

enum class SortMode(val label: String) {
    DATE_DESC("Date ↓"),
    DATE_ASC("Date ↑"),
    NAME_ASC("A–Z");

    fun next(): SortMode = when (this) {
        DATE_DESC -> DATE_ASC
        DATE_ASC -> NAME_ASC
        NAME_ASC -> DATE_DESC
    }
}

enum class MoodFilter(val label: String, val tagValue: String) {
    ALL("All", ""),
    HIGH("High", "high"),
    MID("Mid", "mid"),
    LOW("Low", "low")
}
