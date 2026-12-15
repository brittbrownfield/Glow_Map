plugins {
  id("com.android.application")
  id("org.jetbrains.kotlin.android")
  id("org.jetbrains.kotlin.plugin.compose")
}

android {
  namespace = "app.glowmap"
  compileSdk = 35

  defaultConfig {
    applicationId = "app.glowmap"
    minSdk = 26
    targetSdk = 35
    versionCode = (project.findProperty("glow.versionCode") as String?)?.toInt() ?: 1
    versionName = (project.findProperty("glow.versionName") as String?) ?: "dev"
    // the TomTom key for live traffic comes from the build, never from the code
    val tomtomKey = (project.findProperty("glow.tomtomKey") as String?).orEmpty().filter { it.isLetterOrDigit() }
    buildConfigField("String", "TOMTOM_KEY", "\"$tomtomKey\"")
    // Mapillary's client token, for street photos of a place; also only from the build
    val mapillaryToken = (project.findProperty("glow.mapillaryToken") as String?).orEmpty().filter { it.isLetterOrDigit() || it == '|' }
    buildConfigField("String", "MAPILLARY_TOKEN", "\"$mapillaryToken\"")
  }

  buildTypes {
    release {
      isMinifyEnabled = false
    }
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }

  kotlinOptions {
    jvmTarget = "17"
  }

  buildFeatures {
    compose = true
    buildConfig = true
  }
}

dependencies {
  implementation(platform("androidx.compose:compose-bom:2024.12.01"))
  implementation("androidx.compose.ui:ui")
  implementation("androidx.compose.foundation:foundation")
  implementation("androidx.compose.material3:material3")
  implementation("androidx.activity:activity-compose:1.9.3")
  implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
  implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
  implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
  implementation("org.maplibre.gl:android-sdk:11.8.0")
  implementation("androidx.car.app:app:1.4.0")
  implementation("androidx.work:work-runtime-ktx:2.9.1")
}
