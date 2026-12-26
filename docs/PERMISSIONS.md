# Permissions Register — The Perfect

Every Android permission declared in `AndroidManifest.xml` must be listed here with a written justification and phase status. Broad storage permissions (`READ_EXTERNAL_STORAGE`, `WRITE_EXTERNAL_STORAGE`, `READ_MEDIA_IMAGES`, `READ_MEDIA_VIDEO`) are prohibited where zero-permission Android Photo Picker (`PickVisualMedia`) or Storage Access Framework (`OpenDocument` / `OpenDocumentTree`) suffice.

## Currently Declared Permissions

| Permission | Protection Level | Declared In Manifest? | Justification | Status |
|---|---|---|---|---|
| `android.permission.USE_BIOMETRIC` | Normal (install-time, API 28+) | Merged via `androidx.biometric:biometric:1.4.0` (`:app`) | Required for hardware-backed `BiometricPrompt` vault unlock (`OD-05`, Item U2). Strictly on-device; zero network calls. | REAL (Unit-tested via fakes; hardware runtime `NOT VERIFIED on device`) |
| `android.permission.USE_FINGERPRINT` | Normal (install-time, API 26–27 compat) | Merged via `androidx.biometric:biometric:1.4.0` (`:app`) | Backward-compatibility biometric permission for API 26–27 under `minSdk = 26` (`OD-16`, `OD-05`). Strictly on-device. | REAL (Unit-tested via fakes; hardware runtime `NOT VERIFIED on device`) |
| `android.permission.MANAGE_EXTERNAL_STORAGE` | Special App Access (All-Files Access) | Yes, `app/src/main/AndroidManifest.xml` | Optional and declinable on API 30+. When granted, used by `LocalDirectDirectoryBrowser` for direct folder browsing and by `AndroidStorageVolumeProvider` / the search indexer for filesystem-path indexing. When declined, SAF remains available for folder browsing only and search indexing is blocked; SAF URI indexing is not implemented in v1. If permission is revoked, visible search results are cleared and new searches are blocked, but persisted index metadata remains in the encrypted app-private database until explicit index deletion or full Vault wipe. Not used by vault encryption, backup, or restore paths. Declared as a personal-use exception to `OD-04` (`S-2`, `OD-20`). Play Console declaration is deferred until any distribution (`OD-21`). | REAL (declared); Play declaration `OWNER ACTION PENDING (OD-21)` |

Notes on the current manifest:
- The Phase 0 skeleton declared zero permissions (`ManifestSecurityPolicyTest`, `docs/PHASE_0_EVIDENCE.md`). The rows above are the permissions that are now in the merged build.
- `INTERNET` and `ACCESS_NETWORK_STATE` are **not** declared. Automated `aapt2` checks in `.github/workflows/ci.yml` (PR #91, `a03cebb`; `main` run `51693502917`) confirm both packaged `debug` and `release` APKs exclude `INTERNET` and `ACCESS_NETWORK_STATE`, and that `release` exports only `MainActivity` and `ProfileInstallReceiver` (protected by `android.permission.DUMP`). Runtime network behavior remains unverified on physical hardware. Backup and restore are local-only (see below).

## Backup and Restore File Access (AUD-14)

- Vault backup creation writes a `.vaultbackup` file through the Storage Access Framework (SAF) "create document" picker. The user chooses the destination.
- Vault backup restore reads a `.vaultbackup` file through the SAF "open document" picker. The user chooses the file.
- Neither flow needs a storage permission. Neither flow uses the network.
- Backups never leave the device by the app's own action. Any copy the user makes (for example, to another app or to cloud storage through the system share sheet) is the user's own action.
- Google Drive is **not in v1**. No cloud backup or sync exists in this build. `core-drive` is a skeleton and is not wired.

## Planned Permissions (Pending Owner Decisions & Future Phases)

| Permission | Target Phase | Protection Level | Justification | Owner Decision Dependency |
|---|---|---|---|---|
| `android.permission.INTERNET` | Future Drive phase (`core-drive`) | Normal (install-time) | Would be required **only** if the owner later approves optional Google Drive backup/sync. Not in v1. Not declared, so the app stays offline-only. | `OD-09` / `OD-13` (Drive is out of v1; scheduled backup disabled per `OD-14`) |
| `android.permission.ACCESS_NETWORK_STATE` | Future Drive phase (`core-drive`) | Normal (install-time) | Would check connectivity before any Drive upload. Not in v1. | `OD-09` / `OD-13` (Drive is out of v1; scheduled backup disabled per `OD-14`) |
| `android.permission.POST_NOTIFICATIONS` | Optional | Dangerous (runtime, API 33+) | Optional progress notification for long-running backup/OCR jobs; only declared if foreground work notifications are implemented. | — |

## Explicitly Prohibited Permissions
- `READ_EXTERNAL_STORAGE`, `WRITE_EXTERNAL_STORAGE`, `READ_MEDIA_IMAGES`, `READ_MEDIA_VIDEO`, `READ_MEDIA_AUDIO` (use Photo Picker / SAF instead).
- `ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION`, `ACCESS_BACKGROUND_LOCATION` (not needed by a file manager/vault).
- `QUERY_ALL_PACKAGES`, `REQUEST_INSTALL_PACKAGES`, `SYSTEM_ALERT_WINDOW` (not needed; Play Policy restricted).
- `INTERNET`, `ACCESS_NETWORK_STATE` while Drive is out of v1 (see above).

## Product Policy Defaults (AUD-03)

Assistant default, decided per industry standard and recorded here for review:
- The app is **free** and shows **no advertising**. The repository contains no ad SDK and no billing SDK as of this audit (checked for AdMob, `play-services-ads`, and billing references).
- Because there are no ads and no purchases, no advertising-ID permission (`com.google.android.gms.permission.AD_ID`) is needed and none is declared.
- Any future change to ads or paid features requires a new permissions review and a Play Data safety update before release.

Owner actions that this document does not decide: the privacy policy legal text (`OD-22`) and the Play Console `MANAGE_EXTERNAL_STORAGE` declaration (`OD-21` / `OD-11`).
