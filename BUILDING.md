# Building Rinlo for Android

[English overview](README.md) · [简体中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md)

## Build a debug APK

Use JDK 17 with Android SDK Platform 37.2, the matching Build Tools, NDK 28.2.13676358 and CMake 3.22.1. Set `ANDROID_HOME` or configure `sdk.dir` in a local, untracked `local.properties` file. The first build needs network access to Gradle and the dependency repositories.

```sh
./gradlew :apps:android:assembleDebug
```

On Windows use `gradlew.bat :apps:android:assembleDebug`. The APK appears in `apps/android/build/outputs/apk/debug/`. Android 13 (API 33) or later is required. Gradle uses your local Android debug certificate. The application ID `io.github.kangqiovo.rinlo.source.debug` keeps this build and its storage separate from official installations.

## Getting connected

This client snapshot opens the signed-out interface without a server. The placeholder `rinlo.invalid` is intentionally non-resolving. An independently configured Matrix service and compatible Rinlo extension endpoints are required for login, chat, posts and administration. Set the host in [ManagedAccountPolicy.kt](shared/src/commonMain/kotlin/io/github/kangqiovo/rinlo/session/ManagedAccountPolicy.kt) when those services are available.

The snapshot excludes backend implementations, deployment and signing credentials, official app updates, data transfer between official builds, Firebase project configuration and the downloadable agent runtime. Chat assistance uses example instructions. Review data handling before enabling external integrations. Keep local configuration and credentials out of version control.

## Rinlo Android 源码构建说明

这里提供 [Rinlo](https://github.com/KangQiovo/Rinlo) 安卓客户端的独立源码快照。项目使用 Kotlin Multiplatform、Compose Multiplatform、Miuix 和 Matrix。聊天与会话逻辑位于 `shared`，界面位于 `shared-ui`，Android 宿主、WebRTC 与原生媒体组件位于 `apps/android`。

### 构建调试包

使用 JDK 17，安装 Android SDK 平台 37.2、对应的 Build Tools、NDK 28.2.13676358 以及 CMake 3.22.1。最低运行环境为 Android 13（API 33）。通过 `ANDROID_HOME` 或未提交的 `local.properties` 配置 SDK 路径。

```sh
./gradlew :apps:android:assembleDebug
```

Windows 可用 `gradlew.bat` 执行同一任务。首次构建需要访问 Gradle 和依赖仓库。调试包生成在 `apps/android/build/outputs/apk/debug/`，使用开发者本机的 Android 调试签名和独立包名 `io.github.kangqiovo.rinlo.source.debug`。它与官方客户端分开安装，无法读取官方应用的数据。

### 功能范围

源码保留客户端与协议接口。默认服务域名 `rinlo.invalid` 为不可解析的占位符，构建后可查看未登录界面。登录、聊天、动态、管理等在线功能需要自行提供兼容的 Matrix 服务和 Rinlo 扩展接口，并在 `shared/src/commonMain/kotlin/io/github/kangqiovo/rinlo/session/ManagedAccountPolicy.kt` 中配置服务域名。仅有通用 Matrix 服务器无法提供全部功能。

此快照不包含服务器实现、官方账户、生产配置、签名、跨包迁移、官方软件更新、Firebase 项目配置或可下载的代理运行环境。聊天辅助使用独立的示例指令。自行接入第三方服务前，请先检查数据传输、授权和隐私设置。请勿将个人凭证、签名或本地配置提交到代码仓库。

## Third-party components / 第三方组件

See the [README](README.md) for project licensing. Third-party code, data and build tools retain their own licenses and attribution. 项目许可见 [README](README.zh-CN.md)，第三方代码、数据及构建工具保留各自的许可和署名。

- [AOSP 兼容代码及改动说明](third_party/aosp-reachability/README.md) 包含 [GPLv2 与 Classpath 例外](third_party/aosp-reachability/LICENSE)。源文件、构建转换和保留规则随附。
- [GIFLIB 源码说明](apps/android/src/main/cpp/third-party/giflib/README.md) 与 [许可](apps/android/src/main/cpp/third-party/giflib/COPYING) 随附。
- [机型对照表](shared-ui/src/commonMain/composeResources/files/mobile-models.tsv) 源自 [KHwang9883/MobileModels-csv](https://github.com/KHwang9883/MobileModels-csv/tree/ed049f91b91fd24927dabc4217906511c18f3d5c)，经整理和转换为 TSV 格式，沿用 [CC BY-NC-SA 4.0](https://creativecommons.org/licenses/by-nc-sa/4.0/)。
- [Noto Emoji 2D font](https://github.com/googlefonts/noto-emoji/tree/main/2D/fonts) © 2022 Google Inc. The [bundled font](apps/android/src/main/assets/noto-emoji/Noto-COLRv1.ttf) is unmodified and ships with its [SIL Open Font License 1.1](apps/android/src/main/assets/noto-emoji/LICENSE).
- [Emoji catalog](shared-ui/src/commonMain/composeResources/files/noto-emoji.tsv) derived from [Google Noto Emoji](https://googlefonts.github.io/noto-emoji-files/?view=docs), grouped, filtered and localized for Rinlo. Google's animations are available under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). [Unicode Emoji 18.0](https://unicode.org/Public/18.0.0/emoji/emoji-test.txt) and [CLDR](https://github.com/unicode-org/cldr-json) supply the sequences and Chinese search terms. The catalog includes the Unicode License v3.
- [Gradle Wrapper](https://github.com/gradle/gradle) 使用 [Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0)。其他库的版本和来源可查阅 [Gradle 版本目录](gradle/libs.versions.toml) 及应用的开源致谢页。
