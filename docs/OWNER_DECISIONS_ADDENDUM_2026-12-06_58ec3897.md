# Owner Decisions Addendum (2026-12-06)

Source: owner's written chat answers on 2026-12-06, plus the owner's explicit delegation on 2026-12-22 to select OD-05 defaults by industry-standard security practice. Status words follow the owner's wording. Anything not explicitly approved or delegated stays PENDING.

## Distribution

| ID | Decision | Status | Trigger to revisit |
|---|---|---|---|
| OD-20 | Distribution: The Perfect is for the owner's personal use only. Not shared with anyone. No public store publishing. | OWNER DECIDED (2026-12-06) | Before ANY sharing, including sending one APK to one person. |
| OD-21 | Google Play declaration (OD-11) for `MANAGE_EXTERNAL_STORAGE` and other sensitive items. | DEFERRED while personal use only | Before any Play publishing or any distribution. Owner submits; not the assistant. |
| OD-22 | Privacy policy: support email/URL and distribution channel (OD-09 part). | DEFERRED while personal use only | Before any sharing. Owner provides email/URL. |

## Semantic search v1 (phone + SD card, on-device)

| ID | Decision | Status |
|---|---|---|
| S-1 | Build on-device neural semantic search for phone storage and SD card. | OWNER APPROVED (2026-12-06, "हां") |
| S-2 | `MANAGE_EXTERNAL_STORAGE` may be used for this feature. | OWNER APPROVED for personal use (2026-12-06). Play declaration deferred under OD-21. |
| S-3 | On-device model may be used, subject to its license. | OWNER APPROVED use (2026-12-06). License text NOT VERIFIED. Legal sign-off required before any sharing. |
| S-4 | Cloud search (Google Drive, others) later, as a plugin. | OWNER DIRECTION. Not started. Drive restricted scope needs Google review before use. |
| S-5 | No cloud embedding worker in v1. | ASSISTANT PLAN CHOICE, consistent with owner direction. OD-15 still applies. |

## Later owner-delegated decision (2026-12-22)

| ID | Decision | Status |
|---|---|---|
| OD-05 | Adopt the documented Vault security baseline: authentication-bound Android Keystore KEK (Strong Biometric or device credential through BiometricPrompt/CryptoObject), prohibit a digits-only PIN as the cryptographic gate, offer a strong passphrase-wrapped DEK recovery path, persist exponential lockout after four free failures with a 30-minute cap, respect OS biometric lockout, and disable automatic data wipe. | **OWNER-DELEGATED DEFAULTS APPROVED (2026-12-22)**; implementation remains subject to CI and physical-device verification. |

## Existing decisions that remain in force

| ID | Status | Note |
|---|---|---|
| OD-05 Vault unlock (biometric/device lock + passphrase, lockout) | **APPROVED BY OWNER DELEGATION (2026-12-22)** | See later owner-delegated decision above and `docs/VAULT_RECOVERY_POLICY.md`; TEE/StrongBox behavior remains `NOT VERIFIED` on hardware. |
| OD-07 Repo license and legal review, including 28 binary-only Google SDK entries | PENDING-HUMAN-LEGAL | Required before any sharing. Not approved by the assistant. |
| OD-09 Drive scope (`drive.appdata` vs `drive.file`) | PENDING WRITTEN OWNER CONFIRMATION | Owner's Drive answer on 2026-12-06 asked for full Drive reading; this conflicts with the provisional default. Not decided. |
| OD-12 Product claims | PENDING OWNER REVISION | Currently forbids "AI or neural search" claims. Must be revised before the app says "semantic search" anywhere. |
| OD-15 Embedding worker / Cloudflare | PENDING OWNER REVISION | Currently "Not included". Stays in force for v1. |
| OD-19 On-device OCR (Latin + Devanagari) | Recorded in repo docs | Separate from OD-07. |

## Human-only items (assistant must not decide)

1. Model license verification and legal sign-off (S-3).
2. OD-07 legal review, including 28 binary-only Google SDK entries.
3. OD-21 Play declaration (only when publishing).
4. OD-22 privacy policy text, email, and URL (only before sharing).
5. Any secret, token, key, or keystore committed to the repo: never.
