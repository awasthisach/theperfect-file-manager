# Physical Android Device Testing Checklist (Phase P6)

**Repository:** `awasthisach/theperfect-file-manager`
**Application ID:** `com.theperfectfilemanager` (`minSdk = 26`)
**Baseline reference:** `main` at `c7daa28` (post-PR #111, 2026-12-26; Android CI `51896656775`, CodeQL `51896656792`)
**Status:** **NOT VERIFIED** — emulator runs (`API 34 x86_64`) do **not** satisfy physical-device gates.

> **Evidence rule:** For every row executed on real hardware, record:
> - **Device model & Android OS version** (API level, patch level, StrongBox availability)
> - **Build commit SHA** (exact APK tested; note ephemeral CI debug signing vs production key)
> - **Expected vs actual result**
> - **Sanitized evidence** (log/screenshot without passphrases, keys, raw paths, or personal documents)
> - **Final status:** `PASS`, `FAIL`, or `NOT VERIFIED`

## Test environment header (fill per run)

| Field | Value |
|---|---|
| Device model / OEM | `TBD` |
| Android OS / API / Security patch | `TBD` |
| Hardware keystore level (`KeyInfo`) | `TBD` (Software / TEE / StrongBox) |
| Removable SD card present? | `TBD` |
| Build commit SHA / APK SHA-256 | `TBD` |
| Tester / Date | `TBD` |

## Hardware & platform verification matrix

| ID | Area | Test steps | Expected result | Emulator status | Physical device status | Actual / Evidence |
|---|---|---|---|---|---|---|
| DEV-01 | Keystore | Initialize Vault on physical device; inspect `KeyInfo.getSecurityLevel()` (no key export). | Auth-bound AES key backed by TEE or StrongBox on supported hardware. | NOT VERIFIED | **NOT VERIFIED** | — |
| DEV-02 | Keystore invalidation | Enroll/remove a fingerprint or change lock screen credential; reopen Vault. | Keystore invalidation caught cleanly (`KeystoreInvalidated`), recovery passphrase prompt works without crash. | NOT VERIFIED | **NOT VERIFIED** | — |
| DEV-03 | BiometricPrompt | Unlock Vault via biometric, cancel prompt, fail 5+ times, and test device-credential fallback. | Auth succeeds/fails cleanly; hardware lockout maps to `HardwareBiometricLockout`; no secret leaks. | NOT VERIFIED | **NOT VERIFIED** | — |
| DEV-04 | SQLCipher at-rest | Add files + Latin/Devanagari OCR text; inspect DB file header & bytes off-device (debuggable test build only) and attempt wrong key. | Non-plaintext SQLite header, no sentinel text in raw bytes, wrong key rejected without leaking key hex. | EMULATOR-PASS (`VaultSnapshotRoundTripTest`, `5/5` emulator suite, CI `51836625807`) | **NOT VERIFIED** | — |
| DEV-05 | Vault lock & preview | Open decrypted preview, tap Home / recents (`ON_STOP`), switch tabs mid-decrypt, rapidly lock/unlock. | Preview cleared immediately; stale async preview never appears after lock or tab switch. | Unit-tested (PR #104) | **NOT VERIFIED** | — |
| DEV-06 | `FLAG_SECURE` | On Vault unlock, passphrase entry, lockout, and preview screens, attempt screenshot, screen recording, and inspect Recents thumbnail. | Screenshots/recording blocked and Recents hides Vault contents. | NOT VERIFIED | **NOT VERIFIED** | — |
| DEV-07 | Lockout persistence | Trigger 5 wrong passphrases, force-stop app, reopen. Note residual `SEC-A` (clearing app data resets file-based lockout). | Lockout persists across restart/force-stop; residual clear-data limitation acknowledged (`OD-05`). | Unit-tested | **NOT VERIFIED** | — |
| DEV-08 | Backup & restore | Export encrypted backup to SAF destination; restore on clean Vault; tamper with snapshot/envelope/blob; test wrong passphrase. | Valid backup restores cleanly; any tampered/wrong-passphrase backup is rejected before swap. | Unit-tested (PRs #80/#87/#88/#92/#96) | **NOT VERIFIED** | — |
| DEV-09 | Restore crash / power-loss | Interrupt restore mid-staging and mid-swap (process kill); reopen app. | Either full old Vault, full new Vault, or fail-closed recovery state — never a half-restored unlocked Vault. | Unit crash-injection tested | **NOT VERIFIED** | — |
| DEV-10 | SAF & persisted grants | Pick folder via DocumentsUI; reboot device; move/delete folder externally; revoke access; test offline provider. | Valid grants survive reboot; revoked/missing folders surface clear error without wiping other grants. | Unit-tested (PRs #75/#76) | **NOT VERIFIED** | — |
| DEV-11 | Storage & SD card | Test API 26–29 SAF browsing and API 30+ `MANAGE_EXTERNAL_STORAGE` grant/deny/revoke + return from Settings + removable SD unmount/remount. | SAF folder browsing remains available; search indexing only runs with All-Files Access; revocation clears visible results and blocks new searches while persisted index metadata remains; SD unmount handled without crash. | NOT VERIFIED | **NOT VERIFIED** | — |
| DEV-12 | OCR (Latin & Devanagari) | Run OCR on clean Hindi, mixed Hindi-English, low-res, blurred, rotated, multi-page scanned PDF, empty/corrupt files, and large image; cancel mid-run. | Record recognition quality, failure rate, latency, and peak memory; cancellation never sticks busy flag. | EMULATOR-PASS (3 static fixtures, `MlKitDeviceOcrTest`) | **NOT VERIFIED** | — |
| DEV-13 | Search & indexing | Index large library; rapidly change queries; add excluded folder; trigger one-click delete-index; pause/resume under low battery/thermal state. | Only current query results shown; excluded/deleted items vanish immediately; thermal/battery pause works. | Unit-tested (PRs #85/#86/#98) | **NOT VERIFIED** | — |
| DEV-14 | Privacy & network capture | Capture device traffic during launch, browsing, Vault unlock, OCR, backup/restore; inspect Android backup/device-transfer behavior and logcat. | Zero outbound app traffic; no filenames/paths/secrets in first-party logs; `allowBackup=false` verified under OS tools. | Static & `aapt2` CI-PASS | **NOT VERIFIED** | — |
| DEV-15 | Accessibility & UI | Test TalkBack labels, keyboard/focus order, touch targets, long filenames, Hindi/English overflow, font scaling (`1.3x`–`2.0x`), rotation, and small/large screens. | Readable, navigable, and crash-free across locales and display scales. | `AppLaunchSmokeTest` only | **NOT VERIFIED** | — |
| DEV-16 | Full Vault wipe | Unlock Vault, confirm **Delete entire Vault**, verify DB + `-wal`/`-shm`/`-journal`, blobs, backup/restore staging, restore rollback/journal/temp files, key envelope, lockout state and Keystore KEK are removed; verify exported backups are untouched. Repeat while backup/restore is active; terminate process during deletion and restart. | Wipe waits for active work, blocks unlock, durably records intent, retries before restore recovery after interruption, and ends Uninitialized only after verified deletion; no forensic flash-erase claim. | JVM/CI PASS (PR #111 wipe and recovery regression tests; emulator smoke is not a physical wipe test) | **NOT VERIFIED** | — |

## Release-blocking reminder (not certified yet)

Even after all rows above are completed, public release/sharing still requires:
- Human/legal closure of `OD-07` / `LEG-01` (`LICENSE` and binary-only Google SDK terms)
- `OD-21` / `LEG-02` Google Play `MANAGE_EXTERNAL_STORAGE` declaration
- `OD-22` / `LEG-03` Privacy Policy `[DATE]`, `[DEVELOPER NAME]`, contact details, and public URL
- `OD-12` / `D-03` Semantic Search wording and `S-3` / `D-04` embedding model license
- Verify physical behavior for `SEC-A`, `SEC-K`, and `SEC-L` (SEC-K/SEC-L code and CI are closed; hardware/provider behavior remains unverified); keep any future Drive phase deferred pending fresh scope/security review (`OD-09`); confirm `CODEQL-1` closure in GitHub Security UI (`CI-08`)
- Owner-controlled production signing key, GitHub Release artifact, signature verification, and SHA-256 provenance
