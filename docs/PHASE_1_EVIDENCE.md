# Phase 1 Evidence — The Perfect (`com.theperfectfilemanager`)

- **Environment:** AI Studio Android Sandbox (`Linux 4.19.0-gvisor amd64`, Gradle `9.3.1`, JDK `21.0.13.1`, AGP `9.1.1`, Kotlin `2.4.21`, KSP `2.3.14`)
- **Date:** 2026-12-05
- **Verification Boundary (Honest Scope):**
  - All passing results below are **`SANDBOX-VERIFIED` ONLY** (executed inside the AI Studio Linux container). External verification on **GitHub Actions CI**, the **owner's local machine**, and a **physical Android device** remains **`NOT VERIFIED`**.
  - **SQLCipher AES-256 disk encryption & wrong-key rejection = `NOT VERIFIED`.** `DatabaseMigrationAndForeignKeyTest` executed against **unencrypted SQLite (`androidx.sqlite:sqlite-bundled-jvm:2.5.0`)**, which verifies schema parity, `MIGRATION_1_2` SQL logic, `PRAGMA foreign_keys = ON`, and WAL checkpointing only — it does **NOT** prove on-disk database encryption.
  - **Static Checks vs Runtime Tests:** Manifest, backup-XML, BuildConfig, version-catalog, package-name, and `EncryptedDatabaseFactory` source checks are explicitly classified below as **Static Checks** (not runtime Android OS or SQLCipher behaviour tests).
  - **Package Naming (`OD-03` FINAL):** `:app` `applicationId` and `namespace` are both **`com.theperfectfilemanager`** (product name **`The Perfect`**), verified to build cleanly in the AI Studio sandbox. All 13 library modules (`:core-*`, `:feature-*`) use **`com.theperfect.*`** namespaces and source packages. (Historical note: Phase 0 / initial Phase 1 previously used the template `:app` namespace `com.example`, provisional `com.theperfect.app`, and Phase 0 working `com.trims` test packages; all old/provisional package references have been removed from source code, XML, and Gradle scripts.)
  - **Pending Human Decisions & Phase 2 Blockers:** `OD-05` Vault auth/lockout/passphrase (delegated default — **PENDING WRITTEN OWNER CONFIRMATION, PHASE 2 BLOCKER**), `OD-09` Drive scope (`drive.appdata` provisional default — **PENDING WRITTEN OWNER CONFIRMATION, NOT APPROVED**), `OD-07` (repository `LICENSE`: `TBD`, **28 binary-only Google SDK entries: `PENDING-HUMAN-LEGAL`**; strictly License/Legal, distinct from `OD-19` OCR), Privacy Policy support email/URL (`TBD`), `OD-META` (`metadata.json` kept unchanged inside AI Studio), and `OD-11` (Google Play declaration: `TBD`) remain **`PENDING` / `NOT VERIFIED`**. Phase 2 code has **NOT** started.

---

## 1. Initial Failed Test Runs & Fixes (Full Audit History)

### Failure 1A — `:app` compilation error (Room superclass leakage)
- **Cause:** `AppGraph.kt` in `:app` initially exposed `ThePerfectDatabase` directly while `:core-data` declared Room as `implementation`, causing `MISSING_DEPENDENCY_SUPERCLASS` on `androidx.room.RoomDatabase`.
- **Fix:** Introduced `EncryptedVaultSession` in `:core-data` implementing `Closeable` and exposing `VaultCatalogRepository` so Room remains encapsulated inside `:core-data`.

