package com.theperfect.feature.vault

import com.theperfect.core.data.db.DatabaseKeyMaterial
import com.theperfect.core.model.VaultCatalogRepository
import com.theperfect.core.model.VaultFolder
import com.theperfect.core.model.VaultItemRecord
import com.theperfect.core.model.VaultTag
import com.theperfect.core.model.security.VaultAuthMethod
import com.theperfect.core.model.security.VaultState
import com.theperfect.core.model.security.VaultUnlockOutcome
import com.theperfect.core.security.AndroidKeystoreKekProvider
import com.theperfect.core.security.FileLockoutStateStore
import com.theperfect.core.security.FileVaultKeyEnvelopeStore
import com.theperfect.core.security.KeystoreKekProvider
import com.theperfect.core.security.KeystoreWrappedDek
import com.theperfect.core.security.PassphraseKeyWrapper
import com.theperfect.core.security.PassphrasePolicy
import com.theperfect.core.security.PersistedVaultLockoutController
import com.theperfect.core.security.VaultBlobCipher
import com.theperfect.core.security.VaultCryptoConstants
import com.theperfect.core.security.VaultKeyManager
import java.io.Closeable
import java.io.File
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import java.util.ArrayDeque
import java.util.concurrent.Executors
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VaultUiViewModelTest {

  @get:Rule
  val tempFolder: TemporaryFolder = TemporaryFolder()

  private class InMemoryVaultCatalogRepository : VaultCatalogRepository {
    private val folders = MutableStateFlow<Map<String, VaultFolder>>(emptyMap())
    private val items = MutableStateFlow<Map<String, VaultItemRecord>>(emptyMap())
    private val tags = MutableStateFlow<Map<String, VaultTag>>(emptyMap())

    override fun observeFolders(): Flow<List<VaultFolder>> =
      folders.map { it.values.toList() }

    override fun observeItemsInFolder(
      folderId: String,
      includeTrashed: Boolean,
    ): Flow<List<VaultItemRecord>> = items.map { map ->
      map.values.filter { it.folderId == folderId && (includeTrashed || !it.isTrashed) }
    }

    override fun observeTagsForItem(itemId: String): Flow<List<VaultTag>> =
      tags.map { emptyList() }

    override suspend fun upsertFolder(folder: VaultFolder) {
      folders.value = folders.value + (folder.id to folder)
    }

    override suspend fun upsertItem(item: VaultItemRecord) {
      require(folders.value.containsKey(item.folderId)) {
        "Foreign key violation: missing folder ${item.folderId}"
      }
      items.value = items.value + (item.id to item)
    }

    override suspend fun markItemTrashed(itemId: String, trashedAtEpochMs: Long) {
      val current = items.value[itemId] ?: return
      items.value = items.value + (itemId to current.copy(isTrashed = true, trashedAtEpochMs = trashedAtEpochMs))
    }

    override suspend fun upsertTag(tag: VaultTag) {
      tags.value = tags.value + (tag.id to tag)
    }

    override suspend fun attachTagToItem(itemId: String, tagId: String) = Unit

    override suspend fun deleteFolder(folderId: String) {
      folders.value = folders.value - folderId
    }

    override suspend fun deleteItem(itemId: String) {
      items.value = items.value - itemId
    }
  }

  private class FakeVaultSession(
    val openedKeyMaterial: DatabaseKeyMaterial,
    val catalogRepository: VaultCatalogRepository,
  ) : Closeable {
    var closed: Boolean = false
      private set

    override fun close() {
      closed = true
    }
  }

  private class FakeKeystoreKekProvider : KeystoreKekProvider {
    override val keyAlias: String = AndroidKeystoreKekProvider.DEFAULT_KEY_ALIAS
    override val requiresUserAuthentication: Boolean = true
    private var key: SecretKey? = null

    override fun hasKey(): Boolean = key != null
    override fun generateAuthBoundKey() {
      key = KeyGenerator.getInstance("AES").apply { init(256, SecureRandom()) }.generateKey()
    }
    override fun deleteKey() {
      key = null
    }
    override fun createEncryptCipher(): Cipher {
      val iv = ByteArray(VaultCryptoConstants.GCM_IV_BYTES).also { SecureRandom().nextBytes(it) }
      return Cipher.getInstance(VaultCryptoConstants.AES_GCM_TRANSFORMATION).apply {
        init(Cipher.ENCRYPT_MODE, requireNotNull(key), GCMParameterSpec(VaultCryptoConstants.GCM_TAG_BITS, iv))
      }
    }
    override fun createDecryptCipher(iv: ByteArray): Cipher =
      Cipher.getInstance(VaultCryptoConstants.AES_GCM_TRANSFORMATION).apply {
        init(Cipher.DECRYPT_MODE, requireNotNull(key), GCMParameterSpec(VaultCryptoConstants.GCM_TAG_BITS, iv))
      }
    override fun wrapDek(authenticatedCipher: Cipher, dekBytes: ByteArray): KeystoreWrappedDek {
      authenticatedCipher.updateAAD(AndroidKeystoreKekProvider.KEYSTORE_WRAP_AAD)
      return KeystoreWrappedDek(keyAlias, authenticatedCipher.iv.copyOf(), authenticatedCipher.doFinal(dekBytes))
    }
    override fun unwrapDek(authenticatedCipher: Cipher, wrapped: KeystoreWrappedDek): ByteArray {
      authenticatedCipher.updateAAD(AndroidKeystoreKekProvider.KEYSTORE_WRAP_AAD)
      return authenticatedCipher.doFinal(wrapped.ciphertextWithTag)
    }
  }

  private suspend fun awaitCondition(
    timeoutMs: Long = 2_000L,
    predicate: () -> Boolean,
  ) {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (!predicate() && System.currentTimeMillis() < deadline) {
      delay(15L)
    }
    assertTrue("Condition was not satisfied within ${timeoutMs}ms", predicate())
  }

  @Test
  fun setupAddDecryptLockAndUnlock_encryptsBlobsWithVaultBlobCipherAndClearsStateOnLock() = runBlocking {
    val dir = tempFolder.newFolder("vault_ui_flow")
    val securityDir = File(dir, "vault_security")
    val blobsDir = File(dir, "vault")
    val catalogRepo = InMemoryVaultCatalogRepository()
    val openedSessions = mutableListOf<FakeVaultSession>()
    var nowElapsed = 50_000L

    val keyManager = VaultKeyManager(
      keystoreKekProvider = FakeKeystoreKekProvider(),
      passphraseKeyWrapper = PassphraseKeyWrapper(),
      envelopeStore = FileVaultKeyEnvelopeStore(File(securityDir, "key_envelopes.properties")),
      lockoutController = PersistedVaultLockoutController(
        store = FileLockoutStateStore(File(securityDir, "lockout_state.properties")),
        monotonicClock = { nowElapsed },
      ),
    )
    val controller = VaultSessionController(
      keyManager = keyManager,
      sessionOpener = { keyMaterial -> FakeVaultSession(keyMaterial, catalogRepo).also(openedSessions::add) },
      monotonicClock = { nowElapsed },
    )
    val viewModel = VaultUiViewModel(
      sessionController = controller,
      catalogExtractor = { it.catalogRepository },
      blobCipher = VaultBlobCipher(),
      vaultBlobsDir = blobsDir,
      ioDispatcher = Dispatchers.IO,
      clockEpochMs = { 1_700_000_000_000L },
      idGenerator = { "item-001" },
    )

    try {
      assertEquals(VaultState.Uninitialized, viewModel.uiState.value.vaultState)

      val passChars = "cobalt-harbor-92-vault!".toCharArray()
      val confirmChars = "cobalt-harbor-92-vault!".toCharArray()
      val setupOk = viewModel.setupPassphrase(passChars, confirmChars)
      assertTrue(setupOk)
      assertTrue("Passphrase buffer must be wiped after setup", passChars.all { it == '\u0000' })
      assertTrue("Confirm buffer must be wiped after setup", confirmChars.all { it == '\u0000' })
      assertTrue(viewModel.uiState.value.vaultState is VaultState.Unlocked)

      val secretText = "Passport number P-88412-CONFIDENTIAL"
      val record = viewModel.addEncryptedNote("Passport Backup", secretText)
      assertNotNull(record)
      record!!
      assertEquals("item-001", record.id)
      assertEquals("item-001.tpvb", record.storageRelativePath)

      val blobFile = File(blobsDir, record.storageRelativePath)
      assertTrue("Encrypted blob file must exist on disk", blobFile.isFile)
      val rawDiskBytes = blobFile.readBytes()
      assertEquals("TPVB", String(rawDiskBytes.copyOfRange(0, 4), Charsets.US_ASCII))
      assertFalse(
        "Plaintext must NEVER appear in encrypted blob on disk",
        rawDiskBytes.toString(Charsets.UTF_8).contains("CONFIDENTIAL"),
      )

      awaitCondition { viewModel.uiState.value.items.size == 1 }
      assertEquals("Passport Backup", viewModel.uiState.value.items.single().displayName)

      val preview = viewModel.openItemPreview(record)
      assertNotNull(preview)
      assertEquals(secretText, preview!!.contentText)
      assertEquals(secretText, viewModel.uiState.value.decryptedPreview?.contentText)

      // Lock immediately clears items & decrypted preview from UI state and closes/wipes session.
      viewModel.lock()
      assertTrue(viewModel.uiState.value.vaultState is VaultState.Locked)
      assertTrue("Vault items must be cleared from UI state when locked", viewModel.uiState.value.items.isEmpty())
      assertNull("Decrypted preview must be cleared when locked", viewModel.uiState.value.decryptedPreview)
      assertTrue(openedSessions[0].closed)
      assertTrue(openedSessions[0].openedKeyMaterial.isWiped())

      // Unlock restores observed items.
      val unlockChars = "cobalt-harbor-92-vault!".toCharArray()
      val unlockOutcome = viewModel.unlockWithPassphrase(unlockChars)
      assertTrue("Unlock passphrase buffer must be wiped", unlockChars.all { it == '\u0000' })
      assertEquals(VaultUnlockOutcome.Success(VaultAuthMethod.PASSPHRASE_KDF), unlockOutcome)
      awaitCondition { viewModel.uiState.value.items.size == 1 }

      // Tampering a ciphertext byte causes AEAD rejection with zero decrypted output.
      val tampered = blobFile.readBytes()
      tampered[tampered.lastIndex] = (tampered[tampered.lastIndex].toInt() xor 0xFF).toByte()
      blobFile.writeBytes(tampered)
      val failedPreview = viewModel.openItemPreview(record)
      assertNull(failedPreview)
      assertEquals(VaultUiError.TamperDetected, viewModel.uiState.value.error)
      assertNull(viewModel.uiState.value.decryptedPreview)
    } finally {
      viewModel.close()
    }
  }

  @Test
  fun wrongPassphrase_incrementsLockoutAndPersistsAcrossSimulatedRestart() = runBlocking {
    val dir = tempFolder.newFolder("vault_lockout_restart")
    val envelopeFile = File(dir, "vault_security/key_envelopes.properties")
    val lockoutFile = File(dir, "vault_security/lockout_state.properties")
    val blobsDir = File(dir, "vault")
    val catalogRepo = InMemoryVaultCatalogRepository()
    var nowElapsed = 100_000L

    fun buildViewModel(): VaultUiViewModel<FakeVaultSession> {
      val keyManager = VaultKeyManager(
        keystoreKekProvider = FakeKeystoreKekProvider(),
        passphraseKeyWrapper = PassphraseKeyWrapper(),
        envelopeStore = FileVaultKeyEnvelopeStore(envelopeFile),
        lockoutController = PersistedVaultLockoutController(
          store = FileLockoutStateStore(lockoutFile),
          monotonicClock = { nowElapsed },
        ),
      )
      val controller = VaultSessionController(
        keyManager = keyManager,
        sessionOpener = { keyMaterial -> FakeVaultSession(keyMaterial, catalogRepo) },
        monotonicClock = { nowElapsed },
      )
      return VaultUiViewModel(
        sessionController = controller,
        catalogExtractor = { it.catalogRepository },
        blobCipher = VaultBlobCipher(),
        vaultBlobsDir = blobsDir,
        ioDispatcher = Dispatchers.IO,
      )
    }

    val firstVm = buildViewModel()
    try {
      assertTrue(
        firstVm.setupPassphrase(
          "amber-forest-74-strong!".toCharArray(),
          "amber-forest-74-strong!".toCharArray(),
        ),
      )
      firstVm.lock()

      // First 4 wrong attempts increment persisted counter without cooldown.
      for (attempt in 1..4) {
        val outcome = firstVm.unlockWithPassphrase("wrong-passphrase-attempt-$attempt".toCharArray())
        assertTrue(outcome is VaultUnlockOutcome.InvalidCredentials)
        assertEquals(attempt, (outcome as VaultUnlockOutcome.InvalidCredentials).lockoutStatus.failedAttempts)
        assertFalse(outcome.lockoutStatus.isLockedOut)
        assertTrue(firstVm.uiState.value.items.isEmpty())
      }

      // 5th wrong attempt activates 30-second persisted lockout cooldown.
      val fifthOutcome = firstVm.unlockWithPassphrase("wrong-passphrase-attempt-5".toCharArray())
      assertTrue(fifthOutcome is VaultUnlockOutcome.LockedOut)
      val fifthStatus = (fifthOutcome as VaultUnlockOutcome.LockedOut).lockoutStatus
      assertEquals(5, fifthStatus.failedAttempts)
      assertEquals(30_000L, fifthStatus.remainingLockoutMs)
      assertTrue(fifthStatus.isLockedOut)
      assertTrue("Lockout state file must exist on disk", lockoutFile.isFile)
    } finally {
      firstVm.close()
    }

    // Simulate full app restart 10 seconds later with brand-new instances over the same files.
    nowElapsed += 10_000L
    val restartedVm = buildViewModel()
    try {
      restartedVm.refreshState()
      val lockedAfterRestart = restartedVm.uiState.value.vaultState as VaultState.Locked
      assertEquals(5, lockedAfterRestart.lockoutStatus.failedAttempts)
      assertTrue("Lockout must persist across app restart", lockedAfterRestart.lockoutStatus.isLockedOut)
      assertEquals(20_000L, lockedAfterRestart.lockoutStatus.remainingLockoutMs)
      assertTrue(restartedVm.uiState.value.items.isEmpty())

      // Even the correct passphrase must be rejected while persisted cooldown is active.
      val blockedOutcome = restartedVm.unlockWithPassphrase("amber-forest-74-strong!".toCharArray())
      assertTrue(blockedOutcome is VaultUnlockOutcome.LockedOut)
      assertTrue(restartedVm.uiState.value.vaultState is VaultState.Locked)
      assertTrue(restartedVm.uiState.value.items.isEmpty())

      // Once monotonic cooldown expires, correct passphrase succeeds and resets persisted counter.
      nowElapsed += 21_000L
      restartedVm.refreshState()
      val postCooldownLocked = restartedVm.uiState.value.vaultState as VaultState.Locked
      assertFalse(postCooldownLocked.lockoutStatus.isLockedOut)

      val successOutcome = restartedVm.unlockWithPassphrase("amber-forest-74-strong!".toCharArray())
      assertEquals(VaultUnlockOutcome.Success(VaultAuthMethod.PASSPHRASE_KDF), successOutcome)
      assertTrue(restartedVm.uiState.value.vaultState is VaultState.Unlocked)
    } finally {
      restartedVm.close()
    }
  }

  @Test
  fun setupPassphrase_rejectsDigitsOnlyPinAndMismatchedConfirmationAndWipesBuffers() = runBlocking {
    val dir = tempFolder.newFolder("vault_weak_pass")
    val catalogRepo = InMemoryVaultCatalogRepository()
    val keyManager = VaultKeyManager(
      keystoreKekProvider = FakeKeystoreKekProvider(),
      passphraseKeyWrapper = PassphraseKeyWrapper(),
      envelopeStore = FileVaultKeyEnvelopeStore(File(dir, "env.properties")),
      lockoutController = PersistedVaultLockoutController(
        store = FileLockoutStateStore(File(dir, "lockout.properties")),
        monotonicClock = { 1_000L },
      ),
    )
    val controller = VaultSessionController(
      keyManager = keyManager,
      sessionOpener = { FakeVaultSession(it, catalogRepo) },
      monotonicClock = { 1_000L },
    )
    val viewModel = VaultUiViewModel(
      sessionController = controller,
      catalogExtractor = { it.catalogRepository },
      blobCipher = VaultBlobCipher(),
      vaultBlobsDir = File(dir, "vault"),
      ioDispatcher = Dispatchers.IO,
    )

    try {
      val pinA = "123456".toCharArray()
      val pinB = "123456".toCharArray()
      assertFalse(viewModel.setupPassphrase(pinA, pinB))
      assertEquals(
        VaultUiError.WeakPassphrase(PassphrasePolicy.REASON_DIGITS_ONLY_PIN_FORBIDDEN),
        viewModel.uiState.value.error,
      )
      assertEquals(VaultState.Uninitialized, viewModel.uiState.value.vaultState)
      assertTrue(pinA.all { it == '\u0000' })
      assertTrue(pinB.all { it == '\u0000' })

      val p1 = "valid-passphrase-alpha!".toCharArray()
      val p2 = "valid-passphrase-bravo!".toCharArray()
      assertFalse(viewModel.setupPassphrase(p1, p2))
      assertEquals(VaultUiError.PassphraseMismatch, viewModel.uiState.value.error)
      assertEquals(VaultState.Uninitialized, viewModel.uiState.value.vaultState)
      assertTrue(p1.all { it == '\u0000' })
      assertTrue(p2.all { it == '\u0000' })
    } finally {
      viewModel.close()
    }
  }

  private class DeferredResumeDispatcher : CoroutineDispatcher() {
    @Volatile
    var holdDispatches: Boolean = false
    val resumeHeld: CompletableDeferred<Unit> = CompletableDeferred()
    private val heldTasks = ArrayDeque<Runnable>()

    override fun dispatch(context: CoroutineContext, block: Runnable) {
      if (holdDispatches) {
        synchronized(heldTasks) {
          heldTasks.addLast(block)
        }
        resumeHeld.complete(Unit)
      } else {
        block.run()
      }
    }

    fun releaseAll() {
      val toRun = synchronized(heldTasks) {
        ArrayList(heldTasks).also { heldTasks.clear() }
      }
      toRun.forEach { it.run() }
    }
  }

  @Test
  fun openItemPreview_whenVaultLocksDuringDeferredPreview_doesNotPublishDecryptedPreview() = runBlocking {
    val dir = tempFolder.newFolder("vault_preview_lock_race")
    val securityDir = File(dir, "vault_security")
    val blobsDir = File(dir, "vault")
    val catalogRepo = InMemoryVaultCatalogRepository()
    val ioExecutor = Executors.newSingleThreadExecutor()
    val ioDispatcher = ioExecutor.asCoroutineDispatcher()
    val keyManager = VaultKeyManager(
      keystoreKekProvider = FakeKeystoreKekProvider(),
      passphraseKeyWrapper = PassphraseKeyWrapper(),
      envelopeStore = FileVaultKeyEnvelopeStore(File(securityDir, "key_envelopes.properties")),
      lockoutController = PersistedVaultLockoutController(
        store = FileLockoutStateStore(File(securityDir, "lockout_state.properties")),
        monotonicClock = { 50_000L },
      ),
    )
    val controller = VaultSessionController(
      keyManager = keyManager,
      sessionOpener = { keyMaterial -> FakeVaultSession(keyMaterial, catalogRepo) },
      monotonicClock = { 50_000L },
    )
    val viewModel = VaultUiViewModel(
      sessionController = controller,
      catalogExtractor = { it.catalogRepository },
      blobCipher = VaultBlobCipher(),
      vaultBlobsDir = blobsDir,
      ioDispatcher = ioDispatcher,
      clockEpochMs = { 1_700_000_000_000L },
      idGenerator = { "item-race-001" },
    )

    try {
      assertTrue(
        viewModel.setupPassphrase(
          "cobalt-harbor-92-vault!".toCharArray(),
          "cobalt-harbor-92-vault!".toCharArray(),
        ),
      )
      val record = checkNotNull(viewModel.addEncryptedNote("Secret Note", "TOP-SECRET-PREVIEW"))

      val callerDispatcher = DeferredResumeDispatcher()
      callerDispatcher.holdDispatches = true
      val previewJob = async(callerDispatcher, start = CoroutineStart.UNDISPATCHED) {
        viewModel.openItemPreview(record)
      }

      // Wait until previewReader.readOrNull(record) has actually finished decrypting and
      // is attempting to resume openItemPreview() on callerDispatcher.
      callerDispatcher.resumeHeld.await()

      // Lock the vault before the deferred preview completion resumes.
      viewModel.lock()
      assertTrue(viewModel.uiState.value.vaultState is VaultState.Locked)
      assertNull(viewModel.uiState.value.decryptedPreview)
      assertTrue(viewModel.uiState.value.items.isEmpty())

      // Now allow openItemPreview() to resume with the already-decrypted preview.
      callerDispatcher.holdDispatches = false
      callerDispatcher.releaseAll()
      val result = previewJob.await()

      assertNull("openItemPreview must return null when vault locked before completion", result)
      assertNull(
        "Decrypted preview must NOT be published into UI state after vault lock",
        viewModel.uiState.value.decryptedPreview,
      )
      assertTrue("Vault must remain locked", viewModel.uiState.value.vaultState is VaultState.Locked)
      assertTrue("Vault items must remain empty", viewModel.uiState.value.items.isEmpty())
      assertFalse("isBusy must be false after lock", viewModel.uiState.value.isBusy)
      assertNull("Explicit lock error state must remain null", viewModel.uiState.value.error)
    } finally {
      viewModel.close()
      ioExecutor.shutdown()
    }
  }

  @Test
  fun openItemPreview_whenVaultLocksAndReunlocksDuringDeferredPreview_doesNotPublishStalePreview() = runBlocking {
    val dir = tempFolder.newFolder("vault_preview_reunlock_race")
    val securityDir = File(dir, "vault_security")
    val blobsDir = File(dir, "vault")
    val catalogRepo = InMemoryVaultCatalogRepository()
    val ioExecutor = Executors.newSingleThreadExecutor()
    val ioDispatcher = ioExecutor.asCoroutineDispatcher()
    val keyManager = VaultKeyManager(
      keystoreKekProvider = FakeKeystoreKekProvider(),
      passphraseKeyWrapper = PassphraseKeyWrapper(),
      envelopeStore = FileVaultKeyEnvelopeStore(File(securityDir, "key_envelopes.properties")),
      lockoutController = PersistedVaultLockoutController(
        store = FileLockoutStateStore(File(securityDir, "lockout_state.properties")),
        monotonicClock = { 50_000L },
      ),
    )
    val controller = VaultSessionController(
      keyManager = keyManager,
      sessionOpener = { keyMaterial -> FakeVaultSession(keyMaterial, catalogRepo) },
      monotonicClock = { 50_000L },
    )
    val viewModel = VaultUiViewModel(
      sessionController = controller,
      catalogExtractor = { it.catalogRepository },
      blobCipher = VaultBlobCipher(),
      vaultBlobsDir = blobsDir,
      ioDispatcher = ioDispatcher,
      clockEpochMs = { 1_700_000_000_000L },
      idGenerator = { "item-race-002" },
    )

    try {
      val passphrase = "cobalt-harbor-92-vault!"
      assertTrue(viewModel.setupPassphrase(passphrase.toCharArray(), passphrase.toCharArray()))
      val record = checkNotNull(viewModel.addEncryptedNote("Secret Note", "STALE-SESSION-PREVIEW"))

      val callerDispatcher = DeferredResumeDispatcher()
      callerDispatcher.holdDispatches = true
      val previewJob = async(callerDispatcher, start = CoroutineStart.UNDISPATCHED) {
        viewModel.openItemPreview(record)
      }

      callerDispatcher.resumeHeld.await()

      // Lock and immediately re-unlock into a new session generation before resume.
      viewModel.lock()
      assertEquals(
        VaultUnlockOutcome.Success(VaultAuthMethod.PASSPHRASE_KDF),
        viewModel.unlockWithPassphrase(passphrase.toCharArray()),
      )
      assertTrue(viewModel.uiState.value.vaultState is VaultState.Unlocked)
      assertNull(viewModel.uiState.value.decryptedPreview)

      callerDispatcher.holdDispatches = false
      callerDispatcher.releaseAll()
      val result = previewJob.await()

      assertNull("Stale preview from prior session generation must return null", result)
      assertNull(
        "Stale decrypted preview from prior session generation must NOT be published",
        viewModel.uiState.value.decryptedPreview,
      )
      assertTrue(viewModel.uiState.value.vaultState is VaultState.Unlocked)
    } finally {
      viewModel.close()
      ioExecutor.shutdown()
    }
  }

  @Test
  fun openItemPreview_whenClosedWhileInFlight_doesNotPublishAndClearsBusy() = runBlocking {
    val dir = tempFolder.newFolder("vault_preview_close_race")
    val securityDir = File(dir, "vault_security")
    val blobsDir = File(dir, "vault")
    val catalogRepo = InMemoryVaultCatalogRepository()
    val ioExecutor = Executors.newSingleThreadExecutor()
    val ioDispatcher = ioExecutor.asCoroutineDispatcher()
    val keyManager = VaultKeyManager(
      keystoreKekProvider = FakeKeystoreKekProvider(),
      passphraseKeyWrapper = PassphraseKeyWrapper(),
      envelopeStore = FileVaultKeyEnvelopeStore(File(securityDir, "key_envelopes.properties")),
      lockoutController = PersistedVaultLockoutController(
        store = FileLockoutStateStore(File(securityDir, "lockout_state.properties")),
        monotonicClock = { 50_000L },
      ),
    )
    val controller = VaultSessionController(
      keyManager = keyManager,
      sessionOpener = { keyMaterial -> FakeVaultSession(keyMaterial, catalogRepo) },
      monotonicClock = { 50_000L },
    )
    val viewModel = VaultUiViewModel(
      sessionController = controller,
      catalogExtractor = { it.catalogRepository },
      blobCipher = VaultBlobCipher(),
      vaultBlobsDir = blobsDir,
      ioDispatcher = ioDispatcher,
      clockEpochMs = { 1_700_000_000_000L },
      idGenerator = { "item-close-001" },
    )

    try {
      assertTrue(
        viewModel.setupPassphrase(
          "cobalt-harbor-92-vault!".toCharArray(),
          "cobalt-harbor-92-vault!".toCharArray(),
        ),
      )
      val record = checkNotNull(viewModel.addEncryptedNote("Secret Note", "CLOSED-PREVIEW"))

      val callerDispatcher = DeferredResumeDispatcher()
      callerDispatcher.holdDispatches = true
      val previewJob = async(callerDispatcher, start = CoroutineStart.UNDISPATCHED) {
        viewModel.openItemPreview(record)
      }

      callerDispatcher.resumeHeld.await()
      assertTrue("isBusy must be true while preview is in flight", viewModel.uiState.value.isBusy)

      viewModel.closeItemPreview()
      assertNull(viewModel.uiState.value.decryptedPreview)
      assertFalse("closeItemPreview must clear preview busy state immediately", viewModel.uiState.value.isBusy)

      callerDispatcher.holdDispatches = false
      callerDispatcher.releaseAll()
      val result = previewJob.await()

      assertNull("Closed in-flight preview must return null", result)
      assertNull(
        "Closed in-flight preview must NOT publish decrypted content",
        viewModel.uiState.value.decryptedPreview,
      )
      assertFalse(viewModel.uiState.value.isBusy)
    } finally {
      viewModel.close()
      ioExecutor.shutdown()
    }
  }

  @Test
  fun openItemPreview_whenSupersededByNewerRequest_doesNotOverwriteNewerPreview() = runBlocking {
    val dir = tempFolder.newFolder("vault_preview_supersede_race")
    val securityDir = File(dir, "vault_security")
    val blobsDir = File(dir, "vault")
    val catalogRepo = InMemoryVaultCatalogRepository()
    val ioExecutor = Executors.newSingleThreadExecutor()
    val ioDispatcher = ioExecutor.asCoroutineDispatcher()
    var nextId = 0
    val keyManager = VaultKeyManager(
      keystoreKekProvider = FakeKeystoreKekProvider(),
      passphraseKeyWrapper = PassphraseKeyWrapper(),
      envelopeStore = FileVaultKeyEnvelopeStore(File(securityDir, "key_envelopes.properties")),
      lockoutController = PersistedVaultLockoutController(
        store = FileLockoutStateStore(File(securityDir, "lockout_state.properties")),
        monotonicClock = { 50_000L },
      ),
    )
    val controller = VaultSessionController(
      keyManager = keyManager,
      sessionOpener = { keyMaterial -> FakeVaultSession(keyMaterial, catalogRepo) },
      monotonicClock = { 50_000L },
    )
    val viewModel = VaultUiViewModel(
      sessionController = controller,
      catalogExtractor = { it.catalogRepository },
      blobCipher = VaultBlobCipher(),
      vaultBlobsDir = blobsDir,
      ioDispatcher = ioDispatcher,
      clockEpochMs = { 1_700_000_000_000L },
      idGenerator = { "item-race-${++nextId}" },
    )

    try {
      assertTrue(
        viewModel.setupPassphrase(
          "cobalt-harbor-92-vault!".toCharArray(),
          "cobalt-harbor-92-vault!".toCharArray(),
        ),
      )
      val first = checkNotNull(viewModel.addEncryptedNote("First", "FIRST-PREVIEW"))
      val second = checkNotNull(viewModel.addEncryptedNote("Second", "SECOND-PREVIEW"))

      val callerDispatcherA = DeferredResumeDispatcher()
      callerDispatcherA.holdDispatches = true
      val previewJobA = async(callerDispatcherA, start = CoroutineStart.UNDISPATCHED) {
        viewModel.openItemPreview(first)
      }

      callerDispatcherA.resumeHeld.await()

      val resultB = viewModel.openItemPreview(second)
      assertNotNull("Newer preview request must succeed", resultB)
      assertEquals(second.id, viewModel.uiState.value.decryptedPreview?.itemId)
      assertEquals("SECOND-PREVIEW", viewModel.uiState.value.decryptedPreview?.contentText)
      assertFalse(viewModel.uiState.value.isBusy)

      callerDispatcherA.holdDispatches = false
      callerDispatcherA.releaseAll()
      val resultA = previewJobA.await()

      assertNull("Superseded preview request must return null", resultA)
      assertEquals(second.id, viewModel.uiState.value.decryptedPreview?.itemId)
      assertEquals("SECOND-PREVIEW", viewModel.uiState.value.decryptedPreview?.contentText)
      assertFalse(viewModel.uiState.value.isBusy)
    } finally {
      viewModel.close()
      ioExecutor.shutdown()
    }
  }

  @Test
  fun openItemPreview_whenCancelled_resetsBusyAndRethrowsCancellation() = runBlocking {
    val dir = tempFolder.newFolder("vault_preview_cancel")
    val securityDir = File(dir, "vault_security")
    val blobsDir = File(dir, "vault")
    val catalogRepo = InMemoryVaultCatalogRepository()
    val ioExecutor = Executors.newSingleThreadExecutor()
    val ioDispatcher = ioExecutor.asCoroutineDispatcher()
    val keyManager = VaultKeyManager(
      keystoreKekProvider = FakeKeystoreKekProvider(),
      passphraseKeyWrapper = PassphraseKeyWrapper(),
      envelopeStore = FileVaultKeyEnvelopeStore(File(securityDir, "key_envelopes.properties")),
      lockoutController = PersistedVaultLockoutController(
        store = FileLockoutStateStore(File(securityDir, "lockout_state.properties")),
        monotonicClock = { 50_000L },
      ),
    )
    val controller = VaultSessionController(
      keyManager = keyManager,
      sessionOpener = { keyMaterial -> FakeVaultSession(keyMaterial, catalogRepo) },
      monotonicClock = { 50_000L },
    )
    val viewModel = VaultUiViewModel(
      sessionController = controller,
      catalogExtractor = { it.catalogRepository },
      blobCipher = VaultBlobCipher(),
      vaultBlobsDir = blobsDir,
      ioDispatcher = ioDispatcher,
      clockEpochMs = { 1_700_000_000_000L },
      idGenerator = { "item-cancel-001" },
    )

    try {
      assertTrue(
        viewModel.setupPassphrase(
          "cobalt-harbor-92-vault!".toCharArray(),
          "cobalt-harbor-92-vault!".toCharArray(),
        ),
      )
      val record = checkNotNull(viewModel.addEncryptedNote("Cancel", "CANCEL-PREVIEW"))

      val callerDispatcher = DeferredResumeDispatcher()
      callerDispatcher.holdDispatches = true
      val previewJob = async(callerDispatcher, start = CoroutineStart.UNDISPATCHED) {
        viewModel.openItemPreview(record)
      }

      callerDispatcher.resumeHeld.await()
      assertTrue(viewModel.uiState.value.isBusy)

      previewJob.cancel()
      callerDispatcher.holdDispatches = false
      callerDispatcher.releaseAll()

      var sawCancellation = false
      try {
        previewJob.await()
      } catch (_: CancellationException) {
        sawCancellation = true
      }

      assertTrue("CancellationException must propagate to caller", sawCancellation)
      assertNull(viewModel.uiState.value.decryptedPreview)
      assertFalse("isBusy must be reset after cancellation", viewModel.uiState.value.isBusy)
    } finally {
      viewModel.close()
      ioExecutor.shutdown()
    }
  }
}
