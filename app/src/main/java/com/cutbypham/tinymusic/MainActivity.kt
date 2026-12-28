package com.cutbypham.tinymusic

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.AbsListView
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.Executors

class MainActivity : Activity(), PlaybackService.Listener {

    private lateinit var searchInput: EditText
    private lateinit var saveSearchBtn: ImageButton
    private lateinit var clearSearchBtn: ImageButton
    private lateinit var moodBar: LinearLayout
    private lateinit var tagDivider: View
    private lateinit var tagBarScroll: HorizontalScrollView
    private lateinit var tagBar: LinearLayout
    private lateinit var sortBtn: TextView
    private lateinit var countLabel: TextView
    private lateinit var rescanBtn: TextView
    private lateinit var trackList: ListView
    private lateinit var emptyView: TextView

    private lateinit var seekBar: SeekBar
    private lateinit var elapsedText: TextView
    private lateinit var durationText: TextView
    private lateinit var nowCover: ImageView
    private lateinit var nowTitle: TextView
    private lateinit var nowMeta: TextView
    private lateinit var nowTrackRow: View
    private lateinit var shuffleBtn: ImageButton
    private lateinit var prevBtn: ImageButton
    private lateinit var playPauseBtn: ImageButton
    private lateinit var nextBtn: ImageButton
    private lateinit var loopBtn: ImageButton

    private lateinit var adapter: TrackAdapter
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val uiHandler = Handler(Looper.getMainLooper())

    private var allTracks: List<Track> = emptyList()
    private var visibleTracks: List<Track> = emptyList()
    private var savedTags: List<SearchTag> = emptyList()
    private var moodFilter: MoodFilter = MoodFilter.ALL
    private var sortMode: SortMode = SortMode.DATE_DESC
    private var currentQuery: String = ""
    private var userSeeking = false

    private var service: PlaybackService? = null
    private var bound = false

