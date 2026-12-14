import com.android.build.api.instrumentation.InstrumentationScope
import io.github.kangqiovo.rinlo.buildlogic.VodozemacFenceTransform
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import org.gradle.api.provider.ValueSource
import org.gradle.api.provider.ValueSourceParameters

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
}

check(libs.versions.trixnity.get() == "5.10.1") {
    "Review the JNI reachability compatibility bridge before changing Trixnity."
}
androidComponents {
    onVariants(selector().all()) { variant ->
        variant.instrumentation.transformClassesWith(
            VodozemacFenceTransform::class.java, InstrumentationScope.ALL,
        ) {}
    }
}

abstract class BuildTime : ValueSource<String, ValueSourceParameters.None> {
    override fun obtain(): String = ZonedDateTime.now(ZoneId.of("Asia/Shanghai"))
        .format(DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss", Locale.ROOT))
}

val buildTime = providers.of(BuildTime::class.java) {}
android {
    namespace = "io.github.kangqiovo.rinlo"
    ndkVersion = "28.2.13676358"
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        applicationId = "io.github.kangqiovo.rinlo.source"
        minSdk = libs.versions.androidMinSdk.get().toInt()
        targetSdk = 37
        versionCode = 1
        versionName = "0.3.0-rc7v2"
        val revision = "source"
        val commitTime = ""
        buildConfigField("String", "SOURCE_REVISION", "\"$revision\"")
        buildConfigField("String", "SOURCE_DATE", "\"$commitTime\"")
        buildConfigField("String", "BUILD_TIME", "\"${buildTime.get()}\"")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        externalNativeBuild {
            cmake {
                // Match the GIF optimizer to every ABI shipped by the Matrix and SQLite dependencies.
                abiFilters += setOf("arm64-v8a", "x86_64", "armeabi-v7a", "x86")
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    packaging {
        resources.excludes += setOf("META-INF/AL2.0", "META-INF/LGPL2.1")
    }
}

dependencies {
    implementation(libs.androidx.work.runtime)
    implementation(libs.okhttp)
    constraints { implementation(libs.okio) }
    implementation(libs.firebase.messaging)
    implementation(libs.webrtc)
    implementation(libs.apksig)
    // Keep ML Kit's provider implementation out of unrelated compile classpaths.
    implementation(libs.mlkit.speech) { isTransitive = false }
    implementation(libs.mlkit.genai.common) { isTransitive = false }
    runtimeOnly(libs.mlkit.speech) {
        // These three pinned ML Kit AARs use no AppCompat classes or resources.
        exclude(group = "androidx.appcompat", module = "appcompat")
    }
    implementation(project(":shared"))
    implementation(project(":shared-ui"))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.navigationevent.compose)
    implementation(libs.androidx.lifecycle.runtime)
    implementation(libs.androidx.lifecycle.compose)
    implementation(libs.androidx.lifecycle.viewmodel)
    implementation(libs.androidx.media3.transformer)
    implementation(libs.androidx.media3.effect)
    implementation(libs.compose.foundation)
    implementation(libs.compose.ui)
    implementation(libs.kotlinx.coroutines)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
    // Read the real, resolved color scheme in UI tests. The app already ships the runtime.
    androidTestImplementation(libs.miuix.ui) { isTransitive = false }
}
