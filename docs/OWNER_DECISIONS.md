# Owner Decisions — The Perfect

> Delegated defaults and final owner decisions for Phase 1 and later phases (owner may override any item later).
> Legal, licensing, public-distribution, and personal-device facts must never be invented. On 2026-12-26 the owner delegated routine v1 engineering scope decisions to the assistant; this delegation does not grant legal approval, authorize public distribution, or certify physical-device results.

---

## Decided / Active Decisions

| ID | Topic | Decision | Effective Phase |
|---|---|---|---|
| **OD-01** | Platform Verification | Verified build toolchain, SDK support, and dependency licenses in `docs/PLATFORM_VERIFICATION.md`. No external third-party platform SDK exists in this clean-slate rebuild (previously the Phase 0 working name was "Trims", now finalized as "The Perfect"). | Phase 1 (`SANDBOX-VERIFIED`) |
| **OD-02** | Dependency Injection | Manual composition root via a single `AppGraph` class (`app/src/main/java/com/theperfectfilemanager/AppGraph.kt`). **No Hilt.** | Phase 1+ |
| **OD-03** | Product Name & Package (FINAL) | Product name: **`The Perfect`**. `:app` `applicationId` and `namespace`: **`com.theperfectfilemanager`**. All 13 library modules: **`com.theperfect.*`**. Previously provisional names (`com.theperfect.app`, template `com.example`, Phase 0 working `com.trims`) and legacy packages are removed from code and Gradle scripts. | Phase 1+ |
| **OD-04** | Storage Scope | **AMENDED FOR PERSONAL USE BY `S-2` (2026-12-06).** Original baseline was Storage Access Framework (SAF) and MediaStore only without `MANAGE_EXTERNAL_STORAGE`. For public distribution / Google Play publishing, `OD-04` and `OD-21` remain the mandatory policy gate. | Phase 3 (amended by `S-2`) |
| **OD-06** | Foreign Keys & Migrations | Enforce `PRAGMA foreign_keys = ON` in Room on every connection and test every schema migration. | Phase 1+ |
| **OD-08** | Secrets | Zero secrets in the repository. Secret rotation policy is deferred and does not block Phase 1. | All phases |
| **OD-10** | Retention & Deletion | Proposal written in `docs/RETENTION_AND_DELETION_PROPOSAL.md` only. **Not decided**; deferred to Phase 5 and Phase 6. | Deferred (P5–P6) |
| **OD-12** | Product Claims Discipline | Do **NOT** claim AI or neural search, multi-cloud, scheduled cloud backup, full OCR body search, or on-demand delivery. Describe the app strictly by what is implemented and verified. *(**PENDING OWNER REVISION** per `OWNER_DECISIONS_ADDENDUM_2026-12-06.md`: wording must be approved by owner before UI says "semantic search".)* | All phases |
| **OD-13** | Cloud Providers | Google Drive only (zero stubs for Dropbox/OneDrive/S3/others). | Phase 6 |
| **OD-14** | Scheduled Cloud Backup | **Disabled.** Do not wire background scheduled cloud backup. | Phase 4 / 6 |
| **OD-15** | Embedding Worker / Cloudflare | **Not included.** Do not add embedding workers, workflows, or Cloudflare configuration. *(**PENDING OWNER REVISION** per `OWNER_DECISIONS_ADDENDUM_2026-12-06.md`; stays in force for v1.)* | Never (v1) |
| **OD-16** | Minimum Android SDK | **`minSdk = 26`** (Android 8.0) across all 14 modules. | Phase 1+ |
| **OD-17** | Performance Thresholds | Deferred to Phase 8 (real-device measurements only). | Deferred (P8) |
| **OD-18** | Documentation Language | English for all source code and technical documentation; Devanagari Hindi for owner chat responses. | All phases |
| **OD-19** | On-Device OCR Engine (distinct from `OD-07` License) | On-device ML Kit Text Recognition supporting **Latin and Devanagari**, with honest readiness states only (no hardcoded confidence or fake readiness). | Phase 5 / S2 |
| **OD-20** | Distribution (Personal Use Only) | **OWNER DECIDED (2026-12-06):** The Perfect is for the owner's personal use only. Not shared with anyone; no public store publishing (revisit before sending even one APK to one person). See `docs/OWNER_DECISIONS_ADDENDUM_2026-12-06.md`. | All phases |
| **OD-21** | Google Play Declaration (`OD-11`, `MANAGE_EXTERNAL_STORAGE`) | **DEFERRED while personal use only (`OD-20`).** Owner submits before any Play publishing or distribution. | Deferred |
| **OD-22** | Privacy Policy Contact & Distribution | **DEFERRED while personal use only (`OD-20`).** Owner provides email/URL before any sharing. | Deferred |
| **S-1** | On-Device Semantic Search v1 (Phone + SD Card) | **OWNER APPROVED (2026-12-06, "हां").** Build on-device semantic search for internal storage and mounted SD cards; vault contents excluded in v1. See `docs/SEMANTIC_SEARCH_V2_PLAN.md`. | Phase S0–S5 |
| **S-2** | `MANAGE_EXTERNAL_STORAGE` for Personal Use | **OWNER APPROVED EXCEPTION to `OD-04` for personal use (2026-12-06).** Applies only under `OD-20` (personal use). Public distribution / Play Store declaration remains gated behind `OD-21`; SAF fallback is retained. | Phase S1+ (personal use) |
| **S-3** | On-Device Embedding Model | **OWNER APPROVED use (2026-12-06).** License text **`NOT VERIFIED`**; human license check & legal sign-off required before S3 ships / before any sharing. | Phase S3 |
| **S-4** | Cloud Search Plugin Direction | **OWNER DIRECTION.** Cloud search (Google Drive, others) later via reserved `CloudIndexProvider` SPI, disabled and not implemented in v1. | Phase S6 (not started) |
| **S-5** | No Cloud Embedding Worker in v1 | Consistent with `OD-15`; zero cloud embedding workers in v1. | Phase S0–S5 |

