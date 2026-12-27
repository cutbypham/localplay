package com.cutbypham.localplay

import android.content.Context
import android.graphics.Typeface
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

    fun submit(list: List<Track>, activeTrackId: Long) {
        items = list
        activeId = activeTrackId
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
        holder.title.text = if (isActive) "▸ ${track.cleanTitle}" else track.cleanTitle
        holder.title.setTextColor(
            if (isActive) context.getColor(R.color.oled_text)
            else context.getColor(R.color.oled_text_dim)
        )
        holder.title.setTypeface(null, if (isActive) Typeface.BOLD else Typeface.NORMAL)

        val artist = track.cleanArtist
        holder.sub.text = if (artist.isNotEmpty()) {
            "$artist · ${track.folder} · ${track.shortDate}"
        } else {
            "${track.folder} · ${track.shortDate}"
        }
        holder.duration.text = track.formattedDuration

        CoverLoader.load(context, track.id, track.uri, holder.cover, 96)
        return view
    }

    private class Holder(
        val root: View,
        val cover: ImageView,
        val title: TextView,
        val sub: TextView,
        val duration: TextView
    )
}