### Failure 1B — First `:core-data:testDebugUnitTest` run failed (3 of 9 tests failed)
- **Command:** `gradle testDebugUnitTest --console=plain`
- **Captured Failure Output (Exit Code `1`):**
```text
> Task :core-data:testDebugUnitTest
DatabaseMigrationAndForeignKeyTest > migration1To2_preservesDataAndMatchesExportedV2SchemaExactly FAILED
    java.lang.UnsatisfiedLinkError at DatabaseMigrationAndForeignKeyTest.kt:71
DatabaseMigrationAndForeignKeyTest > foreignKeys_rejectOrphansAndCascadeParentDeletes FAILED
    java.lang.NoClassDefFoundError at DatabaseMigrationAndForeignKeyTest.kt:71
        Caused by: java.lang.ExceptionInInitializerError at DatabaseMigrationAndForeignKeyTest.kt:71
DatabaseMigrationAndForeignKeyTest > walMode_enablesAndCheckpointsCleanly FAILED
    java.lang.NoClassDefFoundError at DatabaseMigrationAndForeignKeyTest.kt:71
        Caused by: java.lang.ExceptionInInitializerError at DatabaseMigrationAndForeignKeyTest.kt:71

> Task :core-data:testDebugUnitTest FAILED
9 tests completed, 3 failed
BUILD FAILED in 10s
```
- **Root Cause:** In an Android library module (`com.android.library`), `testImplementation("androidx.sqlite:sqlite-bundled:2.5.0")` resolved the Android Bionic variant (`sqlite-bundled-android`) instead of the Linux x86_64 JVM variant.
- **Fix:** Switched the `:core-data` test dependency to `androidx.sqlite:sqlite-bundled-jvm:2.5.0` (unencrypted native SQLite for Linux JVM).

### Failure 1C — Post-Phase-1 Audit Catch (old working test packages left in 12 modules)
- **Finding:** Although `CoreDataSkeletonTest` was removed, 12 other library modules previously still had skeleton unit tests under the Phase 0 working package (`com.trims.*`), and `:app` previously used template namespace `com.example`.
- **Fix:** Migrated all 12 library skeleton tests to `package com.theperfect.*`, migrated `:app` `namespace`, `applicationId`, and all `:app` Kotlin sources/tests to `com.theperfectfilemanager`, deleted all old package files, and updated `VersionCatalogPolicyTest` to forbid legacy/template package prefixes across all Kotlin sources and Gradle build scripts.

---

## 2. Dependency Resolution (`:core-data` Runtime Classpath)

**Command:**
```bash
gradle :core-data:dependencies --configuration debugRuntimeClasspath --console=plain
```

**Captured Key Lines (Exit Code `0`):**
```text
+--- androidx.room:room-runtime:2.7.0
+--- androidx.room:room-ktx:2.7.0
+--- androidx.sqlite:sqlite:2.5.0
+--- net.zetetic:sqlcipher-android:4.6.1
|    \--- androidx.sqlite:sqlite:2.2.0 -> 2.5.0 (*)
\--- org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2 (*)

BUILD SUCCESSFUL in 28s
```

---

## 3. KSP Room Codegen & Schema Export (`1.json`, `2.json`)

**Command:**
```bash
gradle :core-data:compileDebugKotlin --console=plain
```

**Captured Output (Exit Code `0`):**
```text
> Task :core-data:kspDebugKotlin
> Task :core-data:compileDebugKotlin

BUILD SUCCESSFUL in 34s
22 actionable tasks: 19 executed, 3 from cache
```

**Exported Schema Artifacts:**
- `core-data/schemas/com.theperfect.core.data.db.ThePerfectDatabase/1.json` (version `1`)
- `core-data/schemas/com.theperfect.core.data.db.ThePerfectDatabase/2.json` (version `2`, KSP-generated, identity hash `8237298830502fb4a93a3150d91e3a5d`)

---

## 4. Old-Package Hygiene Check (`grep`, Post-`com.theperfectfilemanager` Migration)

**Command:**
```bash
grep -rI --exclude-dir=.gradle --exclude-dir=build "com\.trims\|com\.vvf\|com\.example" . | head -40
```

**Result Summary:** Zero matches in any `.kt`, `.xml`, `.gradle.kts`, or `.toml` file. The only matches across the entire repository are historical "previously..." notes inside `docs/` (`ADR-0001-architecture-and-di.md`, `OWNER_DECISIONS.md`, `RELEASE_READINESS.md`, and this file `PHASE_1_EVIDENCE.md`).

---

## 5. Fresh Unit Tests & JUnit XML Counts Across All 14 Modules (Post-Template-Test Removal)

