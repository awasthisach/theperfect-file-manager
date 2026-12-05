# Owner Decisions — The Perfect

> Delegated defaults and final owner decisions for Phase 1 and later phases (owner may override any item later).
> Items marked **PENDING / STOP** must never be decided by AI Studio; the human owner / legal reviewer must decide.

---

## Decided / Active Decisions

| ID | Topic | Decision | Effective Phase |
|---|---|---|---|
| **OD-01** | Platform Verification | Verified build toolchain, SDK support, and dependency licenses in `docs/PLATFORM_VERIFICATION.md`. No external third-party platform SDK exists in this clean-slate rebuild (previously the Phase 0 working name was "Trims", now finalized as "The Perfect"). | Phase 1 (`SANDBOX-VERIFIED`) |
| **OD-02** | Dependency Injection | Manual composition root via a single `AppGraph` class (`app/src/main/java/com/theperfectfilemanager/AppGraph.kt`). **No Hilt.** | Phase 1+ |
| **OD-03** | Product Name & Package (FINAL) | Product name: **`The Perfect`**. `:app` `applicationId` and `namespace`: **`com.theperfectfilemanager`**. All 13 library modules: **`com.theperfect.*`**. Previously provisional names (`com.theperfect.app`, template `com.example`, Phase 0 working `com.trims`) and legacy packages are removed from code and Gradle scripts. | Phase 1+ |
| **OD-04** | Storage Scope | **Storage Access Framework (SAF) and MediaStore only.** Do **NOT** use `MANAGE_EXTERNAL_STORAGE`. If any core feature appears to need all-files access, **STOP** and ask the owner. | Phase 3 |
| **OD-06** | Foreign Keys & Migrations | Enforce `PRAGMA foreign_keys = ON` in Room on every connection and test every schema migration. | Phase 1+ |
| **OD-08** | Secrets | Zero secrets in the repository. Secret rotation policy is deferred and does not block Phase 1. | All phases |
| **OD-10** | Retention & Deletion | Proposal written in `docs/RETENTION_AND_DELETION_PROPOSAL.md` only. **Not decided**; deferred to Phase 5 and Phase 6. | Deferred (P5–P6) |
| **OD-12** | Product Claims Discipline | Do **NOT** claim AI or neural search, multi-cloud, scheduled cloud backup, full OCR body search, or on-demand delivery. Describe the app strictly by what is implemented and verified. | All phases |
| **OD-13** | Cloud Providers | Google Drive only (zero stubs for Dropbox/OneDrive/S3/others). | Phase 6 |
| **OD-14** | Scheduled Cloud Backup | **Disabled.** Do not wire background scheduled cloud backup. | Phase 4 / 6 |
| **OD-15** | Embedding Worker / Cloudflare | **Not included.** Do not add embedding workers, workflows, or Cloudflare configuration. | Never |
| **OD-16** | Minimum Android SDK | **`minSdk = 26`** (Android 8.0) across all 14 modules. | Phase 1+ |
| **OD-17** | Performance Thresholds | Deferred to Phase 8 (real-device measurements only). | Deferred (P8) |
| **OD-18** | Documentation Language | English for all source code and technical documentation; Devanagari Hindi for owner chat responses. | All phases |
| **OD-19** | On-Device OCR Engine (distinct from `OD-07` License) | On-device ML Kit Text Recognition supporting **Latin and Devanagari**, with honest readiness states only (no hardcoded confidence or fake readiness). | Phase 5 |

---

## PENDING / STOP — Requires Human Owner / Legal Reviewer (Do Not Decide Autonomously)

| ID | Topic | Status | Blocker Scope |
|---|---|---|---|
| **OD-05** | Vault Auth, Lockout & Recovery (compromised process in scope, auth-bound Keystore key, passphrase option, persisted lockout, no sole PIN; see `docs/VAULT_RECOVERY_POLICY.md`) | **DELEGATED DEFAULT — PENDING WRITTEN OWNER CONFIRMATION (PHASE 2 BLOCKER)** | Do NOT start Phase 2 until owner confirms `OD-05` in writing |
| **OD-07** | Repository `LICENSE` & Legal Review (Proprietary / Apache-2.0 / MIT / GPL; copyleft policy) + **28 binary-only Google SDK entries** *(strictly License/Legal — never OCR)* | **TBD / `PENDING-HUMAN-LEGAL` (STOP — UNAPPROVED)** | Human owner & legal reviewer must decide; do not add `LICENSE` or approve SDK entries autonomously |
| **OD-09** | Google Drive Scope (Phase 6): `drive.appdata` vs `drive.file` | **PROVISIONAL DEFAULT (`drive.appdata`) — PENDING WRITTEN OWNER CONFIRMATION (NOT APPROVED)** | Owner must confirm `drive.appdata` or `drive.file` in writing before Phase 2 / Phase 6 |
| **OD-PRIV** | Privacy Policy Contact & Distribution: support email (`TBD`), public Privacy Policy URL (`TBD`), and distribution channel | **TBD / PENDING** | Owner must provide real values; keep placeholder `TBD` only |
| **OD-11** | Google Play Declaration & Approval | **TBD / PENDING (STOP — UNAPPROVED)** | Human owner only; builder must not fill or approve |
| **OD-META** | Root `metadata.json` (`MAJOR_CAPABILITY_SERVER_SIDE_GEMINI_API`): keep unchanged as-is inside AI Studio (ignored by Android OS, Gradle, and APK; zero Gemini SDK/API calls exist in Android code). Owner to decide later whether to keep or remove `metadata.json` in standalone GitHub repo. | **KEEP AS-IS IN AI STUDIO / PENDING FINAL OWNER DECISION** | Do not modify or delete `metadata.json` inside AI Studio |
| **STOP-SEC** | Any secret, token, key, or credential needed or discovered | **STOP** | Never commit or invent credentials; ask owner immediately |
| **STOP-PERM** | Any need for `MANAGE_EXTERNAL_STORAGE` or broad storage permission | **STOP** | Prohibited unless owner explicitly overrides `OD-04` |
