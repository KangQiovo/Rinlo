package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.stringResource

data class RinloAppInfo(
    val version: String,
    val build: Long,
    val revision: String,
    val sourceDate: String,
    val buildTime: String,
    val debug: Boolean,
) {
    // The migration APK is a Debug build even when the base version is an RC.
    val channelLabel get() = when {
        debug -> Res.string.about_channel_debug
        rcVersion.containsMatchIn(version) -> Res.string.about_channel_rc
        betaVersion.containsMatchIn(version) -> Res.string.about_channel_beta
        else -> Res.string.about_channel_release
    }
}

private val rcVersion = Regex("""-rc(?=\d|[.+-]|$)""", RegexOption.IGNORE_CASE)
private val betaVersion = Regex("""-beta(?=\d|[.+-]|$)""", RegexOption.IGNORE_CASE)

private enum class AboutLink(val uri: String) {
    Markdown("https://github.com/JetBrains/markdown"),
    Miuix("https://github.com/compose-miuix-ui/miuix/releases/tag/v0.9.5-rc06"),
    Compose("https://github.com/JetBrains/compose-multiplatform/releases/tag/v1.13.0"),
    Kotlin("https://kotlinlang.org/"),
    Coroutines("https://github.com/Kotlin/kotlinx.coroutines"),
    Serialization("https://github.com/Kotlin/kotlinx.serialization"),
    Koin("https://insert-koin.io/"),
    Lognity("https://gitlab.com/connect2x/lognity"),
    Trixnity("https://github.com/connect2x-de/trixnity/tree/v5.10.1"),
    Matrix("https://spec.matrix.org/latest/"),
    Vodozemac("https://github.com/matrix-org/vodozemac/tree/0.9.0"),
    VodozemacBindings("https://gitlab.com/connect2x/trixnity/trixnity-vodozemac-binaries/-/blob/v0.1.3/LICENSE"),
    MobileModels("https://github.com/KHwang9883/MobileModels-csv/tree/ed049f91b91fd24927dabc4217906511c18f3d5c"),
    OpenStreetMap("https://www.openstreetmap.org/copyright"),
    DbIp("https://db-ip.com/"),
    Ip2Region("https://github.com/lionsoul2014/ip2region/tree/90ffc814a235c539d554a55fa01593769cbecf1f"),
    Ip2RegionPython("https://pypi.org/project/py-ip2region/3.0.6/"),
    Room("https://developer.android.com/jetpack/androidx/releases/room3#3.0.3"),
    Sqlitenity("https://gitlab.com/connect2x/sqlitenity"),
    Ktor("https://ktor.io/docs/client-create-and-configure.html"),
    OkHttp("https://square.github.io/okhttp/"),
    Okio("https://square.github.io/okio/"),
    Activity("https://developer.android.com/jetpack/androidx/releases/activity#1.12.4"),
    Lifecycle("https://developer.android.com/jetpack/androidx/releases/lifecycle#2.11.0"),
    NavigationEvent("https://developer.android.com/jetpack/androidx/releases/navigationevent#1.2.0"),
    WorkManager("https://developer.android.com/jetpack/androidx/releases/work#2.12.0"),
    FirebaseMessaging("https://firebase.google.com/docs/cloud-messaging/android/get-started"),
    WebRtc("https://github.com/webrtc-sdk/android"),
    MlKitSpeech("https://developers.google.com/ml-kit/genai/speech-recognition/android"),
    MlKitTerms("https://developers.google.com/ml-kit/terms"),
    HyperChanger("https://github.com/ColdP/HyperChanger/releases/tag/v1.2.2"),
    Zxing("https://github.com/zxing/zxing/releases/tag/zxing-3.5.4"),
    ApkSig("https://android.googlesource.com/platform/tools/apksig/"),
    Media3("https://github.com/androidx/media/tree/1.11.1"),
    Giflib("https://github.com/aseprite/giflib/commit/a8e3114a81f0987a61d06a41c99fd7cc2d58232c"),
    NotoEmoji("https://googlefonts.github.io/noto-emoji-files/?view=docs"),
    NotoColorEmoji("https://github.com/googlefonts/noto-emoji/blob/main/2D/fonts/LICENSE"),
    AttributionLicense("https://creativecommons.org/licenses/by/4.0/"),
    OpenAi("https://developers.openai.com/api/reference/overview/"),
    Anthropic("https://platform.claude.com/docs/en/api/messages/create"),
    DeepSeekHarness("https://github.com/deepseek-ai/deepseek-harness"),
    NodeMobile("https://github.com/fogtape/nodejs-mobile/releases/tag/v24.22.1-0"),
    Owner("https://github.com/KangQiovo"),
}