- **Hygiene Cleanup Applied:** Deleted `ExampleUnitTest.kt`, `ExampleInstrumentedTest.kt`, and unused `androidx-junit` / `junitVersion` from `app/build.gradle.kts` and `gradle/libs.versions.toml`.
- **CI Wrapper Update:** Updated `.github/workflows/ci.yml` to run `./gradlew` (matching `gradle/wrapper/gradle-wrapper.properties` pinned at `9.3.1`), print JUnit XML `<testsuite>` counts, and upload `**/build/test-results/testDebugUnitTest/*.xml`. (Note: Inside the AI Studio sandbox itself, the platform requires `gradle` rather than `./gradlew`.)

**Command (Fresh non-UP-TO-DATE execution on current `com.theperfectfilemanager` / `com.theperfect.*` repo state):**
```bash
gradle testDebugUnitTest --rerun --console=plain
```

**Captured Output (Exit Code `0` — all 14 module test tasks executed fresh):**
```text
> Task :core-backup:testDebugUnitTest
> Task :core-drive:testDebugUnitTest
> Task :core-data:testDebugUnitTest
> Task :core-model:testDebugUnitTest
> Task :core-ocr:testDebugUnitTest
> Task :core-search:testDebugUnitTest
> Task :app:testDebugUnitTest
> Task :core-security:testDebugUnitTest
> Task :core-storage:testDebugUnitTest
> Task :core-testing:testDebugUnitTest
> Task :feature-browser:testDebugUnitTest
> Task :feature-search:testDebugUnitTest
> Task :feature-settings:testDebugUnitTest
> Task :feature-vault:testDebugUnitTest

BUILD SUCCESSFUL in 9s
261 actionable tasks: 14 executed, 247 up-to-date
Configuration cache entry reused.
```

**JUnit XML Counts (`grep -H '<testsuite ' */build/test-results/testDebugUnitTest/TEST-*.xml` — zero `com.example.*` suites):**
```xml
app/build/test-results/testDebugUnitTest/TEST-com.theperfectfilemanager.ManifestSecurityPolicyTest.xml:<testsuite name="com.theperfectfilemanager.ManifestSecurityPolicyTest" tests="5" skipped="0" failures="0" errors="0" timestamp="2026-12-05T19:23:47.533Z" hostname="localhost" time="0.28">
app/build/test-results/testDebugUnitTest/TEST-com.theperfectfilemanager.VersionCatalogPolicyTest.xml:<testsuite name="com.theperfectfilemanager.VersionCatalogPolicyTest" tests="3" skipped="0" failures="0" errors="0" timestamp="2026-12-05T19:23:47.820Z" hostname="localhost" time="2.72">
core-backup/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.backup.CoreBackupSkeletonTest.xml:<testsuite name="com.theperfect.core.backup.CoreBackupSkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-05T19:23:47.509Z" hostname="localhost" time="0.014">
core-data/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.data.DatabaseMigrationAndForeignKeyTest.xml:<testsuite name="com.theperfect.core.data.DatabaseMigrationAndForeignKeyTest" tests="4" skipped="0" failures="0" errors="0" timestamp="2026-12-05T19:23:47.541Z" hostname="localhost" time="0.476">
core-data/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.data.EncryptedDatabasePolicyTest.xml:<testsuite name="com.theperfect.core.data.EncryptedDatabasePolicyTest" tests="5" skipped="0" failures="0" errors="0" timestamp="2026-12-05T19:23:48.026Z" hostname="localhost" time="0.442">
core-drive/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.drive.CoreDriveSkeletonTest.xml:<testsuite name="com.theperfect.core.drive.CoreDriveSkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-05T19:23:47.538Z" hostname="localhost" time="0.071">
core-model/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.model.CoreModelSkeletonTest.xml:<testsuite name="com.theperfect.core.model.CoreModelSkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-05T19:23:49.221Z" hostname="localhost" time="0.013">
core-ocr/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.ocr.CoreOcrSkeletonTest.xml:<testsuite name="com.theperfect.core.ocr.CoreOcrSkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-05T19:23:49.326Z" hostname="localhost" time="0.013">
core-search/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.search.CoreSearchSkeletonTest.xml:<testsuite name="com.theperfect.core.search.CoreSearchSkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-05T19:23:50.219Z" hostname="localhost" time="0.015">
core-security/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.security.CoreSecuritySkeletonTest.xml:<testsuite name="com.theperfect.core.security.CoreSecuritySkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-05T19:23:50.930Z" hostname="localhost" time="0.011">
core-storage/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.storage.CoreStorageSkeletonTest.xml:<testsuite name="com.theperfect.core.storage.CoreStorageSkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-05T19:23:51.029Z" hostname="localhost" time="0.016">
core-testing/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.testing.CoreTestingSkeletonTest.xml:<testsuite name="com.theperfect.core.testing.CoreTestingSkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-05T19:23:52.131Z" hostname="localhost" time="0.066">
feature-browser/build/test-results/testDebugUnitTest/TEST-com.theperfect.feature.browser.FeatureBrowserSkeletonTest.xml:<testsuite name="com.theperfect.feature.browser.FeatureBrowserSkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-05T19:23:52.602Z" hostname="localhost" time="0.016">
feature-search/build/test-results/testDebugUnitTest/TEST-com.theperfect.feature.search.FeatureSearchSkeletonTest.xml:<testsuite name="com.theperfect.feature.search.FeatureSearchSkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-05T19:23:52.908Z" hostname="localhost" time="0.009">
feature-settings/build/test-results/testDebugUnitTest/TEST-com.theperfect.feature.settings.FeatureSettingsSkeletonTest.xml:<testsuite name="com.theperfect.feature.settings.FeatureSettingsSkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-05T19:23:52.934Z" hostname="localhost" time="0.015">
feature-vault/build/test-results/testDebugUnitTest/TEST-com.theperfect.feature.vault.FeatureVaultSkeletonTest.xml:<testsuite name="com.theperfect.feature.vault.FeatureVaultSkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-05T19:23:53.451Z" hostname="localhost" time="0.008">
```

