plugins {
  alias(libs.plugins.android.library)
}

android {
  namespace = "com.theperfect.core.drive"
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
  implementation(project(":core-backup"))

  testImplementation(project(":core-testing"))
  testImplementation(libs.junit)
}
