# Permissions Register — Trims (Working Name)

Every Android permission declared in `AndroidManifest.xml` must be listed here with a written justification and phase status. Broad storage permissions (`READ_EXTERNAL_STORAGE`, `WRITE_EXTERNAL_STORAGE`, `READ_MEDIA_IMAGES`, `READ_MEDIA_VIDEO`) are prohibited where zero-permission Android Photo Picker (`PickVisualMedia`) or Storage Access Framework (`OpenDocument` / `OpenDocumentTree`) suffice.

## Currently Declared Permissions (Phase 0)

| Permission | Protection Level | Declared In Manifest? | Justification | Status |
|---|---|---|---|---|
| *(None)* | N/A | No | Phase 0 skeleton declares zero permissions. | REAL (`ManifestSecurityPolicyTest`, `docs/PHASE_0_EVIDENCE.md`) |
| `android.permission.USE_BIOMETRIC` | Normal (install-time, API 28+) | Merged via `androidx.biometric:biometric:1.1.0` (`:app`) | Required for hardware-backed `BiometricPrompt` vault unlock (`OD-05`, Item U2). Strictly on-device; zero network calls. | REAL (Unit-tested via fakes; hardware runtime `NOT VERIFIED on device`) |
| `android.permission.USE_FINGERPRINT` | Normal (install-time, API 26–27 compat) | Merged via `androidx.biometric:biometric:1.1.0` (`:app`) | Backward-compatibility biometric permission for API 26–27 under `minSdk = 26` (`OD-16`, `OD-05`). Strictly on-device. | REAL (Unit-tested via fakes; hardware runtime `NOT VERIFIED on device`) |

---

## Planned Permissions (Pending Owner Decisions & Future Phases)

| Permission | Target Phase | Protection Level | Justification | Owner Decision Dependency |
|---|---|---|---|---|
| `android.permission.USE_BIOMETRIC` | Phase 2 (`core-security`) | Normal (install-time) | Required for `BiometricPrompt` hardware-backed vault unlock. | `OD-05` |
| `android.permission.INTERNET` | Phase 6 (`core-drive`) | Normal (install-time) | Required **only** if owner enables optional Google Drive backup/sync. Not declared in Phases 0–5 so the app remains strictly offline-only until Drive is implemented. | `OD-08` |
| `android.permission.ACCESS_NETWORK_STATE` | Phase 6 (`core-drive`) | Normal (install-time) | Check connectivity before starting/resuming Google Drive uploads. Only declared if Drive is enabled. | `OD-08` |
| `android.permission.POST_NOTIFICATIONS` | Phase 4/5/6 (optional) | Dangerous (runtime, API 33+) | Optional progress notification for long-running backup/OCR/Drive jobs; only declared if foreground work notifications are implemented. | — |
| `android.permission.MANAGE_EXTERNAL_STORAGE` | Phase 3 (`core-storage`) | Special App Access | **CURRENTLY DECLARED** in `app/src/main/AndroidManifest.xml` (personal-use build). Default design is zero-permission SAF + Photo Picker. Keeping or removing it before any Google Play upload is an open owner decision (`OD-06`); Play All-Files-Access review applies if kept. | `OD-06` |

## Explicitly Prohibited Permissions
- `READ_EXTERNAL_STORAGE`, `WRITE_EXTERNAL_STORAGE`, `READ_MEDIA_IMAGES`, `READ_MEDIA_VIDEO`, `READ_MEDIA_AUDIO` (use Photo Picker / SAF instead).
- `ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION`, `ACCESS_BACKGROUND_LOCATION` (not needed by a file manager/vault).
- `QUERY_ALL_PACKAGES`, `REQUEST_INSTALL_PACKAGES`, `SYSTEM_ALERT_WINDOW` (not needed; Play Policy restricted).