- **Verified XML Total:** `16` suites, **`29` tests, `0` skipped, `0` failures, `0` errors** (`:app` = `8` static checks, `:core-data` = `9` tests, 12 library modules = `12` skeleton smoke tests).

### Breakdown by Test Type (`29` total, `0 skipped`, `0 failures`, `0 errors`)

**A. Runtime Unencrypted SQLite Logic Tests (`sqlite-bundled-jvm:2.5.0` — proves schema, migration, FK, WAL logic ONLY; does NOT prove SQLCipher encryption):**
- `com.theperfect.core.data.DatabaseMigrationAndForeignKeyTest` (`4` tests):
  - `exportedSchemas_v1AndV2_existWithExpectedVersions` — PASS (`SANDBOX-VERIFIED`)
  - `migration1To2_preservesDataAndMatchesExportedV2SchemaExactly` — PASS (`SANDBOX-VERIFIED`)
  - `foreignKeys_rejectOrphansAndCascadeParentDeletes` — PASS (`SANDBOX-VERIFIED`)
  - `walMode_enablesAndCheckpointsCleanly` — PASS (`SANDBOX-VERIFIED`)

**B. Runtime JVM Unit Tests (in-memory key-material & repository logic):**
- `com.theperfect.core.data.EncryptedDatabasePolicyTest` (`4` runtime tests):
  - `keyMaterial_rejectsEmptyShortAndAllZeroKeys` — PASS (`SANDBOX-VERIFIED`)
  - `keyMaterial_copiesDefensivelyAndWipesCleanly` — PASS (`SANDBOX-VERIFIED`)
  - `migrations_coverContiguousChainFromVersion1ToCurrentSchemaVersion` — PASS (`SANDBOX-VERIFIED`)
  - `repository_mapsDomainRecordsAndFiltersTrashedItemsReactively` — PASS (`SANDBOX-VERIFIED`)

**C. Static Checks (source text / XML / Gradle config verification ONLY — not runtime Android OS or SQLCipher behaviour):**
- `com.theperfect.core.data.EncryptedDatabasePolicyTest` (`1` static check):
  - `staticCheck_databaseFactorySource_forbidsDestructiveFallbackAndLegacyPlaintextNames` — PASS (`SANDBOX-VERIFIED`)
- `com.theperfectfilemanager.ManifestSecurityPolicyTest` (`5` static checks):
  - `staticCheck_manifest_disablesAndroidAutoBackup` — PASS (`SANDBOX-VERIFIED`)
  - `staticCheck_manifest_declaresZeroPermissionsInPhase1` — PASS (`SANDBOX-VERIFIED`)
  - `staticCheck_backupRules_excludeAllSensitiveDomains` — PASS (`SANDBOX-VERIFIED`)
  - `staticCheck_stringsXml_matchesOwnerApprovedProductName` — PASS (`SANDBOX-VERIFIED`)
  - `staticCheck_appBuildConfig_matchesApprovedApplicationId` — PASS (`SANDBOX-VERIFIED`)
