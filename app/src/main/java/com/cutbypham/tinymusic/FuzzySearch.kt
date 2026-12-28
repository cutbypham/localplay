package com.cutbypham.tinymusic

import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

object FuzzySearch {
    private val splitRegex = Regex("[\\s\\-_./()\\[\\],&]+")
    private val spaceRegex = Regex("\\s+")
    private val combiningMarks = Regex("\\p{InCombiningDiacriticalMarks}+")

    fun fold(input: String): String {
        val lower = input.lowercase(Locale.ROOT)
            .replace('đ', 'd')
        val normalized = Normalizer.normalize(lower, Normalizer.Form.NFD)
        return combiningMarks.replace(normalized, "")
    }

    /** Returns folded string plus index map back into the original string's char positions. */
    fun foldWithMap(input: String): Pair<String, IntArray> {
        val sb = StringBuilder(input.length)
        val map = IntArray(input.length * 2)
        var outLen = 0
        for (i in input.indices) {
            val raw = input[i]
            val lower = raw.lowercaseChar().let { if (it == 'đ') 'd' else it }
            val norm = Normalizer.normalize(lower.toString(), Normalizer.Form.NFD)
            for (c in norm) {
                if (Character.getType(c) != Character.NON_SPACING_MARK.toInt()) {
                    if (outLen < map.size) {
                        map[outLen] = i
                    }
                    sb.append(c)
                    outLen++
                }
            }
        }
        return sb.toString() to map.copyOf(outLen)
    }

    /**
     * Returns list of character index ranges in [original] to highlight for [query].
     */
    fun findHighlightRanges(original: String, query: String): List<IntRange> {
        val qTrim = query.trim()
        if (qTrim.isEmpty() || original.isEmpty()) return emptyList()

        val (foldedText, map) = foldWithMap(original)
        if (foldedText.isEmpty()) return emptyList()

        val foldedQuery = fold(qTrim)
        val ranges = ArrayList<IntRange>()

        // Exact full phrase match first
        val exactIdx = foldedText.indexOf(foldedQuery)
        if (exactIdx >= 0) {
            val start = map[exactIdx]
            val end = map[(exactIdx + foldedQuery.length - 1).coerceAtMost(map.lastIndex)]
            ranges.add(start..end)
            return ranges
        }

        val qTokens = foldedQuery.split(spaceRegex).filter { it.isNotEmpty() }
        // Find word spans in foldedText
        val wordSpans = ArrayList<IntRange>()
        var i = 0
        while (i < foldedText.length) {
            if (!isSeparator(foldedText[i])) {
                val start = i
                while (i < foldedText.length && !isSeparator(foldedText[i])) i++
                wordSpans.add(start until i)
            } else {
                i++
            }
        }

        for (qt in qTokens) {
            // Prefer exact/substring match inside any word
            var matched = false
            for (span in wordSpans) {
                val word = foldedText.substring(span.first, span.last + 1)
                val sub = word.indexOf(qt)
                if (sub >= 0) {
                    val fStart = span.first + sub
                    val fEnd = fStart + qt.length - 1
                    ranges.add(map[fStart]..map[fEnd.coerceAtMost(map.lastIndex)])
                    matched = true
                }
            }
            if (matched) continue

            // Otherwise highlight best fuzzy-matched word within strict distance
            var bestSpan: IntRange? = null
            var bestDist = Int.MAX_VALUE
            val maxDist = maxAllowedDistance(qt.length)
            if (maxDist > 0) {
                for (span in wordSpans) {
                    val word = foldedText.substring(span.first, span.last + 1)
                    if (abs(word.length - qt.length) > maxDist) continue
                    val dist = levenshtein(qt, word)
                    if (dist <= maxDist && dist < bestDist) {
                        bestDist = dist
                        bestSpan = span
                    }
                }
            }
            bestSpan?.let { span ->
                ranges.add(map[span.first]..map[span.last.coerceAtMost(map.lastIndex)])
            }
        }

        return ranges
    }

    private fun isSeparator(c: Char): Boolean {
        return c.isWhitespace() || c in charArrayOf('-', '_', '.', '/', '(', ')', '[', ']', ',', '&')
    }

