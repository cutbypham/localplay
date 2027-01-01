<div align="center">
  <img src="docs/icon.svg" width="84" height="84" alt="tiny-music icon" />
  <h1>tiny-music</h1>
  <p><b>Tiny pure-black OLED single-screen Android music player for local files in <code>~/Music</code>.</b></p>
  <blockquote><b>26.26 KB</b> (pure Java, zero Kotlin). Smaller than one second of the MP3 it plays. Full UI, album covers, fuzzy search, mood tags, and custom vector controls.</blockquote>
</div>

## Screenshot

<p align="center">
  <img src="docs/screenshot-v2.png" width="240" alt="tiny-music app screenshot" />
</p>

## Why tiny-music? (`v0.6.8`)

- **Tiny footprint:** pure Java (`MainActivity.java`, `PlaybackService.java`) + native Android Views + `MediaPlayer` (**26.26 KB** R8 release APK, zero Compose, zero ExoPlayer, zero Glide, zero AndroidX).
  *(It doesn't stream the cloud, it just plays your MP3s like it's 2009 and your battery actually lasts.)*
- **Pure Floating OLED deck:** `#000000` single screen with song list, left-aligned now-playing cover thumbnail, monochrome seekbar, and custom vector playback controls.
- **Fuzzy search:** accent-insensitive (handles Vietnamese `đ/Đ` and diacritics) & typo-tolerant filename/folder search; shuffle plays from current search matches.
- **Sort & defaults:** `Date ↓` (default), `Date ↑`, `A-Z`, with Shuffle ON + Loop All ON.
- **Mood filter (`All` / `High` / `Mid` / `Low`):** reads ID3v2.3 / v2.4 mood tags in a compact single-row segmented bar beside saved search tags; combines with search, sort, and shuffle.
- **Fast cold start:** instant `tracks_cache.tsv` load + background `MediaStore` refresh + byte-sized RAM/disk cover art cache.
- **Update check:** checks GitHub Releases (`cutbypham/tiny-music`) every 6 hours and posts a notification when a newer version is published.

## Mood Filtering (`High` / `Mid` / `Low`)

`tiny-music` reads mood tags directly from your MP3 files without moving them into separate folders.

- **Supported ID3v2.3 / v2.4 tags:** `TMOO`, `TIT1` (grouping), `TXXX:mood`, or `TXXX:grouping`
- **Accepted values (case-insensitive):** `High`, `Mid` (or `Medium`), `Low`
  - `High`: energetic, hype, workout, driving tracks
  - `Mid`: groovy, casual, mid-tempo tracks
  - `Low`: chill, sad, dreamy, slow ballad / piano tracks

**Tag an MP3 losslessly with `ffmpeg`:**
```sh
ffmpeg -i "song.mp3" -map 0 -c copy -id3v2_version 3 -metadata mood=High -metadata grouping=High "song_tagged.mp3"
```

After adding or updating tags on your phone, tap **Rescan** inside `tiny-music` to refresh the cache. Tapping an active mood chip (`High` / `Mid` / `Low`) switches back to `All`.

### Automated workflow (Windows)
1. **Download:** a daily 3:00 AM Task Scheduler job runs `yt-dlp` (`--download-archive archive.txt`, MP3 + cover art + `--sponsorblock-remove music_offtopic`).
2. **Clean & trim:** `ffmpeg` losslessly trims leading/trailing silence (`-45 dB`, `-c:a copy`) and wipes YouTube junk tags (`description`, `synopsis`, `purl`, `comment`).
3. **Tag mood & metadata:** local **Ollama** (`qwen2.5vl:7b`) uses the title, artist, short description, and `LUFS` loudness to polish `title` / `artist` / `genre` and write `mood` + `grouping` (`High` / `Mid` / `Low`) into ID3v2.3 tags.
4. **Sync:** **Syncthing** syncs the music folder directly to `~/Music` on Android.

## Release

Push a version tag (`v*`) to trigger `.github/workflows/release.yml`, which builds `app-release.apk` and publishes a GitHub Release automatically.

## License

MIT
