<p align="center">
  <img src="docs/rinlo.png" alt="Rinlo" width="108" height="108">
</p>
<h1 align="center">Rinlo</h1>
<p align="center"><strong>和親友，分享日常。</strong></p>
<p align="center">
  <a href="README.md">English</a> · <a href="README.zh-CN.md">简体中文</a> · <strong>繁體中文</strong>
</p>
<p align="center">
  <kbd>Android 13+</kbd> &nbsp; <kbd>Miuix</kbd> &nbsp; <kbd>Matrix</kbd> &nbsp; <kbd>WebRTC</kbd>
</p>

**Rinlo 是一款以 [Miuix](https://github.com/compose-miuix-ui/miuix) 打造的聊天用戶端。** Android 用戶端首個公開原始碼版本以 **0.3.0 RC7** 為基礎。你可以和親友傳訊息、開群組、打語音或視訊電話，也可以在動態裡分享近況。私聊和群組聊天皆支援端對端加密。

| 功能 | 使用方式 |
| --- | --- |
| **聊天** | 在私聊和群組裡傳送語音訊息和檔案。點一下引用，就能跳回原始訊息。 |
| **通話** | 隨時切換語音和視訊，輕點即可放大單人畫面。換裝置時，可以用同一帳號接續通話。 |
| **動態** | 照片、GIF 和影片可以混排，發佈前拖曳調整順序。長按原況照片即可播放，公開動態還可以產生網頁連結分享。 |
| **外觀** | 自由調整玻璃效果和主題，平板可用側邊導覽列。介面支援繁體中文、簡體中文和英文。 |

## 建置 Android 用戶端

依照[建置指南](BUILDING.md)安裝 JDK 17 和 Android 工具，在儲存庫根目錄執行以下指令。

```sh
./gradlew :apps:android:assembleDebug
```

偵錯版可與官方用戶端同時安裝，開啟後即可查看登入畫面。**若要連線使用**，請將預設的 `rinlo.invalid` 換成相容服務的網域。登入和動態等功能還需要 Matrix 以外的 Rinlo 擴充介面。此儲存庫不含伺服器端實作和正式環境的憑證。

## 閱讀原始碼

- [`shared`](shared/) — 用 Kotlin Multiplatform 實作工作階段和聊天邏輯，透過 Trixnity 和 vodozemac 串接 Matrix。
- [`shared-ui`](shared-ui/) — Compose Multiplatform 畫面、Miuix 元件、主題和多語系資源。
- [`apps/android`](apps/android/) — Android 系統整合、WebRTC 通話、媒體處理和內建瀏覽器。

[建置指南與第三方授權](BUILDING.md)

## 原始碼與授權

自有程式碼與品牌標誌尚未授予開源授權。[第三方元件與機型資料](BUILDING.md)沿用各自的授權條款。

<p align="center"><sub>© KangQi 2026</sub></p>
