package com.cutbypham.localplay

import android.content.Context
import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.TextView

class TrackAdapter(private val context: Context) : BaseAdapter() {
    private val inflater = LayoutInflater.from(context)
    private var items: List<Track> = emptyList()
    private var activeId: Long = -1L
    private var highlightQuery: String = ""

    fun submit(list: List<Track>, activeTrackId: Long, query: String = "") {
        items = list
        activeId = activeTrackId
        highlightQuery = query.trim()
        notifyDataSetChanged()
    }

    fun setActiveTrack(activeTrackId: Long) {
        if (activeId == activeTrackId) return
        activeId = activeTrackId
        notifyDataSetChanged()
    }

    override fun getCount(): Int = items.size
    override fun getItem(position: Int): Track = items[position]
    override fun getItemId(position: Int): Long = items[position].id

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val view: View
        val holder: Holder
        if (convertView == null) {
            view = inflater.inflate(R.layout.item_track, parent, false)
            holder = Holder(
                root = view.findViewById(R.id.rowRoot),
                cover = view.findViewById(R.id.rowCover),
                title = view.findViewById(R.id.rowTitle),
                sub = view.findViewById(R.id.rowSub),
                duration = view.findViewById(R.id.rowDuration)
            )
            view.tag = holder
        } else {
            view = convertView
            holder = view.tag as Holder
        }

        val track = items[position]
        val isActive = track.id == activeId

        holder.root.setBackgroundColor(
            if (isActive) context.getColor(R.color.oled_active_row)
            else context.getColor(R.color.oled_black)
        )
        val titleText = if (isActive) "▸ ${track.cleanTitle}" else track.cleanTitle
        holder.title.text = applyHighlight(titleText, highlightQuery, HIGHLIGHT_COLOR)
        holder.title.setTextColor(
            if (isActive) context.getColor(R.color.oled_text)
            else context.getColor(R.color.oled_text_dim)
        )
        holder.title.setTypeface(null, if (isActive) Typeface.BOLD else Typeface.NORMAL)

        val artist = track.cleanArtist
        val subText = if (artist.isNotEmpty()) {
            "$artist · ${track.folder} · ${track.shortDate}"
        } else {
            "${track.folder} · ${track.shortDate}"
        }
        holder.sub.text = applyHighlight(subText, highlightQuery, HIGHLIGHT_COLOR)
        holder.duration.text = track.formattedDuration

        CoverLoader.load(context, track.id, track.uri, holder.cover, 96)
        return view
    }

    private fun applyHighlight(text: String, query: String, color: Int): CharSequence {
        if (query.isEmpty()) return text
        val ranges = FuzzySearch.findHighlightRanges(text, query)
        if (ranges.isEmpty()) return text
        val span = SpannableString(text)
        for (r in ranges) {
            val start = r.first.coerceIn(0, text.length)
            val end = (r.last + 1).coerceIn(start, text.length)
            if (end > start) {
                span.setSpan(ForegroundColorSpan(color), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                span.setSpan(StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        return span
    }

    companion object {
        private const val HIGHLIGHT_COLOR = 0xFFFFD54F.toInt()
    }

    private class Holder(
        val root: View,
        val cover: ImageView,
        val title: TextView,
        val sub: TextView,
        val duration: TextView
    )
}
