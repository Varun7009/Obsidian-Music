<div align="center">
  <img src="app/src/main/res/drawable/ic_notification.png" alt="Obsidian Music Logo" width="120"/>

  # Obsidian Music

  <p align="center">
    <strong>A modern Android music player built with Kotlin, Jetpack Compose, Media3, and custom audio DSP.</strong>
  </p>

  <p align="center">
    <a href="https://trendshift.io/repositories/208466?utm_source=repository-badge&amp;utm_medium=badge&amp;utm_campaign=badge-repository-208466" target="_blank" rel="noopener noreferrer"><img src="https://trendshift.io/api/badge/repositories/208466" alt="Varun7009/Obsidian-Music | Trendshift" width="250" height="55"/></a>
    &nbsp;&nbsp;
    <a href="https://sourceforge.net/projects/obsidian-music.mirror/files/V3.5.4/ObsidianMusic-v3.5.4.apk/download"><img src="https://a.fsdn.com/con/app/sf-download-button" srcset="https://a.fsdn.com/con/app/sf-download-button?button_size=2x 2x" alt="Download Obsidian Music from SourceForge" width="276" height="48"/></a>
  </p>

  <p align="center">
    <a href="LICENSE">
      <img src="https://img.shields.io/badge/License-GPLv3-blue.svg?style=for-the-badge" alt="GNU GPL v3.0" />
    </a>
    <a href="https://github.com/Varun7009/Obsidian-Music/releases">
      <img src="https://img.shields.io/github/v/release/Varun7009/Obsidian-Music?style=for-the-badge&labelColor=0d1117" alt="Latest release" />
    </a>
    <a href="https://t.me/obsidianmusichelp">
      <img src="https://img.shields.io/badge/Telegram-Join%20Chat-2CA5E0?style=for-the-badge&logo=telegram" alt="Join Telegram" />
    </a>
    <img src="https://img.shields.io/badge/Kotlin-2.0.20-7F52FF?style=for-the-badge&logo=kotlin" alt="Kotlin" />
    <img src="https://img.shields.io/badge/Jetpack_Compose-UI-4285F4?style=for-the-badge&logo=android" alt="Jetpack Compose" />
  </p>

  [**Download**](#download) · [**Features**](#features) · [**Tech Stack**](#tech-stack) · [**Building**](#building-from-source) · [**Contributing**](#contributing) · [**Support**](#support) · [**Disclaimer**](#disclaimer) · [**License**](#license)
</div>

> [!IMPORTANT]
> Obsidian Music is an independent third-party audio player and client. It is not affiliated with, endorsed by, or connected to YouTube, Google, Spotify, or any third-party service in any way. Use it at your own discretion.

---

> **Community & Support:** Have a feature request or found a bug? [Join our Telegram group](https://t.me/obsidianmusichelp) or open an issue on [GitHub](https://github.com/Varun7009/Obsidian-Music/issues).

**Obsidian Music** is a feature-rich Android audio player combining local lossless playback (including native `libFLAC` decoding), streaming support, fluid synced lyrics with shader-driven visuals, and a custom Material 3 Compose UI.

## <a id="features"></a>Features

- **Modern Compose UI:** Reactive interface built with Jetpack Compose and Material 3.
- **Immersive Player & Fluid Visuals:** Full-screen player with real-time dynamic warp visuals, frosted glass blur surfaces, animated canvas art, and physics-driven transitions.
- **Real-Time Synced Lyrics:** Line- and word-level synced lyrics with multiple visual styles, translation support, and multiple lyric providers.
- **Custom Audio DSP:** Powered by **Media3 (ExoPlayer)**, native **libFLAC** decoding, precision audio sink, crossfade/automix transitions, and **JadOO DSP** audio processing.
- **Native System Integration:** Media3 `MediaSessionService` background playback, lock-screen media controls, home-screen widgets, and sleep timer.
- **Library & Import Support:** Local folder scanning, playlists, liked tracks, offline downloads with embedded metadata tags, and playlist/track import backed by Room Database.

## <a id="download"></a>Download

- **Latest Release (`v3.5.4`):** [Download ObsidianMusic-v3.5.4.apk](https://github.com/Varun7009/Obsidian-Music/releases/download/V3.5.4/ObsidianMusic-v3.5.4.apk) (79.1 MB)
- **SourceForge Mirror:** [Download v3.5.4 from SourceForge](https://sourceforge.net/projects/obsidian-music.mirror/files/V3.5.4/ObsidianMusic-v3.5.4.apk/download)
- **All Releases:** [GitHub Releases](https://github.com/Varun7009/Obsidian-Music/releases)

> Sideloading requires enabling *"Install unknown apps"* for the browser or file manager you download the APK with.

## <a id="tech-stack"></a>Tech Stack

- **Language & Build:** Kotlin (`2.0.20`), Android Gradle Plugin (`8.9.1`), KSP
- **UI:** Jetpack Compose, Material 3, Haze, Cupertino Compose
- **Playback & Audio:** AndroidX Media3 (`ExoPlayer`, `HLS`, `DASH`, `Session`), native `libFLAC` (C/C++ via NDK & CMake)
- **Architecture & DI:** MVVM, Coroutines & Flow, Dagger Hilt
- **Networking & Storage:** OkHttp, Coil, Room Database, WorkManager

## <a id="building-from-source"></a>Building from Source

### Prerequisites
- **JDK:** 17
- **Android Studio** (or Android SDK CLI tools)
- **Android SDK:** `compileSdk 36` (`minSdk 24`, `targetSdk 35`)
- **NDK:** `27.0.12077973`
- **CMake:** `3.22.1`

### Steps

1. Clone the repository:
   ```bash
   git clone https://github.com/Varun7009/Obsidian-Music.git
   cd Obsidian-Music
   ```
2. Open the project in **Android Studio** (or set `ANDROID_HOME` in your environment).
3. Build a debug APK (release signing via `keystore.properties` is optional—see [keystore.properties.example](keystore.properties.example)—and falls back to debug signing when absent):
   ```bash
   ./gradlew assembleDebug
   ```
4. Run unit tests:
   ```bash
   ./gradlew testDebugUnitTest
   ```
5. Install directly from Android Studio (**Run**) or via `adb install`.

## <a id="contributing"></a>Contributing

Contributions are welcome! Please review our [Contributing Guide](CONTRIBUTING.md), [Code of Conduct](CODE_OF_CONDUCT.md), and [Security Policy](SECURITY.md) before submitting a Pull Request.

[**Contributing Guide**](CONTRIBUTING.md) · [**Code of Conduct**](CODE_OF_CONDUCT.md) · [**Maintainers**](MAINTAINERS.md) · [**Security Policy**](SECURITY.md) · [**Third-Party Licenses**](THIRD_PARTY_LICENSES.md)

## <a id="support"></a>Support

- **Buy Me a Coffee:** [buymeacoffee.com/varun7009](https://buymeacoffee.com/varun7009)
- **GitHub:** [Varun7009/Obsidian-Music](https://github.com/Varun7009/Obsidian-Music)
- **Telegram:** [Join Obsidian Telegram](https://t.me/obsidianmusichelp)

## <a id="disclaimer"></a>Disclaimer & Legal Notice

Obsidian Music is an independent, community-driven audio player and client. It is **not** affiliated with Google LLC, YouTube, Spotify, or any of their parent companies.

- **No Media Hosting:** Obsidian Music does not host, upload, or store copyrighted media files. It operates strictly as a local player and client interface to user-accessible or public APIs.
- **User Responsibility:** Users are responsible for ensuring their use of external streaming or metadata services complies with applicable local laws and service terms.
- **Copyleft:** Obsidian Music is free software under the GPLv3. Any redistribution of binaries must also provide the Corresponding Source under the same license.

## <a id="license"></a>License

Obsidian Music is free software released under the **GNU General Public License v3.0 (GPL-3.0)**. See [LICENSE](LICENSE) for the full license text.

Third-party libraries, native codecs (`libFLAC`), extractors, shaders, typography assets, and audio DSP credits are documented in [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md).
