<div align="center">
  <img src="docs/icon.svg" width="84" height="84" alt="tiny-photos icon" />
  <h1>tiny-photos</h1>
  <p><b>A tiny, high-performance, local-first photo &amp; video gallery for Android.</b></p>
  <blockquote><b>367 KB.</b> The gallery app is smaller than one photo inside it. #1 smallest FOSS gallery (~4x smaller than A Photo Manager).</blockquote>
</div>

## Screenshot

<p align="center">
  <img src="assets/demo.jpg" alt="tiny-photos demo" width="280" />
</p>

## Why I built this

I switched to **Syncthing** to mirror photos and videos directly between my Android phone and my PC (two-way **Send & Receive**, with **Trash Can** versioning on the PC as a 30-day safety net). After ditching Google Photos, I just wanted a **tiny, instant, pure OLED black** local gallery that plays nicely with Syncthing:

- Sorts by real shot/file date (`DATE_TAKEN` -> `File.lastModified()`) so synced files don't all pile under *Today*.
- Moves deleted items straight to `/sdcard/DCIM/.tiny_trash/` (auto-cleaned after 7 days and ignored by Syncthing via `.stignore`) for fast offline deletes that are still recoverable.
- Zero cloud, zero accounts, zero bloat: pure Kotlin + Views in **~366 KB**.
  *(Zero AI trying to make a "Memories" slideshow of your screenshots of error logs.)*

## Download

Grab the latest `.apk` from [GitHub Releases](https://github.com/cutbypham/tiny-photos/releases/latest) (Android 10+).

## Features (`v0.2.3`)

- **River-flow layout:** pure OLED black (`#000000`) deterministic masonry grid with natural aspect ratios, **Google Photos-style date headers** (`Today`, `Yesterday`, weekday, date), and one-tap select-all-day check circles.
- **Two-finger pinch columns:** pinch in/out on the grid to switch between **`1`-`5` columns** with haptic feedback and a fade-out pill.
- **Instant fuzzy search:** inline search bar supporting exact extension filters (`.mp4`, `.gif`, `.png`, `.jpg`), filename fuzzy match, folder, date, and `video`/`photo`.
- **Smart folder pills:** subfolder filter row (`Screenshots`, `OpenCamera`, etc.) ranked automatically by **most used** (`All` covers root `DCIM/` + all subfolders).
- **Hold-and-drag multi-select:** range selection with auto-scroll, select all, share, and bulk trash.
- **Zoomable inline video & GIF player:**
  - Videos play inline via **`TextureView` + `MediaPlayer`** with smooth `1×`-`4×` pinch zoom, double-tap zoom, tap-frame play/pause, seek bar, and mute.
  - Animated **`.gif`** support via built-in `ImageDecoder` + `AnimatedImageDrawable`.
- **Gestures & fast reload:** short `52dp` swipe-down-to-close, swipe-up details & actions sheet (`Draw`, `Share`, `Delete`), haptic scrollbar date scrubbing, and reload on resume with `100ms` observer debounce.
- **Screenshot note drawing:** `Pen`, `Arrow`, and `Rect` tools, 5 colors, `S`/`M`/`L` brush size, **Undo**, **Clear**, direct **Share** (zero file clutter), and **Save**.
- **Built-in Trash & Restore:** 7-day auto-cleaning `/sdcard/DCIM/.tiny_trash/` (ignored by Syncthing via `.stignore`) with full-screen preview, restore to original folder, multi-select restore/delete, and `Empty`.

## Build

Requires JDK 17, Gradle 8.10+, and Android SDK 35.

```bash
gradle assembleRelease
adb install -r app/build/outputs/apk/release/app-release.apk
```

## License

[MIT](LICENSE)
