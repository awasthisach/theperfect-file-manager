# Phase 1 Evidence — The Perfect (`com.theperfectfilemanager`)

- **Environment:** AI Studio Android Sandbox (`Linux 4.19.0-gvisor amd64`, Gradle `9.3.1`, JDK `21.0.13.1`, AGP `9.1.1`, Kotlin `2.4.21`, KSP `2.3.14`)
- **Date:** 2026-12-05
- **Verification Boundary (Honest Scope):**
  - All passing results below are **`SANDBOX-VERIFIED` ONLY** (executed inside the AI Studio Linux container). External verification on **GitHub Actions CI**, the **owner's local machine**, and a **physical Android device** remains **`NOT VERIFIED`**.
  - **SQLCipher AES-256 disk encryption & wrong-key rejection = `NOT VERIFIED`.** `DatabaseMigrationAndForeignKeyTest` executed against **unencrypted SQLite (`androidx.sqlite:sqlite-bundled-jvm:2.5.0`)**, which verifies schema parity, `MIGRATION_1_2` SQL logic, `PRAGMA foreign_keys = ON`, and WAL checkpointing only — it does **NOT** prove on-disk database encryption.
  - **Static Checks vs Runtime Tests:** Manifest, backup-XML, BuildConfig, version-catalog, package-name, and `EncryptedDatabaseFactory` source checks are explicitly classified below as **Static Checks** (not runtime Android OS or SQLCipher behaviour tests).
  - **Package Naming (`OD-03` FINAL):** `:app` `applicationId` and `namespace` are both **`com.theperfectfilemanager`** (product name **`The Perfect`**), verified to build cleanly in the AI Studio sandbox. All 13 library modules (`:core-*`, `:feature-*`) use **`com.theperfect.*`** namespaces and source packages. (Historical note: Phase 0 / initial Phase 1 previously used the template `:app` namespace `com.example`, provisional `com.theperfect.app`, and Phase 0 working `com.trims` test packages; all old/provisional package references have been removed from source code, XML, and Gradle scripts.)
  - **Pending Owner Decisions / STOP Gates:** `OD-07` (repository license & legal review including 28 binary-only Google SDK entries), Privacy Policy support email/URL & distribution, `OD-09` Drive scope choice (`drive.appdata` vs `drive.file`), and `OD-11` (Google Play declaration) remain **`PENDING` / `NOT VERIFIED`**. Phase 2 code has **NOT** started.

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

## 5. Unit Tests Across All 14 Modules (Post-`com.theperfectfilemanager` Migration)

**Command:**
```bash
gradle testDebugUnitTest --console=plain
```

**Captured Output (Exit Code `0`):**
```text
> Task :core-backup:testDebugUnitTest UP-TO-DATE
> Task :core-drive:testDebugUnitTest UP-TO-DATE
> Task :core-model:testDebugUnitTest UP-TO-DATE
> Task :core-ocr:testDebugUnitTest UP-TO-DATE
> Task :core-data:testDebugUnitTest UP-TO-DATE
> Task :core-search:testDebugUnitTest UP-TO-DATE
> Task :core-security:testDebugUnitTest UP-TO-DATE
> Task :core-storage:testDebugUnitTest UP-TO-DATE
> Task :core-testing:testDebugUnitTest UP-TO-DATE
> Task :feature-browser:testDebugUnitTest UP-TO-DATE
> Task :feature-search:testDebugUnitTest UP-TO-DATE
> Task :feature-settings:testDebugUnitTest UP-TO-DATE
> Task :feature-vault:testDebugUnitTest UP-TO-DATE
> Task :app:compileDebugUnitTestKotlin
> Task :app:compileDebugUnitTestJavaWithJavac NO-SOURCE
> Task :app:processDebugUnitTestJavaRes
> Task :app:testDebugUnitTest

BUILD SUCCESSFUL in 9s
261 actionable tasks: 5 executed, 256 up-to-date
Configuration cache entry stored.
```

### Breakdown by Test Type (`0 skipped`, `0 failures`, `0 errors`)

**A. Runtime Unencrypted SQLite Logic Tests (`sqlite-bundled-jvm:2.5.0` — proves schema, migration, FK, WAL logic ONLY; does NOT prove SQLCipher encryption):**
- `com.theperfect.core.data.DatabaseMigrationAndForeignKeyTest`:
  - `exportedSchemas_v1AndV2_existWithExpectedVersions` — PASS (`SANDBOX-VERIFIED`)
  - `migration1To2_preservesDataAndMatchesExportedV2SchemaExactly` — PASS (`SANDBOX-VERIFIED`)
  - `foreignKeys_rejectOrphansAndCascadeParentDeletes` — PASS (`SANDBOX-VERIFIED`)
  - `walMode_enablesAndCheckpointsCleanly` — PASS (`SANDBOX-VERIFIED`)

