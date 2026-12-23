// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 feiudfyg

import java.util.Properties

plugins {
    id("com.android.library")
}

val localProperties = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) {
        file.inputStream().use { load(it) }
    }
}
val fotaUser = localProperties.getProperty("TECHNICS_FOTA_USER", "")
val fotaPassword = localProperties.getProperty("TECHNICS_FOTA_PASS", "")

android {
    namespace = "org.feiudfyg.az100control.core"
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        minSdk = 31
        buildConfigField("String", "FOTA_USER", "\"$fotaUser\"")
        buildConfigField("String", "FOTA_PASSWORD", "\"$fotaPassword\"")
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    testImplementation("junit:junit:4.13.2")
}
