plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kmp.library)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.compose.compiler)
}

kotlin {
    android {
        namespace = "io.github.kangqiovo.rinlo.ui"
        compileSdk {
            version = release(37) {
                minorApiLevel = 2
            }
        }
        minSdk = libs.versions.androidMinSdk.get().toInt()
        androidResources.enable = true
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }
    sourceSets {
        commonMain.dependencies {
            implementation(libs.markdown)
            implementation(libs.compose.runtime)
            implementation(libs.compose.foundation)
            implementation(libs.compose.ui)
            api(libs.compose.resources)
            implementation(project(":shared"))
            implementation(libs.kotlinx.coroutines)
        }
        androidMain.dependencies {
            // The Android host already supplies activity-compose with its locked navigation runtime.
            compileOnly("androidx.activity:activity-compose:${libs.versions.activity.get()}") { isTransitive = false }
            compileOnly("androidx.activity:activity:${libs.versions.activity.get()}") { isTransitive = false }
            implementation(libs.miuix.ui)
            implementation(libs.miuix.glass)
            implementation(libs.miuix.icons.symbol)
            implementation(libs.okhttp)
            implementation(libs.okio)
            implementation(libs.zxing.core)
        }
    }
}

val prepareRegionalResources by tasks.registering(Sync::class) {
    val resources = layout.projectDirectory.dir("src/commonMain/composeResources")
    from(resources)
    // CMP 1.13.0 also receives script-less zh-TW/HK/MO from platform locales.
    for (region in listOf("TW", "HK", "MO")) {
        from(resources.dir("values-b+zh+Hant")) { into("values-zh-r$region") }
    }
    into(layout.buildDirectory.dir("generated/regionalComposeResources"))
}

compose.resources {
    publicResClass = true
    packageOfResClass = "io.github.kangqiovo.rinlo.ui.resources"
    customDirectory("commonMain", layout.dir(prepareRegionalResources.map { it.destinationDir }))
}
