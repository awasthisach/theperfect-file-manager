# Phase S4 Evidence — Search UI & Honest Readiness States (`com.theperfectfilemanager`)

Status: **SANDBOX-PASS (ViewModel Unit Tests, OD-12 Static Policy Check, Lint & Debug APK Build)**
Compose UI Rendering Tests, Real Device Search & GitHub CI: **NOT VERIFIED**

## 1. Scope Implemented

- **`:feature-search` (`SearchScreen.kt`, `SearchUiState.kt`, `SearchUiViewModel.kt`, `strings.xml`, `build.gradle.kts`):**
  - Material 3 Jetpack Compose search screen with query input box, clear button, search button, and bounded results list displaying file display name, canonical path, match type chip (`Filename match`, `Indexed OCR text`, `Text vector match`, `Image vector match`), and optional snippet/score.
  - Honest readiness status card displaying all required states:
    - `INDEXING` (`Indexing (X of Y files)` + progress bar)
    - `READY` (`Ready (N files indexed)`)
    - `PARTIALLY_READY` (`Partially ready (N indexed, M skipped or pending)`)
    - `LICENSE_UNVERIFIED_STOP` (explicit banner stating no license-approved on-device embedding model is installed)
    - `NOT_SUPPORTED` (explicit disabled reason)
    - Pause banners (`Paused: Low battery`, `Paused: Device thermal pressure`, `Paused by user`).
  - Vector/semantic search toggle chip is strictly disabled (`enabled = state.isSemanticSearchEnabled`) whenever `modelReadiness != EmbeddingModelReadiness.READY`, and `SearchUiViewModel.setSemanticMode(true)` refuses to enable it without a verified model.
  - Index control card exposing Start/Resume, Pause, Excluded Folders add/remove list, and One-Click Delete Index with confirmation dialog.
  - Zero prohibited OD-12 marketing strings anywhere in `feature-search/src/main` (enforced by static test `staticCheck_featureSearchStringsAndUi_containNoProhibitedOd12Claims`).
  - Zero new dependencies added to `gradle/libs.versions.toml` (reused existing pinned Compose BOM, Material 3, and Coroutines catalog aliases).
- **`:core-search` (`LocalFileSearchCoordinator.kt`):**
  - Coordinates local filename matching, indexed OCR text matching, and license-gated vector search with defensive vault/DB path exclusion and `HARD_MAX_RESULTS = 100`.
- **UI Test Note:**
  - Robolectric and AndroidX Compose UI test runner dependencies are not pinned in `gradle/libs.versions.toml` (avoiding unapproved `OD-07` dependency additions). All UI state transitions, disabled semantic button behavior, empty state, error state, vault exclusion, and OD-12 copy compliance are verified via JVM `SearchUiViewModelTest`; Compose rendering / touch interaction tests on a device or Robolectric remain `NOT VERIFIED`.

## 2. Sandbox Commands & Verbatim Results

### A. Unit Tests (All 14 Modules)
Command:
```text
gradle testDebugUnitTest --rerun --console=plain
```
Exit code: `0`
Result:
```text
BUILD SUCCESSFUL in 12s
TOTAL_SUITES=33 TOTAL_TESTS=77 FAILURES=0 ERRORS=0 SKIPPED=0
```
Phase S4 test suites included in the run:
- `com.theperfect.feature.search.SearchUiViewModelTest`: tests=5, failures=0, errors=0, skipped=0
- `com.theperfect.feature.search.FeatureSearchSkeletonTest`: tests=1, failures=0, errors=0, skipped=0
- `com.theperfect.core.search.SearchModuleNoNetworkPolicyTest`: tests=1, failures=0, errors=0, skipped=0
- `com.theperfect.core.search.S3HonestyAndNoHeuristicPolicyTest`: tests=3, failures=0, errors=0, skipped=0

*(Note: During initial verification, `staticCheck_featureSearchStringsAndUi_containNoProhibitedOd12Claims` caught prohibited OD-12 phrase strings inside a KDoc comment in `SearchScreen.kt`; the comment was reworded and the full suite was re-run cleanly to 0 failures.)*

### B. Android Lint & Debug APK Assembly
Commands:
```text
gradle lintDebug --console=plain
gradle :app:assembleDebug --console=plain
compile_applet
```
Exit codes: `0`
Results:
```text
gradle lintDebug --console=plain -> BUILD SUCCESSFUL in 1m
gradle :app:assembleDebug --console=plain -> BUILD SUCCESSFUL in 10s
compile_applet -> Build succeeded - the applet is compiled
```

### C. Merged Debug Manifest Permission Check
Command:
```text
grep -E 'uses-permission|android:allowBackup' app/build/intermediates/merged_manifests/debug/processDebugManifest/AndroidManifest.xml
```
Exit code: `0`
Output:
```xml
    <uses-permission android:name="com.theperfectfilemanager.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION" />
        android:allowBackup="false"
```
Zero `INTERNET`, zero `ACCESS_NETWORK_STATE`, and zero `MANAGE_EXTERNAL_STORAGE` permissions added.

## 3. Explicitly NOT VERIFIED Items

1. **Compose UI rendering / instrumented touch tests:** `NOT VERIFIED` (JVM ViewModel tests only; no emulator/device or Robolectric runner in sandbox).
2. **Real on-device semantic/vector search execution:** `NOT VERIFIED` (still gated behind `S-3` human model license verification; no model binary bundled).
3. **GitHub Actions CI on remote `origin/main`:** `NOT VERIFIED` until owner pushes via AI Studio GitHub Push.