- `com.theperfectfilemanager.VersionCatalogPolicyTest` (`3` static checks):
  - `staticCheck_versionCatalog_hasNoDynamicVersionsAndNoHilt` — PASS (`SANDBOX-VERIFIED`)
  - `staticCheck_versionCatalog_hasZeroUnusedAliases` — PASS (`SANDBOX-VERIFIED`)
  - `staticCheck_buildScriptsAndSources_enforceMinSdk26ApprovedPackageAndNoOldPackages` — PASS (`SANDBOX-VERIFIED`)

**D. Skeleton Test Runner Smoke Tests (12 remaining library modules under `com.theperfect.*`):**
- `12` suites, `12` tests executed fresh and passed (`SANDBOX-VERIFIED`).

---

## 6. Android Lint Across All 14 Modules (Post-Template-Test Removal)

**Command:**
```bash
gradle lintDebug --console=plain
```

**Captured Output (Exit Code `0`):**
```text
> Task :core-model:lintDebug
> Task :core-ocr:lintDebug
> Task :core-security:lintDebug
> Task :core-storage:lintDebug
> Task :core-testing:lintDebug
> Task :feature-browser:lintDebug
> Task :core-data:lintDebug
> Task :core-search:lintDebug
> Task :feature-vault:lintDebug
> Task :core-backup:lintDebug
> Task :feature-search:lintDebug
> Task :core-drive:lintDebug
> Task :feature-settings:lintDebug
> Task :app:lintAnalyzeDebug
> Task :app:lintReportDebug
Wrote HTML report to file:///app/applet/app/build/reports/lint-results-debug.html
> Task :app:lintDebug

BUILD SUCCESSFUL in 27s
523 actionable tasks: 323 executed, 12 from cache, 188 up-to-date
Configuration cache entry stored.
```

---

## 7. Debug APK Compilation (`compile_applet`, Post-Template-Test Removal)

**Tool / Command:** `compile_applet`

**Captured Output:**
```text
Build succeeded - the applet is compiled
```

---

## 8. Explicitly `NOT VERIFIED` After Phase 1

1. **SQLCipher on-disk AES-256 encryption & wrong-key rejection (`libsqlcipher.so`):** `NOT VERIFIED` (requires Android device/emulator).
2. **`./gradlew` wrapper execution (`./gradlew testDebugUnitTest`, `./gradlew lintDebug`):** `NOT VERIFIED` inside AI Studio sandbox (the AI Studio container prohibits/does not support `./gradlew` and uses preinstalled `gradle 9.3.1` instead; `./gradlew` must be verified on GitHub Actions CI or owner's local environment).
3. **`ci/engineering-baseline` patch (`commit 509206f`, `git am`) & Git status (`git log`, `git diff`):** `NOT APPLIED / NOT VERIFIED` (the `.patch` file was not attached in the AI Studio workspace, and the AI Studio sandbox does not contain a `.git` repository).
4. **Remote GitHub Actions CI run on `awasthisach/theperfect-file-manager` & owner local machine verification:** `NOT VERIFIED` (AI Studio sandbox has no GitHub push access; owner must apply the patch locally / push to GitHub to trigger the first CI run).
5. **Physical Android device checks:** `NOT VERIFIED`.
6. **Pending Human Decisions / Phase 2 Blockers / STOP gates:** `OD-05` (Vault auth/lockout/passphrase delegated default — **PENDING WRITTEN OWNER CONFIRMATION, PHASE 2 BLOCKER**), `OD-09` (`drive.appdata` provisional default — **PENDING WRITTEN OWNER CONFIRMATION**), `OD-07` (`LICENSE`: `TBD`, **28 binary-only Google SDK entries: `PENDING-HUMAN-LEGAL`**), Privacy Policy support email/URL (`TBD`), `OD-META` (`metadata.json` kept unchanged as-is inside AI Studio), and `OD-11` (Google Play declaration: `TBD`).