    private val progressTicker = object : Runnable {
        override fun run() {
            val svc = service
            if (svc != null && svc.isPlaying && !userSeeking) {
                val dur = svc.getDuration()
                val pos = svc.getCurrentPosition()
                if (dur > 0) {
                    seekBar.progress = ((pos.toLong() * 1000L) / dur.toLong()).toInt().coerceIn(0, 1000)
                }
                elapsedText.text = Track.formatDuration(pos.toLong())
                durationText.text = Track.formatDuration(dur.toLong())
            }
            uiHandler.postDelayed(this, 400L)
        }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val svc = (binder as PlaybackService.LocalBinder).service
            service = svc
            bound = true
            svc.listener = this@MainActivity
            svc.setQueue(visibleTracks)
            if (allTracks.isNotEmpty()) {
                svc.restoreLastTrack(allTracks)
            }
            updatePlayerUi(svc.currentTrack, svc.isPlaying, svc.shuffleOn, svc.loopAll)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service?.listener = null
            service = null
            bound = false
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        searchInput = findViewById(R.id.searchInput)
        saveSearchBtn = findViewById(R.id.saveSearchBtn)
        clearSearchBtn = findViewById(R.id.clearSearchBtn)
        moodBar = findViewById(R.id.moodBar)
        tagDivider = findViewById(R.id.tagDivider)
        tagBarScroll = findViewById(R.id.tagBarScroll)
        tagBar = findViewById(R.id.tagBar)
        sortBtn = findViewById(R.id.sortBtn)
        countLabel = findViewById(R.id.countLabel)
        rescanBtn = findViewById(R.id.rescanBtn)
        trackList = findViewById(R.id.trackList)
        emptyView = findViewById(R.id.emptyView)

        seekBar = findViewById(R.id.seekBar)
        elapsedText = findViewById(R.id.elapsedText)
        durationText = findViewById(R.id.durationText)
        nowCover = findViewById(R.id.nowCover)
        nowTitle = findViewById(R.id.nowTitle)
        nowMeta = findViewById(R.id.nowMeta)
        nowTrackRow = findViewById(R.id.nowTrackRow)
        shuffleBtn = findViewById(R.id.shuffleBtn)
        prevBtn = findViewById(R.id.prevBtn)
        playPauseBtn = findViewById(R.id.playPauseBtn)
        nextBtn = findViewById(R.id.nextBtn)
        loopBtn = findViewById(R.id.loopBtn)

        adapter = TrackAdapter(this)
        trackList.adapter = adapter
        trackList.setOnItemClickListener { _, _, position, _ ->
            buzz()
            hideKeyboard()
            val track = adapter.getItem(position)
            service?.setQueue(visibleTracks)
            service?.playTrack(track)
        }
        trackList.setOnScrollListener(object : AbsListView.OnScrollListener {
            override fun onScrollStateChanged(view: AbsListView?, scrollState: Int) {
                if (scrollState == AbsListView.OnScrollListener.SCROLL_STATE_TOUCH_SCROLL) {
                    hideKeyboard()
                }
            }

            override fun onScroll(
                view: AbsListView?,
                firstVisibleItem: Int,
                visibleItemCount: Int,
                totalItemCount: Int
            ) {}
        })
        nowTrackRow.setOnClickListener {
            val curId = service?.currentTrack?.id ?: return@setOnClickListener
            val idx = visibleTracks.indexOfFirst { it.id == curId }
            if (idx >= 0) {
                buzz()
                hideKeyboard()
                trackList.smoothScrollToPositionFromTop(idx, trackList.height / 4)
            }
        }

        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                currentQuery = s?.toString() ?: ""
                val hasText = currentQuery.trim().isNotEmpty()
                clearSearchBtn.visibility = if (currentQuery.isEmpty()) View.GONE else View.VISIBLE
                saveSearchBtn.visibility = if (hasText) View.VISIBLE else View.GONE
                applyFilterAndSort()
                renderTags()
            }
        })

        searchInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                hideKeyboard()
                true
            } else {
                false
            }
        }

        saveSearchBtn.setOnClickListener {
            val q = currentQuery.trim()
            if (q.length >= 2) {
                buzz()
                savedTags = SearchTagStore.saveOrBump(this, q)
                renderTags()
                Toast.makeText(this, "Saved tag: $q", Toast.LENGTH_SHORT).show()
            }
        }

        clearSearchBtn.setOnClickListener {
            buzz()
            searchInput.setText("")
        }

        savedTags = SearchTagStore.getAll(this)
        renderMoodChips()
        renderTags()

        sortBtn.setOnClickListener {
            buzz()
            sortMode = sortMode.next()
            sortBtn.text = sortMode.label
            applyFilterAndSort()
        }

        rescanBtn.setOnClickListener {
            buzz()
            if (hasAudioPermission()) loadLibrary() else requestNeededPermissions()
        }

        shuffleBtn.setOnClickListener {
            buzz()
            service?.toggleShuffle()
        }
        loopBtn.setOnClickListener {
            buzz()
            service?.toggleLoopAll()
        }
        prevBtn.setOnClickListener {
            buzz()
            service?.setQueue(visibleTracks)
            service?.skipPrev()
        }
        nextBtn.setOnClickListener {
            buzz()
            service?.setQueue(visibleTracks)
            service?.skipNext()
        }
        playPauseBtn.setOnClickListener {
            buzz()
            service?.setQueue(visibleTracks)
            service?.togglePlayPause()
        }

        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    val dur = service?.getDuration() ?: 0
                    elapsedText.text = Track.formatDuration((dur.toLong() * progress) / 1000L)
                }
            }

            override fun onStartTrackingTouch(sb: SeekBar?) {
                userSeeking = true
            }

            override fun onStopTrackingTouch(sb: SeekBar?) {
                userSeeking = false
                val dur = service?.getDuration() ?: 0
                if (dur > 0 && sb != null) {
                    service?.seekTo(((dur.toLong() * sb.progress) / 1000L).toInt())
                }
            }
        })

        val svcIntent = Intent(this, PlaybackService::class.java)
        bindService(svcIntent, connection, Context.BIND_AUTO_CREATE)

        if (hasAudioPermission()) {
            val cached = TrackScanner.loadCache(this)
            if (cached.isNotEmpty()) {
                allTracks = cached
                applyFilterAndSort()
            }
            window.decorView.post {
                loadLibrary(silentIfCached = cached.isNotEmpty())
                UpdateChecker.checkAsync(this)
            }
        } else {
            requestNeededPermissions()
            window.decorView.post { UpdateChecker.checkAsync(this) }
        }
    }

    override fun onResume() {
        super.onResume()
        uiHandler.post(progressTicker)
    }

    override fun onPause() {
        uiHandler.removeCallbacks(progressTicker)
        service?.savePlaybackState()
        super.onPause()
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (currentQuery.isNotEmpty()) {
            searchInput.setText("")
            hideKeyboard()
        } else {
            super.onBackPressed()
        }
    }

    override fun onDestroy() {
        uiHandler.removeCallbacks(progressTicker)
        if (bound) {
            service?.listener = null
            unbindService(connection)
            bound = false
        }
        ioExecutor.shutdownNow()
        super.onDestroy()
    }

    override fun onPlaybackChanged(
        track: Track?,
        isPlaying: Boolean,
        shuffleOn: Boolean,
        loopAll: Boolean
    ) {
        runOnUiThread {
            updatePlayerUi(track, isPlaying, shuffleOn, loopAll)
        }
    }

    private fun updatePlayerUi(
        track: Track?,
        isPlaying: Boolean,
        shuffleOn: Boolean,
        loopAll: Boolean
    ) {
        playPauseBtn.setImageResource(if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play)

        shuffleBtn.setBackgroundResource(if (shuffleOn) R.drawable.bg_toggle_on else 0)
        shuffleBtn.alpha = if (shuffleOn) 1f else 0.35f

        loopBtn.setBackgroundResource(if (loopAll) R.drawable.bg_toggle_on else 0)
        loopBtn.alpha = if (loopAll) 1f else 0.35f

        if (track != null) {
            val artist = track.cleanArtist
            nowTitle.text = track.cleanTitle
            nowMeta.text = if (artist.isNotEmpty()) {
                "$artist · ${track.folder}"
            } else {
                track.folder
            }
            val dur = service?.getDuration()?.takeIf { it > 0 } ?: track.durationMs.toInt()
            val pos = service?.getDisplayPositionMs() ?: 0
            elapsedText.text = Track.formatDuration(pos.toLong())
            durationText.text = Track.formatDuration(dur.toLong())
            if (dur > 0 && !userSeeking) {
                seekBar.progress = ((pos.toLong() * 1000L) / dur.toLong()).toInt().coerceIn(0, 1000)
            }
            CoverLoader.load(this, track.id, track.uri, nowCover, 256)
            adapter.setActiveTrack(track.id)
        } else {
            nowTitle.text = "—"
            nowMeta.text = if (visibleTracks.isEmpty()) "No tracks loaded" else "Tap a song or hit Play"
            durationText.text = "0:00"
            elapsedText.text = "0:00"
            seekBar.progress = 0
            CoverLoader.load(this, -1L, android.net.Uri.EMPTY, nowCover, 256)
        }
    }

    private fun loadLibrary(silentIfCached: Boolean = false) {
        if (!silentIfCached) {
            countLabel.text = "Scanning ~/Music..."
        }
        ioExecutor.execute {
            val scanned = TrackScanner.scanMusicFolder(this)
            val changed = scanned != allTracks
            if (changed) {
                TrackScanner.saveCache(this, scanned)
            }
            runOnUiThread {
                if (changed || !silentIfCached) {
                    allTracks = scanned
                    applyFilterAndSort()
                }
            }
        }
    }

    private fun applyFilterAndSort() {
        val moodFiltered = if (moodFilter == MoodFilter.ALL) {
            allTracks
        } else {
            allTracks.filter { it.mood.equals(moodFilter.tagValue, ignoreCase = true) }
        }

        val filtered = if (currentQuery.isBlank()) {
            when (sortMode) {
                SortMode.DATE_DESC -> moodFiltered.sortedByDescending { it.dateAddedSec }
                SortMode.DATE_ASC -> moodFiltered.sortedBy { it.dateAddedSec }
                SortMode.NAME_ASC -> moodFiltered.sortedBy { it.displayName.lowercase() }
            }
        } else {
            FuzzySearch.filterAndRank(moodFiltered, currentQuery)
        }

        visibleTracks = filtered
        service?.setQueue(visibleTracks)
        service?.restoreLastTrack(allTracks)
        adapter.submit(visibleTracks, service?.currentTrack?.id ?: -1L, currentQuery)

        val noun = if (visibleTracks.size == 1) "track" else "tracks"
        val scope = when {
            currentQuery.isNotBlank() && moodFilter != MoodFilter.ALL -> "${moodFilter.label} · matches"
            currentQuery.isNotBlank() -> "matches"
            moodFilter != MoodFilter.ALL -> moodFilter.label
            else -> "~/Music"
        }
        countLabel.text = "${visibleTracks.size} $noun · $scope"
        emptyView.visibility = if (visibleTracks.isEmpty()) View.VISIBLE else View.GONE
        emptyView.text = when {
            allTracks.isEmpty() -> "No audio files found in Music/"
            moodFilter != MoodFilter.ALL && currentQuery.isBlank() -> "No ${moodFilter.label} tracks (tap Rescan if newly tagged)"
            else -> "No matching files"
        }
    }

    private fun renderMoodChips() {
        moodBar.removeAllViews()
        val density = resources.displayMetrics.density
        for ((index, mf) in MoodFilter.values().withIndex()) {
            val isActive = mf == moodFilter
            val chip = TextView(this).apply {
                text = mf.label
                textSize = 11.5f
                isSingleLine = true
                setPadding(
                    (10 * density).toInt(),
                    (5 * density).toInt(),
                    (10 * density).toInt(),
                    (5 * density).toInt()
                )
                setBackgroundResource(if (isActive) R.drawable.bg_mood_item_active else 0)
                setTextColor(
                    if (isActive) getColor(R.color.oled_black)
                    else getColor(R.color.oled_muted)
                )
                setOnClickListener {
                    buzz()
                    moodFilter = if (isActive && mf != MoodFilter.ALL) MoodFilter.ALL else mf
                    renderMoodChips()
                    applyFilterAndSort()
                }
            }
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            if (index > 0) lp.marginStart = (2 * density).toInt()
            moodBar.addView(chip, lp)
        }
    }

    private fun renderTags() {
        tagBar.removeAllViews()
        if (savedTags.isEmpty()) {
            tagDivider.visibility = View.GONE
            tagBar.visibility = View.GONE
            return
        }
        tagDivider.visibility = View.VISIBLE
        tagBar.visibility = View.VISIBLE
        val density = resources.displayMetrics.density
        val activeKey = currentQuery.trim().lowercase()

        for ((index, tag) in savedTags.withIndex()) {
            val isActive = activeKey.isNotEmpty() && activeKey == tag.query.lowercase()
            val chip = TextView(this).apply {
                text = tag.query
                textSize = 12f
                isSingleLine = true
                setPadding(
                    (12 * density).toInt(),
                    (6 * density).toInt(),
                    (12 * density).toInt(),
                    (6 * density).toInt()
                )
                setBackgroundResource(if (isActive) R.drawable.bg_tag_active else R.drawable.bg_tag)
                setTextColor(
                    if (isActive) getColor(R.color.oled_black)
                    else getColor(R.color.oled_text_dim)
                )
                setOnClickListener {
                    buzz()
                    if (isActive) {
                        searchInput.setText("")
                    } else {
                        savedTags = SearchTagStore.saveOrBump(this@MainActivity, tag.query)
                        searchInput.setText(tag.query)
                        searchInput.setSelection(tag.query.length)
                        hideKeyboard()
                    }
                }
                setOnLongClickListener {
                    buzz()
                    savedTags = SearchTagStore.remove(this@MainActivity, tag.query)
                    renderTags()
                    Toast.makeText(this@MainActivity, "Removed: ${tag.query}", Toast.LENGTH_SHORT).show()
                    true
                }
            }
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            if (index > 0) lp.marginStart = (6 * density).toInt()
            tagBar.addView(chip, lp)
        }
    }

    @Suppress("DEPRECATION")
    private fun buzz(durationMs: Long = 45L) {
        try {
            val vibrator = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(
                    VibrationEffect.createOneShot(durationMs, VibrationEffect.DEFAULT_AMPLITUDE)
                )
            } else {
                vibrator.vibrate(durationMs)
            }
        } catch (_: Exception) {
        }
    }

    private fun hideKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        val token = currentFocus?.windowToken ?: searchInput.windowToken
        imm.hideSoftInputFromWindow(token, 0)
        searchInput.clearFocus()
    }

    private fun hasAudioPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            checkSelfPermission(Manifest.permission.READ_MEDIA_AUDIO) == PackageManager.PERMISSION_GRANTED
        } else {
            checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun requestNeededPermissions() {
        val perms = ArrayList<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.READ_MEDIA_AUDIO)
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                perms.add(Manifest.permission.POST_NOTIFICATIONS)
            }
        } else {
            perms.add(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        requestPermissions(perms.toTypedArray(), REQ_PERMS)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_PERMS) {
            if (hasAudioPermission()) {
                loadLibrary()
            } else {
                countLabel.text = "Storage permission needed"
                emptyView.visibility = View.VISIBLE
                emptyView.text = "Allow audio access and tap Rescan"
            }
        }
    }

    companion object {
        private const val REQ_PERMS = 1001
    }
}
