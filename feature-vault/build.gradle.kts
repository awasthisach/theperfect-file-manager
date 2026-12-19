plugins {
  alias(libs.plugins.android.library)
}

android {
  namespace = "com.theperfect.feature.vault"
  compileSdk { version = release(37) }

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
  implementation(project(":core-security"))
  implementation(project(":core-data"))
  implementation(project(":core-backup"))
  implementation(libs.kotlinx.coroutines.core)

  testImplementation(project(":core-testing"))
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
}