---

## PENDING / STOP — Requires Human Owner / Legal Reviewer (Do Not Decide Autonomously)

| ID | Topic | Status | Blocker Scope |
|---|---|---|---|
| **OD-05** | Vault Auth, Lockout & Recovery (compromised process in scope, auth-bound Keystore key, passphrase option, persisted lockout, no sole PIN; see `docs/VAULT_RECOVERY_POLICY.md`) | **OWNER-DELEGATED INDUSTRY-STANDARD DEFAULTS APPROVED (2026-12-22)** | Implemented in Phase 2 (`:core-security`, `:feature-vault`); real Android Keystore TEE/StrongBox execution remains `NOT VERIFIED` until device test |
| **OD-07** | Repository `LICENSE` & Legal Review (Proprietary / Apache-2.0 / MIT / GPL; copyleft policy) + **28 binary-only Google SDK entries** *(strictly License/Legal — never OCR)* | **TBD / `PENDING-HUMAN-LEGAL` (STOP — UNAPPROVED)** | Required before any sharing; do not add `LICENSE` or approve SDK entries autonomously |
| **OD-12 / OD-15** | Revision wording for AI/neural search product claims (`OD-12`) & embedding worker (`OD-15`) | **PENDING OWNER REVISION** | Do not rewrite claims wording or display "semantic search" in UI until owner approves new text |
| **S-3 License** | On-device model license verification & legal sign-off | **NOT VERIFIED / HUMAN-ONLY** | Required before S3 ships in any build and before any sharing |
| **OD-PRIV / OD-22** | Privacy Policy Contact & Distribution: support email (`TBD`), public Privacy Policy URL (`TBD`), and distribution channel | **DEFERRED (`OD-20` personal use only) / TBD** | Owner must provide real values before any sharing |
| **OD-11 / OD-21** | Google Play Declaration & Approval | **DEFERRED (`OD-20` personal use only) / TBD (STOP)** | Human owner only; required before any Play publishing or distribution |
| **OD-META** | Root `metadata.json` (`MAJOR_CAPABILITY_SERVER_SIDE_GEMINI_API`): keep unchanged as-is inside AI Studio (ignored by Android OS, Gradle, and APK; zero Gemini SDK/API calls exist in Android code). Owner to decide later whether to keep or remove `metadata.json` in standalone GitHub repo. | **KEEP AS-IS IN AI STUDIO / PENDING FINAL OWNER DECISION** | Do not modify or delete `metadata.json` inside AI Studio |
| **STOP-SEC** | Any secret, token, key, or credential needed or discovered | **STOP** | Never commit or invent credentials; ask owner immediately |
| **STOP-PERM** | Any unapproved broad permission outside `OD-04` / personal-use `S-2` | **STOP** | Do not add unapproved permissions; `OD-21` Play declaration required before any publishing |

