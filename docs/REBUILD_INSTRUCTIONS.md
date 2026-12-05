# Rebuild Instructions — AI Studio Sandbox Workflow (Corrected)

> Updated per owner instruction: this project is built, verified, and tested directly inside the **AI Studio Android sandbox** by AI Studio (not via one-command-at-a-time Termux pasting). The owner will push the verified repository to GitHub later.

## Core Rules (Non-Negotiable)

1. **Evidence-first**
   - A feature, test, lint check, or gate is marked `REAL` / `PASS` **only** when both source code and exact captured command output exist in `docs/PHASE_<N>_EVIDENCE.md`.
   - Everything else must be marked `PLANNED` or `NOT VERIFIED`. Never fabricate green results or synthetic benchmarks.

2. **AI Studio Sandbox Execution + GitHub Export**
   - AI Studio creates/edits files, runs Gradle builds (`compile_applet` / `gradle`), runs Android Lint, and executes JVM/Robolectric unit tests directly inside the AI Studio sandbox.
   - Note on sandbox limits: AI Studio sandbox has **no physical device or ADB**. On-device instrumented journeys, hardware Keystore/StrongBox verification, real-device cold-start/search benchmarks, and signed release verification (Phase 8) remain `NOT VERIFIED` until run by the owner on a real device / GitHub Actions CI after pushing to GitHub.
   - Never run destructive actions, alter legal/license choices, or decide owner-owned scope items unilaterally.

3. **Small, Phase-Gated Increments**
   - Follow phase order strictly (`P0` → `P8`). Never skip a phase.
   - Record exact commands and full captured outputs in `docs/PHASE_<N>_EVIDENCE.md`.
   - Update `docs/RELEASE_READINESS.md` after each phase.

4. **Owner Decisions First**
   - Do not unilaterally decide legal terms, license, final product name, final package name, `minSdk`, storage scope, OAuth scope, cloud providers, PIN/biometric policy, data retention, or product claims.
   - Track all open decisions in `docs/OWNER_DECISIONS.md` and proceed only on non-dependent work until answered.

5. **No Carry-Over of Known Defects (Do-Not-Carry List)**
   - No "on-demand" / dynamic feature claims without Play Feature Delivery.
   - No "Semantic AI", TFLite, or "AI model download" claims when only hash/heuristic exists.
   - No multi-cloud provider stubs.
   - No "Scheduled cloud backup is live" claim unless wired and tested.
   - No Draft/placeholder privacy policy in any release candidate.
   - No green CPAS/ORT compliance claim without exact-SHA binding.
   - No full-text OCR body search claim when only tags are stored.
   - No fake performance numbers (Robolectric cold-start, sub-millisecond search claims).
   - No Hilt plugin without an actual DI graph (use manual composition root only).
   - No hardcoded OCR confidence (`1.0`) or fake `isModelReady = true`.
   - No Drive whole-browse implication; provisional scope is hidden app-private `drive.appdata` (pending written owner confirmation of `OD-09`).
   - No treating "Disconnect" as OAuth grant revocation.
   - No direct write to final destination path on download (stage then atomic move).
   - No auto-select all-but-oldest in duplicate cleaner.
   - No legacy plaintext DB name fallback.
   - No production code branching on `isRobolectric`.
   - No debug logs containing file names, paths, tokens, or PII in release.
   - No global OCR cancellation flag (per-job cancellation only).
   - No unbounded search materialization (strict paging required).
   - No dynamic dependency versions (`+`, `latest.release`), no unused catalog aliases, and no `--refresh-dependencies` in CI.
   - No soft-skipped instrumentation tests reported as green.
   - No short 4–6 digit PIN treated as sole cryptographic gate.
   - No "secure delete" / zeroization claims without platform guarantees.
   - No marketing language overstating implemented behavior.

## Security & Privacy Hard Rules

- No secrets committed to the repository.
- Android Auto Backup disabled (`android:allowBackup="false"`) and backup/device-transfer XML rules exclude all app domains by default.
- Vault data keys must be hardware/Keystore auth-bound if owner confirms process-compromise is in scope.
- Backup must capture DB + WAL under a write barrier; restore must stage → open → `integrity_check` → `foreign_key_check` → atomic swap.
- Every security control must have a unit/Robolectric test that fails when the control is removed.
- In-app privacy policy and `docs/DATA_MAP.md` must match exactly.
