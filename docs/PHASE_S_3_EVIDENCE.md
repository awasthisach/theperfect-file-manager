# Phase S3 Evidence — On-Device Embeddings Engine & Vector Store (`com.theperfectfilemanager`)

Status: **SANDBOX-PASS (Engine, Room v5 BLOB Storage, Deterministic Fake-Provider Tests & Static Policy Checks)**
Model Selection, `S-3` Legal Sign-Off, Real On-Device Model Inference & GitHub CI: **NOT VERIFIED / STOP (`PENDING-HUMAN-LEGAL`)**

## 1. Scope Implemented

- **`:core-model` (`EmbeddingModels.kt`):**
  - `EmbeddingModality` (`TEXT`, `IMAGE`), `EmbeddingModelReadiness` (`READY`, `LICENSE_UNVERIFIED_STOP`, `MODEL_ASSET_MISSING`, `FAILED`, `NOT_SUPPORTED`).
  - `TextEmbeddingProvider` (extending `EmbeddingProvider`), `ImageEmbeddingProvider`, `EmbeddingVectorRecord`, `SemanticSearchHit`, `SemanticQueryResult`, and `EmbeddingIndexStore`.
  - `CloudIndexProvider` remains reserved, unimplemented, unwired, and `enabledByDefault == false`.
- **`:core-data` (Room Schema v5 + `MIGRATION_4_5` + KSP `5.json`):**
  - `EmbeddingVectorEntity` (`embedding_vectors` table, composite PK `(canonical_path, chunk_index, modality)`, IEEE-754 `vector_blob` `BLOB`, cascading FK to `indexed_files(canonical_path)` with `ON UPDATE CASCADE ON DELETE CASCADE`).
  - `EmbeddingVectorDao` with atomic `@Transaction` `replaceForFileAndModality(...)` ("one transaction per file").
  - `FloatVectorBlobCodec` (deterministic little-endian IEEE-754 `FloatArray <-> ByteArray` codec rejecting empty, NaN, Infinity, or mismatched byte lengths).
  - `RoomEmbeddingIndexStore` exposed on `EncryptedVaultSession.embeddingIndexStore`.
  - `ThePerfectDatabase.SCHEMA_VERSION = 5`, `DatabaseMigrations.MIGRATION_4_5`, and KSP-exported `core-data/schemas/com.theperfect.core.data.db.ThePerfectDatabase/5.json`.
- **`:core-search` (On-Device Vector Engine & License-Gated Provider Boundary):**
  - `TextChunker`: bounded deterministic Unicode chunking with overlap and `maxChunksPerFile` cap.
  - `VectorMath`: L2 normalization and exact cosine similarity with finite-value validation.
  - `LicenseGatedTextEmbeddingProvider` & `LicenseGatedImageEmbeddingProvider`: honest defaults reporting `LICENSE_UNVERIFIED_STOP`, returning `null`, and writing zero fake vectors (strictly obeying Do-Not-Carry: no hash/heuristic semantic fakes, no runtime model download).
  - `SemanticEmbeddingIndexer`: incremental per-file embedding indexing (re-embeds only when size, mtime, or `modelId` changes; enforces vault exclusion, `the_perfect_vault.db*` exclusion, and 50 MB size cap; one-action `deleteEntireSearchIndex()` wipes embeddings, OCR records, and file metadata).
  - `LocalSemanticSearchEngine`: brute-force cosine similarity search with strict `maxResults` cap (`HARD_MAX_RESULTS = 100`), defensive vault-path filtering, best-chunk per-file aggregation, and honest `SearchReadinessState` reporting.
- **Legal Review Checklist (`docs/S3_MODEL_LICENSE_REVIEW.md`):**
  - Candidate multilingual (English + Hindi/Devanagari) text and cross-modal image models documented for owner legal verification (`S-3`) before any model binary or ML runtime AAR is added.
  - **Zero** new Gradle dependencies, **zero** model binaries, and **zero** new Android manifest permissions added in this commit.

## 2. Sandbox Commands & Verbatim Results

### A. Room KSP Schema Export (`5.json`)
Command:
```text
gradle :core-data:kspDebugKotlin --console=plain
```
Result:
```text
BUILD SUCCESSFUL in 22s
Exported: core-data/schemas/com.theperfect.core.data.db.ThePerfectDatabase/5.json
```

