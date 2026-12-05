# ADR-0001: Multi-Module Architecture, Manual DI & AI Studio Sandbox Workflow

- **Status:** Accepted (Phase 0)
- **Date:** 2026-12-05

## Context

The previous repository (`awasthisach/The-Perfect`) failed audit (NO-SHIP) due to architectural drift, unused Hilt plugin configuration without a real DI graph, dynamic dependency versions, unused catalog aliases, and unverified claims. This clean-slate rebuild ("Trims", working name) must maintain strict module boundaries, reproducible dependency pinning, and evidence-backed phase gates.

Per owner instruction, development and local verification (Gradle build, Android Lint, JVM/Robolectric unit tests) run directly inside the **AI Studio Android sandbox**, and the owner will push the repository to GitHub later.

## Decision

1. **14-Module Clean Layering**
   - Application shell & composition root: `:app`
   - Core domain/data/platform modules: `:core-model`, `:core-data`, `:core-security`, `:core-storage`, `:core-backup`, `:core-search`, `:core-ocr`, `:core-drive`, `:core-testing`
   - Feature UI modules: `:feature-browser`, `:feature-vault`, `:feature-search`, `:feature-settings`
   - Strict acyclic dependency DAG enforced via Gradle module dependencies.

2. **Dependency Injection: Manual Composition Root Only**
   - Use explicit constructor injection wired in `:app` (manual composition root).
   - **No Hilt / Dagger / Koin** plugins or annotations, eliminating annotation-processor bloat and preventing empty/misconfigured DI graphs.

3. **Version Catalog Discipline**
   - Every dependency and plugin version in `gradle/libs.versions.toml` is strictly pinned (no `+`, no ranges, no snapshot/dynamic versions).
   - Zero unused aliases in `gradle/libs.versions.toml`. Dependencies for future phases (Room, SQLCipher, Biometric, OCR, OkHttp/Drive) are added strictly in the phase that introduces and tests them.

4. **Package Identity & AI Studio Platform Compatibility (`OD-03` Final)**
   - **`:app` `applicationId` and `namespace`:** Both are **`com.theperfectfilemanager`** (product name: **`The Perfect`**). Previously during Phase 0 / initial Phase 1, `:app` used the template namespace `com.example` and provisional `applicationId` values; all `:app` sources and tests have now been migrated to `app/src/*/java/com/theperfectfilemanager/` and verified to compile in the AI Studio sandbox.
   - **Library modules:** All 13 library modules (`:core-*`, `:feature-*`) use **`com.theperfect.*`** namespaces and source packages.
   - **Static Enforcement:** `VersionCatalogPolicyTest` statically verifies that zero legacy or template package prefixes remain in Kotlin sources or Gradle build scripts.
   - Preserve existing `signingConfigs` (`release`, `debugConfig`) in `app/build.gradle.kts` and `MAJOR_CAPABILITY_SERVER_SIDE_GEMINI_API` in `metadata.json` for AI Studio build/preview compatibility.
   - Use `gradle` inside AI Studio sandbox and `gradle/actions/setup-gradle` (pinned to Gradle `9.3.1`) in `.github/workflows/ci.yml` so GitHub Actions works immediately upon push.

5. **Security Baseline from Day Zero**
   - Set `android:allowBackup="false"` and explicit exclusion rules in `backup_rules.xml` and `data_extraction_rules.xml`, enforced by an automated Robolectric test that fails if backup is re-enabled.

## Consequences

- **Positive:** Fast builds, minimal APK footprint, clean dependency graph, zero speculative SDKs in `DATA_MAP.md`, and deterministic CI.
- **Trade-off:** Manual wiring in `:app` requires disciplined constructor design as features grow, and on-device hardware tests (StrongBox, real-device benchmarks) cannot run inside the AI Studio sandbox and remain `NOT VERIFIED` until Phase 8 on physical hardware.
