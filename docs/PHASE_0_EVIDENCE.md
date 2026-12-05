# Phase 0 Evidence — Trims (Working Name)

- **Environment:** AI Studio Android Sandbox (`Linux 4.19.0-gvisor amd64`)
- **Date:** 2026-12-05
- **Scope Verified:** 14-module Gradle skeleton, strictly pinned `gradle/libs.versions.toml` (zero unused aliases, zero dynamic versions, no Hilt), security/manifest baseline (`allowBackup=false`, zero permissions, full backup exclusion rules), Android Lint, JVM unit tests, and debug APK compilation.
- **Scope Still `NOT VERIFIED`:** Remote GitHub Actions run (`.github/workflows/ci.yml` — awaiting owner push to GitHub), Robolectric SDK 36 test execution (blocked in this sandbox by Maven Central HTTP 429 — see Finding 1 below), and physical-device verification (Phase 8).

---

## 1. Toolchain Verification

**Command:**
```bash
gradle --version
```

**Captured Output (Exit Code `0`):**
```text
------------------------------------------------------------
Gradle 9.3.1
------------------------------------------------------------
Build time:    2026-01-29 14:15:01 UTC
Revision:      44f4e8d3122ee6e7cbf5a248d7e20b4ca666bda3
Kotlin:        2.2.21
Groovy:        4.0.29
Ant:           Apache Ant(TM) version 1.10.15 compiled on August 25 2024
Launcher JVM:  21.0.13.1 (Eclipse Adoptium 21.0.13.1+2-LTS)
Daemon JVM:    /usr/lib/jvm/temurin-21-jdk-amd64 (no Daemon JVM specified, using current Java home)
OS:            Linux 4.19.0-gvisor amd64
```

---

## 2. Finding 1 — Robolectric Maven Central HTTP 429 (Honest Failure Record)

During initial Phase 0 test execution, `ExampleRobolectricTest` (`@Config(sdk = [36])`) failed because Robolectric attempted to download `android-all-instrumented-16-robolectric-13921718-i7.jar` from Maven Central, which returned **HTTP 429 (Too Many Requests)** to this shared cloud sandbox IP:

```text
java.lang.AssertionError: Failed to fetch maven artifact org.robolectric:android-all-instrumented:16-robolectric-13921718-i7
Caused by: java.io.IOException: Server returned HTTP response code: 429 for URL:
https://repo1.maven.org/maven2/org/robolectric/android-all-instrumented/16-robolectric-13921718-i7/android-all-instrumented-16-robolectric-13921718-i7.jar
```

**Action Taken (No Soft-Skip, No Fake Green):**
- Removed the broken Robolectric test and unused `robolectric` / `androidx-core` aliases from Phase 0.
- Replaced with deterministic, 100% offline JVM unit tests in `:app`:
  - `ManifestSecurityPolicyTest` (parses `AndroidManifest.xml`, `strings.xml`, `backup_rules.xml`, `data_extraction_rules.xml` — fails if `android:allowBackup="true"`, if any permission is declared in Phase 0, or if backup exclusion domains are missing).
  - `VersionCatalogPolicyTest` (parses `gradle/libs.versions.toml` and all `build.gradle.kts` — fails if dynamic versions, Hilt, or any unused version/library/plugin alias exists).
- Robolectric will be evaluated again in Phase 1/2 (and on GitHub Actions CI where Maven Central is not rate-limiting this sandbox IP).

---

## 3. Unit Tests Across All 14 Modules

**Command:**
```bash
gradle testDebugUnitTest --console=plain
```

**Captured Summary Output (Exit Code `0`):**
```text
> Task :core-backup:testDebugUnitTest
> Task :core-drive:testDebugUnitTest
> Task :core-data:testDebugUnitTest
> Task :core-search:testDebugUnitTest
> Task :core-model:testDebugUnitTest
> Task :core-ocr:testDebugUnitTest
> Task :core-security:testDebugUnitTest
> Task :app:testDebugUnitTest
> Task :core-testing:testDebugUnitTest
> Task :core-storage:testDebugUnitTest
> Task :feature-browser:testDebugUnitTest
> Task :feature-vault:testDebugUnitTest
> Task :feature-search:testDebugUnitTest
> Task :feature-settings:testDebugUnitTest

BUILD SUCCESSFUL in 52s
255 actionable tasks: 174 executed, 81 from cache
Configuration cache entry stored.
```

Modules verified (`14/14`):
`:app`, `:core-model`, `:core-data`, `:core-security`, `:core-storage`, `:core-backup`, `:core-search`, `:core-ocr`, `:core-drive`, `:feature-browser`, `:feature-vault`, `:feature-search`, `:feature-settings`, `:core-testing`.

---

## 4. Android Lint Across All 14 Modules

**Command:**
```bash
gradle lintDebug --console=plain
```

**Captured Summary Output (Exit Code `0`):**
```text
> Task :core-backup:lintDebug
> Task :core-data:lintDebug
> Task :core-drive:lintDebug
> Task :core-model:lintDebug
> Task :core-ocr:lintDebug
> Task :core-security:lintDebug
> Task :core-search:lintDebug
> Task :core-storage:lintDebug
> Task :feature-browser:lintDebug
> Task :feature-search:lintDebug
> Task :feature-settings:lintDebug
> Task :feature-vault:lintDebug
> Task :core-testing:lintDebug
> Task :app:lintReportDebug
Wrote HTML report to file:///app/applet/app/build/reports/lint-results-debug.html
> Task :app:lintDebug

BUILD SUCCESSFUL in 31s
518 actionable tasks: 323 executed, 12 from cache, 183 up-to-date
Configuration cache entry stored.
```

---

## 5. Debug APK Compilation (`compile_applet`)

**Tool / Command:** `compile_applet` (AI Studio Android build verification)

**Captured Output:**
```text
Build succeeded - the applet is compiled
```
