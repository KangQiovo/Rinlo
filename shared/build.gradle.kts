import com.android.build.api.instrumentation.InstrumentationScope
import com.android.build.api.variant.KotlinMultiplatformAndroidComponentsExtension
import io.github.kangqiovo.rinlo.buildlogic.VodozemacFenceTransform

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kmp.library)
}

kotlin {
    android {
        namespace = "io.github.kangqiovo.rinlo.core"
        compileSdk {
            version = release(37) {
                minorApiLevel = 2
            }
        }
        minSdk = libs.versions.androidMinSdk.get().toInt()
        withJava()
        optimization { consumerKeepRules.file("consumer-rules.pro") }
        withHostTest {}
        withDeviceTest {
            instrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        }
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }
    sourceSets {
        commonMain.dependencies {
            implementation(libs.kotlinx.coroutines)
            implementation(libs.trixnity.client)
            implementation(libs.trixnity.core)
            implementation(libs.trixnity.crypto.driver)
            implementation(libs.trixnity.room)
            implementation(libs.trixnity.crypto)
            implementation(libs.trixnity.media)
            implementation(libs.sqlitenity.encrypted)
            implementation(libs.trixnity.vodozemac)
            implementation(libs.room3.runtime)
            implementation(libs.kotlinx.serialization.json)
            implementation(libs.koin.core)
            implementation(libs.ktor.client.core)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
        androidMain.dependencies {
            implementation(libs.ktor.client.okhttp)
            implementation(libs.lognity.api)
        }
        getByName("androidDeviceTest").dependencies {
            implementation(libs.androidx.test.runner)
            implementation(libs.androidx.test.junit)
        }
    }
}

check(libs.versions.trixnity.get() == "5.10.1") {
    "Review the JNI reachability compatibility bridge before changing Trixnity."
}
extensions.configure<KotlinMultiplatformAndroidComponentsExtension> {
    onVariants(selector().all()) { variant ->
        variant.deviceTests.values.forEach { test ->
            test.instrumentation.transformClassesWith(
                VodozemacFenceTransform::class.java, InstrumentationScope.ALL,
            ) {}
        }
    }
}