---

## Assistant defaults (not owner-approved)

| ID | Topic | Assistant Default / Technical Note | Status |
|---|---|---|---|
| **OD-05** | Vault KDF | `PBKDF2WithHmacSHA256`, `DEFAULT_ITERATIONS = 600,000`, `MIN_ITERATIONS_FLOOR = 600,000`. This is the implemented portable JCA KDF and meets the documented PBKDF2 work-factor baseline; it is **not memory-hard**. Any Argon2id migration requires versioned envelope support, backward-compatible unlock/migration tests, and Android performance/memory testing. | **IMPLEMENTED; MIGRATION DEFERRED** |
| **OD-05** | Known Lockout Limitation | Assistant default implementation note: lockout counter is file-based (`FileLockoutStateStore`); clearing app data resets it. | **DOCUMENTED LIMITATION** |
| **OD-09** | Google Drive Scope | No Google Drive integration in v1; any future Drive phase requires a fresh scope/security review. | **DEFERRED — NO V1 IMPLEMENTATION** |


## Delegated v1 engineering defaults (2026-12-26)

The owner explicitly delegated routine project decisions and execution. The following defaults are adopted for v1 engineering scope; they do not replace human/legal approval where required:

| Topic | Delegated decision | Boundary |
|---|---|---|
| Distribution | Retain the existing **personal-use-only** scope (`OD-20`). | No sharing or Play release until all legal, policy, privacy, and signing gates are satisfied. |
| Google Drive | Exclude `core-drive` integration from v1; keep the current skeleton isolated. | Any future Drive work is a separate phase and must not be started implicitly. |
| Semantic search claims | Do not present semantic search as a generally available, verified v1 capability. Use accurate descriptions of implemented filename/metadata/OCR search and honest readiness states. | Existing S-1 direction does not prove licensed model shipment, inference readiness, or device performance. |
| Embedding worker | No cloud embedding worker, Cloudflare workflow, or cloud indexing in v1 (`OD-15` / `S-5`). | No cloud service credentials or data transfer are authorized. |
| SEC-A lockout reset | Retain the documented file-based lockout reset-on-app-data-clear limitation for v1; do not silently claim tamper-proof lockout. | A Keystore-bound counter is a separate security enhancement and remains outside the current v1 scope. |
| SEC-K SAF scope | SAF v1 is browsing-only. Search indexing uses the existing filesystem-path indexer and is permitted only while All-Files Access is granted; SAF URI indexing is deferred. On permission revocation, clear visible results and block new searches, but do not claim the persisted encrypted index is erased. | PR #110 implements the permission gate and stale-result clearing; explicit index deletion or full Vault wipe removes the persisted index. |
| SEC-L vault wipe | Full Vault wipe is implemented as a user-confirmed, app-level deletion: durable/fsynced intent, restore/backup/session exclusion, database/sidecar/blob/staging/rollback cleanup, Keystore KEK invalidation, and startup retry after interruption. Exported backup files are not deleted. | PR #111 + CI/CodeQL verify repository behavior. Physical process-death/power-loss and hardware Keystore behavior remain `NOT VERIFIED`; never claim forensic flash sanitization. |
| Main review requirement | Keep `required_approving_review_count = 0` while this is a solo-maintained repository. | Required CI checks, thread resolution, non-fast-forward and deletion protections remain mandatory. Raise to 1 when an independent reviewer is available. |

`OD-07` / `LEG-01` remains **PENDING-HUMAN-LEGAL**: no repository license is selected and no binary-only Google SDK license is approved by this delegation. `OD-21` and `OD-22` remain deferred under personal-use-only scope; real developer identity, support contact, public privacy URL, and Play declaration must not be fabricated. Physical device checklist items remain `NOT VERIFIED` until performed on actual hardware.
