<p align="center">
  <img src="docs/rinlo.png" alt="Rinlo" width="108" height="108">
</p>
<h1 align="center">Rinlo</h1>
<p align="center"><strong>Share everyday moments with the people you love.</strong></p>
<p align="center">
  <strong>English</strong> · <a href="README.zh-CN.md">简体中文</a> · <a href="README.zh-TW.md">繁體中文</a>
</p>
<p align="center">
  <kbd>Android 13+</kbd> &nbsp; <kbd>Miuix</kbd> &nbsp; <kbd>Matrix</kbd> &nbsp; <kbd>WebRTC</kbd>
</p>

**Rinlo is an Android chat client built with [Miuix](https://github.com/compose-miuix-ui/miuix).** It brings encrypted conversations, calls and a shared feed called Moments together for friends and families. This first public snapshot of the Android client follows **0.3.0 RC7**.

<p align="center">
  <a href="https://github.com/KangQiovo/Rinlo/releases/tag/android-v0.3.0-rc7"><strong>Get RC7 for Android</strong></a> &nbsp; | &nbsp;
  <a href="BUILDING.md">Build from source</a> &nbsp; | &nbsp;
  <a href="#credits">Credits</a>
</p>

## Choose a build

**RC7 is a prerelease.** Both downloadable APKs are build 25 for Android 13 or later. They connect to the live Rinlo service. Downloading an APK does not create an account or grant service access.

| Download | Which one to install |
| --- | --- |
| [RC7](https://github.com/KangQiovo/Rinlo/releases/download/android-v0.3.0-rc7/Rinlo-0.3.0-rc7-25-3442731f.apk) | The usual choice. It keeps the official app ID and signing certificate. Install over a compatible earlier release to keep its local data. |
| [Migration Debug](https://github.com/KangQiovo/Rinlo/releases/download/android-v0.3.0-rc7/Rinlo-0.3.0-rc7-25-3442731f-migration-debug.apk) | For testers moving settings from a matching Debug installation. This app is debuggable and has separate storage. Use a test account on a trusted device. |

Download [SHA256SUMS](https://github.com/KangQiovo/Rinlo/releases/download/android-v0.3.0-rc7/SHA256SUMS) to compare the APK checksum. Keep your old device and recovery material until you can read earlier messages and open attachments. If Android reports a signature conflict, check the installed build before uninstalling anything.

<details>
<summary><strong>Move preferences from Debug to RC7</strong></summary>

1. Sign in with the same UID in both apps on one phone. Wait until both conversation lists have loaded.
2. In Debug, go to **Chat settings → Chat storage → Local data transfer**. Tap **Start transfer** and leave this page open.
3. In RC7, open the same page and tap **Receive from Debug** within five minutes. Each transfer works once.

Appearance, language, chat and notification settings, notes, conversation preferences and order can transfer. Existing notes and stronger privacy choices are preserved. Messages and attachments sync separately. Recovery may require your old device or backup passphrase. Credentials, encryption keys, drafts and cached files stay in the source app.

</details>

## Inside Rinlo

| Area | What to try |
| --- | --- |
| **Conversations** | Send text, voice notes, photos, GIFs, videos, files, locations and contact cards. Tap a quote to find the original. Hold a message to reply, copy or select several messages to forward. |
| **Contacts and groups** | Add a friend by UID or QR code. Give them a private note, find groups by number, browse shared files and manage invitations, member roles and announcements. |
| **Calls** | Switch between voice and video. Enlarge a participant in a group call. To try a handoff, open Rinlo on another device signed in to the same account and accept the request there. |
| **Moments** | Arrange up to nine photos, GIFs and videos before posting. Swipe through a gallery or hold a supported motion photo to play it. Public posts can open in a browser. |
| **Reading and sharing** | Preview Markdown and other files. Choose the built-in browser, an external browser or a prompt each time. Search a conversation or a profile and jump to a result. |
| **Personalization** | Adjust glass effects and colors, change languages, and work with a side dock on tablets. Set defaults in Chat settings and manage pinning and notifications inside each conversation. |

### Privacy and test coverage

Private and group chats support Matrix end-to-end encryption. Signing in verifies your account. Reading older encrypted history also requires access to the relevant keys. **Anyone with a public post link can see its contents**, including the displayed name, UID, publication time and available device, app version and regional information. Review these before sharing. Optional AI features can send selected content to the configured provider.

Android 13 and 16 emulator checks covered navigation, media, browser rendering and upgrade paths. Real-world checks remain open for camera-specific motion photos, call handoff across networks, background delivery on manufacturer Android builds, account recovery with existing history and DeepSeek sign-in. A picker that supplies only a still image cannot provide motion playback.

## Build and explore

Install JDK 17 and the Android tools in the [build guide](BUILDING.md). From the repository root run

```sh
./gradlew :apps:android:assembleDebug
```

This creates `io.github.kangqiovo.rinlo.source.debug`, an independent developer app with the placeholder host `rinlo.invalid`. You can inspect the signed-out interface right away. Online features need a compatible Matrix service and Rinlo extensions. The public snapshot excludes the server, production configuration, signing credentials, official updates, the transfer bridge between official builds and the downloadable agent runtime. Building locally produces a different APK from the downloads above.

| Start here | Where to look |
| --- | --- |
| [Shared logic](shared/) | Kotlin Multiplatform sessions, room state, synchronization and encryption |
| [Shared interface](shared-ui/) | Compose Multiplatform screens, Miuix components, themes and translations |
| [Android host](apps/android/) | WebRTC calls, system notifications, media processing, WebView and platform storage |
| [Dependency versions](gradle/libs.versions.toml) | Kotlin, Compose, Miuix, Trixnity and the Android toolchain |

## Reporting a problem

In [Issues](https://github.com/KangQiovo/Rinlo/issues), include the build, Android version, device model, steps and the actual result. For browser issues, include the WebView version. Remove names, messages, account identifiers, addresses and secrets from screenshots and logs.

## Credits

Thanks to the people who built the libraries, datasets and tools behind Rinlo. The list below distinguishes bundled work from online services and design references.

| Project | People and organizations | Contribution |
| --- | --- | --- |
| [Miuix](https://github.com/compose-miuix-ui/miuix) | compose-miuix-ui | Controls, icons and glass effects |
| [Kotlin](https://kotlinlang.org/), [Coroutines](https://github.com/Kotlin/kotlinx.coroutines), [Serialization](https://github.com/Kotlin/kotlinx.serialization) | JetBrains | Shared logic, asynchronous tasks and JSON |
| [Compose Multiplatform](https://github.com/JetBrains/compose-multiplatform) | JetBrains | Screens and localized resources |
| [AndroidX](https://github.com/androidx/androidx), [Media3](https://github.com/androidx/media), [apksig](https://android.googlesource.com/platform/tools/apksig/) | Android Open Source Project | Navigation, Room, background tasks, media and APK verification |
| [Matrix](https://spec.matrix.org/) | Matrix.org Foundation | Messaging standard |
| [Trixnity](https://github.com/connect2x-de/trixnity), [Lognity](https://gitlab.com/connect2x/lognity) | connect2x GmbH | Matrix client, synchronization and logging |
| [vodozemac](https://github.com/matrix-org/vodozemac), [JNI](https://gitlab.com/connect2x/trixnity/trixnity-vodozemac-binaries) | matrix-org, connect2x | Olm and Megolm encryption |
| [SQLitenity](https://gitlab.com/connect2x/sqlitenity) | connect2x GmbH, Felix Hilgers | Local database driver |
| [SQLite3 Multiple Ciphers](https://github.com/utelle/SQLite3MultipleCiphers/tree/v2.5.1) | Ulrich Telle | SQLite encryption in SQLitenity |
| [Ktor](https://ktor.io/), [OkHttp](https://square.github.io/okhttp/), [Okio](https://square.github.io/okio/) | JetBrains, Square | Requests and file I/O |
| [Koin](https://insert-koin.io/) | Arnaud Giuliani | Dependency injection |
| [WebRTC](https://webrtc.org/), [Android SDK](https://github.com/webrtc-sdk/android) | WebRTC project authors, webrtc-sdk | Voice and video calls |
| [ZXing](https://github.com/zxing/zxing) | ZXing | Contact and authenticator QR codes |
| [GIFLIB](apps/android/src/main/cpp/third-party/giflib/README.md) | Gershon Elber, Eric S. Raymond, Otto Moerbeek | GIF decoding and lossless optimization |
| [Firebase Cloud Messaging](https://github.com/firebase/firebase-android-sdk/tree/main/firebase-messaging) | Google, Firebase | Push delivery where configured |
| [AOSP libcore](third_party/aosp-reachability/README.md) | AOSP, Oracle | JNI compatibility helper |
| [MobileModels-csv](https://github.com/KHwang9883/MobileModels-csv/tree/ed049f91b91fd24927dabc4217906511c18f3d5c) | KHwang9883 | Device catalog converted to TSV under [CC BY-NC-SA 4.0](https://creativecommons.org/licenses/by-nc-sa/4.0/) |
| [Gradle](https://github.com/gradle/gradle), [ASM](https://asm.ow2.io/) | Gradle, OW2 | Builds and bytecode transformation |

### Services and references

- Map data © [OpenStreetMap contributors](https://www.openstreetmap.org/copyright) (ODbL). Animated emoji are from Google’s [Noto Emoji](https://googlefonts.github.io/noto-emoji-files/?view=docs) ([CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)).
- Speech recognition uses [Google ML Kit](https://developers.google.com/ml-kit/genai/speech-recognition/android) on supported devices, subject to the [ML Kit terms](https://developers.google.com/ml-kit/terms).
- Thanks to **ColdP** for [HyperChanger](https://github.com/ColdP/HyperChanger), a reference for the screen transitions.

## Source and licensing

Rinlo’s original client code is available for review. No project-wide open-source license has been granted for that code or the brand assets. Third-party components retain their own terms. See the [notices and build guide](BUILDING.md) for the included source, licenses and dataset attribution.

<p align="center"><sub>© KangQi 2026</sub></p>