### B. Full Unit & Migration Test Rerun (All 14 Modules)
Command:
```text
gradle testDebugUnitTest --rerun --console=plain
```
Result:
```text
BUILD SUCCESSFUL in 24s
TOTAL_SUITES=31 TOTAL_TESTS=67 FAILURES=0 ERRORS=0 SKIPPED=0
```
Verbatim JUnit XML counts across all 31 suites:
- `com.theperfectfilemanager.ManifestSecurityPolicyTest`: tests=5, failures=0, errors=0, skipped=0
- `com.theperfectfilemanager.VersionCatalogPolicyTest`: tests=3, failures=0, errors=0, skipped=0
- `com.theperfect.core.backup.CoreBackupSkeletonTest`: tests=1, failures=0, errors=0, skipped=0
- `com.theperfect.core.data.DatabaseMigrationAndForeignKeyTest`: tests=4, failures=0, errors=0, skipped=0
- `com.theperfect.core.data.EncryptedDatabasePolicyTest`: tests=5, failures=0, errors=0, skipped=0
- `com.theperfect.core.data.FloatVectorBlobCodecTest`: tests=5, failures=0, errors=0, skipped=0
- `com.theperfect.core.drive.CoreDriveSkeletonTest`: tests=1, failures=0, errors=0, skipped=0
- `com.theperfect.core.model.CoreModelSkeletonTest`: tests=1, failures=0, errors=0, skipped=0
- `com.theperfect.core.ocr.BundledMlKitPolicyTest`: tests=3, failures=0, errors=0, skipped=0
- `com.theperfect.core.ocr.CoreOcrSkeletonTest`: tests=1, failures=0, errors=0, skipped=0
- `com.theperfect.core.ocr.OcrFixtureContractTest`: tests=2, failures=0, errors=0, skipped=0
- `com.theperfect.core.ocr.OnDeviceOcrProcessorTest`: tests=5, failures=0, errors=0, skipped=0
- `com.theperfect.core.search.CoreSearchSkeletonTest`: tests=1, failures=0, errors=0, skipped=0
- `com.theperfect.core.search.FileInventoryIndexerTest`: tests=2, failures=0, errors=0, skipped=0
- `com.theperfect.core.search.S3HonestyAndNoHeuristicPolicyTest`: tests=3, failures=0, errors=0, skipped=0
- `com.theperfect.core.search.SearchModuleNoNetworkPolicyTest`: tests=1, failures=0, errors=0, skipped=0
- `com.theperfect.core.search.SemanticEmbeddingIndexerAndSearchTest`: tests=2, failures=0, errors=0, skipped=0
- `com.theperfect.core.search.VectorMathAndChunkerTest`: tests=4, failures=0, errors=0, skipped=0
- `com.theperfect.core.security.CoreSecuritySkeletonTest`: tests=1, failures=0, errors=0, skipped=0
- `com.theperfect.core.security.PassphrasePolicyAndWrapperTest`: tests=2, failures=0, errors=0, skipped=0
- `com.theperfect.core.security.PersistedVaultLockoutControllerTest`: tests=1, failures=0, errors=0, skipped=0
- `com.theperfect.core.security.VaultBlobCipherAndSubkeyTest`: tests=2, failures=0, errors=0, skipped=0
- `com.theperfect.core.security.VaultKeyManagerAndPolicyTest`: tests=2, failures=0, errors=0, skipped=0
- `com.theperfect.core.storage.CoreStorageSkeletonTest`: tests=1, failures=0, errors=0, skipped=0
- `com.theperfect.core.storage.inventory.LocalFileInventoryEnumeratorTest`: tests=2, failures=0, errors=0, skipped=0
- `com.theperfect.core.testing.CoreTestingSkeletonTest`: tests=1, failures=0, errors=0, skipped=0
- `com.theperfect.feature.browser.FeatureBrowserSkeletonTest`: tests=1, failures=0, errors=0, skipped=0
- `com.theperfect.feature.search.FeatureSearchSkeletonTest`: tests=1, failures=0, errors=0, skipped=0
- `com.theperfect.feature.settings.FeatureSettingsSkeletonTest`: tests=1, failures=0, errors=0, skipped=0
- `com.theperfect.feature.vault.FeatureVaultSkeletonTest`: tests=1, failures=0, errors=0, skipped=0
- `com.theperfect.feature.vault.VaultSessionControllerTest`: tests=2, failures=0, errors=0, skipped=0

### C. Android Lint & Debug APK Build
Commands:
```text
gradle lintDebug --console=plain
compile_applet
```
Result:
```text
gradle lintDebug --console=plain -> BUILD SUCCESSFUL in 1m 2s
compile_applet -> Build succeeded - the applet is compiled
```

### D. Merged Debug Manifest Permission Check
Command:
```text
grep -E 'uses-permission|android:allowBackup' app/build/intermediates/merged_manifests/debug/processDebugManifest/AndroidManifest.xml
```
Result:
```xml
    <uses-permission android:name="com.theperfectfilemanager.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION" />
        android:allowBackup="false"
```
Zero `INTERNET`, zero `ACCESS_NETWORK_STATE`, and zero `MANAGE_EXTERNAL_STORAGE` permissions in the merged debug APK.

## 3. Explicitly NOT VERIFIED Items

1. **On-device ML model license verification (`S-3`):** **STOP / PENDING-HUMAN-LEGAL** — see `docs/S3_MODEL_LICENSE_REVIEW.md`. No model binary or ML runtime AAR has been added yet.
2. **Real on-device text & image embedding inference quality, latency, battery/thermal impact, and APK size growth:** **NOT VERIFIED** — requires owner `S-3` model selection + wiring (S3b) and physical Android hardware execution.
3. **SQLCipher AES-256 on-disk encryption of `embedding_vectors` BLOBs (`libsqlcipher.so`):** **NOT VERIFIED** — JVM migration tests run against unencrypted `sqlite-bundled-jvm`.
4. **GitHub Actions CI (`origin/main`):** **NOT VERIFIED** until owner pushes via AI Studio GitHub Push and checks the remote workflow run.
