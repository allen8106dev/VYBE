# VYBE

An Android YouTube music player with playlists, a queue, voice controls and an opt-in offline wake phrase. Application ID: `com.allen.vybe`. Kotlin, Compose/Material3, Room, DataStore and Media3. Android 10/API29 minimum, SDK37 target, compile SDK37.1.

## Try it

Open this directory in Android Studio, sync, and run `app` on an authorized device. Search and playback use YouTube. Connect a Google account to search and manage YouTube playlists. New playlists, copies and album saves are private YouTube playlists. Likes and listening history are kept on the phone.

To switch accounts, tap the account icon on Home, the account row in Your library, or Switch Google account in Settings. Pick a Google account and approve YouTube access if asked. Cancelling keeps your current session. VYBE remembers the selected account name for renewal and keeps access tokens in memory. Switching leaves previous grants intact. Use Disconnect in Settings to revoke the active grant.

On connection, older local playlists migrate automatically. VYBE checks the private playlist's title, description, video IDs and order before deleting the original playlist and its entries. A partial transfer resumes from the verified prefix on refresh. If interrupted, use Library > Refresh YouTube playlists with the same account. Leave the temporary VYBE transfer description in place until verification is complete. Existing likes, history and shared song metadata are retained. A quota limit or unavailable video can leave a transfer pending.

Use Your library + to create a private YouTube playlist or import audio. Downloads supports likes, song menus, queueing and custom order. Songs downloaded from YouTube keep their original video ID for playlist sync. Imported files can join those playlists in VYBE on this device only. Sharing a playlist shares its YouTube entries. Imported files are converted to MP3 and saved under Music/VYBE through MediaStore. Choose Download MP3 from a song menu to send its public YouTube URL to ArgonFetch. VYBE tries an MP3 first and can encode alternate audio from the same video locally. Availability depends on the service. Downloads are limited to 256 MB per source file. Downloaded files play locally from playlists and queues when linked to a song. This uses Android MediaCodec and LAME 3.100, with NDK 27.0.12077973 and CMake 3.22.1 required to build.

For the first-run account flow and distribution setup, see [Getting started](docs/GETTING_STARTED.md) and [Google OAuth setup](docs/GOOGLE_SETUP.md).

YouTube cloud operations require [Google Cloud setup](docs/GOOGLE_SETUP.md). YouTube plays in the app's retained browser player. MP3 conversion is a separate third-party service. Review YouTube API restrictions before distribution. See [device playback findings](docs/PLAYBACK_FEASIBILITY.md) for platform limitations and measured results.

Settings ? Browser lab opens an independent WebView fixture with an original host-block rule and request diagnostics. The added media proof uses the pinned Rust engine through a Java/JNI boundary, a controlled HTML-audio fixture, and a separate platform MediaSession. The media research engine now enforces bundled EasyList/EasyPrivacy subresource rules, with a native player, browser mini-player and local timed-lyrics import. Exact Brave equivalence and YouTube video-ad blocking are not established. The older generic diagnostics fixture retains its original host rule.

## Build and test (Windows)

```powershell
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :browser-lab:testDebugUnitTest
.\gradlew.bat :app:assembleDebugAndroidTest :app:lintDebug
.\gradlew.bat :app:connectedDebugAndroidTest
.\gradlew.bat :app:assemblePerformance
.\gradlew.bat :app:assemblePerformanceAndroidTest -PtestBuildType=performance
.\gradlew.bat signingReport
```

Use the project's daemon JVM criteria (Java25). The machine inspected already had that runtime and SDK37.1; a Java17 launcher delegates to the configured daemon. Do not silently downgrade Gradle/AGP or change the app ID to resolve local setup. First dependency resolution needs network access.

Debug APK: `app/build/outputs/apk/debug/app-debug.apk`. For everyday smoothness checks, use `app/build/outputs/apk/performance/app-performance.apk`: it enables R8 and resource optimization, excludes debugging/tooling overhead, and uses the existing debug certificate so it can update the development install without clearing data. Release signing remains unconfigured. Keep rules preserve the Vosk, JNA and Rust filtering native interfaces.

The performance variant includes the original local audio fixture for repeatable playback checks. Build its matching instrumentation APK with `-PtestBuildType=performance`; a debug test APK cannot be used against obfuscated app dependencies. Install both APKs, then use the framework-only probe below. It measures real window frame work during repeated navigation and scrolling; `mode=smoke` checks the system media session and voice native bindings. The standard AndroidJUnitRunner depends on runtime APIs that R8 can remove from the app, so use this platform entry point for the optimized variant.

```powershell
adb shell am instrument -w com.allen.vybe.test/com.allen.vybe.PlatformPerformanceProbe
adb shell am instrument -w -e mode smoke com.allen.vybe.test/com.allen.vybe.PlatformPerformanceProbe
adb pull /sdcard/Android/data/com.allen.vybe/files/ui-frame-times.txt
```

## Evidence and remaining work

- [Spotify and YouTube Music comparison, offline options and recommendation roadmap](docs/PREMIUM_COMPARISON.md)

- [Progress and feature matrix](docs/PROGRESS.md)
- [Test results](docs/TEST_RESULTS.md)
- [Architecture](docs/ARCHITECTURE.md)
- [Open-source evaluation](docs/OPEN_SOURCE_EVALUATION.md)
- [Browser research](docs/BROWSER_RESEARCH.md)
- [Device checklist](docs/MANUAL_DEVICE_CHECKLIST.md)
- [Notices](docs/THIRD_PARTY_NOTICES.md)

Research clones and generated artifacts are excluded from source control. No credentials are checked in.


## 2026-11-24 artwork player and browser revision

Added an opaque native artwork player, creator-channel thumbnail lookup, artwork mini-player and automatic LRCLIB lyrics matching. A browser-only document-start visibility/response-filter experiment supplements Rust network filtering. Native full-player/mini-player controls and live lyrics passed on the phone; actual YouTube progressed on Android Home and in Clock with the native player covering the browser. Exact Brave parity, actual YouTube advertising suppression, physical-lock playback and Gemini voice commands remain unverified/unmet. See [PLAYBACK_FEASIBILITY.md](docs/PLAYBACK_FEASIBILITY.md) for current evidence; this entry supersedes earlier pending-mini-player/provider notes.


Latest retained-navigation revision: normal YouTube song playback uses one MainActivity browser attachment across Home/Search/Library. A real YouTube navigation test passed through those destinations; four focused device tests and 17 offline tests passed, with build/lint successful. See PLAYBACK_FEASIBILITY.md for current playback findings.

## 2026-11-24 library and player controls

Added track likes on the mini-player, full player, home lists and playlist rows. Liked Songs stays local to the device. Playlist actions now include editing name and description, editing song order/removing tracks, adding songs, queueing the full playlist, making a local copy and sharing. Playlist pages can search and sort tracks. Voice controls can like and unlike the current song. Queue insertion skips tracks already in the queue.

`build-library-player-features.log` records a successful debug build, unit test, instrumentation APK build and lint run for the library/player changes. A few small follow-up changes, including playlist-copy persistence assertions and voice-like parser assertions, were made after that run and have not been rebuilt. Device validation is also pending because the wireless Android device disconnected. Gemini has controlled pause/play/skip, but direct Gemini requests to find and play a named song remain unsupported in the current sideloaded setup. The VYBE voice assistant and its “Hey Music” wake phrase are separate from Gemini.
