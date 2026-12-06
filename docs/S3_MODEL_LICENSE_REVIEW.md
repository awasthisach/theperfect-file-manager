# Phase S3 — On-Device Embedding Model License Review (`S-3`)

Status: **STOP / PENDING-HUMAN-LEGAL (`NOT VERIFIED`)**
**S3b (real embedding model) is BLOCKED until a human legal reviewer signs off.**
Owner Decision Reference: `docs/OWNER_DECISIONS_ADDENDUM_2026-12-06.md` (`S-3`, `OD-20`) & `docs/SEMANTIC_SEARCH_V2_PLAN.md` Sections 5, 6, 7.

## Required Legal Review Fields Checklist (Human Legal Reviewer Only)

Before S3b can proceed, a human legal reviewer must inspect and sign off on all of the following fields for every selected model artifact:

- [ ] **License text:** Full verbatim upstream `LICENSE` text verified at the exact pinned revision/commit SHA.
- [ ] **Weights license:** Explicit license governing the trained model weights (distinct from inference code license where applicable).
- [ ] **Redistribution terms:** Conditions or restrictions on bundling, redistributing, or packaging weights inside an APK or distributing to end users.
- [ ] **Attribution:** Required `NOTICE`, copyright headers, citation, or in-app attribution obligations.
- [ ] **Model size:** Exact on-disk quantized weight size (bytes/MB) and measured APK / device storage impact.

## Current Code State

- **Zero ML model binaries** (`.tflite`, `.onnx`, `.task`, `.ort`, `.gguf`) and **zero new ML runtime AARs** have been bundled into the repository or APK.
- `core-search` ships with `LicenseGatedTextEmbeddingProvider` and `LicenseGatedImageEmbeddingProvider` by default, which honestly report `EmbeddingModelReadiness.LICENSE_UNVERIFIED_STOP` and `SearchReadinessState.NOT_SUPPORTED`, write zero vectors, and never fall back to hash/heuristic fakes.
- Once a human legal reviewer signs off on the required fields above and the owner records a written pick (model ID, exact upstream commit/checksum, delivery mode: bundled in APK vs. user-imported local file, and target runtime), a concrete provider implementing `TextEmbeddingProvider` and/or `ImageEmbeddingProvider` will be wired in S3b.

## Candidate On-Device Models for Owner Legal Verification

> **WARNING:** Upstream license names and quantized sizes below are **unverified reference notes** gathered from public model cards, NOT legal verification. Every row remains `NOT VERIFIED / PENDING-HUMAN-LEGAL` until the owner personally inspects the exact upstream `LICENSE` / `NOTICE` / model-card terms for the chosen revision and signs off in writing.

### A. Text Embedding Candidates (English + Hindi / Devanagari support required by `OD-19`)

| Candidate Model | Modality & Script Coverage | Upstream Declared License *(NOT VERIFIED)* | Est. INT8 Quantized Size *(NOT VERIFIED)* | Typical Android Runtime | Notes / Risks |
|---|---|---|---|---|---|
| `intfloat/multilingual-e5-small` | Text (100 languages incl. English + Hindi/Devanagari), 384-dim | MIT *(verify exact HF repo LICENSE)* | ~118 MB (INT8 ONNX) | ONNX Runtime Mobile (MIT) | Strong English+Hindi retrieval; large APK impact if bundled |
| `sentence-transformers/paraphrase-multilingual-MiniLM-L12-v2` | Text (50+ languages incl. English + Hindi/Devanagari), 384-dim | Apache-2.0 *(verify exact HF repo LICENSE)* | ~120 MB (INT8 ONNX/TFLite) | ONNX Runtime Mobile / LiteRT | Mature multilingual model; large APK impact if bundled |
| `BAAI/bge-m3` / `BAAI/bge-small-en-v1.5` | `bge-small-en` is English-only (384-dim); `bge-m3` is multilingual but ~560+ MB | MIT *(verify exact HF repo LICENSE)* | ~33 MB (EN-only) / >500 MB (M3) | ONNX Runtime Mobile | `bge-small-en` lacks Devanagari; `bge-m3` too heavy for phone RAM |
| Google MediaPipe `Universal Sentence Encoder` (`.tflite`) | Text (English-focused), 100-dim | Apache-2.0 *(verify TFHub/Kaggle model card + MediaPipe SDK terms)* | ~6 MB (TFLite) | MediaPipe Tasks / LiteRT (Apache-2.0) | Very small (~6 MB) but weak on Hindi/Devanagari |

### B. Image / Cross-Modal Embedding Candidates (Text-to-Image & Image-to-Image Search)

| Candidate Model | Modality & Script Coverage | Upstream Declared License *(NOT VERIFIED)* | Est. Quantized Size *(NOT VERIFIED)* | Typical Android Runtime | Notes / Risks |
|---|---|---|---|---|---|
| `google/siglip-base-patch16-224` or `siglip-so400m` (or multilingual SigLIP2) | Cross-modal Text + Image | Apache-2.0 *(verify exact HF repo LICENSE)* | ~90–200 MB (image+text quantized) | LiteRT / ONNX Runtime Mobile | Strong zero-shot image search; check RAM & Hindi text encoder |
| Apple `MobileCLIP-S0` | Cross-modal Text + Image (English-focused), 512-dim | Apple Sample Code License *(NON-OSI — check carefully!)* | ~55–70 MB | ONNX Runtime Mobile / LiteRT | Fast on mobile, **non-standard license requires strict legal review** |
| MediaPipe `MobileNetV3` Image Embedder (`.tflite`) | Image-to-Image only (no text-to-image), 1024-dim | Apache-2.0 *(verify model card & SDK terms)* | ~4–15 MB | MediaPipe Tasks / LiteRT | Tiny APK impact, but **does not support text-to-image queries** |

## Owner Decisions Needed Before S3b (Bundling / Wiring Real Model)

1. **Selected Text Model (S-3a):** Exact upstream repo URL, revision/commit SHA, and written confirmation that its `LICENSE` / `NOTICE` is accepted.
2. **Selected Image Model (S-3b):** Exact upstream repo URL, revision/commit SHA, and written confirmation that its `LICENSE` / `NOTICE` is accepted (and whether text-to-image or image-to-image only is required in v1).
3. **Runtime Choice:** `LiteRT` (Apache-2.0) vs. `MediaPipe Tasks` (Apache-2.0) vs. `ONNX Runtime Android` (MIT) — adds pinned Maven dependency requiring `OD-07` entry.
4. **Model Delivery Mode (Plan Section 7):**
   - **Option A — Bundled inside APK:** Zero runtime downloads (preserves zero network permission), increases APK size by ~50–200 MB depending on chosen model.
   - **Option B — User-imported local model file via SAF picker:** Keeps APK small AND preserves zero network permission (user copies verified `.tflite`/`.onnx` file onto device and picks it once; app verifies SHA-256 checksum).
   - *(Note: In-app network download would require `INTERNET` permission and contradict the v1 no-network search guarantee.)*
