plugins { java }

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    // Include the public API's full type dependencies, but leave the AGP
    // implementation to the root plugin classloader.
    implementation("com.android.tools.build:gradle-api:9.5.3") {
        exclude(group = "com.android.tools.build", module = "gradle")
    }
    // Align the API to the root plugin instead of AGP's older default KGP API.
    implementation("org.jetbrains.kotlin:kotlin-gradle-plugin-api:2.5.0")
    implementation("org.ow2.asm:asm:9.9")
}

dependencyLocking { lockAllConfigurations() }
