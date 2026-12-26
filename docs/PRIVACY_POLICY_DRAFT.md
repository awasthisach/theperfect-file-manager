# Privacy Policy — The Perfect

> **DRAFT. यह कानूनी सलाह नहीं है।** इसे Play Console में डालने से पहले किसी वकील से जाँच करवाएँ। जिन जगहों पर `[ ]` है, वे भरनी होंगी।

**Effective date:** [DATE]
**App:** The Perfect, package `com.theperfectfilemanager`
**Developer:** [DEVELOPER NAME]
**Contact:** Awasthi.sach@gmail.com

---

## 1. Summary

- The Perfect works offline. You do not need an account to use it.
- The app does not send your files, file names, search index, OCR text, or vault contents to the developer or to any third party.
- The app does not show advertising and has no in-app purchases.

## 2. What the app accesses on your device

- **Files and folders you choose to browse or back up.** SAF is used for user-selected folder browsing and manual backup destinations. Search indexing uses the filesystem-path indexer only while optional All-Files Access is granted.
- **All-files access (optional, personal-use build).** On Android 11 and later, you can grant this permission so the app can list folders directly and run filesystem-path search indexing. SAF v1 supports folder browsing only; it does not index SAF URIs. You can revoke All-Files Access at any time in Android settings. When revoked, visible search results are cleared and new searches are blocked, but the existing encrypted index metadata remains in the app-private database until you explicitly delete the index or wipe the Vault.
- **Biometric unlock (optional).** If you turn it on, the app uses Android's biometric prompt. The app never sees your fingerprint or face data. Android returns only "success" or "failed".

## 3. Data stored on your device

All of the following stays in the app's private storage on your device:

- **Search index:** file names and metadata, used for on-device search.
- **OCR text:** text recognised from images and PDFs, using on-device text recognition (ML Kit). No image is sent anywhere for recognition.
- **Vault:** items you add to the vault are encrypted on your device. The encryption keys are protected by the passphrase you set and, when biometric unlock is enabled, also by Android Keystore. After restoring from a backup, biometric unlock must be re-enabled because Keystore-bound keys are never exported. [VERIFY: confirm exact encryption wording before any public publication.]
- **Settings:** your preferences, such as the vault auto-lock time.

## 4. Vault backups

- You create a backup yourself and choose where to save it using the system file picker. The backup is a plain ZIP container holding individually encrypted payloads: an encrypted SQLCipher database snapshot, AES-256-GCM encrypted file blobs, and a passphrase-wrapped key envelope. Because the outer ZIP container itself is not encrypted, archive metadata such as entry names and the manifest file may remain visible.
- The app does not independently upload backups or choose a cloud provider. Google Drive sync integration is not part of this version.
- If you select a **cloud-backed document provider** in Android's system file picker as the manual backup destination, that provider **may upload or sync** the backup under its own terms and privacy policy. You choose the destination; the app writes the backup to that selected destination and does not independently select or operate the provider.
- If you lose your passphrase, the backup cannot be restored. The developer cannot recover it.
- If you copy a backup to another place yourself (for example, to cloud storage through the share menu), that copy is under your control and that service's privacy policy.

## 5. Network access

The app does not request the internet permission and does not itself initiate network transfers. However, when you choose a cloud-backed document provider as the manual backup destination, that provider may upload or sync the backup under its own terms and privacy policy. This transfer is performed by the provider you selected, not by an app-operated cloud service. [VERIFY before each release: the manifest still does not declare INTERNET and no app-owned network transfer path has been added.]

## 6. Third parties

The app does not include advertising SDKs, analytics SDKs, or crash-reporting services that send data to third parties. [VERIFY: confirm against the final dependency list before publication.]

## 7. Children

The app is not directed at children under 13 and does not knowingly collect personal information from anyone.

## 8. Deleting your data

- Use **Delete entire Vault** in the unlocked Vault screen to remove the encrypted Vault database, blobs, local staging/restore artifacts and Vault key material from this app. This is application-level deletion, not forensic flash sanitization. Previously exported backup files are not deleted; delete those separately at the destination you chose.
- Clear the app's data or uninstall the app to delete the search index, OCR text, vault contents, and settings from your device.
- Backup files you created are stored where you chose. Delete them there.

## 9. Changes to this policy

If this policy changes, the new version will be published at the same link with a new effective date.

## 10. Contact

For privacy questions, email **Awasthi.sach@gmail.com**.
