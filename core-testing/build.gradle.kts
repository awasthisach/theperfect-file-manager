plugins {
  alias(libs.plugins.android.library)
}

android {
  namespace = "com.theperfect.core.testing"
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
  implementation(libs.junit)

  testImplementation(libs.junit)
}
