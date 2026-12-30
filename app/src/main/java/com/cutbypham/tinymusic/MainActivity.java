package com.cutbypham.tinymusic;

import android.Manifest;
import android.app.Activity;
import android.content.ComponentName;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.MediaStore;
import android.text.Editable;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.util.LruCache;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.AbsListView;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

public final class MainActivity extends Activity implements PlaybackService.Listener, View.OnClickListener, View.OnLongClickListener, AdapterView.OnItemClickListener, TextView.OnEditorActionListener {
    private static final int C_BLACK = 0xFF000000, C_SURFACE = 0xFF111113, C_ACTIVE = 0xFF1A1A1E, C_LINE = 0xFF222226;
    private static final int C_WHITE = 0xFFFFFFFF, C_DIM = 0xFFB8B8C0, C_MUTED = 0xFF787882, C_HL = 0xFFFFD54F;
    private static final int REQ_PERMS = 1001;
    private static final String KEY_TAGS = "saved_search_tags", CACHE_FILE = "tracks_cache.tsv";
    private static final String[] SORT_LABELS = {"Date ↓", "Date ↑", "A–Z"};
    private static final String[] MOOD_LABELS = {"All", "High", "Mid", "Low"};
    private static final String[] MOOD_VALS = {"", "high", "mid", "low"};
    private static final Pattern SPLIT_RE = Pattern.compile("[\\s\\-_./()\\[\\],&]+");
    private static final Pattern SPACE_RE = Pattern.compile("\\s+");
    private static final Pattern MARKS_RE = Pattern.compile("\\p{InCombiningDiacriticalMarks}+");
    private static final SimpleDateFormat DATE_FMT = new SimpleDateFormat("yyyy-MM-dd", Locale.US);

    static final class Track {
        final long id, dateAddedSec, durationMs;
        final Uri uri;
        final String displayName, title, artist, folder, path, mood;
        Track(long id, Uri uri, String displayName, String title, String artist, String folder, String path, long dateAddedSec, long durationMs, String mood) {
            this.id = id; this.uri = uri; this.displayName = displayName; this.title = title; this.artist = artist;
            this.folder = folder; this.path = path; this.dateAddedSec = dateAddedSec; this.durationMs = durationMs; this.mood = mood;
        }
        String cleanTitle() {
            int dot = displayName.lastIndexOf('.');
            String base = dot > 0 ? displayName.substring(0, dot) : displayName;
            return base.trim().isEmpty() ? title : base;
        }
        String cleanArtist() { return (artist.trim().isEmpty() || isMojibake(artist, displayName)) ? "" : artist; }
        String shortDate() { return formatDate(dateAddedSec); }
        String fmtDur() { return formatDur(durationMs); }
    }

    static final class Tag {
        final String q; final int c; final long t;
        Tag(String q, int c, long t) { this.q = q; this.c = c; this.t = t; }
    }

    private EditText searchInput;
    private TextView saveSearchBtn, clearSearchBtn, sortBtn, countLabel, rescanBtn, emptyView;
    private TextView elapsedText, durationText, nowTitle, nowMeta, verLink;
    private GlyphView shuffleBtn, prevBtn, playPauseBtn, nextBtn, loopBtn;
    private LinearLayout moodBar, tagBar, nowTrackRow;
    private View tagDivider;
    private SeekBar seekBar;
    private ImageView nowCover;
    private ListView trackList;
    private TrackAdapter adapter;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private float dp = 1f;
    private List<Track> allTracks = Collections.emptyList(), visibleTracks = Collections.emptyList();
    private List<Tag> savedTags = Collections.emptyList();
    private int moodIdx, sortIdx;
    private String query = "";
    private boolean userSeeking, bound;
    private PlaybackService svc;

