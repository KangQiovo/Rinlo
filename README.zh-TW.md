<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/rinlo-dark.png">
    <img src="docs/rinlo.png" alt="Rinlo" width="108" height="108">
  </picture>
</p>
<h1 align="center">Rinlo</h1>
<p align="center"><strong>更簡潔的聊天App</strong></p>
<p align="center">
  <a href="README.md">English</a> · <a href="README.zh-CN.md">简体中文</a> · <strong>繁體中文</strong>
</p>
<p align="center">
  <kbd>Android 13+</kbd> &nbsp; <kbd>Miuix</kbd> &nbsp; <kbd>Matrix</kbd> &nbsp; <kbd>WebRTC</kbd>
</p>

**Rinlo 是一款以 [Miuix](https://github.com/compose-miuix-ui/miuix) 打造的 Android 聊天用戶端。** 你可以和親友傳送加密訊息、打語音或視訊電話，也可以在動態裡分享近況。目前原始碼對應 **0.3.0 Debug 組建 37**。

<p align="center">
  <a href="https://github.com/KangQiovo/Rinlo/releases/tag/android-v0.3.0-debug"><strong>Android Debug · 37</strong></a> &nbsp; | &nbsp;
  <a href="https://github.com/KangQiovo/Rinlo/releases/tag/android-v0.3.0-rc7"><strong>下載 Android RC7v2</strong></a> &nbsp; | &nbsp;
  <a href="BUILDING.md">從原始碼建置</a> &nbsp; | &nbsp;
  <a href="#致謝">致謝名單</a>
</p>

## 介面預覽

<p align="center">
  <a href="docs/screenshots/sign-in.png"><img src="docs/screenshots/sign-in.png" width="23%" alt="深色登入畫面和藍色雙氣泡圖示"></a>
  <a href="docs/screenshots/chat.png"><img src="docs/screenshots/chat.png" width="23%" alt="在對話中展開工具列，可選擇相片、通話、位置和檔案"></a>
  <a href="docs/screenshots/group.png"><img src="docs/screenshots/group.png" width="23%" alt="深色群組設定，顯示群主、成員與邀請選項"></a>
  <a href="docs/screenshots/chat-settings.png"><img src="docs/screenshots/chat-settings.png" width="23%" alt="輸入狀態、原圖傳送與語音播放設定"></a>
</p>
<p align="center"><sub>登入 &nbsp; · &nbsp; 聊天工具列 &nbsp; · &nbsp; 群組設定 &nbsp; · &nbsp; 聊天設定</sub></p>

點選圖片可查看原圖。畫面擷取自 **0.3.0 開發版**，深色介面使用 Android 17 模擬器，淺色介面使用 Android 16 模擬器。帳號與對話均為虛構範例。可下載的 RC7v2 較早，介面與目前開發版有差異。

## 選擇安裝檔

**[0.3.0 Debug 組建 37](https://github.com/KangQiovo/Rinlo/releases/tag/android-v0.3.0-debug)** 適用於 Android 13 以上版本。此版本可偵錯，連線至正式服務，與候選版分開安裝。請在可信任的裝置使用測試帳號。本版加入排程訊息橫幅與活動頁，支援透過直連通道更新。選擇直連收信後，重新開啟應用程式及重新開機時預設自動恢復，兩項皆可個別關閉。聊天長文可收合，複製時保留全文。

**RC7v2 是預覽版本，需使用 Android 13 或更新版本。** [RC7 發佈頁](https://github.com/KangQiovo/Rinlo/releases/tag/android-v0.3.0-rc7)也保留了舊版的組建 25。下載新版請選擇**組建編號 26**，檔名中的星號代表八位修訂碼。兩個官方安裝檔都會連線至正式營運的 Rinlo 服務，安裝後仍需註冊或登入。

| 下載 | 適用情況 |
| --- | --- |
| [RC7v2 候選版](https://github.com/KangQiovo/Rinlo/releases/tag/android-v0.3.0-rc7) | 選擇 `Rinlo-0.3.0-rc7v2-26-*.apk`，修訂碼之後緊接 `.apk`。沿用正式版的套件名稱與簽章，可直接更新相容的舊版並保留本機資料。 |
| [移轉用 Debug](https://github.com/KangQiovo/Rinlo/releases/tag/android-v0.3.0-rc7) | 選擇 `Rinlo-0.3.0-rc7v2-26-*-migration-debug.apk`，供先前使用相同簽章 Debug 版的測試者移轉設定。此版本允許偵錯，與候選版分開儲存資料。建議只在可信任的裝置上使用測試帳號。 |

下載 [SHA256SUMS-rc7v2](https://github.com/KangQiovo/Rinlo/releases/download/android-v0.3.0-rc7/SHA256SUMS-rc7v2) 後，依完整檔名核對檔案雜湊值。確認能開啟過去的訊息和附件前，請保留舊裝置與復原資料。若系統提示簽章不符，請先核對已安裝的版本，避免解除安裝時遺失資料。

<details>
<summary><strong>從 Debug 移轉至 RC7v2</strong></summary>

1. 在同一支手機的兩個應用程式登入相同 UID，等候對話清單載入完成。
2. 在 Debug 開啟「聊天設定 → 聊天儲存空間 → 本機資料移轉」，點選「開始移轉」，讓這個頁面保持開啟。
3. 五分鐘內切換至 RC7v2，在相同位置點選「從 Debug 接收」。每次授權只能接收一次。

可移轉外觀、語言、聊天與通知設定、好友和群組備註、對話偏好與排序。既有備註和較嚴格的隱私設定會保留。聊天記錄及附件會另外同步，解密可能需要舊裝置或備份密碼。登入憑證、金鑰、草稿和快取不會隨設定移轉。

</details>

## 認識 Rinlo

| 情境 | 用法 |
| --- | --- |
| **聊天** | 傳送文字、語音、相片、GIF、影片、檔案、位置及名片。點選引用內容可跳至原文，長按訊息即可回覆、複製或多選轉傳。 |
| **Noto 表情** | 點選加號左邊的笑臉，可搜尋 3,953 個表情，其中 881 個有動畫。長按動圖可預覽。輸入框空白時，點選靜態表情可單獨傳送，長按可插入文字。有草稿時，點選靜態表情會直接插入游標位置。 |
| **聯絡人和群組** | 透過 UID 或 QR Code 加入好友，為好友設定只有自己看得到的備註。依群組編號搜尋群組、瀏覽共用檔案，管理邀請、成員角色與公告。 |
| **通話** | 在語音與視訊之間切換，放大群組通話中個別成員的畫面。要試用通話移轉，請在另一台登入相同帳號的裝置開啟 Rinlo，在前景接受請求。 |
| **動態** | 每則動態可混合排列最多九項相片、GIF 與影片，發佈前可調整順序。預覽時左右滑動切換，長按播放支援的原況照片。公開貼文可以網頁連結瀏覽。 |
| **閱讀與分享** | 預覽 Markdown 等檔案。網頁連結可選用內建或外部瀏覽器，也可每次詢問。搜尋聊天記錄或個人頁面的動態，點選結果就能跳至原文。 |
| **個人化** | 調整玻璃效果與配色、切換語言，在平板使用側邊欄。聊天設定可管理通用偏好，也可為每個對話分別設定置頂與通知。 |

### 隱私與測試範圍

應用程式內含表情目錄和彩色字型。預覽或傳送動圖時，應用程式可能向 Google Fonts 請求所選表情。無法取得動圖時可傳送對應的靜態圖。

私聊與群組聊天支援 Matrix 端對端加密。登入能確認帳號身分，讀取較早的加密記錄還需要對應金鑰。**任何取得公開連結的人都能檢視貼文**，包括暱稱、UID、發佈時間，以及可取得的裝置型號、應用程式版本和所在地區資訊。分享前請檢查內容。啟用選用的 AI 功能時，所選內容可能會傳送給設定的服務供應商。

Android 13 與 16 模擬器已檢查頁面操作、媒體、網頁顯示與覆蓋安裝。各廠牌的原況照片、跨網路移轉通話、背景通知、舊帳號聊天記錄復原與 DeepSeek 實際登入仍待實機驗證。相簿若只提供靜態相片，應用程式無法還原缺少的影片。

## 從原始碼建置

依照[建置指南](BUILDING.md)安裝 JDK 17 和 Android 工具，在專案根目錄執行以下指令。

```sh
./gradlew :apps:android:assembleDebug
```

開發版使用獨立的套件名稱 `io.github.kangqiovo.rinlo.source.debug` 及預留網域 `rinlo.invalid`，可直接檢視未登入的畫面。線上功能需要相容的 Matrix 服務和 Rinlo 擴充介面。公開原始碼不含伺服器、正式環境設定、簽署憑證、官方更新服務、官方版本間的移轉介面與按需下載的助理執行環境。自行建置的 APK 與上方的官方安裝檔有這些差異。

| 原始碼入口 | 內容 |
| --- | --- |
| [shared](shared/) | Kotlin Multiplatform 工作階段、聊天室狀態、訊息同步與加密 |
| [shared-ui](shared-ui/) | Compose Multiplatform 畫面、Miuix 元件、佈景主題與三語資源 |
| [apps/android](apps/android/) | WebRTC 通話、系統通知、媒體處理、WebView 和本機儲存 |
| [相依套件版本](gradle/libs.versions.toml) | Kotlin、Compose、Miuix、Trixnity 和 Android 工具鏈版本 |

### 從加入好友到換手機

1. **找到好友。** 登入後在聯絡人頁面以 UID 搜尋，確認個人資料後再送出邀請。遇到同名好友，可以加上只有自己看得見的備註。
2. **約個地方碰面。** 在聊天輸入列點選 **＋** 傳送相片、分享位置或發起通話。長按訊息可以引用回覆，之後點選引用內容就能回到原文。
3. **調整通知。** 若只想將一個群組設為靜音，打開該群組右上角的設定即可。若要調整所有對話的語音播放速度或關閉輸入狀態分享，請前往 **我 → 聊天設定**。
4. **換手機。** 先讓舊裝置保持登入。在新裝置上登入並完成聊天記錄復原，實際開啟一則舊訊息和一份附件，確認能讀取後再移除舊裝置。

### 從畫面找到原始碼

想了解訊息的操作方式，可以從[聊天頁面](shared-ui/src/commonMain/kotlin/io/github/kangqiovo/rinlo/ui/ChatRoomScreen.kt)和[聊天工具列](shared-ui/src/commonMain/kotlin/io/github/kangqiovo/rinlo/ui/ChatComposerTools.kt)開始。[個別對話設定](shared-ui/src/commonMain/kotlin/io/github/kangqiovo/rinlo/ui/ConversationSettings.kt)只影響目前的對話，[聊天設定](shared-ui/src/commonMain/kotlin/io/github/kangqiovo/rinlo/ui/ChatSettingsPage.kt)則管理共用偏好。動態的頁面切換與內容排版分別見[動態頁面](shared-ui/src/commonMain/kotlin/io/github/kangqiovo/rinlo/ui/MomentsPage.kt)與[圖文元件](shared-ui/src/commonMain/kotlin/io/github/kangqiovo/rinlo/ui/MomentsContent.kt)。

[桌面入口](apps/android/src/main/res/mipmap-anydpi-v33/ic_launcher.xml)和[應用程式內的圖示](shared-ui/src/androidMain/kotlin/io/github/kangqiovo/rinlo/ui/RinloBrandMark.android.kt)共用前景和背景圖層。可分別查看[藍白版](docs/rinlo.png)與[黑藍版](docs/rinlo-dark.png)。通知列採用雙氣泡單色輪廓，由 Android 系統著色。

## 回報問題

請在 [Issues](https://github.com/KangQiovo/Rinlo/issues) 提供組建編號、Android 版本、裝置型號、重現步驟與實際結果。網頁問題請附上 WebView 版本。請先移除截圖與記錄中的暱稱、訊息、帳號、位址及憑證。

## 致謝

感謝以下社群、維護者和貢獻者。以下分別列出用戶端採用的元件與資料、線上服務和設計參考。

| 專案 | 作者與團隊 | 用途 |
| --- | --- | --- |
| [Miuix](https://github.com/compose-miuix-ui/miuix) | compose-miuix-ui | 元件、圖示和玻璃效果 |
| [Kotlin](https://kotlinlang.org/), [Coroutines](https://github.com/Kotlin/kotlinx.coroutines), [Serialization](https://github.com/Kotlin/kotlinx.serialization) | JetBrains | 共用邏輯、非同步工作和 JSON |
| [Compose Multiplatform](https://github.com/JetBrains/compose-multiplatform) | JetBrains | 畫面和在地化資源 |
| [AndroidX](https://github.com/androidx/androidx), [Media3](https://github.com/androidx/media), [apksig](https://android.googlesource.com/platform/tools/apksig/) | Android Open Source Project | 導覽、Room、背景工作、媒體和 APK 驗證 |
| [Matrix](https://spec.matrix.org/) | Matrix.org Foundation | 訊息通訊協定 |
| [Trixnity](https://github.com/connect2x-de/trixnity), [Lognity](https://gitlab.com/connect2x/lognity) | connect2x GmbH | Matrix 用戶端、同步和記錄 |
| [vodozemac](https://github.com/matrix-org/vodozemac), [JNI](https://gitlab.com/connect2x/trixnity/trixnity-vodozemac-binaries) | matrix-org, connect2x | Olm 和 Megolm 加密 |
| [SQLitenity](https://gitlab.com/connect2x/sqlitenity) | connect2x GmbH, Felix Hilgers | 本機資料庫驅動程式 |
| [SQLite3 Multiple Ciphers](https://github.com/utelle/SQLite3MultipleCiphers/tree/v2.5.1) | Ulrich Telle | SQLitenity 中的 SQLite 加密 |
| [Ktor](https://ktor.io/), [OkHttp](https://square.github.io/okhttp/), [Okio](https://square.github.io/okio/) | JetBrains, Square | 網路請求與檔案讀寫 |
| [Koin](https://insert-koin.io/) | Arnaud Giuliani | 相依性注入 |
| [WebRTC](https://webrtc.org/), [Android SDK](https://github.com/webrtc-sdk/android) | WebRTC project authors, webrtc-sdk | 語音和視訊通話 |
| [ZXing](https://github.com/zxing/zxing) | ZXing | 好友與驗證器 QR Code |
| [GIFLIB](apps/android/src/main/cpp/third-party/giflib/README.md) | Gershon Elber, Eric S. Raymond, Otto Moerbeek | GIF 解碼與無損最佳化 |
| [Firebase Cloud Messaging](https://github.com/firebase/firebase-android-sdk/tree/main/firebase-messaging) | Google, Firebase | 已設定服務的推播通知 |
| [AOSP libcore](third_party/aosp-reachability/README.md) | AOSP, Oracle | JNI 相容程式碼 |
| [MobileModels-csv](https://github.com/KHwang9883/MobileModels-csv/tree/ed049f91b91fd24927dabc4217906511c18f3d5c) | KHwang9883 | 機型資料轉為 TSV，沿用 [CC BY-NC-SA 4.0](https://creativecommons.org/licenses/by-nc-sa/4.0/) |
| [Gradle](https://github.com/gradle/gradle), [ASM](https://asm.ow2.io/) | Gradle, OW2 | 建置與位元組碼轉換 |

### 服務與設計參考

- 地圖資料 © [OpenStreetMap 貢獻者](https://www.openstreetmap.org/copyright)（ODbL）。
- [Google Noto Emoji](https://googlefonts.github.io/noto-emoji-files/?view=docs) 提供動態表情（[CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)）和[在地化表情目錄](shared-ui/src/commonMain/composeResources/files/noto-emoji.tsv)的原始清單。隨附的 [Noto COLRv1 字型](https://github.com/googlefonts/noto-emoji/tree/main/2D/fonts) 保留原檔與 [SIL 開放字型授權條款 1.1](apps/android/src/main/assets/noto-emoji/LICENSE)。
- 字元序列來自 [Unicode Emoji 18.0](https://unicode.org/Public/18.0.0/emoji/emoji-test.txt)，簡繁中文搜尋詞來自 [Unicode CLDR](https://github.com/unicode-org/cldr-json)。表情目錄中附有 Unicode 授權條款第 3 版。
- 支援的裝置使用 [Google ML Kit](https://developers.google.com/ml-kit/genai/speech-recognition/android) 進行語音辨識，適用 [ML Kit 條款](https://developers.google.com/ml-kit/terms)。
- 感謝 **ColdP** 的 [HyperChanger](https://github.com/ColdP/HyperChanger)，其畫面轉場為 Rinlo 的無縫動畫提供了參考。

## 原始碼與授權

Rinlo 自有用戶端原始碼公開供查閱。自有程式碼與品牌素材尚未採用專案層級的開放原始碼授權。第三方元件沿用各自的條款，隨附原始碼、授權與資料來源請見[建置與第三方聲明](BUILDING.md)。

<p align="center"><sub>© KangQi 2026</sub></p>
