# Technical Assessments — Argon2id (`SEC-B`) & Compose BOM (`I-03`)

**Date:** 2026-12-25
**Baseline:** `main` at `bac079f`
**Purpose:** Evidence-based engineering assessments for deferred upgrades that must **not** be applied opportunistically without dedicated testing and compatibility gates.

---

## 1. `SEC-B` — Vault Passphrase KDF: PBKDF2-HMAC-SHA256 → Argon2id Assessment

### Current state
- Implementation: `PassphraseKeyWrapper` (`core-security/src/main/java/com/theperfect/core/security/PassphrasePolicy.kt`) uses `PBKDF2WithHmacSHA256` with `DEFAULT_ITERATIONS = 600_000` and strict bounds `MIN_ITERATIONS_FLOOR = 600_000`, `MAX_ITERATIONS_CEILING = 1_200_000` (`CORESEC-001`).
- Trade-off: meets the documented portable JCA PBKDF2 work-factor baseline with zero extra native dependencies, but PBKDF2 is **not memory-hard** against GPU/ASIC offline cracking of exported backups or captured key envelopes.

### Recommended migration architecture (separate PR + device benchmarking)
1. **Do not break existing vaults or backups.** Keep reading `kdf=PBKDF2WithHmacSHA256` envelopes indefinitely via a versioned envelope field (e.g., `kdf_version=1` for PBKDF2, `kdf_version=2` for Argon2id).
2. **Candidate mobile parameters (benchmark on low-end Android hardware before fixing):**
   - Start with OWASP-aligned / mobile-tuned Argon2id parameters (`m=32 MiB–64 MiB`, `t=1–3`, `p=1–2`) targeting ~150–300 ms unlock time off the UI thread while avoiding OOM on constrained devices (`minSdk = 26`).
3. **Dependency choice & license check (`OD-07`):**
   - Pure-Java or native Argon2id libraries (e.g., BouncyCastle `Argon2BytesGenerator` vs. `argon2-jvm` / native `libargon2`) must undergo license review (`OD-07`), R8 shrinking verification, and CycloneDX `releaseRuntimeClasspath` SBOM tracking (`I-05`).
4. **Re-wrap strategy:**
   - Migrate existing local envelopes opportunistically **only after** a successful passphrase unlock (atomic `fd.sync()` replace via `AtomicFileMove`, keeping backup export/restore compatibility tested against both v1 and v2 envelopes).
5. **Mandatory verification gate:**
   - Round-trip golden vector tests (v1 PBKDF2 legacy restore + v2 Argon2id new backup), parameter-ceiling DoS rejection tests (mirroring `CORESEC-001`), and physical Android device timing/memory measurements.

**Decision:** Keep `SEC-B` tracked as a separately scoped future enhancement; do **not** alter `PassphrasePolicy` or backup format v1 inside bug-fix PRs.

---

## 2. `I-03` — Compose BOM Upgrade Assessment (`2024.09.00` → `2026.12.00`)

### Current state
- `gradle/libs.versions.toml` pins `composeBom = "2024.09.00"`, `kotlin = "2.4.21"`, `agp = "9.1.1"`, `compileSdk { version = release(37) }`, `targetSdk = 36`, `minSdk = 26`.

### Verified upstream state (December 2026)
- Latest official stable Compose BOM on Google Maven / Android Developers is **`androidx.compose:compose-bom:2026.12.00`** (Dec 2, 2026), bundling core Compose `1.13.1` and Material 3 `1.5.0`.
- Upstream Compose November '26 (`2026.11.01`) release notes state that it requires **Kotlin 2.2+** (already satisfied by `2.4.21`) and **`compileSdk 37.1`** (this repo currently uses `compileSdk { version = release(37) }`).
- Material 2 (`androidx.compose.material:material`) is officially deprecated in favor of Material 3.

### Risk & recommended upgrade plan
- Jumping 27 months in a single BOM bump (`2024.09.00` → `2026.12.00`) carries Material 3 API/behavior changes, potential `compileSdk 37.1` requirement, and visual/TalkBack/layout differences that **cannot** be safely verified from a headless container without full emulator screenshot/device QA.
- **Recommended staged PR (when a developer with emulator/device UI verification is available):**
  1. Confirm `compileSdk` compatibility (`37` vs `37.1`) in Android Studio / CI.
  2. Update `composeBom` in a dedicated PR (and check paired `activity-compose` / `lifecycle-runtime-ktx` / `navigation-compose` releases).
  3. Run full `testDebugUnitTest`, `lintDebug`, `lintRelease`, `assembleRelease`, `connectedDebugAndroidTest`, and manual physical-device visual + TalkBack + Hindi/English font-scaling verification.

**Decision:** Keep `composeBom` pinned at `2024.09.00` on `main` until that dedicated UI/SDK-verified upgrade PR runs.
