pluginManagement {
  repositories {
    google {
      content {
        includeGroupByRegex("com\\.android.*")
        includeGroupByRegex("com\\.google.*")
        includeGroupByRegex("androidx.*")
      }
    }
    mavenCentral()
    gradlePluginPortal()
  }
}

plugins { id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0" }

dependencyResolutionManagement {
  repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
  repositories {
    google()
    mavenCentral()
  }
}

rootProject.name = "The Perfect"

include(":app")
include(":core-model")
include(":core-data")
include(":core-security")
include(":core-storage")
include(":core-backup")
include(":core-search")
include(":core-ocr")
include(":core-drive")
include(":feature-browser")
include(":feature-vault")
include(":feature-search")
include(":feature-settings")
include(":core-testing")