**B. Runtime JVM Unit Tests (in-memory key-material & repository logic):**
- `com.theperfect.core.data.EncryptedDatabasePolicyTest`:
  - `keyMaterial_rejectsEmptyShortAndAllZeroKeys` — PASS (`SANDBOX-VERIFIED`)
  - `keyMaterial_copiesDefensivelyAndWipesCleanly` — PASS (`SANDBOX-VERIFIED`)
  - `migrations_coverContiguousChainFromVersion1ToCurrentSchemaVersion` — PASS (`SANDBOX-VERIFIED`)
  - `repository_mapsDomainRecordsAndFiltersTrashedItemsReactively` — PASS (`SANDBOX-VERIFIED`)

**C. Static Checks (source text / XML / Gradle config verification ONLY — not runtime Android OS or SQLCipher behaviour):**
- `com.theperfect.core.data.EncryptedDatabasePolicyTest`:
  - `staticCheck_databaseFactorySource_forbidsDestructiveFallbackAndLegacyPlaintextNames` — PASS (`SANDBOX-VERIFIED`)
- `com.theperfectfilemanager.ManifestSecurityPolicyTest`:
  - `staticCheck_manifest_disablesAndroidAutoBackup` — PASS (`SANDBOX-VERIFIED`)
  - `staticCheck_manifest_declaresZeroPermissionsInPhase1` — PASS (`SANDBOX-VERIFIED`)
  - `staticCheck_backupRules_excludeAllSensitiveDomains` — PASS (`SANDBOX-VERIFIED`)
  - `staticCheck_stringsXml_matchesOwnerApprovedProductName` — PASS (`SANDBOX-VERIFIED`)
  - `staticCheck_appBuildConfig_matchesApprovedApplicationId` — PASS (`SANDBOX-VERIFIED`)
- `com.theperfectfilemanager.VersionCatalogPolicyTest`:
  - `staticCheck_versionCatalog_hasNoDynamicVersionsAndNoHilt` — PASS (`SANDBOX-VERIFIED`)
  - `staticCheck_versionCatalog_hasZeroUnusedAliases` — PASS (`SANDBOX-VERIFIED`)
  - `staticCheck_buildScriptsAndSources_enforceMinSdk26ApprovedPackageAndNoOldPackages` — PASS (`SANDBOX-VERIFIED`)

**D. Skeleton Test Runner Smoke Tests (12 remaining library modules under `com.theperfect.*`):**
- All 12 modules executed and passed (`SANDBOX-VERIFIED`).

---

## 6. Android Lint Across All 14 Modules (Post-`com.theperfectfilemanager` Migration)

**Command:**
```bash
gradle lintDebug --console=plain
```

**Captured Output (Exit Code `0`):**
```text
> Task :core-backup:lintDebug
> Task :core-data:lintDebug
> Task :core-drive:lintDebug
> Task :core-model:lintDebug
> Task :core-ocr:lintDebug
> Task :core-search:lintDebug
> Task :core-security:lintDebug
> Task :core-storage:lintDebug
> Task :core-testing:lintDebug
> Task :feature-browser:lintDebug
> Task :feature-search:lintDebug
> Task :feature-settings:lintDebug
> Task :feature-vault:lintDebug
> Task :app:lintAnalyzeDebugAndroidTest
> Task :app:lintAnalyzeDebugUnitTest
> Task :app:lintAnalyzeDebug
> Task :app:lintReportDebug
Wrote HTML report to file:///app/applet/app/build/reports/lint-results-debug.html
> Task :app:lintDebug

BUILD SUCCESSFUL in 14s
523 actionable tasks: 21 executed, 502 up-to-date
Configuration cache entry stored.
```

---

## 7. Debug APK Compilation (`compile_applet`, Post-`com.theperfectfilemanager` Migration)

**Tool / Command:** `compile_applet`

**Captured Output:**
```text
Build succeeded - the applet is compiled
```

---

## 8. Explicitly `NOT VERIFIED` After Phase 1

1. **SQLCipher on-disk AES-256 encryption & wrong-key rejection (`libsqlcipher.so`):** `NOT VERIFIED` (requires Android device/emulator).
2. **Remote GitHub Actions CI & owner local machine verification:** `NOT VERIFIED` (pending GitHub push; `.github/workflows/ci.yml` is ready).
3. **Physical Android device checks:** `NOT VERIFIED`.
4. **Pending Owner Decisions / Human STOP gates:** `OD-07` (repository license & legal review), Privacy Policy support email/URL & distribution, `OD-09` (Drive scope `drive.appdata` vs `drive.file`), and `OD-11` (Google Play declarations) remain `PENDING` / `NOT VERIFIED`.
