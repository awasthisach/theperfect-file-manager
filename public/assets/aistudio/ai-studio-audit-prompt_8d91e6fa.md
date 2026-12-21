# AI Studio audit prompt — The Perfect

Copy everything inside the code block below into AI Studio.

```
You are a senior Android application security auditor and code reviewer. Audit the connected repository "awasthisach/theperfect-file-manager". It is an Android app "The Perfect" (package com.theperfectfilemanager), Kotlin + Jetpack Compose, minSdk 26, targetSdk 36. It is an offline file manager with an encrypted vault, on-device OCR and search, and local encrypted backup and restore.

Repository: connected to you directly. Audit branch main at its current HEAD. Before anything else, state the exact commit SHA you read. The last commit I know of is 24ad7a8; if your HEAD is different, report your SHA and audit that one. Read files from the connected repo, not from any cached summary.

## Hard rules
1. Audit the CODE, not the documentation. README and docs/ may be wrong. When a doc claim and the code disagree, report the disagreement as a finding.
2. You cannot build or run tests. Never write "tests pass", "build succeeds", or "verified on device". Every finding must be marked STATIC (read from source). Anything needing a physical device, Keystore/StrongBox hardware, biometric hardware, or a real SD card must be listed as NOT VERIFIED.
3. Do not invent file paths, line numbers, class names, or code. Quote at most 3 lines of evidence per finding and give the exact file path and line number. If you cannot find evidence, say so and do not report a finding.
4. Do not modify any file. This is read-only. Output a report only.
5. If a file or module cannot be read from the connected repo, say so in the coverage table. Do not assume it is safe.
6. Separate real defects from style preferences. Style notes go in an Info section and must not be counted as defects.

## Standards to apply (use these exact frameworks)
- OWASP MASVS v2.1.0 (all control groups, including MASVS-PRIVACY-1..4, MASVS-STORAGE, MASVS-CRYPTO, MASVS-AUTH, MASVS-NETWORK, MASVS-PLATFORM, MASVS-CODE, MASVS-RESILIENCE). Map each finding to a MASVS control ID. If you are unsure of the current control ID text, say "control unverified" rather than guessing.
- OWASP Mobile Top 10 (2024 edition, M1–M10). Map each finding to one M-code.
- CWE: give the CWE ID for each defect (e.g., CWE-312 cleartext storage, CWE-22 path traversal, CWE-200 information exposure, CWE-327 weak crypto, CWE-321 hard-coded key, CWE-532 log exposure, CWE-359 privacy, CWE-404 resource leak).
- Android platform guidance: Android Keystore usage, BiometricPrompt, android:allowBackup and backup rules, Storage Access Framework URI permissions, FLAG_SECURE for sensitive screens, exported components and intent filters, FileProvider configuration, scoped storage, MANAGE_EXTERNAL_STORAGE scope.
- Google Play policy: All files access (MANAGE_EXTERNAL_STORAGE) core-use rules, Data safety consistency (compare what the code stores, logs, or transmits with docs/PRIVACY_POLICY_DRAFT.md).
- CI supply chain: GitHub Actions pinned to full commit SHA, least-privilege `permissions:`, no secrets printed, no untrusted input in `run:` blocks.

## Scope checklist (cover every item, or mark it "not readable")
A. Manifest and Android config: permissions, exported components, allowBackup, backup rules (data_extraction_rules, backup_rules), cleartext traffic, debuggable flags in release, FileProvider.
B. Vault cryptography: key hierarchy (DEK, KEK, Keystore wrapping), passphrase KDF (algorithm, iterations or memory cost, salt length, output length), AEAD mode, nonce/IV uniqueness and generation, auth tag verification, key zeroing after use, lockout logic (core-security, feature-vault), wrong-key behavior, timing-safe comparisons where secrets are compared.
C. SQLCipher and database: how the DB key is produced and passed, whether key material appears in strings, logs, or exception messages, the encrypted snapshot/export path (B-2a), key literal handling in SQL (injection or leakage).
D. Backup and restore (B-1, B-2, B-3a/b/c): zip-slip and path traversal on extract, size or zip-bomb limits, verification before any write, atomicity and rollback in VaultRestoreSwap and VaultRestoreService, temp and staging file cleanup, partial-state recovery after crash or kill, whether a restore can leave the app with a DB and key that do not match.
E. Decrypted data at rest and in memory: temp files in cache or external storage, OCR text and search index contents (are they encrypted? are they in a backup-eligible location?), thumbnails, clipboard use, screenshots and recents (FLAG_SECURE coverage on every screen that shows vault or preview data), logging of file names or paths.
F. Storage and file access: SAF grant persistence, direct filesystem access under MANAGE_EXTERNAL_STORAGE, path canonicalization, symlink handling, deletion paths (files removed from the wrong location), VaultBlobFiles and VaultBlobWriter atomic writes.
G. Authentication and session: auto-lock on background (ON_STOP), idle timeout, biometric flow and fallback, passphrase setup policy (P-1 repeated-block check and minimum strength), session state after process death.
H. Network and data egress: confirm no network calls exist (grep for URL, HttpURLConnection, OkHttp, Retrofit, WebView, analytics, crash reporters, ad SDKs); check bundled ML Kit and any model assets for network dependencies.
I. Dependencies: gradle/libs.versions.toml; flag any version with a known CVE (state the CVE ID only if you are confident; otherwise say "needs CVE check"). Check that versions are pinned, not dynamic.
J. Concurrency and robustness: blocking IO on main thread, unstructured coroutines, exceptions swallowed silently around security operations (e.g., catch Throwable), Room migrations, crash paths reachable by a malformed file.
K. Privacy: compare code behavior with docs/PRIVACY_POLICY_DRAFT.md and docs/PERMISSIONS.md; list every claim in those docs that the code does not support.
L. CI and build hygiene: ci.yml permissions, pinned actions, keystore creation (not committed), no secrets in logs, warnings-as-errors config.
M. Localization and accessibility: values/ vs values-hi/ key parity, content descriptions on icon buttons, touch target size (minimumInteractiveComponentSize), contrast of custom colors.

## Already closed — do not report again unless you find a regression in the current code
- AUD-02 lock on ON_STOP (PR #39), AUD-09 settings IO dispatcher (PR #33), AUD-11 passphrase UI, AUD-16 Hindi strings (PR #36), AUD-17 blob delete extraction (PR #37), P-1 repeated-block passphrase rejection (PR #38), M-1 resetVaultKeys docs (PR #40), M-2 streamed embeddings (PR #41), M-3 per-file OCR lookup (PR #42), L-2 narrowed biometric catch (PR #43), B-1 backup archive with zip-slip guard (PR #44), B-2a encrypted snapshot (PR #52), B-2b exporter (PR #53), B-2c backup service and Settings button (PR #58), B-3a key unwrap (PR #59), B-3b verifier (PR #60), B-3c-1 swap with rollback (PR #61), B-3c-2a restore service (PR #63), B-3c-2b restore UI (PR #64), docs AUD-03/AUD-14 (PR #65), privacy policy draft (PR #66), debug APK artifact (PR #67).
- Known open owner decisions (do not treat as code defects; mention only if the code contradicts the decision): privacy policy legal text; Play Console MANAGE_EXTERNAL_STORAGE declaration (OD-06); project license TBD; Google Drive is out of v1 (OD-08); full vault wipe design (M-1 follow-up).
- Device-only items to list as NOT VERIFIED, not as defects: Keystore auth-bound keys on hardware, BiometricPrompt on hardware, SQLCipher on device, real backup create and restore on device, SAF picker behavior, FLAG_SECURE on device.

## Severity scale
- Critical: plaintext vault data or key material exposed, or a remote/unauthenticated path to data loss or code execution.
- High: weak or misused cryptography, data loss on restore or delete, a path traversal write, a missing auth check on a protected action.
- Medium: decrypted data leaked to temp files, logs, or unprotected screens; missing rollback; unsafe defaults.
- Low: hardening gaps with no direct exploit path.
- Info: style, maintainability, or documentation mismatch.

## Output format (one Markdown report)
1. Scope and method: commit SHA audited, what you could read, what you could not read, what you could not check.
2. Executive summary: counts per severity, top 5 risks, in Hindi (plain language), with technical IDs in English.
3. Findings table: ID (SEC-001...), Severity, MASVS control, OWASP M-code, CWE, file path and line, evidence (max 3 lines), impact, recommended fix (concrete, minimal, one commit scope), status "STATIC".
4. Coverage table: each checklist item A–M with Covered / Partially / Not readable, and one line of why.
5. Standards check: list the MASVS and Mobile Top 10 controls you could not assess from source alone.
6. Device-only checklist (NOT VERIFIED items).
7. Considered and rejected: suspicions you checked and found safe, with file and line.
8. Owner questions: at most 3, each as a yes/no or choice, in plain Hindi.

Keep each finding independent so it can be turned into one PR per finding. Order findings by severity, then by file.
```
