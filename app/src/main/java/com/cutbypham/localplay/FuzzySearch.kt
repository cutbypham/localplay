package com.cutbypham.localplay

import java.text.Normalizer
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

object FuzzySearch {
    private val splitRegex = Regex("[\\s\\-_./()\\[\\]]+")
    private val spaceRegex = Regex("\\s+")
    private val combiningMarks = Regex("\\p{InCombiningDiacriticalMarks}+")

    private fun fold(input: String): String {
        val lower = input.lowercase(Locale.ROOT)
            .replace('đ', 'd')
        val normalized = Normalizer.normalize(lower, Normalizer.Form.NFD)
        return combiningMarks.replace(normalized, "")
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
        // Prefer filename + folder path over embedded metadata.
        val fileAndFolder = fold("${track.cleanTitle} ${track.displayName} ${track.folder}")
        if (fileAndFolder.contains(fullQuery)) return 100

        val allText = fold(track.searchBlob)
        if (allText.contains(fullQuery)) return 95

        val tokens = allText.split(splitRegex).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return 0

        var total = 0f
        for (qt in qTokens) {
            var best = 0f
            for (tt in tokens) {
                if (tt.contains(qt)) {
                    best = 1f
                    break
                }
                val maxLen = max(qt.length, tt.length)
                if (maxLen == 0) continue
                if (kotlin.math.abs(qt.length - tt.length) > (maxLen * 0.55f).toInt() + 1) continue
                val dist = levenshtein(qt, tt)
                val sim = 1f - dist.toFloat() / maxLen.toFloat()
                if (sim > best) best = sim
            }
            if (best < 0.52f) return 0
            total += best
        }

        return ((total / qTokens.size) * 90f).toInt()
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
