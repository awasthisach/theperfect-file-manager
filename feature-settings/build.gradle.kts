plugins {
  alias(libs.plugins.android.library)
}

android {
  namespace = "com.theperfect.feature.settings"
  compileSdk { version = release(36) { minorApiLevel = 1 } }

  defaultConfig {
    minSdk = 26
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }

  lint {
    abortOnError = true
  }
}

dependencies {
  implementation(project(":core-model"))
  implementation(project(":core-backup"))
  implementation(project(":core-drive"))

  testImplementation(project(":core-testing"))
  testImplementation(libs.junit)
}
