// SPDX-FileCopyrightText: 2026 Chris Palmer <chris@red-oxide.org>
// SPDX-License-Identifier: GPL-3.0-only

import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.android)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.kotlin.serialization)
}

android {
  namespace = "org.red_oxide.pressbox"
  compileSdk = 36
  buildToolsVersion = "36.0.0"

  defaultConfig {
    applicationId = "org.red_oxide.pressbox"
    minSdk = 31
    targetSdk = 36
    // Calendar versions, YY.MINOR.PATCH (see CHANGELOG.md); the code is the
    // same as digits, MINOR and PATCH three each (26.1.2 is 26001002), so it
    // always increases, and is above the codes of the old YYYY.M.PATCH scheme.
    versionCode = 26000000
    versionName = "26.0.0"
  }

  buildTypes {
    release {
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
      // Unsigned unless you sign it; see the README.
    }
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }

  buildFeatures { compose = true }

  lint { warningsAsErrors = false }

  testOptions.unitTests {
    // Robolectric runs the tests of the store and the screens on the JVM.
    isIncludeAndroidResources = true
    all { it.testLogging.exceptionFormat = TestExceptionFormat.FULL }
  }
}

kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

dependencies {
  implementation(platform(libs.androidx.compose.bom))
  implementation(libs.androidx.activity.compose)
  implementation(libs.androidx.biometric)
  implementation(libs.androidx.compose.material.icons)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.tooling.prev)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.glance.appwidget)
  implementation(libs.androidx.lifecycle.runtime)
  implementation(libs.androidx.work.runtime)
  implementation(libs.coil.compose)
  implementation(libs.coil.network.okhttp)
  implementation(libs.kotlinx.serialization.json)
  implementation(libs.media3.exoplayer)
  implementation(libs.media3.exoplayer.hls)
  implementation(libs.media3.session)
  implementation(libs.media3.ui)
  implementation(libs.okhttp)
  debugImplementation(libs.androidx.compose.ui.test.mf)
  debugImplementation(libs.androidx.compose.ui.tooling)
  testImplementation(libs.androidx.compose.ui.test.junit4)
  testImplementation(libs.androidx.work.testing)
  testImplementation(libs.junit)
  testImplementation(libs.mockwebserver)
  testImplementation(libs.robolectric)
}
