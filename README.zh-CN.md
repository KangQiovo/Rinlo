<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/rinlo-dark.png">
    <img src="docs/rinlo.png" alt="Rinlo" width="108" height="108">
  </picture>
</p>
<h1 align="center">Rinlo</h1>
<p align="center"><strong>更简洁的聊天App</strong></p>
<p align="center">
  <a href="README.md">English</a> · <strong>简体中文</strong> · <a href="README.zh-TW.md">繁體中文</a>
</p>
<p align="center">
  <kbd>Android 13+</kbd> &nbsp; <kbd>Miuix</kbd> &nbsp; <kbd>Matrix</kbd> &nbsp; <kbd>WebRTC</kbd>
</p>

**Rinlo 是一款用 [Miuix](https://github.com/compose-miuix-ui/miuix) 打造的 Android 聊天客户端。** 你可以在私聊和群聊里交换加密消息，与亲友通话，或在动态里分享日常。当前源码对应 **0.3.0 Debug 构建 37**。

<p align="center">
  <a href="https://github.com/KangQiovo/Rinlo/releases/tag/android-v0.3.0-debug"><strong>Android Debug · 37</strong></a> &nbsp; | &nbsp;
  <a href="https://github.com/KangQiovo/Rinlo/releases/tag/android-v0.3.0-rc7"><strong>下载 Android RC7v2</strong></a> &nbsp; | &nbsp;
  <a href="BUILDING.md">从源码构建</a> &nbsp; | &nbsp;
  <a href="#致谢">致谢名单</a>
</p>

## 界面预览

<p align="center">
  <a href="docs/screenshots/sign-in.png"><img src="docs/screenshots/sign-in.png" width="23%" alt="深色登录页和蓝色双气泡图标"></a>
  <a href="docs/screenshots/chat.png"><img src="docs/screenshots/chat.png" width="23%" alt="私聊展开工具栏，可以选择照片、通话、位置和文件"></a>
  <a href="docs/screenshots/group.png"><img src="docs/screenshots/group.png" width="23%" alt="深色群设置，显示群主、群成员和邀请入口"></a>
  <a href="docs/screenshots/chat-settings.png"><img src="docs/screenshots/chat-settings.png" width="23%" alt="输入状态、原图发送与语音播放设置"></a>
</p>
<p align="center"><sub>登录 &nbsp; · &nbsp; 聊天工具栏 &nbsp; · &nbsp; 群设置 &nbsp; · &nbsp; 聊天设置</sub></p>

点击图片可查看原图。截图来自 **0.3.0 开发版**，深色界面使用 Android 17 模拟器，浅色界面使用 Android 16 模拟器。账号和对话均为虚构示例。可下载的 RC7v2 较早，界面与当前开发版有差异。

## 该下载哪个包

**[0.3.0 Debug 构建 37](https://github.com/KangQiovo/Rinlo/releases/tag/android-v0.3.0-debug)** 适用于 Android 13 及以上。它可调试，连接正式服务，与候选版独立安装，请在可信设备使用测试账号。本版新增定时消息横幅和活动页，支持通过直连通道刷新。选择直连收信后，重新打开应用和重启手机时的自动恢复默认开启，两项可分别关闭。聊天长文可折叠，复制时保留全文。

**RC7v2 是预发布版，最低支持 Android 13。** [RC7 发布页](https://github.com/KangQiovo/Rinlo/releases/tag/android-v0.3.0-rc7)同时保留了旧构建 25。下载新版请认准**构建号 26**，文件名中的星号代表八位修订号。两个官方安装包都会连接实际运营的 Rinlo 服务，安装后仍需注册或登录。

| 下载 | 适用情况 |
| --- | --- |
| [RC7v2 候选包](https://github.com/KangQiovo/Rinlo/releases/tag/android-v0.3.0-rc7) | 选择 `Rinlo-0.3.0-rc7v2-26-*.apk`，修订号之后紧接 `.apk`。沿用正式版包名和签名，可以覆盖兼容的旧正式版并保留本地数据。 |
| [迁移 Debug](https://github.com/KangQiovo/Rinlo/releases/tag/android-v0.3.0-rc7) | 选择 `Rinlo-0.3.0-rc7v2-26-*-migration-debug.apk`，供此前使用同签名 Debug 的测试者迁移设置。它与候选包分开存储数据，允许调试。建议仅在可信设备上使用测试账号。 |

下载 [SHA256SUMS-rc7v2](https://github.com/KangQiovo/Rinlo/releases/download/android-v0.3.0-rc7/SHA256SUMS-rc7v2) 后，按完整文件名核对安装包摘要。确认旧消息和附件能打开之前，请保留旧设备和恢复资料。若系统提示签名冲突，先核对已装版本，避免卸载时丢失数据。

<details>
<summary><strong>从 Debug 迁移到 RC7v2</strong></summary>

1. 在同一台手机的两个应用中登录同一 UID，等待会话列表加载完成。
2. 在 Debug 打开「聊天设置 → 聊天存储 → 本地数据迁移」，点击「开始迁移」，保留此页面。
3. 五分钟内切到 RC7v2，在相同位置点击「从 Debug 接收」。每次授权只可接收一次。

可迁移外观、语言、聊天与通知设置、好友和群备注、会话偏好及排序。已有备注和更严格的隐私设置会保留。聊天记录和附件单独同步，解密可能需要旧设备或备份口令。登录凭据、密钥、草稿和缓存不会随设置迁移。

</details>

## 在 Rinlo 里能做什么

| 场景 | 用法 |
| --- | --- |
| **聊天** | 发送文字、语音、照片、GIF、视频、文件、位置和名片。点击引用可找回原文，长按消息可回复、复制或多选转发。 |
| **Noto 表情** | 点击加号左边的笑脸，可搜索 3,953 个表情，其中 881 个有动画。长按动图可以预览。输入框为空时点按静态表情可单独发送，长按可插入文字。有草稿时点按静态表情即可插到光标处。 |
| **联系人和群聊** | 通过 UID 或二维码添加好友，给好友写仅自己可见的备注。按群号查找群聊，查看群文件，管理邀请、成员角色和群公告。 |
| **通话** | 语音和视频可相互切换，群通话中可单独放大成员画面。尝试转接时，请让登录同一账号的另一台设备打开 Rinlo，在前台接受请求。 |
| **动态** | 一条动态最多混排九项照片、GIF 和视频，发布前可调整顺序。预览时左右滑动切换，长按播放受支持的实况照片。公开动态可通过网页链接浏览。 |
| **阅读和分享** | 预览 Markdown 等文件。网页链接可在应用内、外部浏览器打开，也可每次询问。搜索聊天和个人主页动态后，点击结果直达原文。 |
| **个性化** | 调整玻璃效果和配色，切换语言，在平板上使用侧边栏。聊天设置管理通用偏好，单个会话可以独立设置置顶和通知。 |

### 隐私与测试范围

表情目录和彩色字体随包提供。预览或发送动图时，应用可能向 Google Fonts 请求所选表情。动图不可用时可发送对应静态图。

私聊和群聊支持 Matrix 端到端加密。登录确认账号身份，读取旧的加密记录还需要相应密钥。**拿到公开动态链接的人都可以浏览帖子**，包括昵称、UID、发布时间，以及可用的机型、应用版本和归属地信息。分享前请检查内容。开启可选的 AI 功能时，所选内容可能会发送给配置的服务商。

Android 13、16 模拟器已检查页面操作、媒体、网页渲染和覆盖安装。不同厂商的实况照片、跨网通话接管、后台消息投递、旧账号历史恢复与 DeepSeek 真账号登录仍需实机验证。若相册只提供静态照片，应用无法还原其中缺失的视频。

## 从源码构建

按[构建指南](BUILDING.md)安装 JDK 17 和 Android 工具，在项目根目录运行以下命令。

```sh
./gradlew :apps:android:assembleDebug
```

本地生成的开发包使用独立包名 `io.github.kangqiovo.rinlo.source.debug` 和占位域名 `rinlo.invalid`，可以直接查看未登录界面。联网需要兼容的 Matrix 服务及 Rinlo 扩展接口。公开快照不含服务端、生产配置、签名凭据、官方更新服务、官方包之间的迁移桥接和按需下载的助手运行环境。自行构建的 APK 与上面的官方安装包有这些差异。

| 源码入口 | 内容 |
| --- | --- |
| [shared](shared/) | Kotlin Multiplatform 会话、房间状态、消息同步和加密 |
| [shared-ui](shared-ui/) | Compose Multiplatform 页面、Miuix 组件、主题和三语资源 |
| [apps/android](apps/android/) | WebRTC 通话、系统通知、媒体处理、WebView 和本地存储 |
| [依赖版本目录](gradle/libs.versions.toml) | Kotlin、Compose、Miuix、Trixnity 和 Android 工具链版本 |

### 从添加好友到换机

1. **找到好友。** 登录后在联系人页按 UID 搜索，核对资料再发送申请。遇到同名好友，可以设置只有自己能看见的备注。
2. **约个地方见面。** 在聊天框点 **＋** 发送照片、分享位置或发起通话。长按消息可以引用回复，之后点一下引用内容就能回到原文。
3. **调整提醒。** 只想让一个群安静下来，在该群右上角的会话设置中开启免打扰就行。想调整所有会话的语音播放速度或关闭输入状态共享，进入 **我 → 聊天设置**。
4. **换手机。** 先让旧设备保持登录。在新设备上登录并完成聊天记录恢复，实际打开一条旧消息和一份附件，确认可读后再移除旧设备。

### 从界面找到源码

想了解一条消息的交互，可以从[聊天页](shared-ui/src/commonMain/kotlin/io/github/kangqiovo/rinlo/ui/ChatRoomScreen.kt)和[聊天工具栏](shared-ui/src/commonMain/kotlin/io/github/kangqiovo/rinlo/ui/ChatComposerTools.kt)开始。[会话设置](shared-ui/src/commonMain/kotlin/io/github/kangqiovo/rinlo/ui/ConversationSettings.kt)只针对当前会话，[聊天设置](shared-ui/src/commonMain/kotlin/io/github/kangqiovo/rinlo/ui/ChatSettingsPage.kt)管理通用偏好。动态的页面切换和内容排版分别见[动态页](shared-ui/src/commonMain/kotlin/io/github/kangqiovo/rinlo/ui/MomentsPage.kt)与[图文组件](shared-ui/src/commonMain/kotlin/io/github/kangqiovo/rinlo/ui/MomentsContent.kt)。

[桌面入口](apps/android/src/main/res/mipmap-anydpi-v33/ic_launcher.xml)和[应用内图标](shared-ui/src/androidMain/kotlin/io/github/kangqiovo/rinlo/ui/RinloBrandMark.android.kt)共用前景和背景图层。可分别查看[蓝白版](docs/rinlo.png)和[黑蓝版](docs/rinlo-dark.png)。通知栏使用双气泡单色轮廓，由 Android 系统着色。

## 反馈问题

在 [Issues](https://github.com/KangQiovo/Rinlo/issues) 提交构建号、Android 版本、机型、复现步骤和实际结果。网页问题请补充 WebView 版本。截图和日志请先移除昵称、消息、账号、地址和凭据。

## 致谢

感谢以下社区、维护者和贡献者。客户端使用的组件和数据、在线服务以及设计参考分别列出。

| 项目 | 作者与团队 | 用途 |
| --- | --- | --- |
| [Miuix](https://github.com/compose-miuix-ui/miuix) | compose-miuix-ui | 组件、图标和玻璃效果 |
| [Kotlin](https://kotlinlang.org/), [Coroutines](https://github.com/Kotlin/kotlinx.coroutines), [Serialization](https://github.com/Kotlin/kotlinx.serialization) | JetBrains | 共享逻辑、异步任务和 JSON |
| [Compose Multiplatform](https://github.com/JetBrains/compose-multiplatform) | JetBrains | 界面和本地化资源 |
| [AndroidX](https://github.com/androidx/androidx), [Media3](https://github.com/androidx/media), [apksig](https://android.googlesource.com/platform/tools/apksig/) | Android Open Source Project | 导航、Room、后台任务、媒体和 APK 校验 |
| [Matrix](https://spec.matrix.org/) | Matrix.org Foundation | 消息协议标准 |
| [Trixnity](https://github.com/connect2x-de/trixnity), [Lognity](https://gitlab.com/connect2x/lognity) | connect2x GmbH | Matrix 客户端、同步和日志 |
| [vodozemac](https://github.com/matrix-org/vodozemac), [JNI](https://gitlab.com/connect2x/trixnity/trixnity-vodozemac-binaries) | matrix-org, connect2x | Olm 和 Megolm 加密 |
| [SQLitenity](https://gitlab.com/connect2x/sqlitenity) | connect2x GmbH, Felix Hilgers | 本地数据库驱动 |
| [SQLite3 Multiple Ciphers](https://github.com/utelle/SQLite3MultipleCiphers/tree/v2.5.1) | Ulrich Telle | SQLitenity 中的 SQLite 加密 |
| [Ktor](https://ktor.io/), [OkHttp](https://square.github.io/okhttp/), [Okio](https://square.github.io/okio/) | JetBrains, Square | 网络请求与文件读写 |
| [Koin](https://insert-koin.io/) | Arnaud Giuliani | 依赖注入 |
| [WebRTC](https://webrtc.org/), [Android SDK](https://github.com/webrtc-sdk/android) | WebRTC project authors, webrtc-sdk | 音视频通话 |
| [ZXing](https://github.com/zxing/zxing) | ZXing | 好友与验证器二维码 |
| [GIFLIB](apps/android/src/main/cpp/third-party/giflib/README.md) | Gershon Elber, Eric S. Raymond, Otto Moerbeek | GIF 解码与无损优化 |
| [Firebase Cloud Messaging](https://github.com/firebase/firebase-android-sdk/tree/main/firebase-messaging) | Google, Firebase | 已配置服务的消息推送 |
| [AOSP libcore](third_party/aosp-reachability/README.md) | AOSP, Oracle | JNI 兼容代码 |
| [MobileModels-csv](https://github.com/KHwang9883/MobileModels-csv/tree/ed049f91b91fd24927dabc4217906511c18f3d5c) | KHwang9883 | 机型表整理为 TSV，沿用 [CC BY-NC-SA 4.0](https://creativecommons.org/licenses/by-nc-sa/4.0/) |
| [Gradle](https://github.com/gradle/gradle), [ASM](https://asm.ow2.io/) | Gradle, OW2 | 构建与字节码转换 |

### 服务和设计参考

- 地图数据 © [OpenStreetMap 贡献者](https://www.openstreetmap.org/copyright)（ODbL）。
- [Google Noto Emoji](https://googlefonts.github.io/noto-emoji-files/?view=docs) 提供动态表情（[CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)）和[本地化表情目录](shared-ui/src/commonMain/composeResources/files/noto-emoji.tsv)的原始列表。随附的 [Noto COLRv1 字体](https://github.com/googlefonts/noto-emoji/tree/main/2D/fonts) 保留原文件与 [SIL 开放字体许可证 1.1](apps/android/src/main/assets/noto-emoji/LICENSE)。
- 字符序列来自 [Unicode Emoji 18.0](https://unicode.org/Public/18.0.0/emoji/emoji-test.txt)，简繁中文搜索词来自 [Unicode CLDR](https://github.com/unicode-org/cldr-json)。表情目录中附有 Unicode 许可证第 3 版。
- 受支持设备上的语音识别使用 [Google ML Kit](https://developers.google.com/ml-kit/genai/speech-recognition/android)，适用 [ML Kit 条款](https://developers.google.com/ml-kit/terms)。
- 感谢 **ColdP** 的 [HyperChanger](https://github.com/ColdP/HyperChanger)，其页面过渡为 Rinlo 的无缝动画提供了参考。

## 源码与许可

Rinlo 自有客户端代码公开供查阅。自有代码及品牌素材尚未授予项目级开源许可。第三方组件沿用各自条款，随附源码、许可和数据来源见[构建与第三方声明](BUILDING.md)。

<p align="center"><sub>© KangQi 2026</sub></p>
