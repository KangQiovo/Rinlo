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

**Rinlo is a chat client built with [Miuix](https://github.com/compose-miuix-ui/miuix).** This first public release of the Android source is based on **0.3.0 RC7**. It brings end-to-end encrypted chats, voice and video calls, and a shared feed called Moments into one app.

| Feature | What you can do |
| --- | --- |
| **Chat** | Send voice notes and files in direct or group chats. Tap a quote to jump back to the original message. |
| **Calls** | Switch between voice and video, enlarge a participant’s video, or move a call to another device signed in to the same account. |
| **Moments** | Arrange photos, GIFs and videos before posting. Press and hold a motion photo to play it. Share a public post with a web link. |
| **Interface** | Adjust the glass effect, switch themes, and use a side dock on tablets. The interface is available in English, Simplified Chinese and Traditional Chinese. |

## Build the Android client

Set up JDK 17 and the Android tools listed in the [build guide](BUILDING.md), then run the following from the repository root.

```sh
./gradlew :apps:android:assembleDebug
```

The debug app installs alongside the official client. You can explore the sign-in screen immediately. **To go online**, replace the placeholder host `rinlo.invalid` with a compatible service. Sign-in and Moments depend on Rinlo extensions in addition to Matrix. The server and production credentials are outside this repository.

## Explore the source

- [`shared`](shared/) — Kotlin Multiplatform session and chat logic, including Matrix integration with Trixnity and vodozemac.
- [`shared-ui`](shared-ui/) — Compose Multiplatform screens, Miuix components, themes and translations.
- [`apps/android`](apps/android/) — Android platform integration, WebRTC calls, media processing and the in-app browser.

[Build guide and third-party notices](BUILDING.md)

## Source and licenses

Rinlo’s original code is available for review. No open-source license has been granted for the code or brand assets. [Third-party components and the device catalog](BUILDING.md) retain their own licenses.

<p align="center"><sub>© KangQi 2026</sub></p>
