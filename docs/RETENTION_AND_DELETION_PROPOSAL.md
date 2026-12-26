# Data Retention & Deletion Proposal (OD-10) — The Perfect

> **STATUS: PROPOSAL ONLY — NOT DECIDED.**
> Per `OD-10`, AI Studio does not decide item-level retention/deletion rules. This proposal remains for owner review; Google Drive retention is a future Phase 6 topic and Google Drive is excluded from v1. The implemented full-Vault wipe described below is an operational whole-vault deletion path, not an owner decision on Trash or per-item retention.

---

## 1. Proposed Retention Rules (For Owner Review)

1. **Trash / Soft Delete (`vault_items.is_trashed`, `trashed_at_epoch_ms`):**
   - Proposal: Items moved to Trash remain hidden from normal folder views until the user explicitly chooses **Restore** or **Delete Permanently**, with an optional owner-approved auto-purge window (e.g., 30 days or manual-only).
2. **Permanent Local Deletion:**
   - Proposal: Removing a vault item deletes its SQLCipher DB row (cascading to `item_tag_cross_ref` and future Phase 5 OCR/search rows via `ON DELETE CASCADE`) and unlinks its encrypted blob file in app-private storage.
   - **Honest Wording Constraint:** Never claim "military-grade secure delete" or "hardware flash zeroization", because Android F2FS/ext4 wear-leveling prevents app-level overwrite guarantees.
3. **Temporary Staging & Cache Files:**
   - Proposal: Import/export/backup/restore/OCR staging files live exclusively in app-private cache/staging folders, are deleted in `finally` blocks, and are swept on app cold start.
4. **Google Drive Backup Retention (Phase 6, `drive.appdata`):**
   - Proposal: Backups created by The Perfect in Google Drive's hidden app-private `appDataFolder` (`drive.appdata`) remain under the user's Google account until the user deletes them via the app or disconnects/clears app data in Google Drive settings. Disconnecting locally clears local OAuth tokens; revoking access calls Google's OAuth revoke endpoint without silently deleting existing Drive backup files unless the user explicitly chooses to delete them.
5. **App Uninstall:**
   - All app-private databases, encrypted vault blobs, Keystore keys, and staging files are removed by Android OS upon uninstall (`allowBackup="false"` ensures zero silent cloud copies).

---

## 2. Implemented Whole-Vault Wipe (SEC-L; not an OD-10 retention decision)

- PR #111 adds a user-confirmed full-Vault wipe with a durable/fsynced intent, exclusive restore/session coordination, backup-export quiescence, verified deletion of the encrypted DB/sidecars, Vault blobs, local backup/restore staging and rollback artifacts, and Android Keystore key invalidation.
- Interrupted or partial wipes fail closed and are retried at startup before restore recovery. Exported backup archives outside app-private storage are not deleted.
- This is application-level deletion/key invalidation only. It does not guarantee forensic flash sanitization, and physical power-loss/hardware behavior remains `NOT VERIFIED` until device testing.
- This implementation does not decide Trash auto-purge, item-level retention, OCR retention, or any future Google Drive retention policy.

---

## 3. Questions Deferred to Phase 5 / Phase 6 Owner Sign-Off
- Should Trash auto-purge after N days (e.g., 30 days) or be strictly manual permanent delete?
- Should OCR extracted text be deleted immediately when a vault item is moved to Trash, or only on permanent delete?
- How many prior encrypted backups (if any) should the app suggest keeping in Google Drive under `drive.appdata`?
