package com.cutbypham.tinymusic

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

data class SearchTag(
    val query: String,
    val count: Int,
    val lastUsedMs: Long
)

object SearchTagStore {
    private const val PREFS = "tinymusic_prefs"
    private const val KEY_TAGS = "saved_search_tags"
    private const val MAX_TAGS = 25

    fun getAll(context: Context): List<SearchTag> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_TAGS, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val list = ArrayList<SearchTag>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val q = obj.optString("q", "").trim()
                if (q.isEmpty()) continue
                list.add(
                    SearchTag(
                        query = q,
                        count = obj.optInt("c", 1).coerceAtLeast(1),
                        lastUsedMs = obj.optLong("t", 0L)
                    )
                )
            }
            sort(list)
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun saveOrBump(context: Context, query: String): List<SearchTag> {
        val clean = query.trim()
        if (clean.length < 2) return getAll(context)
        val key = clean.lowercase(Locale.ROOT)
        val now = System.currentTimeMillis()

        val list = getAll(context).toMutableList()
        val idx = list.indexOfFirst { it.query.lowercase(Locale.ROOT) == key }
        if (idx >= 0) {
            val old = list[idx]
            list[idx] = old.copy(query = clean, count = old.count + 1, lastUsedMs = now)
        } else {
            list.add(SearchTag(query = clean, count = 1, lastUsedMs = now))
        }

        val sorted = sort(list).take(MAX_TAGS)
        persist(context, sorted)
        return sorted
    }

    fun remove(context: Context, query: String): List<SearchTag> {
        val key = query.trim().lowercase(Locale.ROOT)
        val filtered = getAll(context).filterNot { it.query.lowercase(Locale.ROOT) == key }
        persist(context, filtered)
        return filtered
    }

    private fun sort(list: List<SearchTag>): List<SearchTag> {
        return list.sortedWith(
            compareByDescending<SearchTag> { it.count }
                .thenByDescending { it.lastUsedMs }
        )
    }

    private fun persist(context: Context, list: List<SearchTag>) {
        val arr = JSONArray()
        for (t in list) {
            arr.put(
                JSONObject()
                    .put("q", t.query)
                    .put("c", t.count)
                    .put("t", t.lastUsedMs)
            )
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_TAGS, arr.toString())
            .apply()
    }
}
