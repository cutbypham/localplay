# localplay

Tiny pure-black OLED single-screen Android music player for local files in `~/Music`.

<p align="center">
  <img src="docs/screenshot.png" width="240" alt="localplay app screenshot" />
</p>

## Features
- **Tiny footprint:** pure Kotlin + native Android Views + `MediaPlayer` (~65 KB R8 release APK, zero Compose/ExoPlayer/Glide/AndroidX)
- **Pure black `#000000` OLED UI:** single screen with song list + bottom player deck
- **Fuzzy search:** accent-insensitive (handles Vietnamese `đ/Đ` and diacritics) & typo-tolerant filename/folder search; shuffle plays from current search matches
- **Sort:** `Date ↓` (default), `Date ↑`, `A–Z`
- **Defaults:** Shuffle ON + Loop All ON
- **Fast cold start:** instant `tracks_cache.tsv` load + background `MediaStore` refresh
- **Cover art cache:** byte-sized RAM LRU + persistent disk thumbnail cache
- **Update check:** checks GitHub Releases (`cutbypham/localplay`) every 6 hours and posts a notification when a newer version is published

## Release
Push a version tag (`v*`) to trigger `.github/workflows/release.yml`, which builds `app-release.apk` and publishes a GitHub Release automatically.

## License
MIT
