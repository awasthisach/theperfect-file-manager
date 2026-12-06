# Phase S4 Evidence — Search UI & Honest Readiness States (`com.theperfectfilemanager`)

Status: **VERIFIED (CI)** — `origin/main` commit `959c33b` (`"feat(search): implement search UI and index control"`)
Device-Only Checks (Compose UI Rendering, Real On-Device Model Search): **NOT VERIFIED**

## 1. CI Verification Record (`origin/main`)

- **Commit:** `959c33b` (`"feat(search): implement search UI and index control"`)
- **GitHub Actions CI Status:** **GREEN — VERIFIED (CI)**
  - Unit tests across all 14 modules: **33 suites, 77 tests, 0 failures**
  - Android Lint (`lintDebug`): **PASS**
  - Debug APK build (`:app:assembleDebug`): **PASS**
  - Artifacts: `ci-reports` uploaded
- **Room Schema:** `ThePerfectDatabase.SCHEMA_VERSION = 6` (`6.json` exported)
- **Security & Privacy Invariants (CI-checked):**
  - Zero ML model binaries (`.tflite`, `.onnx`, `.task`, `.ort`, `.gguf`) in the repository
  - Zero `INTERNET` or `MANAGE_EXTERNAL_STORAGE` permissions in merged manifests (`core-ocr` contains only a `tools:node="remove"` rule for `INTERNET`)
  - `android:allowBackup="false"`

## 2. Deliverables Mapped to Covering Test Classes

| Deliverable | Files | Covering Test Class(es) |
|---|---|---|
| Material 3 Compose Search UI (`SearchScreen`, `SearchUiState`, `SearchUiViewModel`, `strings.xml`) — query box, result list (filename, canonical path, match type), index controls | `feature-search/src/main/java/com/theperfect/feature/search/SearchScreen.kt`, `SearchUiState.kt`, `SearchUiViewModel.kt`, `feature-search/src/main/res/values/strings.xml` | `com.theperfect.feature.search.SearchUiViewModelTest`, `com.theperfect.feature.search.FeatureSearchSkeletonTest` |
| Honest readiness states (`INDEXING` with file progress, `READY`, `PARTIALLY_READY`, `LICENSE_UNVERIFIED_STOP`, `NOT_SUPPORTED`, pause reasons) | `SearchUiState.kt`, `SearchUiViewModel.kt`, `SearchScreen.kt` | `com.theperfect.feature.search.SearchUiViewModelTest` |
| Disabled vector/semantic search toggle & explicit disabled reason when model is not `READY` | `SearchUiState.kt`, `SearchUiViewModel.kt`, `SearchScreen.kt` | `com.theperfect.feature.search.SearchUiViewModelTest`, `com.theperfect.core.search.S3HonestyAndNoHeuristicPolicyTest` |
| Local search coordinator (filename match, indexed OCR text match, license-gated vector path, bounded result limit, vault exclusion) | `core-search/src/main/java/com/theperfect/core/search/LocalFileSearchCoordinator.kt` | `com.theperfect.feature.search.SearchUiViewModelTest`, `com.theperfect.core.search.SemanticEmbeddingIndexerAndSearchTest` |
| OD-12 claims discipline (zero prohibited claims in `feature-search/src/main`) & no-network policy | `feature-search/src/main/**`, `core-search/src/main/**` | `com.theperfect.feature.search.SearchUiViewModelTest`, `com.theperfect.core.search.SearchModuleNoNetworkPolicyTest`, `com.theperfectfilemanager.ManifestSecurityPolicyTest`, `com.theperfectfilemanager.VersionCatalogPolicyTest` |

## 3. Device-Only Checks (`NOT VERIFIED`)

| Check | Status | Exact Verification Test or Manual Step Required |
|---|---|---|
| Compose `SearchScreen` rendering, layout, accessibility touch targets, and interactive tap flows | `NOT VERIFIED` | Run an AndroidX Compose UI instrumented test (`createComposeRule()` / `androidTest`) on a physical Android device or emulator exercising `search_query_input`, `semantic_search_toggle` disabled state, `readiness_status_card`, and `confirm_delete_index_button`. |
| Real on-device vector/semantic search quality & latency | `NOT VERIFIED` | Blocked on human `S-3` legal sign-off (`docs/S3_MODEL_LICENSE_REVIEW.md`); after S3b wires a legally verified model, run an on-device retrieval test on a physical Android phone with fixture images and bilingual text. |
| On-device ML Kit OCR accuracy (Latin + Devanagari) | `NOT VERIFIED` | Execute `MlKitDeviceOcrTest` (`core-ocr/src/androidTest`) on a physical Android device against `english_sample.png`, `devanagari_sample.png`, and `scanned_sample.pdf`. |
| Keystore TEE/StrongBox & `BiometricPrompt` unlock flow | `NOT VERIFIED` | Run manual unlock/lock/wrong-passphrase journey and instrumented Keystore test on a physical Android device with lock screen and biometrics enrolled. |
| SQLCipher AES-256 on-disk encryption (`libsqlcipher.so`) | `NOT VERIFIED` | Open `the_perfect_vault.db` on a physical Android device, pull the database file in debug mode, verify non-SQLite ciphertext header and wrong-key rejection. |
| Debug/Release APK size measurement | `NOT VERIFIED` | Build APK on target configuration after S3b model selection and measure exact APK size via `ls -lh app/build/outputs/apk/...` or Android Studio APK Analyzer. |
