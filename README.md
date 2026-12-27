# tiny-photos

A tiny, high-performance, local-first photo gallery for Android.

**Release APK size:** ~252 KB (R8 minified, pure Kotlin + Views, only `androidx.recyclerview`).

## Features

- **River-flow layout:** vertical masonry grid (`StaggeredGridLayoutManager`) preserving natural aspect ratios, toggleable `2` / `3` / `4` columns.
- **Fast local loading:** `MediaStore` query on a background thread + `ContentResolver.loadThumbnail` + in-memory `LruCache` with scroll cancellation.
- **Zero-bloat viewer:** horizontal swipe paging (`PagerSnapHelper`), pinch & double-tap zoom, share, delete (`MediaStore.createDeleteRequest`), and hand-off to the system video player.
- **Pure dark, edge-to-edge UI:** no accounts, no cloud, no telemetry.

## Build

Requires JDK 17, Gradle 8.10+, and Android SDK 35.

```bash
gradle assembleRelease
adb install -r app/build/outputs/apk/release/app-release.apk
```

## License

[MIT](LICENSE)
