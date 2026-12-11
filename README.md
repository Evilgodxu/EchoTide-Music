<div align="center">

<img src="docs/design/app-icon/mipmap-xxxhdpi/ic_launcher.webp" width="96" alt="Echo Tide" />

# Echo Tide · 忆潮音乐

**Immersive listening, faithful to the original sound**

**English** | [简体中文](README.zh-CN.md)

![License](https://img.shields.io/badge/license-AGPL--3.0-blue)
![Platform](https://img.shields.io/badge/platform-Android-brightgreen)
![Version](https://img.shields.io/badge/version-6.7.1-informational)
![Kotlin](https://img.shields.io/badge/Kotlin-2.5.0-purple)
![AGP](https://img.shields.io/badge/AGP-9.5.3-blue)
![Gradle](https://img.shields.io/badge/Gradle-9.9.4-blue)
![Compose BOM](https://img.shields.io/badge/Compose%20BOM-2026.12.00-blue)
![minSdk](https://img.shields.io/badge/minSdk-34-orange)
![targetSdk](https://img.shields.io/badge/targetSdk-37-orange)

<img src="docs/Screenshot/promo-hero.webp" width="100%" alt="Echo Tide UI preview: framed portrait player, landscape player and landscape 3D cover carousel" />

</div>

## Showcase

Portrait or landscape, immersion is the only goal.

| Portrait player | Landscape player | Landscape 3D carousel |
| :---: | :---: | :---: |
| <img src="docs/Screenshot/device-portrait.webp" width="215" alt="Portrait player (framed)" /> | <img src="docs/Screenshot/device-landscape.webp" width="380" alt="Landscape player (framed)" /> | <img src="docs/Screenshot/device-carousel.webp" width="380" alt="Landscape 3D cover carousel (framed)" /> |

> The screenshots are captures from a real device. Cover art and lyrics remain the property of their respective authors and are shown for interface demonstration only.

## Tech Stack

| Layer | Technology |
| --- | --- |
| Language | Kotlin 2.5.0 |
| UI | Jetpack Compose (BOM 2026.12.00) + Material 3 |
| Playback | Media3 ExoPlayer 1.11.1 + MediaSessionService (USB exclusive output goes through the native isochronous layer) |
| Audio decoding | In-process renderers for FLAC / ALAC / MP3 / Opus (`libechotide_codec`), and uncompressed PCM (WAV) handed to the audio sink as-is — no dependency on the system `audio/raw` decoder |
| Navigation | In-house layered overlays (persistent player + overlay pages, no routing library) |
| Dependency injection | Manual DI (singletons held on Application) |
| Persistence | DataStore 1.3.0 (Preferences + typed stores via kotlinx.serialization) |
| Image loading | OkHttp + BitmapFactory, in-house memory LRU |
| Network | OkHttp 5.5.1 |
| Serialization | kotlinx.serialization 1.13.0 |
| Async | kotlinx.coroutines 1.11.0 (incl. coroutines-guava bridging MediaController futures) |
| Icons | Local Material Symbols paths inlined as ImageVector, no material-icons-extended |
| Adaptive layout | In-house window size classes (`windowsize/`), no third-party adaptive library |
| Lifecycle | androidx.lifecycle 2.11.1, activity-compose 1.13.0 |
| Native layer | NDK 30.0.16248370, CMake 4.1.2, **C++23** (`-std=c++23`, GNU extensions off): usbfs isochronous output in `libechotide_usb_iso`, in-process decoders in `libechotide_codec` (ALAC, FLAC) |
| Build | AGP 9.5.3, Gradle 9.9.4, refreshVersions |

The isochronous layer is deliberately small: about 15 KB with no dependency beyond the usbfs headers in the platform sysroot and libc. It exports exactly eight JNI entry points, uses pthread directly for threads, mutexes and condition variables, and keeps URBs and the ring buffer in raw memory. Every failure path returns an error code, so no C++ exception runtime is needed — pulling one in would drag along libunwind and libc++abi and roughly quadruple the size.

### Version policy

Every version in the table above is the newest stable release as of 2026-12; previews and release
candidates are filtered out by `rejectVersionIf` in `settings.gradle.kts`. There is deliberately
**no compatibility layer**: sources are written the way the current version wants them, and an
unsupported toolchain fails the build instead of silently falling back to an older language level
or API.

The native layer targets **C++23**, the newest published standard in practice: the C++26 DIS ballot
was rejected in October 2026 (60% in favour, 66.67% required) and no compiler implements it
completely. `CXX_EXTENSIONS OFF` keeps the sources on plain standard C++, so swapping compilers does
not change semantics.

## Project Structure

```
.
├── .github/
│   └── workflows/                      # Release cleanup workflow
├── app/
│   └── src/main/
│       ├── kotlin/com/yichao/evilgodxu/
│       │   ├── data/                    # Data layer
│       │   │   ├── cache/               #   Cache ledger (category registry / per-category usage sampling / cold-start reclaim)
│       │   │   ├── music/               #   Music domain
│       │   │   │   ├── analysis/        #     Lossless containers, PCM formats, FFT & full-track spectrum, container header parsing
│       │   │   │   ├── api/             #     Song / cover / lyric retrieval, lyric codec (LRC / QRC / KRC / lrcx), audio quality, translation & HTTP client
│       │   │   │   ├── clip/            #     Sharing, default ringtone / alarm setup, readable local URIs, spectrum image export
│       │   │   │   ├── download/        #     Track download & cache
│       │   │   │   ├── highlight/       #     Chorus (highlight) location by pure lyric analysis, whole-library segment table (background scan + persist)
│       │   │   │   ├── metadata/        #     Cover pipeline & colour extraction, metadata / lyric read-write (ranged streaming tag I/O), embedded-tag backfill, per-level caches
│       │   │   │   ├── model/           #     Track & search data models (platform key as identity)
│       │   │   │   ├── panel/           #     Shared playback state holder, search logic & lyric translation
│       │   │   │   ├── playback/        #     Playback state, queue switching, sorting, recent plays, USB exclusive output, output routing, playback-chain readings (decoder, decoded / output spec, fault)
│       │   │   │   ├── proxy/           #     Proxy sources (import / parse / engine / storage) & custom-platform registry
│       │   │   │   ├── recommend/       #     Lyric text features (shared with chorus location)
│       │   │   │   ├── remote/          #     Remote cover loading & size-bounded LRU cache
│       │   │   │   ├── MusicScanner.kt  #     MediaStore scanning & track enrichment
│       │   │   │   └── PlaylistRefresher.kt  # Playlist refresh pipeline
│       │   │   ├── persistence/         #   Persisted-data declarations & shared paths (single source of truth for on-disk file names)
│       │   │   ├── playlist/            #   Playlist store (smart / custom), grouping & per-artist track order
│       │   │   ├── repository/          #   Settings repository
│       │   │   └── settings/            #   Settings DataStore, playback & playback-layout preferences, system app-locale mirror
│       │   ├── floatingwindow/          # Mini player overlay manager & controller
│       │   │   └── miniplayer/          #   Mini player overlay / compact bar / expandable playlist
│       │   ├── localization/            # In-app language management
│       │   ├── log/                     # CrashLogManager
│       │   ├── navigation/              # Layered-overlay root (AppRoot / AppDestination)
│       │   ├── permission/              # Permission checks, settings-page round trips & return-to-foreground
│       │   ├── report/                  # Device audio report (one-off file generated for sharing)
│       │   ├── screens/                 # Screens (home / settings / spectrum / metadata)
│       │   │   ├── home/                #   Home player + startup permission chain + playlists (incl. artist pages) + online search
│       │   │   │   ├── compact/         #     Portrait assembly (compact/player: portrait player)
│       │   │   │   ├── expanded/        #     Landscape assembly (expanded/player: landscape player)
│       │   │   │   └── component/       #     analysis / audioinfo / bar / dialog / panel / permission / player / playlist (incl. playlist/expanded) / queue / search / shell / swipe
│       │   │   ├── settings/            #   Settings (in-page levels: appearance & language / playback / lyric layout / proxy sources / storage / about)
│       │   │   │   ├── assembly/        #     Assembly
│       │   │   │   ├── component/       #     appearance / cache / dialog / entry / info / playback / proxy
│       │   │   │   └── level/           #     In-page levels (typography / storage)
│       │   │   ├── spectrum/            #   Spectrum analysis screen (assembly / component)
│       │   │   └── metadata/            #   Metadata editing screen (assembly / component)
│       │   ├── service/                 # MediaSessionService playback engine
│       │   ├── theme/                   # Material 3 colour & typography
│       │   ├── ui/                      # Globally shared UI: cover fade / transitions / prefetch / flow-frame store, dialog & picker skeletons, player & section pieces, icons
│       │   ├── update/                  # Update check, in-app update & APK verification
│       │   ├── utils/                   # General utilities
│       │   ├── windowsize/              # Window size classes & landscape form detection
│       │   ├── App.kt                   # Application entry (holds singletons & CompositionLocals)
│       │   ├── AppContainer.kt          # Manually wired container of shared singletons
│       │   ├── AppContent.kt            # Root composable (navigation host & global dialogs)
│       │   ├── MainActivity.kt          # Sole Activity (system bars, external intents, app locale)
│       │   └── MainViewModel.kt         # Activity-scoped ViewModel (incl. AppUiState)
│       ├── cpp/                         # Native layer: usbfs isochronous transfer for USB exclusive output (JNI bridge + isochronous stream)
│       └── res/                         # Resources (values / values-en)
├── baselineprofile/                     # Baseline & startup profile source set
├── gradle/
│   ├── libs.versions.toml               # Version catalog (dependency management)
│   └── wrapper/
├── docs/                                # Proxy source spec, screenshots & design mockups
├── LICENSE
├── build.gradle.kts
├── settings.gradle.kts
└── gradle.properties
```

The interface spec for custom proxy sources lives in [忆潮代理音源规范](docs/忆潮代理音源规范.md).
APK size, alignment and signing audits use the toolkit published with the [template repository](https://github.com/Evilgodxu/android-template); it is not shipped with this repository.

## Audio Info Panel

Swipe up on the play/pause button to open a read-only sheet for the current playback chain. Every row is what the pipeline itself reported, not what the file header claims: the decoder actually in use (`c2.android.flac.decoder` for a platform codec, `echotide.flac.decoder` for an in-process one), the source stream, the PCM stream handed to the audio sink, the stream written out, shared or exclusive output mode, playback and readiness state, and which stage of the chain failed — file, decode, output, or device. Fields the pipeline has not reported yet read `—`.

## Permissions

| Permission | Purpose |
| --- | --- |
| Display over other apps | Mini player during background playback, and the playlist it expands into |
| All files access | Writing tags back to audio files, exporting cover art |
| Music access (`READ_MEDIA_AUDIO`) | Read the device library and play from it |
| Images (`READ_MEDIA_IMAGES`, `READ_MEDIA_VISUAL_USER_SELECTED`) | Embedded cover art and local cover candidates; Android 14's partial "selected photos" grant counts as granted |
| Foreground service (`mediaPlayback`, `FOREGROUND_SERVICE_MEDIA_PLAYBACK`) | Background playback + notification / lock-screen controls, and keeps the process perceptible while the screen is off or the app is in the background |
| Notifications (`POST_NOTIFICATIONS`) | Version-update download completion notification (Android 13+) |
| Network (`INTERNET`, `ACCESS_NETWORK_STATE`) | Online search, lyric and cover retrieval, update check |
| Audio settings (`MODIFY_AUDIO_SETTINGS`) | Audio configuration and device routing of the playback engine |
| Wake lock (`WAKE_LOCK`) | Keeps the playback engine running with the screen off |
| Install packages (`REQUEST_INSTALL_PACKAGES`) | Launches the system installer for an in-app update |
| Write settings (`WRITE_SETTINGS`) | Sets a track as the default incoming-call ringtone / alarm ringtone |

The startup chain walks music access → notifications → all-files access, each requested at most once per launch; a refusal is not asked again in the same launch and the chain runs again on the next start. All-files access comes last because it only affects writing tags and covers, and should not stand between the user and playback; after a refusal it is asked again on the spot when a long-press action needs it (rename, lyrics, cover, delete) or when the metadata editor opens. Everything else is requested at the moment it matters: images in the metadata editor and when picking a local cover, and write-settings when a track is set as the default ringtone. System authorization pages open in the same task as the app, so returning is just the normal back gesture; since a granted toggle leaves the user on the system page, the app watches the grant and brings itself back to the foreground. Android 14's partial "selected photos" grant is treated the same as the full image permission — the query still returns the images the user has selected, which is enough to pick a cover.

## Background Playback & Scheduling

Playback moves to the background only as far as the UI does; its threads do not follow. Three threads have millisecond-level deadlines and all run at the audio priority (nice -19): the media3 playback thread, the USB exclusive isochronous streaming thread, and the asynchronous release of the audio track. Android tracks scheduling groups per thread: once the process is classified as background, its threads are moved into a group that may only run on the little cores, where a low nice value merely queues there. Priority is therefore raised regardless of foreground or background, never switched on UI visibility — and the UI thread is on display priority, already below audio, so it is never starved.

The foreground service is the prerequisite for that tier: a process that loses its perceptible state has all its threads demoted together. The app therefore does not run media3's default behaviour in the two places that drop foreground — a session that momentarily has no timeline keeps its existing notification and foreground state, and a background start (media keys, Bluetooth keys, head units, headset plug, external intents) never pauses playback that is already running. The service still stops when nothing is playing and nothing is buffering.

The wake lock needed for screen-off and online playback is held by the player itself (`WAKE_MODE_NETWORK`), which covers network streams and local files alike.

## Getting Started

### Requirements

- JDK 21
- Android Studio (the latest stable release is recommended)
- An Android SDK that contains API 37 (`compileSdk`)

### Build

```bash
git clone https://github.com/Evilgodxu/EchoTide-Music.git
cd EchoTide-Music

# Debug build
./gradlew assembleDebug

# Release build (requires signing configuration first, see below)
./gradlew assembleRelease
```

The APK is written to `app/build/outputs/apk/` as `EchoTideMusic-<versionName>-arm64-v8a.apk`; only the `arm64-v8a` ABI is built.

### Release Signing

The release build reads the signing credentials from `local.properties` in the project root:

```properties
KEYSTORE_PASSWORD=your_keystore_password
KEY_ALIAS=your_key_alias
KEY_PASSWORD=your_key_password
```

The keystore file is expected at `jh.keystore` in the project root (to relocate it, change `storeFile` in `app/build.gradle.kts`). Both files are git-ignored; never commit them.

## Disclaimer

Echo Tide is a player for a local music library. Its built-in online capabilities cover only public song search,
cover fetching, lyric fetching and preview playback; proxy sources merely declare personal network interface
configurations, and the app provides no runtime cracking service of any kind.

## Acknowledgements

- The NetEase Cloud Music search service once referenced [Qplayer](https://github.com/TIMER-err/qplayer)
- List drag-reorder references [Reorderable](https://github.com/Calvin-LL/Reorderable) through an equivalent implementation, and is not consumed as a dependency
- The Kotlin-native search services for NetEase Cloud Music, Kugou, Kuwo and QQ are implemented based on [musicdl](https://github.com/CharlesPikachu/musicdl)
- App icon designed by 「新建文件夹001」 ([Xiaohongshu profile](https://xhslink.cn/o/1dZk6ujEe8N), ID 5282478962), used with permission

## License

[AGPL-3.0](LICENSE) © 2026 Evilgodxu
