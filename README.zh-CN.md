<p align="center">
  <img src="docs/rinlo.png" alt="Rinlo" width="108" height="108">
</p>
<h1 align="center">Rinlo</h1>
<p align="center"><strong>和亲友，分享日常。</strong></p>
<p align="center">
  <a href="README.md">English</a> · <strong>简体中文</strong> · <a href="README.zh-TW.md">繁體中文</a>
</p>
<p align="center">
  <kbd>Android 13+</kbd> &nbsp; <kbd>Miuix</kbd> &nbsp; <kbd>Matrix</kbd> &nbsp; <kbd>WebRTC</kbd>
</p>

**Rinlo 是一款用 [Miuix](https://github.com/compose-miuix-ui/miuix) 打造的聊天客户端。** Android 客户端首个公开源码版本基于 **0.3.0 RC7**。你可以和亲友聊私信、开群聊、打音视频电话，也可以在动态里分享近况。私聊和群聊支持端到端加密。

| 功能 | 使用方式 |
| --- | --- |
| **聊天** | 在私聊和群聊里发送语音和文件。点一下引用，就能跳回原消息。 |
| **通话** | 语音和视频随时切换，轻点放大单人画面。换设备时，可以用同一账号接续通话。 |
| **动态** | 照片、GIF 和视频可以混排，发布前拖动调整顺序。长按实况照片即可播放，公开动态还可以生成网页链接分享。 |
| **外观** | 自由调节玻璃效果和主题，平板可用侧边导航栏。界面支持简体中文、繁体中文和英语。 |

## 构建 Android 客户端

按[构建指南](BUILDING.md)安装 JDK 17 和 Android 工具，在仓库根目录运行以下命令。

```sh
./gradlew :apps:android:assembleDebug
```

调试包可与官方客户端同时安装，打开即可查看登录界面。**如需联网使用**，请将占位域名 `rinlo.invalid` 换成兼容服务的域名。登录和动态等功能还依赖 Matrix 之外的 Rinlo 扩展接口。此仓库不包含服务端实现和生产凭据。

## 阅读源码

- [`shared`](shared/) — 用 Kotlin Multiplatform 实现会话与聊天逻辑，通过 Trixnity 和 vodozemac 接入 Matrix。
- [`shared-ui`](shared-ui/) — Compose Multiplatform 页面、Miuix 组件、主题和多语言资源。
- [`apps/android`](apps/android/) — Android 系统集成、WebRTC 通话、媒体处理和内置浏览器。

[构建指南与第三方许可](BUILDING.md)

## 源码与许可

自有代码和品牌标识尚未授予开源许可。[第三方组件及机型数据](BUILDING.md)沿用各自的许可。

<p align="center"><sub>© KangQi 2026</sub></p>
