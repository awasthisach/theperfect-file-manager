# ADR-0002: Phase 1 Encrypted Room + SQLCipher Data Layer & Migration Verification

- **Status:** Accepted (Phase 1)
- **Date:** 2026-12-05

## Context

Phase 1 requires a local encrypted persistence foundation (`core-data`, `core-model`) with:
- `minSdk = 26` (`OD-16`), package `com.theperfect.app` (`OD-03`), and manual composition root `AppGraph` (`OD-02`).
- Room + SQLCipher encryption with zero legacy plaintext DB name fallback and zero destructive migration fallback.
- Exported schemas under version control and automated tests verifying every migration and `PRAGMA foreign_keys = ON` (`OD-06`).

## Decision

1. **Modern SQLCipher (`net.zetetic:sqlcipher-android:4.6.1`) + Room (`2.7.0`)** *(updated in `gradle/libs.versions.toml` to `4.22.0` on `2026-12-19` via `e448475`; verified in Android CI run `51687134533` on `95873cd`)*
   - Uses `SupportOpenHelperFactory(keyCopy, null, true)` wired via `EncryptedDatabaseFactory`.
   - Rejects empty, `< 32`-byte, or all-zero keys via `DatabaseKeyMaterial.fromBytes(...)`.
   - Single database filename `the_perfect_vault.db`; no legacy plaintext fallback.
   - Enables `JournalMode.WRITE_AHEAD_LOGGING` and enforces `PRAGMA foreign_keys = ON` on every connection via `ForeignKeyEnforcementCallback`.

2. **Schema Export & Explicit Migration Chain**
   - KSP (`2.3.14`) exports Room schemas to `core-data/schemas/com.theperfect.core.data.db.ThePerfectDatabase/`.
   - Baseline `1.json` (`folders`, `vault_items`) and KSP-exported `2.json` (adding `is_trashed`, `trashed_at_epoch_ms`, `tags`, `item_tag_cross_ref`, and composite/FK indices) are tracked in version control.
   - `DatabaseMigrations.MIGRATION_1_2` executes explicit non-destructive SQL statements; `fallbackToDestructiveMigration()` is forbidden and guarded by unit test.

3. **Real Native SQLite Migration & FK Testing on JVM**
   - `DatabaseMigrationAndForeignKeyTest` uses `androidx.sqlite:sqlite-bundled:2.5.0` (`BundledSQLiteDriver`) to execute real SQLite databases directly on the Linux JVM without an Android emulator or Maven Central Robolectric download.
   - Tests prove: `1.json` -> `MIGRATION_1_2` preserves rows and produces exact table/column/FK/index parity with KSP-exported `2.json`; `PRAGMA foreign_keys = ON` rejects orphans and cascades deletes; `PRAGMA foreign_key_check` returns 0 violations; `PRAGMA integrity_check` returns `ok`; WAL mode checkpoints cleanly.
   - Because `libsqlcipher.so` is compiled for Android Bionic rather than Linux glibc, on-device SQLCipher ciphertext verification (wrong-key open failure on Android hardware/emulator) is honestly marked `NOT VERIFIED` until Android device testing in Phase 8.
