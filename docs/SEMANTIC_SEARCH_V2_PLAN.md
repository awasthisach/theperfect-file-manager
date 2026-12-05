# Semantic Search v1 Plan (On-device: phone + SD card) — v2

Status: PLANNED. No code written. Distribution: personal use only (OD-20).
Language: English for technical docs (OD-18).

## 1. Decisions in force

See `OWNER_DECISIONS_ADDENDUM_2026-12-06.md`. Summary:
- S-1 build on-device semantic search for phone and SD card: approved.
- S-2 `MANAGE_EXTERNAL_STORAGE`: approved for personal use. Play declaration deferred (OD-21).
- S-3 on-device model: use approved. License NOT VERIFIED. Legal sign-off before any sharing.
- S-4 cloud later, as a plugin: direction only.
- OD-20 personal use only: no sharing.

## 2. Scope v1

In scope:
- Index files on internal storage and mounted SD cards.
- File types: images (JPEG, PNG, WebP), PDFs with text, plain text, and documents with extractable text where a parser exists.
- Image search by meaning, using an on-device image embedding model.
- Text search by meaning, using an on-device text embedding model.
- OCR text from images and scanned PDFs (on-device ML Kit, Latin + Devanagari, OD-19).
- Honest readiness states: Indexing, Ready, Partially ready, Not supported.

Out of scope v1:
- Google Drive and any cloud index (S-4, later plugin).
- Cloud embedding worker (S-5).
- Vault contents: never indexed in v1. Vault items stay encrypted and excluded.
- Duplicate cleaning (REQ-P3-03): separate track.
- Video and audio content search.

## 3. Architecture

Modules (existing skeleton):
- `core-storage`: file enumeration over internal storage and SD cards. `MANAGE_EXTERNAL_STORAGE` for personal use (S-2); SAF folder access as the fallback path.
- `core-search`: index orchestration, query, ranking.
- `core-ocr`: ML Kit text recognition wrapper (Latin + Devanagari).
- `core-data`: encrypted index store in the existing SQLCipher `ThePerfectDatabase`. New tables: file metadata, embeddings, OCR text.
- `feature-search`: search UI and readiness states.

Plugin boundary for later cloud (S-4):
- `EmbeddingProvider` interface, with the on-device implementation in v1.
- `CloudIndexProvider` SPI reserved, not implemented, not wired, disabled by default.

Embedding storage:
- Vectors stored as BLOB in an SQLCipher table, one row per file (and per chunk for long text).
- v1 query: brute-force cosine similarity over stored vectors, with a result limit. Add an approximate index only if Phase 8 measurements require it (OD-17 deferred).

Indexing pipeline:
1. Enumerate files (metadata only: path, size, modified time, MIME).
2. Skip vault paths, hidden system folders, and files over a size cap (proposed default 50 MB, owner to confirm).
3. Extract text (OCR or parser) where applicable.
4. Compute embedding on-device.
5. Write one transaction per file. Incremental: re-index only when size or modified time changes.
6. Resumable: progress saved; pause on low battery or thermal pressure (proposed).

## 4. Permissions and privacy (personal use)

- Permissions: `MANAGE_EXTERNAL_STORAGE` (S-2). No network permission used by search modules.
- Files never leave the device in v1. Enforced by: no network code in search modules, and a static test that fails if any search module uses network APIs.
- Privacy policy: deferred while personal use only (OD-22). Required before any sharing.
- Index deletion: one action clears the whole index and all embeddings.
- User can exclude folders from indexing.

## 5. Phases (each commit passes its own tests; evidence in `docs/PHASE_S_N_EVIDENCE.md`)

- S0: Record decisions (addendum file). Revise OD-12 and OD-15 wording only after the owner approves the new text. Docs only.
- S1: File inventory and metadata index. No ML. Tests: enumeration on fixture folders, skip rules, vault exclusion, SD path handling with fake volumes.
- S2: OCR text extraction (ML Kit). Tests: fixture images with known text, Devanagari fixture. Device checks NOT VERIFIED until run on hardware.
- S3: Embedding provider and on-device model. Choose model only after license check (S-3). Tests: deterministic fake provider in unit tests; real model run NOT VERIFIED until device run.
- S4: Search UI and readiness states. Tests: ViewModel tests with fake index; honest-state checks.
- S5: Incremental indexing, pause/resume, exclusions, delete-index action. Tests: crash-injection and resume tests.
- S6: Cloud plugin (S-4). Not planned here. Separate approval.

## 6. Human-only items (before the stated trigger)

1. Model license verification and legal sign-off (S-3): before S3 ships in any build.
2. OD-07 legal review, including 28 binary-only Google SDK entries: before any sharing.
3. OD-21 Play declaration: before any Play publishing.
4. OD-22 privacy policy text, email, URL: before any sharing.
5. Performance thresholds (OD-17): set in Phase 8 on real devices.

## 7. Risks

- Battery and heat from indexing large photo libraries: pause/resume, optional charging-only mode (proposed).
- Model size increases APK size: measure in S3; decide bundled vs downloaded with the owner.
- Devanagari OCR quality varies: report honestly, no full body-search claim (OD-12).
- SD card unmount or path change: handled in S1 with fake volumes; device check required.
- Android storage API differences across versions: device matrix needed; NOT VERIFIED until run.

## 8. Acceptance (v1 done when)

- Search returns relevant results for images and text on a test device with a fixture set (device output pasted as evidence).
- No network calls from search modules (static test in CI).
- Vault contents never appear in results (test).
- Index delete removes all embeddings (test).
- Every UI claim matches tested behavior (OD-12).
