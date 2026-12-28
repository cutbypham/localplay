package com.cutbypham.tinymusic

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.MediaPlayer
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import kotlin.random.Random

class PlaybackService : Service() {

    interface Listener {
        fun onPlaybackChanged(track: Track?, isPlaying: Boolean, shuffleOn: Boolean, loopAll: Boolean)
    }

    inner class LocalBinder : Binder() {
        val service: PlaybackService get() = this@PlaybackService
    }

    private val binder = LocalBinder()
    private var mediaPlayer: MediaPlayer? = null
    private lateinit var mediaSession: MediaSession
    private lateinit var audioManager: AudioManager
    private lateinit var notificationManager: NotificationManager
    private lateinit var prefs: SharedPreferences
    private var focusRequest: AudioFocusRequest? = null
    private var fadeAnimator: ValueAnimator? = null
    private var pendingSeekMs: Int = 0
    private var prepared: Boolean = false
    private var consecutiveErrors: Int = 0

    private var queue: List<Track> = emptyList()
    private val history = ArrayDeque<Track>()

    var currentTrack: Track? = null
        private set
    var isPlaying: Boolean = false
        private set
    var shuffleOn: Boolean = true
        private set
    var loopAll: Boolean = true
        private set

    var listener: Listener? = null

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY && isPlaying) {
                pause()
            }
        }
    }

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> pause()
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> mediaPlayer?.setVolume(0.25f, 0.25f)
            AudioManager.AUDIOFOCUS_GAIN -> mediaPlayer?.setVolume(1f, 1f)
        }
    }

    override fun onCreate() {
        super.onCreate()
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        createChannel()

        mediaSession = MediaSession(this, "tiny-music").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = resumeOrStart()
                override fun onPause() = pause()
                override fun onSkipToNext() = skipNext()
                override fun onSkipToPrevious() = skipPrev()
                override fun onSeekTo(pos: Long) = seekTo(pos.toInt())
                override fun onStop() = pause()
            })
            isActive = true
        }

        registerReceiver(noisyReceiver, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TOGGLE -> togglePlayPause()
            ACTION_NEXT -> skipNext()
            ACTION_PREV -> skipPrev()
            ACTION_STOP -> {
                pause()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    fun setQueue(tracks: List<Track>) {
        queue = tracks
    }

    fun restoreLastTrack(tracks: List<Track>) {
        if (currentTrack != null || tracks.isEmpty()) return
        val lastId = prefs.getLong(KEY_LAST_TRACK_ID, -1L)
        if (lastId <= 0L) return
        val track = tracks.firstOrNull { it.id == lastId } ?: return
        val lastPos = prefs.getInt(KEY_LAST_POS_MS, 0).coerceAtLeast(0)
        currentTrack = track
        pendingSeekMs = lastPos
        isPlaying = false
        notifyListener()
    }

    fun getDisplayPositionMs(): Int {
        return if (mediaPlayer != null) getCurrentPosition() else pendingSeekMs
    }

    fun savePlaybackState() {
        val t = currentTrack ?: return
        prefs.edit()
            .putLong(KEY_LAST_TRACK_ID, t.id)
            .putInt(KEY_LAST_POS_MS, getDisplayPositionMs())
            .apply()
    }

    fun playTrack(track: Track, recordHistory: Boolean = true, startPositionMs: Int = 0) {
        val prev = currentTrack
        if (recordHistory && prev != null && prev.id != track.id) {
            history.addLast(prev)
            if (history.size > 50) history.removeFirst()
        }

        if (!requestAudioFocus()) return

        currentTrack = track
        pendingSeekMs = startPositionMs
        prepared = false
        savePlaybackState()
        releasePlayer()

        val mp = MediaPlayer().apply {
            setWakeMode(applicationContext, PowerManager.PARTIAL_WAKE_LOCK)
            setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            setOnPreparedListener {
                if (it !== mediaPlayer) return@setOnPreparedListener
                prepared = true
                consecutiveErrors = 0
                if (pendingSeekMs > 0) {
                    try { it.seekTo(pendingSeekMs) } catch (_: Throwable) {}
                }
                pendingSeekMs = 0
                it.setVolume(0f, 0f)
                it.start()
                fadeVolume(it, 0f, 1f, 140L)
                this@PlaybackService.isPlaying = true
                updateSessionAndNotification()
                notifyListener()
            }
            setOnCompletionListener {
                if (it !== mediaPlayer || !prepared) return@setOnCompletionListener
                onTrackCompleted()
            }
            setOnErrorListener { player, what, _ ->
                if (player !== mediaPlayer) return@setOnErrorListener true
                // Ignore transient invalid-state error (-38) instead of skipping.
                if (what == -38) return@setOnErrorListener true
                prepared = false
                this@PlaybackService.isPlaying = false
                notifyListener()
                consecutiveErrors++
                if (consecutiveErrors < MAX_CONSECUTIVE_ERRORS) {
                    skipNext()
                }
                true
            }
        }

        try {
            mp.setDataSource(applicationContext, track.uri)
            mp.prepareAsync()
            mediaPlayer = mp
            isPlaying = true
            startForeground(NOTIF_ID, buildNotification(track, true))
            notifyListener()
        } catch (_: Throwable) {
            releasePlayer()
            isPlaying = false
            notifyListener()
        }
    }

    fun togglePlayPause() {
        val mp = mediaPlayer
        if (mp != null && currentTrack != null) {
            if (mp.isPlaying) pause() else resume()
        } else {
            resumeOrStart()
        }
    }

    private fun resumeOrStart() {
        val mp = mediaPlayer
        val cur = currentTrack
        if (mp != null && cur != null) {
            resume()
        } else if (cur != null) {
            playTrack(cur, recordHistory = false, startPositionMs = pendingSeekMs)
        } else if (queue.isNotEmpty()) {
            val pick = if (shuffleOn) queue[Random.nextInt(queue.size)] else queue.first()
            playTrack(pick, recordHistory = false)
        }
    }

    fun resume() {
        val mp = mediaPlayer ?: return
        if (!prepared) return
        if (!requestAudioFocus()) return
        try {
            fadeAnimator?.cancel()
            mp.setVolume(0f, 0f)
            mp.start()
            fadeVolume(mp, 0f, 1f, 120L)
            isPlaying = true
            updateSessionAndNotification()
            notifyListener()
        } catch (_: Throwable) {
        }
    }

    fun pause() {
        val mp = mediaPlayer ?: return
        savePlaybackState()
        isPlaying = false
        updateSessionAndNotification()
        notifyListener()
        if (!prepared) return
        try {
            if (mp.isPlaying) {
                fadeVolume(mp, 1f, 0f, 110L) {
                    try {
                        if (!isPlaying && mp === mediaPlayer && mp.isPlaying) {
                            mp.pause()
                            mp.setVolume(1f, 1f)
                        }
                    } catch (_: Throwable) {
                    }
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun fadeVolume(mp: MediaPlayer, from: Float, to: Float, durationMs: Long, onEnd: (() -> Unit)? = null) {
        fadeAnimator?.cancel()
        val anim = ValueAnimator.ofFloat(from, to).apply {
            duration = durationMs
            addUpdateListener { va ->
                val v = va.animatedValue as Float
                try {
                    if (mp === mediaPlayer) mp.setVolume(v, v)
                } catch (_: Throwable) {
                }
            }
            if (onEnd != null) {
                addListener(object : AnimatorListenerAdapter() {
                    private var cancelled = false
                    override fun onAnimationCancel(animation: Animator) { cancelled = true }
                    override fun onAnimationEnd(animation: Animator) {
                        if (!cancelled) onEnd()
                    }
                })
            }
        }
        fadeAnimator = anim
        anim.start()
    }

    fun skipNext() {
        if (queue.isEmpty()) return
        val cur = currentTrack
        val next = if (shuffleOn) {
            val pool = if (queue.size > 1 && cur != null) queue.filter { it.id != cur.id } else queue
            pool[Random.nextInt(pool.size)]
        } else {
            val idx = if (cur != null) queue.indexOfFirst { it.id == cur.id } else -1
            val nextIdx = idx + 1
            if (nextIdx >= queue.size) {
                if (loopAll) queue.first() else {
                    pause()
                    return
                }
            } else {
                queue[nextIdx]
            }
        }
        playTrack(next, recordHistory = true)
    }

    fun skipPrev() {
        val mp = mediaPlayer
        if (mp != null && getCurrentPosition() > 3000) {
            seekTo(0)
            return
        }
        if (history.isNotEmpty()) {
            playTrack(history.removeLast(), recordHistory = false)
            return
        }
        if (queue.isEmpty()) return
        val cur = currentTrack
        val idx = if (cur != null) queue.indexOfFirst { it.id == cur.id } else 0
        val prevIdx = if (idx <= 0) queue.lastIndex else idx - 1
        playTrack(queue[prevIdx], recordHistory = false)
    }

    fun toggleShuffle() {
        shuffleOn = !shuffleOn
        notifyListener()
    }

    fun toggleLoopAll() {
        loopAll = !loopAll
        notifyListener()
    }

    fun getCurrentPosition(): Int {
        if (!prepared) return pendingSeekMs
        return try {
            mediaPlayer?.currentPosition ?: 0
        } catch (_: Throwable) {
            0
        }
    }

    fun getDuration(): Int {
        if (!prepared) return currentTrack?.durationMs?.toInt() ?: 0
        return try {
            val d = mediaPlayer?.duration ?: 0
            if (d > 0) d else (currentTrack?.durationMs?.toInt() ?: 0)
        } catch (_: Throwable) {
            currentTrack?.durationMs?.toInt() ?: 0
        }
    }

    fun seekTo(ms: Int) {
        val clamped = ms.coerceAtLeast(0)
        pendingSeekMs = clamped
        if (!prepared) return
        try {
            mediaPlayer?.seekTo(clamped)
            savePlaybackState()
            updateSessionAndNotification()
        } catch (_: Throwable) {
        }
    }

    private fun onTrackCompleted() {
        if (queue.isEmpty()) {
            isPlaying = false
            notifyListener()
            return
        }
        if (!loopAll && !shuffleOn) {
            val idx = currentTrack?.let { c -> queue.indexOfFirst { it.id == c.id } } ?: -1
            if (idx >= queue.lastIndex) {
                isPlaying = false
                updateSessionAndNotification()
                notifyListener()
                return
            }
        }
        skipNext()
    }

    private fun notifyListener() {
        listener?.onPlaybackChanged(currentTrack, isPlaying, shuffleOn, loopAll)
    }

    private fun requestAudioFocus(): Boolean {
        val req = focusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setOnAudioFocusChangeListener(focusListener)
            .build()
            .also { focusRequest = it }
        return audioManager.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    private fun updateSessionAndNotification() {
        val track = currentTrack ?: return
        val stateCode = if (isPlaying) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED
        val state = PlaybackState.Builder()
            .setActions(
                PlaybackState.ACTION_PLAY or
                    PlaybackState.ACTION_PAUSE or
                    PlaybackState.ACTION_PLAY_PAUSE or
                    PlaybackState.ACTION_SKIP_TO_NEXT or
                    PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                    PlaybackState.ACTION_SEEK_TO
            )
            .setState(stateCode, getCurrentPosition().toLong(), if (isPlaying) 1f else 0f)
            .build()
        mediaSession.setPlaybackState(state)

        val metaBuilder = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, track.cleanTitle)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, track.cleanArtist.ifEmpty { track.folder })
            .putLong(MediaMetadata.METADATA_KEY_DURATION, getDuration().toLong())
        CoverLoader.getCachedOrLoadSync(this, track.id, track.uri, 256)?.let {
            metaBuilder.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, it)
        }
        mediaSession.setMetadata(metaBuilder.build())

        notificationManager.notify(NOTIF_ID, buildNotification(track, isPlaying))
    }

    private fun buildNotification(track: Track, playing: Boolean): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val prevAction = Notification.Action.Builder(
            android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_prev),
            "Prev",
            servicePendingIntent(ACTION_PREV, 1)
        ).build()

        val playPauseAction = Notification.Action.Builder(
            android.graphics.drawable.Icon.createWithResource(
                this,
                if (playing) R.drawable.ic_pause else R.drawable.ic_play
            ),
            if (playing) "Pause" else "Play",
            servicePendingIntent(ACTION_TOGGLE, 2)
        ).build()

        val nextAction = Notification.Action.Builder(
            android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_next),
            "Next",
            servicePendingIntent(ACTION_NEXT, 3)
        ).build()

        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(track.cleanTitle)
            .setContentText(track.cleanArtist.ifEmpty { track.folder })
            .setContentIntent(openIntent)
            .setOngoing(playing)
            .setShowWhen(false)
            .setColor(0xFF000000.toInt())
            .addAction(prevAction)
            .addAction(playPauseAction)
            .addAction(nextAction)
            .setStyle(
                Notification.MediaStyle()
                    .setMediaSession(mediaSession.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2)
            )
            .build()
    }

    private fun servicePendingIntent(action: String, reqCode: Int): PendingIntent {
        val intent = Intent(this, PlaybackService::class.java).setAction(action)
        return PendingIntent.getService(
            this,
            reqCode,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Playback",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                setShowBadge(false)
                description = "tiny-music audio playback controls"
            }
            notificationManager.createNotificationChannel(ch)
        }
    }

    private fun releasePlayer() {
        prepared = false
        fadeAnimator?.cancel()
        mediaPlayer?.let {
            try {
                it.reset()
                it.release()
            } catch (_: Throwable) {
            }
        }
        mediaPlayer = null
    }

    override fun onDestroy() {
        fadeAnimator?.cancel()
        savePlaybackState()
        try {
            unregisterReceiver(noisyReceiver)
        } catch (_: Throwable) {
        }
        releasePlayer()
        mediaSession.release()
        focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        super.onDestroy()
    }

    companion object {
        private const val PREFS_NAME = "tinymusic_prefs"
        private const val KEY_LAST_TRACK_ID = "last_track_id"
        private const val KEY_LAST_POS_MS = "last_pos_ms"
        private const val MAX_CONSECUTIVE_ERRORS = 3
        private const val CHANNEL_ID = "tinymusic_playback"
        private const val NOTIF_ID = 101
        const val ACTION_TOGGLE = "com.cutbypham.tinymusic.TOGGLE"
        const val ACTION_NEXT = "com.cutbypham.tinymusic.NEXT"
        const val ACTION_PREV = "com.cutbypham.tinymusic.PREV"
        const val ACTION_STOP = "com.cutbypham.tinymusic.STOP"
    }
}
