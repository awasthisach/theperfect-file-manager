plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.cyclonedx.bom)
}

android {
  namespace = "com.theperfectfilemanager"
  compileSdk { version = release(37) }

  defaultConfig {
    // Owner decision OD-03 (final): package & namespace com.theperfectfilemanager
    applicationId = "com.theperfectfilemanager"
    // Owner decision OD-16: minSdk 26
    minSdk = 26
    targetSdk = 36
    versionCode = 1
    versionName = "0.2.0-phase1"

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
  }

  // Do not remove or modify these signingConfigs. They are necessary for building, installing,
  // and updating Android apps in AI Studio.
  signingConfigs {
    create("release") {
      val keystorePath = System.getenv("KEYSTORE_PATH") ?: "${rootDir}/my-upload-key.jks"
      storeFile = file(keystorePath)
      storePassword = System.getenv("STORE_PASSWORD")
      keyAlias = "upload"
      keyPassword = System.getenv("KEY_PASSWORD")
    }
    create("debugConfig") {
      storeFile = file("${rootDir}/debug.keystore")
      storePassword = "android"
      keyAlias = "androiddebugkey"
      keyPassword = "android"
    }
  }

  buildTypes {
    release {
      isCrunchPngs = false
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      // Do not remove or modify this signingConfig assignment. It is necessary for Android apps in
      // AI Studio.
      signingConfig = signingConfigs.getByName("release")
    }
    debug {
      // Do not remove or modify this signingConfig assignment. It is necessary for Android apps in
      // AI Studio.
      signingConfig = signingConfigs.getByName("debugConfig")
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }
  buildFeatures {
    compose = true
    buildConfig = true
  }
  lint {
    abortOnError = true
    warningsAsErrors = false
  }
  dependenciesInfo {
    includeInApk = false
    includeInBundle = true
  }
}

dependencies {
  implementation(project(":core-model"))
  implementation(project(":core-data"))
  implementation(project(":core-security"))
  implementation(project(":core-storage"))
  implementation(project(":core-backup"))
  implementation(project(":core-search"))
  implementation(project(":core-ocr"))
  implementation(project(":core-drive"))
  implementation(project(":feature-browser"))
  implementation(project(":feature-vault"))
  implementation(project(":feature-search"))
  implementation(project(":feature-settings"))

  implementation(platform(libs.androidx.compose.bom))
  implementation(libs.androidx.activity.compose)
  implementation(libs.androidx.biometric)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.graphics)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.navigation.compose)

  testImplementation(project(":core-testing"))
  testImplementation(libs.junit)

  debugImplementation(libs.androidx.compose.ui.tooling)
  debugImplementation(libs.androidx.compose.ui.test.manifest)

  androidTestImplementation(platform(libs.androidx.compose.bom))
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  androidTestImplementation(libs.androidx.test.runner)
  androidTestImplementation(libs.androidx.room.runtime)
  androidTestImplementation(libs.sqlcipher.android)
}

// Scope the CycloneDX SBOM strictly to shipped release runtime dependencies (I-05).
// Without includeConfigs, cyclonedx-gradle-plugin scans test/lint/UTP host configurations as well.
tasks.cyclonedxDirectBom {
  includeConfigs = listOf("releaseRuntimeClasspath")
  skipConfigs = listOf("(?i).*test.*")
  testConfigs = emptyList()
}
