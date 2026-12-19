<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/rinlo-dark.png">
    <img src="docs/rinlo.png" alt="Rinlo" width="108" height="108">
  </picture>
</p>
<h1 align="center">Rinlo</h1>
<p align="center"><strong>A simpler chat app.</strong></p>
<p align="center">
  <strong>English</strong> · <a href="README.zh-CN.md">简体中文</a> · <a href="README.zh-TW.md">繁體中文</a>
</p>
<p align="center">
  <kbd>Android 13+</kbd> &nbsp; <kbd>Miuix</kbd> &nbsp; <kbd>Matrix</kbd> &nbsp; <kbd>WebRTC</kbd>
</p>

**Rinlo is an Android chat client built with [Miuix](https://github.com/compose-miuix-ui/miuix).** It brings encrypted conversations, calls and a shared feed called Moments together for friends and families. This snapshot tracks **0.3.0 Debug, build 37**.

<p align="center">
  <a href="https://github.com/KangQiovo/Rinlo/releases/tag/android-v0.3.0-debug"><strong>Android Debug · 37</strong></a> &nbsp; | &nbsp;
  <a href="https://github.com/KangQiovo/Rinlo/releases/tag/android-v0.3.0-rc7"><strong>Get RC7v2 for Android</strong></a> &nbsp; | &nbsp;
  <a href="BUILDING.md">Build from source</a> &nbsp; | &nbsp;
  <a href="#credits">Credits</a>
</p>

## Screenshots

<p align="center">
  <a href="docs/screenshots/sign-in.png"><img src="docs/screenshots/sign-in.png" width="23%" alt="Dark sign-in screen with the blue Rinlo mark"></a>
  <a href="docs/screenshots/chat.png"><img src="docs/screenshots/chat.png" width="23%" alt="Direct chat with photo, video, call, location and file actions"></a>
  <a href="docs/screenshots/group.png"><img src="docs/screenshots/group.png" width="23%" alt="Group members, owner badge and invitations in dark mode"></a>
  <a href="docs/screenshots/chat-settings.png"><img src="docs/screenshots/chat-settings.png" width="23%" alt="Typing status, original photos and voice playback preferences"></a>
</p>
<p align="center"><sub>Sign in &nbsp; · &nbsp; Chat tools &nbsp; · &nbsp; Group settings &nbsp; · &nbsp; Chat settings</sub></p>

Tap any screenshot to see it at full size. These are app windows from a **0.3.0 development build** on Android 17 (dark) and Android 16 (light) emulators. The accounts and conversations are fictional. The downloadable RC7v2 predates the current interface.

## Choose a build

**[0.3.0 Debug · build 37](https://github.com/KangQiovo/Rinlo/releases/tag/android-v0.3.0-debug)** is a separate, debuggable app for testing on Android 13 or later. It connects to the live service. Use a test account on a trusted device. This build adds scheduled inbox banners, activity pages and live content updates over the direct connection. When you select direct delivery, automatic recovery on reopening and after reboot starts enabled. Both switches can be changed independently. Long messages now collapse without truncating copied text.

**RC7v2 is a prerelease for Android 13 or later.** The [RC7 release page](https://github.com/KangQiovo/Rinlo/releases/tag/android-v0.3.0-rc7) lists both builds. Look for **build 26** and check the eight-character revision in each filename. The older build 25 is still available on the same page. Both official variants use the live Rinlo service and require an account.

| Download | Which one to install |
| --- | --- |
| [RC7v2](https://github.com/KangQiovo/Rinlo/releases/tag/android-v0.3.0-rc7) | Choose `Rinlo-0.3.0-rc7v2-26-*.apk` with the eight-character revision immediately before `.apk` to upgrade a compatible earlier official build and keep its local data. |
| [Migration Debug](https://github.com/KangQiovo/Rinlo/releases/tag/android-v0.3.0-rc7) | Choose `Rinlo-0.3.0-rc7v2-26-*-migration-debug.apk` to transfer settings from a matching Debug installation. This app is debuggable and has separate storage. Use a test account on a trusted device. |

Compare the complete APK filename and checksum against [SHA256SUMS-rc7v2](https://github.com/KangQiovo/Rinlo/releases/download/android-v0.3.0-rc7/SHA256SUMS-rc7v2). Keep your old device and recovery material until you can read earlier messages and open attachments. If Android reports a signature conflict, check the installed build before uninstalling anything.

<details>
<summary><strong>Move preferences from Debug to RC7v2</strong></summary>

1. Sign in with the same UID in both apps on one phone. Wait until both conversation lists have loaded.
2. In Debug, go to **Chat settings → Chat storage → Local data transfer**. Tap **Start transfer** and leave this page open.
3. In RC7v2, open the same page and tap **Receive from Debug** within five minutes. Each transfer works once.

Appearance, language, chat and notification settings, notes, conversation preferences and order can transfer. Existing notes and stronger privacy choices are preserved. Messages and attachments sync separately. Recovery may require your old device or backup passphrase. Credentials, encryption keys, drafts and cached files stay in the source app.

</details>

## Inside Rinlo

| Area | What to try |
| --- | --- |
| **Conversations** | Send text, voice notes, photos, GIFs, videos, files, locations and contact cards. Tap a quote to find the original. Hold a message to reply, copy or select several messages to forward. |
| **Noto Emoji** | Tap the smile next to **+** to search 3,953 emoji. Hold one of the 881 animations to preview it. Tap a still emoji to send a sticker, or hold it to start a text message. With a draft open, tapping a still emoji inserts it at the cursor. |
| **Contacts and groups** | Add a friend by UID or QR code. Give them a private note, find groups by number, browse shared files and manage invitations, member roles and announcements. |
| **Calls** | Switch between voice and video. Enlarge a participant in a group call. To try a handoff, open Rinlo on another device signed in to the same account and accept the request there. |
| **Moments** | Arrange up to nine photos, GIFs and videos before posting. Swipe through a gallery or hold a supported motion photo to play it. Public posts can open in a browser. |
| **Reading and sharing** | Preview Markdown and other files. Choose the built-in browser, an external browser or a prompt each time. Search a conversation or a profile and jump to a result. |
| **Personalization** | Adjust glass effects and colors, change languages, and work with a side dock on tablets. Set defaults in Chat settings and manage pinning and notifications inside each conversation. |

### Privacy and test coverage

The emoji index and color font are bundled. Previewing or sending an animation can request that emoji from Google Fonts. A static version can be sent if the animation is unavailable.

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

### Try a conversation

1. **Meet a friend.** After signing in, open Contacts and look up a friend by UID. Confirm their profile before sending a request. A private remark helps you tell people with the same nickname apart.
2. **Make plans.** Open the conversation and tap **+** to send a photo, choose a location or start a call. Long-press a message to reply to it. Tap the quoted text later to find the original message.
3. **Set the right notifications.** Use the menu in a conversation to pin or mute that chat. For settings that apply across conversations, open **Me → Chat settings**. You can change voice playback speed or stop sharing when you're typing.
4. **Move to another phone.** Keep the old device signed in. After signing in on the new phone, complete history recovery and open an older message and attachment before removing the old device.

### Follow a feature in the code

Start with the [chat screen](shared-ui/src/commonMain/kotlin/io/github/kangqiovo/rinlo/ui/ChatRoomScreen.kt) and its [attachment menu](shared-ui/src/commonMain/kotlin/io/github/kangqiovo/rinlo/ui/ChatComposerTools.kt). The [conversation settings](shared-ui/src/commonMain/kotlin/io/github/kangqiovo/rinlo/ui/ConversationSettings.kt) belong to one room, while [chat preferences](shared-ui/src/commonMain/kotlin/io/github/kangqiovo/rinlo/ui/ChatSettingsPage.kt) apply across rooms. For posts, follow the [Moments page](shared-ui/src/commonMain/kotlin/io/github/kangqiovo/rinlo/ui/MomentsPage.kt) into the [media layout](shared-ui/src/commonMain/kotlin/io/github/kangqiovo/rinlo/ui/MomentsContent.kt).

The [launcher](apps/android/src/main/res/mipmap-anydpi-v33/ic_launcher.xml) and [in-app icon](shared-ui/src/androidMain/kotlin/io/github/kangqiovo/rinlo/ui/RinloBrandMark.android.kt) use the same foreground and background layers. Compare the [blue and white](docs/rinlo.png) and [black and blue](docs/rinlo-dark.png) versions. Android applies its own tint to monochrome notification icons.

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

- Map data © [OpenStreetMap contributors](https://www.openstreetmap.org/copyright) (ODbL).
- [Google Noto Emoji](https://googlefonts.github.io/noto-emoji-files/?view=docs) provides the animated artwork ([CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)) and the source list for the [localized catalog](shared-ui/src/commonMain/composeResources/files/noto-emoji.tsv). The original [Noto COLRv1 font](https://github.com/googlefonts/noto-emoji/tree/main/2D/fonts) ships under the [SIL Open Font License 1.1](apps/android/src/main/assets/noto-emoji/LICENSE).
- [Unicode Emoji 18.0](https://unicode.org/Public/18.0.0/emoji/emoji-test.txt) supplies the character sequences. Search terms in Simplified and Traditional Chinese come from [Unicode CLDR](https://github.com/unicode-org/cldr-json). The catalog includes the Unicode License v3.
- Speech recognition uses [Google ML Kit](https://developers.google.com/ml-kit/genai/speech-recognition/android) on supported devices, subject to the [ML Kit terms](https://developers.google.com/ml-kit/terms).
- Thanks to **ColdP** for [HyperChanger](https://github.com/ColdP/HyperChanger), a reference for the screen transitions.

## Source and licensing

Rinlo’s original client code is available for review. No project-wide open-source license has been granted for that code or the brand assets. Third-party components retain their own terms. See the [notices and build guide](BUILDING.md) for the included source, licenses and dataset attribution.

<p align="center"><sub>© KangQi 2026</sub></p>
