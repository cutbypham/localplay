package com.cutbypham.tinymusic;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.drawable.Icon;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.MediaPlayer;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Binder;
import android.os.IBinder;
import android.os.PowerManager;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

public final class PlaybackService extends Service implements AudioManager.OnAudioFocusChangeListener, MediaPlayer.OnPreparedListener, MediaPlayer.OnCompletionListener, MediaPlayer.OnErrorListener, ValueAnimator.AnimatorUpdateListener, Runnable {
    public interface Listener {
        void onPlaybackChanged(MainActivity.Track track, boolean isPlaying, boolean shuffleOn, boolean loopAll);
    }

    public final class LocalBinder extends Binder {
        PlaybackService getService() { return PlaybackService.this; }
    }

    static final String PREFS = "tinymusic_prefs";
    static final String ACTION_TOGGLE = "com.cutbypham.tinymusic.TOGGLE";
    static final String ACTION_NEXT = "com.cutbypham.tinymusic.NEXT";
    static final String ACTION_PREV = "com.cutbypham.tinymusic.PREV";
    static final String ACTION_STOP = "com.cutbypham.tinymusic.STOP";
    private static final String KEY_LAST_ID = "last_track_id";
    private static final String KEY_LAST_POS = "last_pos_ms";
    private static final String CH_ID = "tinymusic_playback";
    private static final int NOTIF_ID = 101;

    private final LocalBinder binder = new LocalBinder();
    private final ArrayDeque<MainActivity.Track> history = new ArrayDeque<>();
    private final Random rng = new Random();
    private MediaPlayer mp;
    private MediaSession session;
    private AudioManager audio;
    private NotificationManager nm;
    private SharedPreferences prefs;
    private AudioFocusRequest focusReq;
    private ValueAnimator fade;
    private int pendingSeekMs, errCount;
    private boolean prepared;
    private List<MainActivity.Track> queue = Collections.emptyList();

    MainActivity.Track currentTrack;
    boolean isPlaying, shuffleOn = true, loopAll = true;
    Listener listener;

