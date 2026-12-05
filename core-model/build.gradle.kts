plugins {
  alias(libs.plugins.android.library)
}

android {
  namespace = "com.theperfect.core.model"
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
  implementation(libs.kotlinx.coroutines.core)
  testImplementation(libs.junit)
}
