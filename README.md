# Spoopify — Native Android Music Player

**Spoopify** (`com.spoopify.music`) is a standalone, native Android music player built with **Kotlin**, **Jetpack Compose**, **Material 3**, **AndroidX Media3 (ExoPlayer + MediaSessionService)**, **Room**, and **Preferences DataStore**.

It was designed using **Jukebox+ (Minecraft 26.1.2 Fabric)** as a technical reference—adapting its clean Spotify-inspired dark palette, hybrid audio metadata extraction, magic-byte file validation, sorting/searching model, playlist workflows, and smart autoplay queue logic into native Android architecture.

---

## Implemented Features

### 1. Clean, Spotify-Inspired UI (Dark & Light Themes)
- **Dark Mode Primary Experience**: `#121212` main background, `#181818` secondary surfaces, `#242424` elevated cards, `#1DB954` green accents for active playback & key actions. Optional Light Mode toggle in Settings.
- **Simple Bottom Navigation**: `Home`, `Search`, and `Library`.
- **Home Screen**: Time-of-day greeting, 2-column quick-access grid (Liked Songs & Playlists), Continue Listening card, Recently Played, Recently Added, Your Albums, Liked Songs preview, and a clean empty-library onboarding view.
- **Persistent Mini-Player**: Thin green progress bar, artwork, title/artist, like toggle, play/pause, next track, and smooth tap-to-expand transition.
- **Immersive Full-Screen Player**: Large album artwork, interactive seekbar with timestamps, Shuffle, Previous, Play/Pause, Next, Repeat (`Off`, `Repeat All`, `Repeat One`), Playback Speed (`0.75x`–`2.0x`), Sleep Timer, Equalizer shortcut, and Queue sheet.

### 2. Audio Playback Engine & Effects (AndroidX Media3)
- **Background Playback & Media Notification**: `SpoopifyPlaybackService` (`MediaSessionService`) with lock-screen controls, Bluetooth/headphone button support, audio focus handling, and automatic pause when headphones/Bluetooth disconnect (`setHandleAudioBecomingNoisy(true)`).
- **Supported Audio Formats**: `MP3`, `FLAC`, `WAV`, `AAC`, `M4A`, `OGG`, `Opus`, and `3GP (AMR-WB)` via Media3/ExoPlayer.
- **8–24 kbps Ultra-Low-Bitrate Mode**: Genuine on-device transcoding (`AudioTranscoder`) using `MediaExtractor` + `MediaCodec` + `MediaMuxer` with stereo-to-mono downmixing and linear resampling (`8`, `12`, `16`, and `24 kbps` via Opus / Mono AAC / AMR-WB), configurable globally in Settings or per-track via `Compress (8–24 kbps)`.
- **Advanced Audio Features**:
  - Real device-backed 5-band Equalizer with presets and custom band tuning (`android.media.audiofx.Equalizer`).
  - Bass Boost (`android.media.audiofx.BassBoost`).
  - Volume Normalization (`LoudnessEnhancer` / ReplayGain tag support).
  - Crossfade slider (`0s`–`10s`), Gapless playback, Playback Speed (`0.5x`–`2.0x`), and Sleep Timer.

### 3. Music Library & Playlists (Room Persistence)
- Browse by **Songs**, **Playlists**, **Albums**, **Artists**, and **Favorites**.
- Sort by Date Added, Title, Artist, Album, Duration, or Most Played (ascending/descending), plus inline library filtering.
- Multi-select batch mode (Play, Add to Queue, Delete) and duplicate track detection.
- Edit track metadata (`Title`, `Artist`, `Album`, `Genre`, `Track #`) and inspect full track details.
- Full Playlist management: create, edit details, duplicate, delete, reorder tracks, Play All, and Shuffle Play.

### 4. Playback Queue & Smart Autoplay
- Real Room-persisted queue with Play Next, Add to Queue, Jump to Track, Reorder (Move Up/Down), Remove, Clear, and Save Queue as Playlist.
- Restores queue and playback position across app restarts (configurable).
- Smart Autoplay selects tracks from Library, Current Playlist, or Recently Played while avoiding recently played repeats.

### 5. Music Importing, Multi-Source Search & Download Manager
- **Online Multi-Provider Search** (`OnlineMusicSearchService`): Mirrors Jukebox+'s search-and-play workflow on Android using legitimate open music catalogs (**Audius** and **Internet Archive Audio**), allowing instant streaming, background downloading into the local library, adding to queue, or adding to playlists with progress and cancellation.
- **Local Files & Folders**: Android SAF file picker (single/multiple files), recursive folder picker (`OpenDocumentTree`), and Device MediaStore audio library scanner (`READ_MEDIA_AUDIO` / `READ_EXTERNAL_STORAGE`).
- **Direct Audio URLs**: Validates HTTP/HTTPS direct audio links, rejects HTML/JSON responses via magic-byte inspection, shows real-time progress, supports cancellation and retry, and caches downscaled album artwork (`ArtworkManager`).
- **Modular External Metadata Preview**: Public `open.spotify.com/oembed` metadata lookup (`ExternalMetadataResolver`) for previewing Spotify link titles/thumbnails without unauthorized downloading or DRM circumvention.

---

## Project Structure

```text
Spoopify/
├── app/
│   ├── build.gradle.kts
│   └── src/
│       ├── main/
│       │   ├── AndroidManifest.xml
│       │   ├── java/com/spoopify/music/
│       │   │   ├── MainActivity.kt
│       │   │   ├── SpoopifyApp.kt
│       │   │   ├── di/AppContainer.kt
│       │   │   ├── audio/          # SpoopifyPlaybackService, PlaybackController, QueueManager, AudioEffectsManager
│       │   │   ├── data/           # Room database, DAOs, entities, repositories, DataStore settings
│       │   │   ├── domain/model/   # Track, Playlist, AlbumSummary, ArtistSummary, PlaybackUiState, etc.
│       │   │   ├── importer/       # ImportManager, MetadataExtractor, ArtworkManager, AudioFormatSupport, ExternalMetadataResolver
│       │   │   └── ui/             # Theme, reusable components, Home, Search, Library, Detail, Import, Player, Queue, Settings
│       │   └── res/
│       └── test/java/com/spoopify/music/
└── README.md
```

---

## Build & Installation Instructions

### Requirements
- JDK 17
- Android SDK Platform 34 & Build Tools 34.0.0 (`local.properties` points `sdk.dir` to `C:\Android`)

### Build APKs
From `C:\Users\user\Documents\Spoopify`:

```powershell
# Run unit tests
.\gradlew.bat testDebugUnitTest

# Build Debug APK
.\gradlew.bat assembleDebug

# Build Release APK (R8 minified, debug-key signed for local installability)
.\gradlew.bat assembleRelease
```

### Generated APK Locations
- **Debug APK**: `app\build\outputs\apk\debug\app-debug.apk`
- **Release APK**: `app\build\outputs\apk\release\app-release.apk`

### Install on Device / Emulator via ADB
```powershell
adb install -r app\build\outputs\apk\debug\app-debug.apk
```
# Spoopify
# Spoopify
# Spoopify
# Spoopify