    private final BroadcastReceiver noisy = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(i.getAction()) && isPlaying) pause();
        }
    };

    private MediaPlayer fadingMp;

    @Override public void onCreate() {
        super.onCreate();
        audio = (AudioManager) getSystemService(AUDIO_SERVICE);
        nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        NotificationChannel ch = new NotificationChannel(CH_ID, "Playback", NotificationManager.IMPORTANCE_LOW);
        ch.setShowBadge(false);
        ch.setDescription("tiny-music audio playback controls");
        nm.createNotificationChannel(ch);

        session = new MediaSession(this, "tiny-music");
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { resumeOrStart(); }
            @Override public void onPause() { pause(); }
            @Override public void onSkipToNext() { skipNext(); }
            @Override public void onSkipToPrevious() { skipPrev(); }
            @Override public void onSeekTo(long pos) { seekTo((int) pos); }
            @Override public void onStop() { pause(); }
        });
        session.setActive(true);
        registerReceiver(noisy, new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY));
    }

    @Override public IBinder onBind(Intent i) { return binder; }

    @Override public int onStartCommand(Intent i, int flags, int startId) {
        String a = i != null ? i.getAction() : null;
        if (ACTION_TOGGLE.equals(a)) togglePlayPause();
        else if (ACTION_NEXT.equals(a)) skipNext();
        else if (ACTION_PREV.equals(a)) skipPrev();
        else if (ACTION_STOP.equals(a)) { pause(); stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); }
        return START_NOT_STICKY;
    }

    void setQueue(List<MainActivity.Track> q) { queue = q; }

    void restoreLastTrack(List<MainActivity.Track> tracks) {
        if (currentTrack != null || tracks.isEmpty()) return;
        long lastId = prefs.getLong(KEY_LAST_ID, -1L);
        if (lastId <= 0L) return;
        for (MainActivity.Track t : tracks) {
            if (t.id == lastId) {
                currentTrack = t;
                pendingSeekMs = Math.max(0, prefs.getInt(KEY_LAST_POS, 0));
                isPlaying = false;
                notifyListener();
                return;
            }
        }
    }

    int getDisplayPositionMs() { return mp != null ? getCurrentPosition() : pendingSeekMs; }

    void savePlaybackState() {
        if (currentTrack == null) return;
        prefs.edit().putLong(KEY_LAST_ID, currentTrack.id).putInt(KEY_LAST_POS, getDisplayPositionMs()).apply();
    }

    void playTrack(MainActivity.Track track, boolean recordHistory, int startPosMs) {
        if (recordHistory && currentTrack != null && currentTrack.id != track.id) {
            history.addLast(currentTrack);
            if (history.size() > 50) history.removeFirst();
        }
        if (!requestFocus()) return;

        currentTrack = track;
        pendingSeekMs = startPosMs;
        prepared = false;
        savePlaybackState();
        releasePlayer();

        final MediaPlayer p = new MediaPlayer();
        p.setWakeMode(getApplicationContext(), PowerManager.PARTIAL_WAKE_LOCK);
        p.setAudioAttributes(mediaAttrs());
        p.setOnPreparedListener(this);
        p.setOnCompletionListener(this);
        p.setOnErrorListener(this);

        try {
            p.setDataSource(getApplicationContext(), track.uri);
            p.prepareAsync();
            mp = p;
            isPlaying = true;
            startForeground(NOTIF_ID, buildNotif(track, true));
            notifyListener();
        } catch (Throwable ignored) {
            releasePlayer();
            isPlaying = false;
            notifyListener();
        }
    }

    void togglePlayPause() {
        if (mp != null && currentTrack != null) { if (mp.isPlaying()) pause(); else resume(); }
        else resumeOrStart();
    }

    private void resumeOrStart() {
        if (mp != null && currentTrack != null) resume();
        else if (currentTrack != null) playTrack(currentTrack, false, pendingSeekMs);
        else if (!queue.isEmpty()) playTrack(shuffleOn ? queue.get(rng.nextInt(queue.size())) : queue.get(0), false, 0);
    }

    void resume() {
        if (mp == null || !prepared || !requestFocus()) return;
        try {
            if (fade != null) fade.cancel();
            mp.setVolume(0f, 0f); mp.start();
            fadeVolume(mp, 0f, 1f, 120L, null);
            isPlaying = true; updateSessionAndNotif(); notifyListener();
        } catch (Throwable ignored) {}
    }

    void pause() {
        final MediaPlayer p = mp;
        if (p == null) return;
        savePlaybackState();
        isPlaying = false; updateSessionAndNotif(); notifyListener();
        if (!prepared) return;
        try {
            if (p.isPlaying()) fadeVolume(p, 1f, 0f, 110L, this);
        } catch (Throwable ignored) {}
    }

    @Override public void onAudioFocusChange(int ch) {
        if (ch == AudioManager.AUDIOFOCUS_LOSS || ch == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) pause();
        else if (ch == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK && mp != null) mp.setVolume(0.25f, 0.25f);
        else if (ch == AudioManager.AUDIOFOCUS_GAIN && mp != null) mp.setVolume(1f, 1f);
    }

    @Override public void onPrepared(MediaPlayer player) {
        if (player != mp) return;
        prepared = true; errCount = 0;
        if (pendingSeekMs > 0) { try { player.seekTo(pendingSeekMs); } catch (Throwable ignored) {} }
        pendingSeekMs = 0; player.setVolume(0f, 0f); player.start();
        fadeVolume(player, 0f, 1f, 140L, null);
        isPlaying = true; updateSessionAndNotif(); notifyListener();
    }

    @Override public void onCompletion(MediaPlayer player) {
        if (player != mp || !prepared) return;
        if (queue.isEmpty()) { isPlaying = false; notifyListener(); return; }
        if (!loopAll && !shuffleOn && currentTrack != null && indexOfId(currentTrack.id) >= queue.size() - 1) {
            isPlaying = false; updateSessionAndNotif(); notifyListener(); return;
        }
        skipNext();
    }

    @Override public boolean onError(MediaPlayer player, int what, int extra) {
        if (player != mp || what == -38) return true;
        prepared = false; isPlaying = false; notifyListener();
        if (++errCount < 3) skipNext();
        return true;
    }

    @Override public void onAnimationUpdate(ValueAnimator va) {
        float v = (Float) va.getAnimatedValue();
        try { if (fadingMp == mp && mp != null) mp.setVolume(v, v); } catch (Throwable ignored) {}
    }

    @Override public void run() {
        try { if (!isPlaying && fadingMp == mp && mp != null && mp.isPlaying()) { mp.pause(); mp.setVolume(1f, 1f); } }
        catch (Throwable ignored) {}
    }

    private void fadeVolume(MediaPlayer p, float from, float to, long dur, Runnable onEnd) {
        if (fade != null) fade.cancel();
        fadingMp = p;
        ValueAnimator a = ValueAnimator.ofFloat(from, to);
        a.setDuration(dur);
        a.addUpdateListener(this);
        if (onEnd != null) {
            a.addListener(new AnimatorListenerAdapter() {
                boolean cancelled;
                @Override public void onAnimationCancel(Animator an) { cancelled = true; }
                @Override public void onAnimationEnd(Animator an) { if (!cancelled) onEnd.run(); }
            });
        }
        fade = a; a.start();
    }

    void skipNext() {
        if (queue.isEmpty()) return;
        MainActivity.Track next;
        if (shuffleOn) {
            List<MainActivity.Track> pool = queue;
            if (queue.size() > 1 && currentTrack != null) {
                pool = new ArrayList<>(queue.size() - 1);
                for (MainActivity.Track t : queue) if (t.id != currentTrack.id) pool.add(t);
            }
            next = pool.get(rng.nextInt(pool.size()));
        } else {
            int idx = currentTrack != null ? indexOfId(currentTrack.id) : -1;
            int ni = idx + 1;
            if (ni >= queue.size()) { if (loopAll) next = queue.get(0); else { pause(); return; } }
            else next = queue.get(ni);
        }
        playTrack(next, true, 0);
    }

    void skipPrev() {
        if (mp != null && getCurrentPosition() > 3000) { seekTo(0); return; }
        if (!history.isEmpty()) { playTrack(history.removeLast(), false, 0); return; }
        if (queue.isEmpty()) return;
        int idx = currentTrack != null ? indexOfId(currentTrack.id) : 0;
        playTrack(queue.get(idx <= 0 ? queue.size() - 1 : idx - 1), false, 0);
    }

    void toggleShuffle() { shuffleOn = !shuffleOn; notifyListener(); }
    void toggleLoopAll() { loopAll = !loopAll; notifyListener(); }

    int getCurrentPosition() {
        if (!prepared || mp == null) return pendingSeekMs;
        try { return mp.getCurrentPosition(); } catch (Throwable ignored) { return 0; }
    }

    int getDuration() {
        int fallback = currentTrack != null ? (int) currentTrack.durationMs : 0;
        if (!prepared || mp == null) return fallback;
        try { int d = mp.getDuration(); return d > 0 ? d : fallback; } catch (Throwable ignored) { return fallback; }
    }

    void seekTo(int ms) {
        int c = Math.max(0, ms);
        pendingSeekMs = c;
        if (!prepared || mp == null) return;
        try { mp.seekTo(c); savePlaybackState(); updateSessionAndNotif(); } catch (Throwable ignored) {}
    }

    private int indexOfId(long id) {
        for (int i = 0; i < queue.size(); i++) if (queue.get(i).id == id) return i;
        return -1;
    }

    private void notifyListener() {
        if (listener != null) listener.onPlaybackChanged(currentTrack, isPlaying, shuffleOn, loopAll);
    }

    private static AudioAttributes mediaAttrs() {
        return new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build();
    }

    private boolean requestFocus() {
        if (focusReq == null) {
            focusReq = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(mediaAttrs()).setOnAudioFocusChangeListener(this).build();
        }
        return audio.requestAudioFocus(focusReq) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
    }

    private void updateSessionAndNotif() {
        MainActivity.Track t = currentTrack;
        if (t == null) return;
        session.setPlaybackState(new PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS | PlaybackState.ACTION_SEEK_TO)
            .setState(isPlaying ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED, getCurrentPosition(), isPlaying ? 1f : 0f)
            .build());
        MediaMetadata.Builder mb = new MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, t.cleanTitle())
            .putString(MediaMetadata.METADATA_KEY_ARTIST, t.cleanArtist().isEmpty() ? t.folder : t.cleanArtist())
            .putLong(MediaMetadata.METADATA_KEY_DURATION, getDuration());
        Bitmap art = MainActivity.getArtSync(this, t.id, t.uri, 256);
        if (art != null) mb.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art);
        session.setMetadata(mb.build());
        nm.notify(NOTIF_ID, buildNotif(t, isPlaying));
    }

    private Notification buildNotif(MainActivity.Track t, boolean playing) {
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Builder(this, CH_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(t.cleanTitle())
            .setContentText(t.cleanArtist().isEmpty() ? t.folder : t.cleanArtist())
            .setContentIntent(open)
            .setOngoing(playing)
            .setShowWhen(false)
            .setColor(0xFF000000)
            .addAction(new Notification.Action.Builder(Icon.createWithResource(this, android.R.drawable.ic_media_previous), "Prev", svcPi(ACTION_PREV, 1)).build())
            .addAction(new Notification.Action.Builder(Icon.createWithResource(this, playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play), playing ? "Pause" : "Play", svcPi(ACTION_TOGGLE, 2)).build())
            .addAction(new Notification.Action.Builder(Icon.createWithResource(this, android.R.drawable.ic_media_next), "Next", svcPi(ACTION_NEXT, 3)).build())
            .setStyle(new Notification.MediaStyle().setMediaSession(session.getSessionToken()).setShowActionsInCompactView(0, 1, 2))
            .build();
    }

    private PendingIntent svcPi(String action, int req) {
        return PendingIntent.getService(this, req, new Intent(this, PlaybackService.class).setAction(action), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private void releasePlayer() {
        prepared = false;
        if (fade != null) fade.cancel();
        if (mp != null) { try { mp.reset(); mp.release(); } catch (Throwable ignored) {} mp = null; }
    }

    @Override public void onDestroy() {
        if (fade != null) fade.cancel();
        savePlaybackState();
        try { unregisterReceiver(noisy); } catch (Throwable ignored) {}
        releasePlayer();
        session.release();
        if (focusReq != null) audio.abandonAudioFocusRequest(focusReq);
        super.onDestroy();
    }
}