@Composable
internal fun AboutLogo(logo: @Composable () -> Unit) {
    AppSurface(Modifier.size(84.dp).clip(CircleShape), CircleShape, Color.Transparent) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { logo() }
    }
}

@Composable
internal fun AboutPage(
    route: HomeRoute,
    info: RinloAppInfo,
    onRouteChange: (HomeRoute) -> Unit,
    logo: @Composable () -> Unit,
    topPadding: Dp,
    updates: AppUpdates? = null,
) {
    val colors = LocalRinloColors.current
    val links = LocalUriHandler.current
    var pendingLink by rememberSaveable(route) { mutableStateOf<AboutLink?>(null) }
    var confirmingLink by rememberSaveable(route) { mutableStateOf(false) }
    var linkError by rememberSaveable(route) { mutableStateOf(false) }
    val browser = LocalChatWebBrowser.current
    fun confirm(link: AboutLink) {
        if (browser != null && browser.allowed(link.uri)) {
            browser.open(link.uri)
            return
        }
        linkError = false
        pendingLink = link
        confirmingLink = true
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, top = topPadding + 12.dp, end = 16.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        when (route) {
            HomeRoute.ABOUT -> {
                item {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (updates == null) {
                            AboutLogo(logo)
                        } else {
                            val check = stringResource(Res.string.app_update_check)
                            val openUpdates = { onRouteChange(HomeRoute.APP_UPDATES) }
                            // Keep the activation target above the Miuix surface, including its semantics.
                            Box(Modifier.size(84.dp).clip(CircleShape)) {
                                Box(Modifier.clearAndSetSemantics { }) { AboutLogo(logo) }
                                Box(Modifier.matchParentSize()
                                    .clickable(role = Role.Button, onClick = openUpdates)
                                    .clearAndSetSemantics {
                                        role = Role.Button
                                        contentDescription = check
                                        onClick(label = check) { openUpdates(); true }
                                    })
                            }
                        }
                        AppText("Rinlo", style = RinloType.display)
                        AppText(
                            stringResource(Res.string.about_version, info.version, info.build.toString()),
                            style = RinloType.detail,
                            color = colors.muted,
                        )
                    }
                }
                item {
                    AboutGroup(stringResource(Res.string.about_build_identity)) {
                        val unavailable = stringResource(Res.string.about_unknown)
                        AppListItem(stringResource(Res.string.about_revision), info.revision.ifBlank { unavailable })
                        AppListItem(stringResource(Res.string.about_build_time), info.buildTime.ifBlank { unavailable })
                        AppListItem(stringResource(Res.string.about_source_date), info.sourceDate.ifBlank { unavailable })
                        AppListItem(
                            stringResource(Res.string.about_channel),
                            stringResource(info.channelLabel),
                        )
                    }
                }
                item {
                    AboutGroup(stringResource(Res.string.about_other)) {
                        SettingsRow(
                            title = stringResource(Res.string.about_acknowledgements),
                            icon = SettingsIcon.ABOUT,
                            onClick = { onRouteChange(HomeRoute.APP_CREDITS) },
                        )
                        SettingsRow(
                            title = stringResource(Res.string.about_security),
                            icon = SettingsIcon.PERMISSIONS,
                            summary = stringResource(Res.string.about_privacy_summary),
                            onClick = { onRouteChange(HomeRoute.APP_PRIVACY) },
                        )
                        SettingsRow(
                            title = stringResource(Res.string.about_author),
                            icon = SettingsIcon.PROFILE,
                            summary = "KangQiovo",
                            onClick = { onRouteChange(HomeRoute.APP_AUTHOR) },
                        )
                    }
                }
            }
            HomeRoute.APP_CREDITS -> {
                val apache = "Apache-2.0"
                item {
                    AboutGroup(stringResource(Res.string.about_open_source)) {
                        AppListItem(
                            "JetBrains Markdown 0.7.3", apache,
                            onClick = { confirm(AboutLink.Markdown) },
                        )
                        AppListItem(
                            "miuix 0.9.5-rc06", "${stringResource(Res.string.about_miuix)} | $apache",
                            onClick = { confirm(AboutLink.Miuix) },
                        )
                        AppListItem(
                            "Compose Multiplatform 1.13.0", "${stringResource(Res.string.about_compose)} | $apache",
                            onClick = { confirm(AboutLink.Compose) },
                        )
                        AppListItem(
                            "Trixnity 5.10.1", "${stringResource(Res.string.about_trixnity)} | $apache",
                            onClick = { confirm(AboutLink.Trixnity) },
                        )
                        AppListItem("Matrix", stringResource(Res.string.about_matrix), onClick = { confirm(AboutLink.Matrix) })
                        AppListItem(
                            "vodozemac 0.9.0", "${stringResource(Res.string.about_vodozemac)} | $apache",
                            onClick = { confirm(AboutLink.Vodozemac) },
                        )
                        AppListItem(
                            "Trixnity vodozemac JNI v0.1.3",
                            "${stringResource(Res.string.about_vodozemac_bindings)} | $apache",
                            onClick = { confirm(AboutLink.VodozemacBindings) },
                        )
                    }
                }
                item {
                    AboutGroup(stringResource(Res.string.about_storage_and_network)) {
                        AppListItem("SQLitenity 0.0.8", apache, onClick = { confirm(AboutLink.Sqlitenity) })
                        AppListItem("AndroidX Room 3.0.3", apache, onClick = { confirm(AboutLink.Room) })
                        AppListItem("Ktor Client 3.5.2", apache, onClick = { confirm(AboutLink.Ktor) })
                        AppListItem("OkHttp 5.3.2", apache, onClick = { confirm(AboutLink.OkHttp) })
                        AppListItem("Okio 3.18.1", apache, onClick = { confirm(AboutLink.Okio) })
                    }
                }
                item {
                    AboutGroup(stringResource(Res.string.about_android_libraries)) {
                        AppListItem("AndroidX Activity 1.12.4", apache, onClick = { confirm(AboutLink.Activity) })
                        AppListItem("AndroidX Lifecycle 2.11.0", apache, onClick = { confirm(AboutLink.Lifecycle) })
                        AppListItem("AndroidX NavigationEvent 1.2.0", apache, onClick = { confirm(AboutLink.NavigationEvent) })
                        AppListItem("WorkManager 2.12.0", apache, onClick = { confirm(AboutLink.WorkManager) })
                        AppListItem(
                            "ZXing Core 3.5.4", "${stringResource(Res.string.about_zxing)} | $apache",
                            onClick = { confirm(AboutLink.Zxing) },
                        )
                        AppListItem("Android apksig 9.5.3", apache, onClick = { confirm(AboutLink.ApkSig) })
                        AppListItem("AndroidX Media3 1.11.1", apache, onClick = { confirm(AboutLink.Media3) })
                        AppListItem("GIFLIB a8e3114", "MIT", onClick = { confirm(AboutLink.Giflib) })
                        AppListItem(
                            "WebRTC Android SDK 150.7871.10",
                            stringResource(Res.string.about_calls) + " | BSD-3-Clause",
                            onClick = { confirm(AboutLink.WebRtc) },
                        )
                        AppListItem(
                            "Firebase Messaging 26.0.3", "Android SDK | $apache",
                            onClick = { confirm(AboutLink.FirebaseMessaging) },
                        )
                    }
                }
                item {
                    AboutGroup(stringResource(Res.string.about_kotlin_libraries)) {
                        AppListItem("Kotlin 2.5.0", apache, onClick = { confirm(AboutLink.Kotlin) })
                        AppListItem("kotlinx.coroutines 1.11.0", apache, onClick = { confirm(AboutLink.Coroutines) })
                        AppListItem("kotlinx.serialization 1.11.0", apache, onClick = { confirm(AboutLink.Serialization) })
                        AppListItem("Koin 4.2.2", apache, onClick = { confirm(AboutLink.Koin) })
                        AppListItem("Lognity 2.2.0", apache, onClick = { confirm(AboutLink.Lognity) })
                    }
                }
                item {
                    AboutGroup(stringResource(Res.string.about_data_sources)) {
                        AppListItem(
                            stringResource(Res.string.devices_model_data),
                            "KHwang9883/MobileModels-csv | CC BY-NC-SA 4.0",
                            onClick = { confirm(AboutLink.MobileModels) },
                        )
                        AppListItem(
                            "OpenStreetMap", "${stringResource(Res.string.about_map_credits)} | ODbL 1.0",
                            onClick = { confirm(AboutLink.OpenStreetMap) },
                        )
                        AppListItem(
                            "ip2region XDB v3", "${stringResource(Res.string.about_ip_region)} | $apache",
                            onClick = { confirm(AboutLink.Ip2Region) },
                        )
                        AppListItem(
                            "DB-IP Lite | City & ASN", "${stringResource(Res.string.about_dbip)} | CC BY 4.0",
                            onClick = { confirm(AboutLink.DbIp) },
                        )
                        AppListItem(
                            "py-ip2region 3.0.6", "${stringResource(Res.string.about_ip_lookup)} | $apache",
                            onClick = { confirm(AboutLink.Ip2RegionPython) },
                        )
                    }
                }
                item {
                    AboutGroup(stringResource(Res.string.about_third_party)) {
                        AppListItem(
                            "Google ML Kit", "${stringResource(Res.string.about_speech)} | 1.0.0-beta1",
                            onClick = { confirm(AboutLink.MlKitSpeech) },
                        )
                        AppListItem(
                            stringResource(Res.string.about_mlkit_terms), "Google ML Kit",
                            onClick = { confirm(AboutLink.MlKitTerms) },
                        )
                        AppListItem(
                            "HyperChanger v1.2.2", stringResource(Res.string.about_motion_reference),
                            onClick = { confirm(AboutLink.HyperChanger) },
                        )
                    }
                }
                item {
                    AboutGroup(stringResource(Res.string.about_optional_runtime)) {
                        AppListItem(
                            "DeepSeek Harness 0.2.2-rc.5", "@deepseek-ai/cordis 4.1.0 | MIT",
                            onClick = { confirm(AboutLink.DeepSeekHarness) },
                        )
                        AppListItem(
                            "Node.js Mobile 24.22.1-0", stringResource(Res.string.about_runtime_notice),
                            onClick = { confirm(AboutLink.NodeMobile) },
                        )
                    }
                }
                item {
                    AboutGroup(stringResource(Res.string.about_ai_references)) {
                        AppListItem("Animated Noto Emoji", "Google | CC BY 4.0", onClick = { confirm(AboutLink.NotoEmoji) })
                        AppListItem("Noto Color Emoji 2.057", "© 2022 Google Inc. | SIL OFL 1.1", onClick = { confirm(AboutLink.NotoColorEmoji) })
                        AppListItem("CC BY 4.0", "Creative Commons", onClick = { confirm(AboutLink.AttributionLicense) })
                        AppListItem(
                            "OpenAI", stringResource(Res.string.about_openai_docs),
                            onClick = { confirm(AboutLink.OpenAi) },
                        )
                        AppListItem(
                            "Anthropic", stringResource(Res.string.about_anthropic_docs),
                            onClick = { confirm(AboutLink.Anthropic) },
                        )
                    }
                }
            }
            HomeRoute.APP_PRIVACY -> item {
                AboutGroup(stringResource(Res.string.about_security)) {
                    AppListItem(
                        stringResource(Res.string.about_encryption),
                        stringResource(Res.string.about_encryption_summary),
                    )
                    AppListItem(
                        stringResource(Res.string.about_login_security),
                        stringResource(Res.string.about_login_security_summary),
                    )
                    AppListItem(
                        stringResource(Res.string.about_calls),
                        stringResource(Res.string.about_call_privacy),
                        onClick = { confirm(AboutLink.WebRtc) },
                    )
                    AppListItem(
                        stringResource(Res.string.about_push),
                        stringResource(Res.string.about_push_privacy),
                        onClick = { confirm(AboutLink.FirebaseMessaging) },
                    )
                    AppListItem(stringResource(Res.string.ai_assist), stringResource(Res.string.about_ai_privacy))
                    AppListItem(stringResource(Res.string.agent_title), stringResource(Res.string.agent_scope))
                    AppListItem(
                        stringResource(Res.string.about_speech),
                        stringResource(Res.string.about_speech_privacy),
                        onClick = { confirm(AboutLink.MlKitTerms) },
                    )
                    AppListItem(
                        stringResource(Res.string.about_location_data),
                        stringResource(Res.string.about_location_privacy),
                        onClick = { confirm(AboutLink.OpenStreetMap) },
                    )
                }
            }
            HomeRoute.APP_AUTHOR -> item {
                AboutGroup(stringResource(Res.string.about_author)) {
                    AppListItem("KangQiovo", stringResource(Res.string.about_author_summary))
                    AppListItem("GitHub", "KangQiovo", onClick = { confirm(AboutLink.Owner) })
                }
            }
            else -> Unit
        }
    }

    RinloDialog(
        show = confirmingLink && pendingLink != null,
        onDismiss = { confirmingLink = false },
        title = stringResource(Res.string.about_external_title),
        summary = pendingLink?.uri,
        scrollContent = true,
    ) {
        if (linkError) {
            AppText(
                stringResource(Res.string.about_link_unavailable),
                color = colors.error,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        RinloDialogAction(
            stringResource(Res.string.about_external_open),
            onClick = {
                pendingLink?.let { next ->
                    linkError = runCatching { links.openUri(next.uri) }.isFailure
                    if (!linkError) confirmingLink = false
                }
            },
            modifier = Modifier.fillMaxWidth(),
            primary = true,
        )
        RinloDialogAction(
            stringResource(Res.string.nickname_cancel),
            onClick = { confirmingLink = false },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun AboutGroup(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        AppSectionTitle(title)
        AppCard(Modifier.fillMaxWidth(), content)
    }
}