    fun filterAndRank(tracks: List<Track>, query: String): List<Track> {
        val q = fold(query.trim())
        if (q.isEmpty()) return tracks

        val qTokens = q.split(spaceRegex).filter { it.isNotEmpty() }
        if (qTokens.isEmpty()) return tracks

        val scored = ArrayList<Pair<Track, Int>>()
        for (track in tracks) {
            val score = scoreTrack(track, q, qTokens)
            if (score > 0) {
                scored.add(track to score)
            }
        }
        scored.sortByDescending { it.second }
        return scored.map { it.first }
    }

    private fun scoreTrack(track: Track, fullQuery: String, qTokens: List<String>): Int {
        // Prefer filename/title + folder over metadata.
        val fileAndFolder = fold("${track.cleanTitle} ${track.folder}")
        if (fileAndFolder.contains(fullQuery)) return 200

        val artistFold = fold(track.cleanArtist)
        if (artistFold.contains(fullQuery)) return 185

        val allText = fold("${track.cleanTitle} ${track.cleanArtist} ${track.folder}")
        if (allText.contains(fullQuery)) return 175

        val tokens = allText.split(splitRegex).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return 0

        var simSum = 0f
        var totalEdits = 0
        val matchedIndices = IntArray(qTokens.size) { -1 }

        for ((qi, qt) in qTokens.withIndex()) {
            var bestSim = 0f
            var bestEdits = 99
            var bestIdx = -1
            val maxDist = maxAllowedDistance(qt.length)

            for ((ti, tt) in tokens.withIndex()) {
                if (tt == qt) {
                    bestSim = 1f
                    bestEdits = 0
                    bestIdx = ti
                    break
                }
                if (qt.length >= 2 && tt.contains(qt)) {
                    val sim = 0.96f
                    if (sim > bestSim) {
                        bestSim = sim
                        bestEdits = 0
                        bestIdx = ti
                    }
                    continue
                }
                if (maxDist == 0 || abs(qt.length - tt.length) > maxDist) continue
                val dist = levenshtein(qt, tt)
                if (dist <= maxDist) {
                    val sim = 1f - dist.toFloat() / max(qt.length, tt.length).toFloat()
                    if (sim > bestSim) {
                        bestSim = sim
                        bestEdits = dist
                        bestIdx = ti
                    }
                }
            }

            if (bestIdx < 0 || bestSim < 0.72f) return 0
            simSum += bestSim
            totalEdits += bestEdits
            matchedIndices[qi] = bestIdx
        }

        val avgSim = simSum / qTokens.size
        if (avgSim < 0.78f) return 0

        // Reject noisy multi-word matches where every token needed an edit
        if (qTokens.size >= 2 && totalEdits >= qTokens.size) return 0

        var score = (avgSim * 120f).toInt()

        // Big boost when query words appear in order & close together (e.g. "phan manh quynh")
        if (qTokens.size >= 2) {
            var orderedPairs = 0
            var closePairs = 0
            for (k in 0 until matchedIndices.lastIndex) {
                val a = matchedIndices[k]
                val b = matchedIndices[k + 1]
                if (b > a) {
                    orderedPairs++
                    if (b - a == 1) closePairs++
                }
            }
            score += orderedPairs * 12 + closePairs * 18
            // Strongly prefer matches that start/sit in title or artist with no huge gap
            if (totalEdits > 0 && orderedPairs == 0) return 0
        }

        return score
    }

    private fun maxAllowedDistance(tokenLen: Int): Int = when {
        tokenLen <= 3 -> 0
        tokenLen <= 5 -> 1
        tokenLen <= 8 -> 2
        else -> 3
    }

    private fun levenshtein(a: String, b: String): Int {
        val m = a.length
        val n = b.length
        if (m == 0) return n
        if (n == 0) return m

        val dp = IntArray(m + 1) { it }
        for (j in 1..n) {
            var prev = dp[0]
            dp[0] = j
            val bj = b[j - 1]
            for (i in 1..m) {
                val tmp = dp[i]
                val cost = if (a[i - 1] == bj) 0 else 1
                dp[i] = min(min(dp[i] + 1, dp[i - 1] + 1), prev + cost)
                prev = tmp
            }
        }
        return dp[m]
    }
}