    // Cover art cache
    private static final int MAX_ART_BYTES = (int) Math.max(8 * 1024 * 1024, Math.min(32 * 1024 * 1024, Runtime.getRuntime().maxMemory() / 6));
    private static final LruCache<Long, Bitmap> artCache = new LruCache<Long, Bitmap>(MAX_ART_BYTES) {
        @Override protected int sizeOf(Long k, Bitmap v) { return v.getByteCount(); }
    };
    private static final Set<Long> noArt = Collections.synchronizedSet(new HashSet<>());
    private static final Map<Long, List<ImageView>> inFlight = Collections.synchronizedMap(new HashMap<>());
    private static final Handler artMain = new Handler(Looper.getMainLooper());

    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            if (svc != null && svc.isPlaying && !userSeeking) {
                int d = svc.getDuration(), p = svc.getCurrentPosition();
                if (d > 0) seekBar.setProgress(Math.max(0, Math.min(1000, (int) ((p * 1000L) / d))));
                elapsedText.setText(formatDur(p)); durationText.setText(formatDur(d));
            }
            ui.postDelayed(this, 400L);
        }
    };

    private final ServiceConnection conn = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName n, IBinder b) {
            svc = ((PlaybackService.LocalBinder) b).getService();
            bound = true; svc.listener = MainActivity.this; svc.setQueue(visibleTracks);
            if (!allTracks.isEmpty()) svc.restoreLastTrack(allTracks);
            updatePlayerUi(svc.currentTrack, svc.isPlaying, svc.shuffleOn, svc.loopAll);
        }
        @Override public void onServiceDisconnected(ComponentName n) {
            if (svc != null) svc.listener = null; svc = null; bound = false;
        }
    };

    @SuppressWarnings("deprecation")
    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        dp = getResources().getDisplayMetrics().density;
        getWindow().setBackgroundDrawable(new ColorDrawable(C_BLACK));
        getWindow().setStatusBarColor(C_BLACK);
        getWindow().setNavigationBarColor(C_BLACK);

        setContentView(buildUi());

        adapter = new TrackAdapter(this);
        trackList.setAdapter(adapter);
        trackList.setOnItemClickListener(this);
        trackList.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(AbsListView v, int state) { if (state == SCROLL_STATE_TOUCH_SCROLL) hideKb(); }
            @Override public void onScroll(AbsListView v, int f, int vis, int tot) {}
        });

        searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int st, int c, int a) {}
            @Override public void onTextChanged(CharSequence s, int st, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {
                query = s != null ? s.toString() : "";
                clearSearchBtn.setVisibility(query.isEmpty() ? View.GONE : View.VISIBLE);
                saveSearchBtn.setVisibility(query.trim().isEmpty() ? View.GONE : View.VISIBLE);
                applyFilterAndSort(); renderTags();
            }
        });
        searchInput.setOnEditorActionListener(this);

        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int prog, boolean fromUser) {
                if (fromUser) { int d = svc != null ? svc.getDuration() : 0; elapsedText.setText(formatDur((d * (long) prog) / 1000L)); }
            }
            @Override public void onStartTrackingTouch(SeekBar sb) { userSeeking = true; }
            @Override public void onStopTrackingTouch(SeekBar sb) {
                userSeeking = false;
                int d = svc != null ? svc.getDuration() : 0;
                if (d > 0) { if (svc != null) svc.seekTo((int) ((d * (long) sb.getProgress()) / 1000L)); }
            }
        });

        savedTags = loadTags();
        renderMoodChips(); renderTags();
        bindService(new Intent(this, PlaybackService.class), conn, BIND_AUTO_CREATE);

        if (hasAudioPerm()) {
            List<Track> cached = loadCache();
            if (!cached.isEmpty()) { allTracks = cached; applyFilterAndSort(); }
            loadLibrary(!cached.isEmpty());
        } else requestPerms();
    }

    private View buildUi() {
        LinearLayout root = vcol(C_BLACK, 0, 0);
        // Top search bar
        LinearLayout searchWrap = hrow(C_BLACK, 12, 10);
        LinearLayout searchBox = hrow(C_SURFACE, 10, 6);
        searchBox.setBackground(bg(C_SURFACE, 12, C_LINE));
        searchBox.setLayoutParams(llp(0, -2, 1f, 0, 0, 0, 0));
        TextView ico = txt("⌕", 15f, C_MUTED, false); ico.setPadding(0, 0, px(6), 0); searchBox.addView(ico);
        searchInput = new EditText(this);
        searchInput.setHint("Search songs, artists, folders...");
        searchInput.setHintTextColor(C_MUTED); searchInput.setTextColor(C_WHITE);
        searchInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        searchInput.setBackground(null); searchInput.setSingleLine(true);
        searchInput.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        searchInput.setPadding(0, px(4), 0, px(4));
        searchInput.setLayoutParams(llp(0, -2, 1f, 0, 0, 0, 0));
        searchBox.addView(searchInput);
        saveSearchBtn = chip("+", 14f, C_BLACK, C_HL, 8, 8, 4, 1); saveSearchBtn.setVisibility(View.GONE);
        saveSearchBtn.setLayoutParams(llp(-2, -2, 0f, 4, 0, 0, 0)); searchBox.addView(saveSearchBtn);
        clearSearchBtn = chip("✕", 12f, C_WHITE, C_ACTIVE, 8, 8, 5, 2); clearSearchBtn.setVisibility(View.GONE);
        clearSearchBtn.setLayoutParams(llp(-2, -2, 0f, 4, 0, 0, 0)); searchBox.addView(clearSearchBtn);
        searchWrap.addView(searchBox);
        root.addView(searchWrap);

        // Mood + Saved Tags bar
        LinearLayout filterBar = hrow(C_BLACK, 12, 4);
        moodBar = hrow(C_SURFACE, 3, 3); moodBar.setBackground(bg(C_SURFACE, 9, C_LINE));
        filterBar.addView(moodBar);
        tagDivider = new View(this); tagDivider.setBackgroundColor(C_LINE);
        tagDivider.setLayoutParams(llp(px(1), px(20), 0f, 8, 0, 8, 0)); filterBar.addView(tagDivider);
        HorizontalScrollView tagScroll = new HorizontalScrollView(this);
        tagScroll.setHorizontalScrollBarEnabled(false);
        tagScroll.setLayoutParams(llp(0, -2, 1f, 0, 0, 0, 0));
        tagBar = hrow(0, 0, 0); tagScroll.addView(tagBar); filterBar.addView(tagScroll);
        root.addView(filterBar);

        // Count / Sort / Rescan row
        LinearLayout metaRow = hrow(C_BLACK, 12, 6);
        countLabel = txt("Scanning ~/Music...", 11.5f, C_MUTED, false);
        countLabel.setLayoutParams(llp(0, -2, 1f, 0, 0, 0, 0)); metaRow.addView(countLabel);
        sortBtn = chip(SORT_LABELS[0], 11.5f, C_DIM, C_SURFACE, 7, 9, 4, 3);
        metaRow.addView(sortBtn);
        rescanBtn = chip("Rescan", 11.5f, C_DIM, C_SURFACE, 7, 9, 4, 4);
        rescanBtn.setLayoutParams(llp(-2, -2, 0f, 6, 0, 0, 0)); metaRow.addView(rescanBtn);
        String ver = "0.6.4";
        try { ver = getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (Throwable ignored) {}
        verLink = chip("v" + ver + " ↗", 11.5f, C_DIM, C_SURFACE, 7, 9, 4, 10);
        verLink.setLayoutParams(llp(-2, -2, 0f, 6, 0, 0, 0)); metaRow.addView(verLink);
        root.addView(metaRow);

        // Divider + ListView + Empty view
        View d1 = new View(this); d1.setBackgroundColor(C_LINE); d1.setLayoutParams(llp(-1, 1, 0f, 0, 0, 0, 0)); root.addView(d1);
        trackList = new ListView(this);
        trackList.setBackgroundColor(C_BLACK); trackList.setDivider(new ColorDrawable(C_LINE)); trackList.setDividerHeight(1);
        trackList.setLayoutParams(llp(-1, 0, 1f, 0, 0, 0, 0)); root.addView(trackList);
        emptyView = txt("No audio files found in Music/", 13f, C_MUTED, false);
        emptyView.setGravity(Gravity.CENTER); emptyView.setPadding(px(16), px(24), px(16), px(24)); emptyView.setVisibility(View.GONE);
        root.addView(emptyView);

        // Bottom player deck
        LinearLayout deck = vcol(C_SURFACE, 14, 12);
        View d2 = new View(this); d2.setBackgroundColor(C_LINE); d2.setLayoutParams(llp(-1, 1, 0f, 0, 0, 0, 0)); root.addView(d2);

        seekBar = new SeekBar(this); seekBar.setMax(1000); seekBar.setPadding(px(8), px(6), px(8), px(6));
        seekBar.setProgressTintList(ColorStateList.valueOf(C_WHITE));
        seekBar.setThumbTintList(ColorStateList.valueOf(C_WHITE));
        seekBar.setProgressBackgroundTintList(ColorStateList.valueOf(C_LINE));
        seekBar.setLayoutParams(llp(-1, -2, 0f, 0, 0, 0, 0)); deck.addView(seekBar);

        LinearLayout times = hrow(0, 4, 2);
        elapsedText = txt("0:00", 11.5f, C_MUTED, false); elapsedText.setLayoutParams(llp(0, -2, 1f, 0, 0, 0, 0)); times.addView(elapsedText);
        durationText = txt("0:00", 11.5f, C_MUTED, false); times.addView(durationText);
        deck.addView(times);

        nowTrackRow = hrow(0, 0, 8); nowTrackRow.setId(5); nowTrackRow.setOnClickListener(this);
        nowCover = new ImageView(this); nowCover.setBackground(bg(C_ACTIVE, 10, 0)); nowCover.setClipToOutline(true);
        nowCover.setLayoutParams(llp(px(52), px(52), 0f, 0, 0, 12, 0)); nowTrackRow.addView(nowCover);
        LinearLayout nowText = vcol(0, 0, 0); nowText.setLayoutParams(llp(0, -2, 1f, 0, 0, 0, 0));
        nowTitle = txt("—", 15f, C_WHITE, true); nowMeta = txt("No tracks loaded", 12f, C_MUTED, false);
        nowText.addView(nowTitle); nowText.addView(nowMeta); nowTrackRow.addView(nowText);
        deck.addView(nowTrackRow);

        LinearLayout ctrls = hrow(0, 0, 8); ctrls.setGravity(Gravity.CENTER);
        shuffleBtn = gBtn(4, C_MUTED, C_SURFACE, C_LINE, 46, 46, 12, 6);
        prevBtn = gBtn(2, C_WHITE, C_ACTIVE, C_LINE, 56, 54, 14, 7);
        playPauseBtn = gBtn(0, C_BLACK, C_WHITE, 0, 74, 56, 16, 8);
        nextBtn = gBtn(3, C_WHITE, C_ACTIVE, C_LINE, 56, 54, 14, 9);
        loopBtn = gBtn(5, C_MUTED, C_SURFACE, C_LINE, 46, 46, 12, 11);
        ctrls.addView(shuffleBtn); ctrls.addView(prevBtn); ctrls.addView(playPauseBtn); ctrls.addView(nextBtn); ctrls.addView(loopBtn);
        deck.addView(ctrls);
        root.addView(deck);
        return root;
    }

    @Override public void onClick(View v) {
        buzz();
        switch (v.getId()) {
            case 1: {
                String q = query.trim();
                if (q.length() >= 2) { savedTags = saveOrBumpTag(q); renderTags(); Toast.makeText(this, "Saved tag: " + q, Toast.LENGTH_SHORT).show(); }
                break;
            }
            case 2: searchInput.setText(""); break;
            case 3: sortIdx = (sortIdx + 1) % 3; sortBtn.setText(SORT_LABELS[sortIdx]); applyFilterAndSort(); break;
            case 4: if (hasAudioPerm()) loadLibrary(false); else requestPerms(); break;
            case 5: {
                if (svc == null || svc.currentTrack == null) return;
                long id = svc.currentTrack.id;
                for (int i = 0; i < visibleTracks.size(); i++) {
                    if (visibleTracks.get(i).id == id) { hideKb(); trackList.smoothScrollToPositionFromTop(i, trackList.getHeight() / 4); break; }
                }
                break;
            }
            case 6: if (svc != null) svc.toggleShuffle(); break;
            case 7: if (svc != null) { svc.setQueue(visibleTracks); svc.skipPrev(); } break;
            case 8: if (svc != null) { svc.setQueue(visibleTracks); svc.togglePlayPause(); } break;
            case 9: if (svc != null) { svc.setQueue(visibleTracks); svc.skipNext(); } break;
            case 10: try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/cutbypham/tiny-music/releases/latest"))); } catch (Throwable ignored) {} break;
            case 11: if (svc != null) svc.toggleLoopAll(); break;
            case 20: {
                int idx = (Integer) v.getTag();
                moodIdx = (idx == moodIdx && idx != 0) ? 0 : idx;
                renderMoodChips(); applyFilterAndSort();
                break;
            }
            case 21: {
                String tq = (String) v.getTag();
                boolean act = !query.trim().isEmpty() && query.trim().equalsIgnoreCase(tq);
                if (act) searchInput.setText("");
                else { savedTags = saveOrBumpTag(tq); searchInput.setText(tq); searchInput.setSelection(tq.length()); hideKb(); }
                break;
            }
        }
    }

    @Override public boolean onLongClick(View v) {
        if (v.getId() == 21) {
            String tq = (String) v.getTag();
            buzz(); savedTags = removeTag(tq); renderTags();
            Toast.makeText(this, "Removed: " + tq, Toast.LENGTH_SHORT).show();
            return true;
        }
        return false;
    }

    @Override public void onItemClick(AdapterView<?> parent, View v, int pos, long id) {
        buzz(); hideKb();
        if (svc != null) { svc.setQueue(visibleTracks); svc.playTrack(adapter.getItem(pos), true, 0); }
    }

    @Override public boolean onEditorAction(TextView v, int actionId, KeyEvent ev) {
        if (actionId == EditorInfo.IME_ACTION_SEARCH) { hideKb(); return true; }
        return false;
    }

    @Override protected void onResume() { super.onResume(); ui.post(ticker); }
    @Override protected void onPause() { ui.removeCallbacks(ticker); if (svc != null) svc.savePlaybackState(); super.onPause(); }
    @SuppressWarnings("deprecation")
    @Override public void onBackPressed() { if (!query.isEmpty()) { searchInput.setText(""); hideKb(); } else super.onBackPressed(); }
    @Override protected void onDestroy() {
        ui.removeCallbacks(ticker);
        if (bound) { if (svc != null) svc.listener = null; unbindService(conn); bound = false; }
        super.onDestroy();
    }

    @Override public void onPlaybackChanged(Track t, boolean playing, boolean shuf, boolean loop) {
        runOnUiThread(new Task(5, t, new boolean[]{playing, shuf, loop}, 0L, 0));
    }

    private void updatePlayerUi(Track t, boolean playing, boolean shuf, boolean loop) {
        playPauseBtn.kind = playing ? 1 : 0; playPauseBtn.invalidate();
        shuffleBtn.setBackground(bg(shuf ? C_ACTIVE : C_SURFACE, 12, shuf ? C_WHITE : C_LINE));
        shuffleBtn.color = shuf ? C_WHITE : C_MUTED; shuffleBtn.invalidate();
        loopBtn.setBackground(bg(loop ? C_ACTIVE : C_SURFACE, 12, loop ? C_WHITE : C_LINE));
        loopBtn.color = loop ? C_WHITE : C_MUTED; loopBtn.invalidate();
        if (t != null) {
            String art = t.cleanArtist();
            nowTitle.setText(t.cleanTitle());
            nowMeta.setText(art.isEmpty() ? t.folder : art + " · " + t.folder);
            int d = svc != null && svc.getDuration() > 0 ? svc.getDuration() : (int) t.durationMs;
            int p = svc != null ? svc.getDisplayPositionMs() : 0;
            elapsedText.setText(formatDur(p)); durationText.setText(formatDur(d));
            if (d > 0 && !userSeeking) seekBar.setProgress(Math.max(0, Math.min(1000, (int) ((p * 1000L) / d))));
            loadArt(this, t.id, t.uri, nowCover, 256);
            adapter.setActive(t.id);
        } else {
            nowTitle.setText("—"); nowMeta.setText(visibleTracks.isEmpty() ? "No tracks loaded" : "Tap a song or hit Play");
            elapsedText.setText("0:00"); durationText.setText("0:00"); seekBar.setProgress(0);
            loadArt(this, -1L, Uri.EMPTY, nowCover, 256);
        }
    }

    private void loadLibrary(boolean silent) {
        if (!silent) countLabel.setText("Scanning ~/Music...");
        new Thread(new Task(1, null, null, 0L, 0)).start();
    }

    private final class Task implements Runnable {
        final int mode, argI; final Object a, b; final long id;
        Task(int m, Object a, Object b, long id, int argI) { this.mode = m; this.a = a; this.b = b; this.id = id; this.argI = argI; }
        @SuppressWarnings("unchecked")
        @Override public void run() {
            if (mode == 1) { List<Track> s = scanMusic(); saveCache(s); runOnUiThread(new Task(2, s, null, 0L, 0)); }
            else if (mode == 2) { allTracks = (List<Track>) a; applyFilterAndSort(); }
            else if (mode == 3) {
                Bitmap bmp = getArtSync((Context) a, id, (Uri) b, argI);
                List<ImageView> done = inFlight.remove(id);
                if (bmp != null && done != null) artMain.post(new Task(4, done, bmp, id, 0));
            } else if (mode == 4) {
                List<ImageView> done = (List<ImageView>) a; Bitmap bmp = (Bitmap) b;
                synchronized (done) { for (ImageView v : done) if (Long.valueOf(id).equals(v.getTag())) applyArt(v, bmp); }
            } else if (mode == 5) {
                boolean[] fl = (boolean[]) b;
                updatePlayerUi((Track) a, fl[0], fl[1], fl[2]);
            }
        }
    }

    private void applyFilterAndSort() {
        List<Track> m = moodIdx == 0 ? allTracks : new ArrayList<>();
        if (moodIdx != 0) for (Track t : allTracks) if (MOOD_VALS[moodIdx].equalsIgnoreCase(t.mood)) m.add(t);
        List<Track> res;
        if (query.trim().isEmpty()) {
            res = new ArrayList<>(m);
            for (int i = 1; i < res.size(); i++) {
                Track cur = res.get(i); int j = i - 1;
                while (j >= 0) {
                    Track p = res.get(j);
                    int c = sortIdx == 0 ? Long.compare(cur.dateAddedSec, p.dateAddedSec)
                        : (sortIdx == 1 ? Long.compare(p.dateAddedSec, cur.dateAddedSec) : p.displayName.compareToIgnoreCase(cur.displayName));
                    if (c > 0) { res.set(j + 1, p); j--; } else break;
                }
                res.set(j + 1, cur);
            }
        } else res = fuzzyFilter(m, query);
        visibleTracks = res;
        if (svc != null) { svc.setQueue(res); svc.restoreLastTrack(allTracks); }
        adapter.submit(res, svc != null && svc.currentTrack != null ? svc.currentTrack.id : -1L, query);
        String noun = res.size() == 1 ? "track" : "tracks";
        String scope = !query.trim().isEmpty() && moodIdx != 0 ? MOOD_LABELS[moodIdx] + " · matches"
            : (!query.trim().isEmpty() ? "matches" : (moodIdx != 0 ? MOOD_LABELS[moodIdx] : "~/Music"));
        countLabel.setText(res.size() + " " + noun + " · " + scope);
        emptyView.setVisibility(res.isEmpty() ? View.VISIBLE : View.GONE);
        emptyView.setText(allTracks.isEmpty() ? "No audio files found in Music/"
            : (moodIdx != 0 && query.trim().isEmpty() ? "No " + MOOD_LABELS[moodIdx] + " tracks (tap Rescan if newly tagged)" : "No matching files"));
    }

    private void renderMoodChips() {
        moodBar.removeAllViews();
        for (int i = 0; i < MOOD_LABELS.length; i++) {
            final int idx = i; boolean act = i == moodIdx;
            TextView c = txt(MOOD_LABELS[i], 11.5f, act ? C_BLACK : C_MUTED, act);
            c.setSingleLine(true); c.setPadding(px(9), px(4), px(9), px(4));
            if (act) c.setBackground(bg(C_WHITE, 7, 0));
            c.setId(20); c.setTag(i); c.setOnClickListener(this);
            if (i > 0) c.setLayoutParams(llp(-2, -2, 0f, 2, 0, 0, 0));
            moodBar.addView(c);
        }
    }

    private void renderTags() {
        tagBar.removeAllViews();
        if (savedTags.isEmpty()) { tagDivider.setVisibility(View.GONE); tagBar.setVisibility(View.GONE); return; }
        tagDivider.setVisibility(View.VISIBLE); tagBar.setVisibility(View.VISIBLE);
        String activeKey = query.trim().toLowerCase(Locale.ROOT);
        for (int i = 0; i < savedTags.size(); i++) {
            final Tag tag = savedTags.get(i);
            final boolean act = !activeKey.isEmpty() && activeKey.equals(tag.q.toLowerCase(Locale.ROOT));
            TextView c = txt(tag.q, 12f, act ? C_BLACK : C_DIM, act);
            c.setSingleLine(true); c.setPadding(px(11), px(5), px(11), px(5));
            c.setBackground(bg(act ? C_WHITE : C_SURFACE, 10, act ? 0 : C_LINE));
            c.setId(21); c.setTag(tag.q); c.setOnClickListener(this); c.setOnLongClickListener(this);
            if (i > 0) c.setLayoutParams(llp(-2, -2, 0f, 6, 0, 0, 0));
            tagBar.addView(c);
        }
    }

    // --- Saved Search Tags ---
    private List<Tag> loadTags() {
        String raw = getSharedPreferences(PlaybackService.PREFS, MODE_PRIVATE).getString(KEY_TAGS, null);
        if (raw == null) return Collections.emptyList();
        try {
            JSONArray arr = new JSONArray(raw); List<Tag> out = new ArrayList<>(arr.length());
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i); if (o == null) continue;
                String q = o.optString("q", "").trim(); if (q.isEmpty()) continue;
                out.add(new Tag(q, Math.max(1, o.optInt("c", 1)), o.optLong("t", 0L)));
            }
            sortTags(out);
            return out;
        } catch (Throwable ignored) { return Collections.emptyList(); }
    }

    private List<Tag> saveOrBumpTag(String q) {
        String clean = q.trim(); if (clean.length() < 2) return loadTags();
        String key = clean.toLowerCase(Locale.ROOT); long now = System.currentTimeMillis();
        List<Tag> list = new ArrayList<>(loadTags()); boolean found = false;
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).q.toLowerCase(Locale.ROOT).equals(key)) { list.set(i, new Tag(clean, list.get(i).c + 1, now)); found = true; break; }
        }
        if (!found) list.add(new Tag(clean, 1, now));
        sortTags(list);
        if (list.size() > 25) list = list.subList(0, 25);
        persistTags(list); return list;
    }

    private static void sortTags(List<Tag> l) {
        for (int i = 1; i < l.size(); i++) {
            Tag cur = l.get(i); int j = i - 1;
            while (j >= 0) {
                Tag p = l.get(j);
                if (cur.c > p.c || (cur.c == p.c && cur.t > p.t)) { l.set(j + 1, p); j--; } else break;
            }
            l.set(j + 1, cur);
        }
    }

    private List<Tag> removeTag(String q) {
        String key = q.trim().toLowerCase(Locale.ROOT);
        List<Tag> out = new ArrayList<>();
        for (Tag t : loadTags()) if (!t.q.toLowerCase(Locale.ROOT).equals(key)) out.add(t);
        persistTags(out); return out;
    }

    private void persistTags(List<Tag> list) {
        JSONArray arr = new JSONArray();
        try { for (Tag t : list) arr.put(new JSONObject().put("q", t.q).put("c", t.c).put("t", t.t)); } catch (Throwable ignored) {}
        getSharedPreferences(PlaybackService.PREFS, MODE_PRIVATE).edit().putString(KEY_TAGS, arr.toString()).apply();
    }

    // --- MediaStore + Cache + ID3 Mood Scanner ---
    private List<Track> loadCache() {
        File f = new File(getFilesDir(), CACHE_FILE);
        if (!f.exists() || f.length() == 0L) return Collections.emptyList();
        try (BufferedReader br = new BufferedReader(new FileReader(f))) {
            List<Track> out = new ArrayList<>(256); String line;
            while ((line = br.readLine()) != null) {
                String[] p = line.split("\t", -1); if (p.length < 9) continue;
                try {
                    out.add(new Track(Long.parseLong(p[0]), Uri.parse(p[1]), p[2], p[3], p[4], p[5], p[6],
                        Long.parseLong(p[7]), Long.parseLong(p[8]), p.length >= 10 ? p[9] : ""));
                } catch (Throwable ignored) {}
            }
            return out;
        } catch (Throwable ignored) { return Collections.emptyList(); }
    }

    private void saveCache(List<Track> tracks) {
        try (BufferedWriter w = new BufferedWriter(new FileWriter(new File(getFilesDir(), CACHE_FILE)))) {
            for (Track t : tracks) {
                w.write(t.id + "\t" + cleanTab(t.uri.toString()) + "\t" + cleanTab(t.displayName) + "\t" + cleanTab(t.title) + "\t"
                    + cleanTab(t.artist) + "\t" + cleanTab(t.folder) + "\t" + cleanTab(t.path) + "\t" + t.dateAddedSec + "\t" + t.durationMs + "\t" + cleanTab(t.mood));
                w.newLine();
            }
        } catch (Throwable ignored) {}
    }

    private static String cleanTab(String s) { return s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' '); }

    @SuppressWarnings("deprecation")
    private List<Track> scanMusic() {
        List<Track> tracks = new ArrayList<>();
        Uri col = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;
        boolean qPlus = Build.VERSION.SDK_INT >= 29;
        String pathCol = qPlus ? MediaStore.Audio.Media.RELATIVE_PATH : MediaStore.Audio.Media.DATA;
        String[] proj = {MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DISPLAY_NAME, MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST, pathCol, MediaStore.Audio.Media.DATE_ADDED, MediaStore.Audio.Media.DATE_MODIFIED, MediaStore.Audio.Media.DURATION};
        String sel = qPlus ? MediaStore.Audio.Media.IS_PENDING + " = 0 AND (" + pathCol + " LIKE ? OR " + pathCol + " LIKE ?)" : pathCol + " LIKE ?";
        String[] args = qPlus ? new String[]{"Music/%", "music/%"} : new String[]{"%/Music/%"};
        try (Cursor c = getContentResolver().query(col, proj, sel, args, MediaStore.Audio.Media.DATE_ADDED + " DESC")) {
            if (c == null) return tracks;
            int idI = c.getColumnIndexOrThrow(proj[0]), nmI = c.getColumnIndexOrThrow(proj[1]), tiI = c.getColumnIndexOrThrow(proj[2]);
            int arI = c.getColumnIndexOrThrow(proj[3]), paI = c.getColumnIndexOrThrow(proj[4]), adI = c.getColumnIndexOrThrow(proj[5]);
            int moI = c.getColumnIndexOrThrow(proj[6]), duI = c.getColumnIndexOrThrow(proj[7]);
            while (c.moveToNext()) {
                String nm = c.getString(nmI); if (nm == null || !isAudio(nm)) continue;
                long id = c.getLong(idI), dur = c.getLong(duI), ad = c.getLong(adI);
                if (ad <= 0L) ad = c.getLong(moI);
                String rp = c.getString(paI); if (rp == null) rp = "";
                String ti = c.getString(tiI);
                if (ti == null || ti.trim().isEmpty()) { int d = nm.lastIndexOf('.'); ti = d > 0 ? nm.substring(0, d) : nm; }
                String ar = c.getString(arI); if (ar == null || "<unknown>".equals(ar)) ar = "";
                Uri u = ContentUris.withAppendedId(col, id);
                tracks.add(new Track(id, u, nm, ti, ar, extractFolder(rp), rp, ad, dur, readId3Mood(u, nm)));
            }
        } catch (Throwable ignored) {}
        return tracks;
    }

    private static boolean isAudio(String n) {
        int d = n.lastIndexOf('.'); if (d < 0) return false;
        String e = n.substring(d + 1).toLowerCase(Locale.ROOT);
        return "mp3".equals(e) || "flac".equals(e) || "m4a".equals(e) || "wav".equals(e) || "ogg".equals(e) || "opus".equals(e) || "aac".equals(e) || "wma".equals(e) || "alac".equals(e);
    }

    private static String extractFolder(String rp) {
        String n = rp.replace('\\', '/'); while (n.startsWith("/")) n = n.substring(1); while (n.endsWith("/")) n = n.substring(0, n.length() - 1);
        if (n.isEmpty()) return "Music";
        int idx = n.toLowerCase(Locale.ROOT).indexOf("music/");
        String after = idx >= 0 ? n.substring(idx + 6) : n;
        String cl = after.contains(".") ? new File(after).getParent() : after;
        if (cl == null) cl = "";
        while (cl.startsWith("/")) cl = cl.substring(1); while (cl.endsWith("/")) cl = cl.substring(0, cl.length() - 1);
        return cl.isEmpty() ? "Music" : cl;
    }

    private String readId3Mood(Uri uri, String name) {
        if (!name.toLowerCase(Locale.ROOT).endsWith(".mp3")) return "";
        try (InputStream is = getContentResolver().openInputStream(uri)) {
            if (is == null) return "";
            byte[] h = new byte[10];
            if (readFully(is, h, 10) < 10 || h[0] != 'I' || h[1] != 'D' || h[2] != '3') return "";
            int ver = h[3] & 0xFF; if (ver != 3 && ver != 4) return "";
            int rem = ((h[6] & 0x7F) << 21) | ((h[7] & 0x7F) << 14) | ((h[8] & 0x7F) << 7) | (h[9] & 0x7F);
            byte[] fh = new byte[10]; String fb = "";
            while (rem >= 10) {
                if (readFully(is, fh, 10) < 10) break; rem -= 10;
                String id = new String(fh, 0, 4, StandardCharsets.ISO_8859_1);
                if (id.charAt(0) == 0) break;
                int fsz = ver == 4 ? (((fh[4] & 0x7F) << 21) | ((fh[5] & 0x7F) << 14) | ((fh[6] & 0x7F) << 7) | (fh[7] & 0x7F))
                    : (((fh[4] & 0xFF) << 24) | ((fh[5] & 0xFF) << 16) | ((fh[6] & 0xFF) << 8) | (fh[7] & 0xFF));
                if (fsz <= 0 || fsz > rem) break;
                if ("TMOO".equals(id) || "TIT1".equals(id) || ("TXXX".equals(id) && fsz <= 128)) {
                    byte[] data = new byte[fsz]; int rd = readFully(is, data, fsz); rem -= fsz;
                    if (rd >= 2) {
                        if ("TXXX".equals(id)) {
                            String[] kv = parseTxxx(data, rd);
                            if (kv != null) {
                                String v = normMood(kv[1]);
                                if ("mood".equalsIgnoreCase(kv[0]) && !v.isEmpty()) return v;
                                if ("grouping".equalsIgnoreCase(kv[0]) && !v.isEmpty() && fb.isEmpty()) fb = v;
                            }
                        } else {
                            String v = normMood(decodeId3(data, 1, rd - 1, data[0] & 0xFF));
                            if ("TMOO".equals(id) && !v.isEmpty()) return v;
                            if ("TIT1".equals(id) && !v.isEmpty() && fb.isEmpty()) fb = v;
                        }
                    }
                } else { skipFully(is, fsz); rem -= fsz; }
            }
            return fb;
        } catch (Throwable ignored) { return ""; }
    }

    private static int readFully(InputStream is, byte[] b, int len) throws Exception {
        int t = 0; while (t < len) { int n = is.read(b, t, len - t); if (n <= 0) break; t += n; } return t;
    }

    private static void skipFully(InputStream is, long n) throws Exception {
        while (n > 0) { long s = is.skip(n); if (s > 0) n -= s; else { if (is.read() == -1) break; n--; } }
    }

    private static String decodeId3(byte[] d, int off, int len, int enc) {
        if (len <= 0) return "";
        Charset cs = enc == 1 ? StandardCharsets.UTF_16 : (enc == 2 ? StandardCharsets.UTF_16BE : (enc == 3 ? StandardCharsets.UTF_8 : StandardCharsets.ISO_8859_1));
        return new String(d, off, len, cs).replace("\0", "").trim();
    }

    private static String[] parseTxxx(byte[] d, int len) {
        int enc = d[0] & 0xFF; boolean wide = enc == 1 || enc == 2; int sep = -1;
        for (int i = 1; i < len; i += (wide ? 2 : 1)) {
            if (wide ? (i + 1 < len && d[i] == 0 && d[i + 1] == 0) : d[i] == 0) { sep = i; break; }
        }
        if (sep < 0) return null;
        int vs = sep + (wide ? 2 : 1);
        return new String[]{decodeId3(d, 1, sep - 1, enc), decodeId3(d, vs, len - vs, enc)};
    }

    private static String normMood(String s) {
        String l = s.trim().toLowerCase(Locale.ROOT);
        return "high".equals(l) ? "High" : (("mid".equals(l) || "medium".equals(l)) ? "Mid" : ("low".equals(l) ? "Low" : ""));
    }

    // --- FuzzySearch (Vietnamese NFD folding + Levenshtein + highlight spans) ---
    static String fold(String s) {
        return MARKS_RE.matcher(Normalizer.normalize(s.toLowerCase(Locale.ROOT).replace('đ', 'd'), Normalizer.Form.NFD)).replaceAll("");
    }

    private static List<Track> fuzzyFilter(List<Track> tracks, String qRaw) {
        String q = fold(qRaw.trim()); if (q.isEmpty()) return tracks;
        String[] qt = SPACE_RE.split(q); if (qt.length == 0) return tracks;
        List<Track> out = new ArrayList<>(); List<Integer> scores = new ArrayList<>();
        for (Track t : tracks) {
            int sc = scoreTrack(t, q, qt);
            if (sc > 0) { out.add(t); scores.add(sc); }
        }
        for (int i = 1; i < out.size(); i++) {
            Track ct = out.get(i); int cs = scores.get(i), j = i - 1;
            while (j >= 0 && scores.get(j) < cs) { out.set(j + 1, out.get(j)); scores.set(j + 1, scores.get(j)); j--; }
            out.set(j + 1, ct); scores.set(j + 1, cs);
        }
        return out;
    }

    private static int scoreTrack(Track t, String fullQ, String[] qt) {
        String ff = fold(t.cleanTitle() + " " + t.folder); if (ff.contains(fullQ)) return 200;
        String af = fold(t.cleanArtist()); if (af.contains(fullQ)) return 185;
        String all = fold(t.cleanTitle() + " " + t.cleanArtist() + " " + t.folder); if (all.contains(fullQ)) return 175;
        String[] toks = SPLIT_RE.split(all);
        float simSum = 0f; int edits = 0; int[] mIdx = new int[qt.length];
        for (int qi = 0; qi < qt.length; qi++) {
            String q = qt[qi]; float bs = 0f; int be = 99, bi = -1, md = maxDist(q.length());
            for (int ti = 0; ti < toks.length; ti++) {
                String tt = toks[ti]; if (tt.isEmpty()) continue;
                if (tt.equals(q)) { bs = 1f; be = 0; bi = ti; break; }
                if (q.length() >= 2 && tt.contains(q) && 0.96f > bs) { bs = 0.96f; be = 0; bi = ti; continue; }
                if (md == 0 || Math.abs(q.length() - tt.length()) > md) continue;
                int d = lev(q, tt);
                if (d <= md) { float s = 1f - d / (float) Math.max(q.length(), tt.length()); if (s > bs) { bs = s; be = d; bi = ti; } }
            }
            if (bi < 0 || bs < 0.72f) return 0;
            simSum += bs; edits += be; mIdx[qi] = bi;
        }
        float avg = simSum / qt.length;
        if (avg < 0.78f || (qt.length >= 2 && edits >= qt.length)) return 0;
        int sc = (int) (avg * 120f);
        if (qt.length >= 2) {
            int ord = 0, cls = 0;
            for (int k = 0; k < mIdx.length - 1; k++) if (mIdx[k + 1] > mIdx[k]) { ord++; if (mIdx[k + 1] - mIdx[k] == 1) cls++; }
            sc += ord * 12 + cls * 18;
            if (edits > 0 && ord == 0) return 0;
        }
        return sc;
    }

    private static int maxDist(int l) { return l <= 3 ? 0 : (l <= 5 ? 1 : (l <= 8 ? 2 : 3)); }

    private static int lev(String a, String b) {
        int m = a.length(), n = b.length();
        int[] dp = new int[m + 1]; for (int i = 0; i <= m; i++) dp[i] = i;
        for (int j = 1; j <= n; j++) {
            int prev = dp[0]; dp[0] = j; char bj = b.charAt(j - 1);
            for (int i = 1; i <= m; i++) {
                int tmp = dp[i]; dp[i] = Math.min(Math.min(dp[i] + 1, dp[i - 1] + 1), prev + (a.charAt(i - 1) == bj ? 0 : 1)); prev = tmp;
            }
        }
        return dp[m];
    }

    static CharSequence highlight(String orig, String qRaw) {
        String qt = qRaw.trim(); if (qt.isEmpty() || orig.isEmpty()) return orig;
        StringBuilder sb = new StringBuilder(orig.length()); int[] map = new int[orig.length() * 2]; int ol = 0;
        for (int i = 0; i < orig.length(); i++) {
            char lo = Character.toLowerCase(orig.charAt(i)); if (lo == 'đ') lo = 'd';
            String n = Normalizer.normalize(String.valueOf(lo), Normalizer.Form.NFD);
            for (int j = 0; j < n.length(); j++) {
                char c = n.charAt(j);
                if (Character.getType(c) != Character.NON_SPACING_MARK && ol < map.length) { map[ol++] = i; sb.append(c); }
            }
        }
        String ft = sb.toString(), fq = fold(qt); if (ft.isEmpty() || fq.isEmpty()) return orig;
        SpannableString sp = new SpannableString(orig);
        int ex = ft.indexOf(fq);
        if (ex >= 0) {
            int s = map[ex], e = map[Math.min(ol - 1, ex + fq.length() - 1)] + 1;
            if (e > s) { sp.setSpan(new ForegroundColorSpan(C_HL), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE); sp.setSpan(new StyleSpan(Typeface.BOLD), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE); }
            return sp;
        }
        for (String tok : SPACE_RE.split(fq)) {
            int idx = ft.indexOf(tok);
            if (idx >= 0) {
                int s = map[idx], e = map[Math.min(ol - 1, idx + tok.length() - 1)] + 1;
                if (e > s) { sp.setSpan(new ForegroundColorSpan(C_HL), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE); sp.setSpan(new StyleSpan(Typeface.BOLD), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE); }
            }
        }
        return sp;
    }

    // --- Cover Art Loader ---
    private void loadArt(Context ctx, long id, Uri uri, ImageView iv, int targetPx) {
        iv.setTag(id);
        if (id <= 0L || noArt.contains(id)) { applyPlaceholder(iv); return; }
        Bitmap cached = artCache.get(id);
        if (cached != null && !cached.isRecycled()) { applyArt(iv, cached); return; }
        applyPlaceholder(iv);
        synchronized (inFlight) {
            List<ImageView> w = inFlight.get(id);
            if (w != null) { synchronized (w) { w.add(iv); } return; }
            List<ImageView> nw = new ArrayList<>(); nw.add(iv); inFlight.put(id, nw);
        }
        new Thread(new Task(3, ctx.getApplicationContext(), uri, id, targetPx)).start();
    }

    static Bitmap getArtSync(Context ctx, long id, Uri uri, int targetPx) {
        if (id <= 0L || noArt.contains(id)) return null;
        Bitmap c = artCache.get(id); if (c != null && !c.isRecycled()) return c;
        File dir = new File(ctx.getCacheDir(), "covers"); if (!dir.exists()) dir.mkdirs();
        File f = new File(dir, id + ".jpg");
        Bitmap b = null;
        if (f.exists() && f.length() > 0L) {
            BitmapFactory.Options o = new BitmapFactory.Options(); o.inPreferredConfig = Bitmap.Config.RGB_565;
            try { b = BitmapFactory.decodeFile(f.getAbsolutePath(), o); } catch (Throwable ignored) {}
        }
        if (b == null) {
            MediaMetadataRetriever mmr = new MediaMetadataRetriever();
            try {
                mmr.setDataSource(ctx, uri); byte[] raw = mmr.getEmbeddedPicture();
                if (raw != null) {
                    BitmapFactory.Options bo = new BitmapFactory.Options(); bo.inJustDecodeBounds = true;
                    BitmapFactory.decodeByteArray(raw, 0, raw.length, bo);
                    int s = 1, mx = Math.max(bo.outWidth, bo.outHeight); while (mx / s > targetPx * 2) s *= 2;
                    BitmapFactory.Options o = new BitmapFactory.Options(); o.inSampleSize = s; o.inPreferredConfig = Bitmap.Config.RGB_565;
                    Bitmap dec = BitmapFactory.decodeByteArray(raw, 0, raw.length, o);
                    if (dec != null) {
                        int lg = Math.max(dec.getWidth(), dec.getHeight());
                        if (lg > targetPx) {
                            float sc = targetPx / (float) lg;
                            b = Bitmap.createScaledBitmap(dec, Math.max(1, (int) (dec.getWidth() * sc)), Math.max(1, (int) (dec.getHeight() * sc)), true);
                            if (b != dec) dec.recycle();
                        } else b = dec;
                        try (FileOutputStream fos = new FileOutputStream(f)) { b.compress(Bitmap.CompressFormat.JPEG, 82, fos); } catch (Throwable ignored) {}
                    }
                }
            } catch (Throwable ignored) {}
            finally { try { mmr.release(); } catch (Throwable ignored) {} }
        }
        if (b == null) noArt.add(id); else artCache.put(id, b);
        return b;
    }

    private static void applyArt(ImageView v, Bitmap b) { v.setPadding(0, 0, 0, 0); v.setScaleType(ImageView.ScaleType.CENTER_CROP); v.setImageBitmap(b); }
    private static void applyPlaceholder(ImageView v) { v.setImageDrawable(null); }

    // --- Adapter ---
    private final class TrackAdapter extends BaseAdapter {
        private final Context ctx; private List<Track> items = Collections.emptyList(); private long activeId = -1L; private String hq = "";
        TrackAdapter(Context c) { ctx = c; }
        void submit(List<Track> l, long id, String q) { items = l; activeId = id; hq = q.trim(); notifyDataSetChanged(); }
        void setActive(long id) { if (activeId != id) { activeId = id; notifyDataSetChanged(); } }
        @Override public int getCount() { return items.size(); }
        @Override public Track getItem(int p) { return items.get(p); }
        @Override public long getItemId(int p) { return items.get(p).id; }
        @Override public View getView(int pos, View cv, ViewGroup parent) {
            LinearLayout root; ImageView cov; TextView ti, su, du;
            if (cv == null) {
                root = hrow(C_BLACK, 12, 8);
                cov = new ImageView(ctx); cov.setBackground(bg(C_ACTIVE, 7, 0)); cov.setClipToOutline(true);
                cov.setLayoutParams(llp(px(42), px(42), 0f, 0, 0, 10, 0)); root.addView(cov);
                LinearLayout mid = vcol(0, 0, 0); mid.setLayoutParams(llp(0, -2, 1f, 0, 0, 8, 0));
                ti = txt("", 14f, C_DIM, false); su = txt("", 11.5f, C_MUTED, false);
                mid.addView(ti); mid.addView(su); root.addView(mid);
                du = txt("", 11.5f, C_MUTED, false); root.addView(du);
                root.setTag(new Object[]{cov, ti, su, du});
            } else {
                root = (LinearLayout) cv; Object[] h = (Object[]) root.getTag();
                cov = (ImageView) h[0]; ti = (TextView) h[1]; su = (TextView) h[2]; du = (TextView) h[3];
            }
            Track t = items.get(pos); boolean act = t.id == activeId;
            root.setBackgroundColor(act ? C_ACTIVE : C_BLACK);
            ti.setText(highlight(act ? "▸ " + t.cleanTitle() : t.cleanTitle(), hq));
            ti.setTextColor(act ? C_WHITE : C_DIM); ti.setTypeface(act ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            String a = t.cleanArtist();
            su.setText(highlight(a.isEmpty() ? t.folder + " · " + t.shortDate() : a + " · " + t.folder + " · " + t.shortDate(), hq));
            du.setText(t.fmtDur());
            loadArt(ctx, t.id, t.uri, cov, 96);
            return root;
        }
    }

    // --- Helpers ---
    private static boolean hasCjk(String s) {
        for (int i = 0; i < s.length(); i++) {
            int c = s.charAt(i);
            if ((c >= 0x4E00 && c <= 0x9FFF) || (c >= 0x3400 && c <= 0x4DBF) || (c >= 0x3000 && c <= 0x303F) || (c >= 0xFF00 && c <= 0xFFEF) || c == 0xFFFD) return true;
        }
        return false;
    }
    private static boolean isMojibake(String m, String f) { return hasCjk(m) && !hasCjk(f); }
    private static String formatDate(long s) { if (s <= 0L) return "—"; synchronized (DATE_FMT) { return DATE_FMT.format(new Date(s * 1000L)); } }
    static String formatDur(long ms) { long ts = Math.max(0L, ms / 1000L); long s = ts % 60L; return (ts / 60L) + ":" + (s < 10 ? "0" + s : s); }

    private void buzz() { try { Vibrator v = (Vibrator) getSystemService(VIBRATOR_SERVICE); if (v != null) v.vibrate(VibrationEffect.createOneShot(45L, VibrationEffect.DEFAULT_AMPLITUDE)); } catch (Throwable ignored) {} }
    private void hideKb() { try { InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE); imm.hideSoftInputFromWindow(searchInput.getWindowToken(), 0); searchInput.clearFocus(); } catch (Throwable ignored) {} }
    private boolean hasAudioPerm() { return checkSelfPermission(Build.VERSION.SDK_INT >= 33 ? Manifest.permission.READ_MEDIA_AUDIO : Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED; }
    private void requestPerms() {
        List<String> ps = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 33) { ps.add(Manifest.permission.READ_MEDIA_AUDIO); if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) ps.add(Manifest.permission.POST_NOTIFICATIONS); }
        else ps.add(Manifest.permission.READ_EXTERNAL_STORAGE);
        requestPermissions(ps.toArray(new String[0]), REQ_PERMS);
    }
    @Override public void onRequestPermissionsResult(int rc, String[] ps, int[] gr) {
        super.onRequestPermissionsResult(rc, ps, gr);
        if (rc == REQ_PERMS) { if (hasAudioPerm()) loadLibrary(false); else { countLabel.setText("Storage permission needed"); emptyView.setVisibility(View.VISIBLE); emptyView.setText("Allow audio access and tap Rescan"); } }
    }

    private LinearLayout vcol(int bgc, int ph, int pv) { LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.VERTICAL); if (bgc != 0) l.setBackgroundColor(bgc); if (ph != 0 || pv != 0) l.setPadding(px(ph), px(pv), px(ph), px(pv)); return l; }
    private LinearLayout hrow(int bgc, int ph, int pv) { LinearLayout l = new LinearLayout(this); l.setGravity(Gravity.CENTER_VERTICAL); if (bgc != 0) l.setBackgroundColor(bgc); if (ph != 0 || pv != 0) l.setPadding(px(ph), px(pv), px(ph), px(pv)); return l; }
    private TextView txt(String s, float sp, int c, boolean bold) { TextView t = new TextView(this); t.setText(s); t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp); t.setTextColor(c); if (bold) t.setTypeface(Typeface.DEFAULT_BOLD); t.setMaxLines(1); t.setEllipsize(TextUtils.TruncateAt.END); return t; }
    private TextView chip(String s, float sp, int c, int bgc, int rad, int ph, int pv, int id) { TextView t = txt(s, sp, c, true); t.setBackground(bg(bgc, rad, 0)); t.setPadding(px(ph), px(pv), px(ph), px(pv)); t.setId(id); t.setOnClickListener(this); return t; }
    private GlyphView gBtn(int kind, int fg, int bgc, int st, int w, int h, int rad, int id) {
        GlyphView g = new GlyphView(this, kind, fg);
        g.setBackground(bg(bgc, rad, st));
        g.setLayoutParams(llp(px(w), px(h), 0f, 5, 0, 5, 0));
        g.setId(id); g.setOnClickListener(this);
        return g;
    }

    /** Crisp geometric vector transport icons (no emoji font rendering quirks). */
    private final class GlyphView extends View {
        int kind, color;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        GlyphView(Context c, int k, int col) { super(c); kind = k; color = col; }
        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), cx = w * 0.5f, cy = h * 0.5f, s = Math.min(w, h) * 0.22f;
            p.setColor(color);
            if (kind == 0) { // Play triangle
                p.setStyle(Paint.Style.FILL); path.reset();
                path.moveTo(cx - s * 0.65f, cy - s); path.lineTo(cx + s * 0.95f, cy); path.lineTo(cx - s * 0.65f, cy + s); path.close();
                c.drawPath(path, p);
            } else if (kind == 1) { // Pause bars
                p.setStyle(Paint.Style.FILL);
                float bw = s * 0.42f, g = s * 0.28f;
                c.drawRoundRect(cx - g - bw, cy - s * 0.92f, cx - g, cy + s * 0.92f, 3f, 3f, p);
                c.drawRoundRect(cx + g, cy - s * 0.92f, cx + g + bw, cy + s * 0.92f, 3f, 3f, p);
            } else if (kind == 2) { // Prev (bar + left triangle)
                p.setStyle(Paint.Style.FILL);
                c.drawRoundRect(cx - s * 0.92f, cy - s * 0.85f, cx - s * 0.58f, cy + s * 0.85f, 2f, 2f, p);
                path.reset(); path.moveTo(cx + s * 0.85f, cy - s * 0.85f); path.lineTo(cx - s * 0.42f, cy); path.lineTo(cx + s * 0.85f, cy + s * 0.85f); path.close();
                c.drawPath(path, p);
            } else if (kind == 3) { // Next (right triangle + bar)
                p.setStyle(Paint.Style.FILL);
                path.reset(); path.moveTo(cx - s * 0.85f, cy - s * 0.85f); path.lineTo(cx + s * 0.42f, cy); path.lineTo(cx - s * 0.85f, cy + s * 0.85f); path.close();
                c.drawPath(path, p);
                c.drawRoundRect(cx + s * 0.58f, cy - s * 0.85f, cx + s * 0.92f, cy + s * 0.85f, 2f, 2f, p);
            } else if (kind == 4) { // Shuffle arrows
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(s * 0.24f); p.setStrokeCap(Paint.Cap.ROUND); p.setStrokeJoin(Paint.Join.ROUND);
                path.reset();
                path.moveTo(cx - s * 0.95f, cy + s * 0.55f); path.lineTo(cx - s * 0.35f, cy + s * 0.55f); path.lineTo(cx + s * 0.35f, cy - s * 0.55f); path.lineTo(cx + s * 0.88f, cy - s * 0.55f);
                path.moveTo(cx + s * 0.55f, cy - s * 0.88f); path.lineTo(cx + s * 0.92f, cy - s * 0.55f); path.lineTo(cx + s * 0.55f, cy - s * 0.22f);
                path.moveTo(cx - s * 0.95f, cy - s * 0.55f); path.lineTo(cx - s * 0.35f, cy - s * 0.55f); path.lineTo(cx + s * 0.35f, cy + s * 0.55f); path.lineTo(cx + s * 0.88f, cy + s * 0.55f);
                path.moveTo(cx + s * 0.55f, cy + s * 0.22f); path.lineTo(cx + s * 0.92f, cy + s * 0.55f); path.lineTo(cx + s * 0.55f, cy + s * 0.88f);
                c.drawPath(path, p);
            } else { // Loop arrows
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(s * 0.24f); p.setStrokeCap(Paint.Cap.ROUND); p.setStrokeJoin(Paint.Join.ROUND);
                path.reset();
                path.moveTo(cx - s * 0.85f, cy - s * 0.1f); path.lineTo(cx - s * 0.85f, cy - s * 0.52f); path.lineTo(cx + s * 0.85f, cy - s * 0.52f);
                path.moveTo(cx + s * 0.52f, cy - s * 0.85f); path.lineTo(cx + s * 0.88f, cy - s * 0.52f); path.lineTo(cx + s * 0.52f, cy - s * 0.19f);
                path.moveTo(cx + s * 0.85f, cy + s * 0.1f); path.lineTo(cx + s * 0.85f, cy + s * 0.52f); path.lineTo(cx - s * 0.85f, cy + s * 0.52f);
                path.moveTo(cx - s * 0.52f, cy + s * 0.19f); path.lineTo(cx - s * 0.88f, cy + s * 0.52f); path.lineTo(cx - s * 0.52f, cy + s * 0.85f);
                c.drawPath(path, p);
            }
        }
    }
    private GradientDrawable bg(int c, int r, int st) { GradientDrawable d = new GradientDrawable(); d.setColor(c); d.setCornerRadius(r * dp); if (st != 0) d.setStroke(Math.max(1, px(1)), st); return d; }
    private LinearLayout.LayoutParams llp(int w, int h, float wt, int lm, int tm, int rm, int bm) { LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, h, wt); lp.setMargins(px(lm), px(tm), px(rm), px(bm)); return lp; }
    private int px(int v) { return (int) (v * dp); }
}
