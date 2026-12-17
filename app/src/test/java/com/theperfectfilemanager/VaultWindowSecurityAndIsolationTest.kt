package com.theperfectfilemanager

import com.theperfect.core.model.VaultCatalogRepository
import com.theperfect.core.model.VaultFolder
import com.theperfect.core.model.VaultItemRecord
import com.theperfect.core.model.VaultTag
import com.theperfect.core.model.browser.BrowserEntry
import com.theperfect.core.model.browser.DirectDirectoryBrowser
import com.theperfect.core.model.browser.SafTreeBrowser
import com.theperfect.core.model.browser.SafTreeGrant
import com.theperfect.core.model.browser.SafTreeGrantStore
import com.theperfect.core.model.search.AllFilesAccessGate
import com.theperfect.core.model.search.AllFilesAccessStatus
import com.theperfect.core.model.search.StorageVolumeDescriptor
import com.theperfect.core.model.search.StorageVolumeProvider
import com.theperfect.core.model.security.VaultAuthMethod
import com.theperfect.core.model.security.VaultLockoutStatus
import com.theperfect.core.model.security.VaultState
import com.theperfect.core.security.AndroidKeystoreKekProvider
import com.theperfect.core.security.FileLockoutStateStore
import com.theperfect.core.security.FileVaultKeyEnvelopeStore
import com.theperfect.core.security.KeystoreKekProvider
import com.theperfect.core.security.KeystoreWrappedDek
import com.theperfect.core.security.PassphraseKeyWrapper
import com.theperfect.core.security.PersistedVaultLockoutController
import com.theperfect.core.security.VaultBlobCipher
import com.theperfect.core.security.VaultCryptoConstants
import com.theperfect.core.security.VaultKeyManager
import com.theperfect.feature.browser.BrowserUiViewModel
import com.theperfect.feature.vault.VaultSessionController
import com.theperfect.feature.vault.VaultUiState
import com.theperfect.feature.vault.VaultUiViewModel
import java.io.Closeable
import java.io.File
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Regression tests for AUD-03 (Vault screen FLAG_SECURE coverage, Browser visibility isolation,
 * and ON_RESUME idle-timeout refresh).
 *
 * Note: Actual Android WindowManager screenshot blocking and Recents thumbnail redaction require
 * physical-device verification and remain NOT VERIFIED on JVM.
 */
class VaultWindowSecurityAndIsolationTest {

  @get:Rule
  val tempFolder: TemporaryFolder = TemporaryFolder()

  private fun repoRoot(): File {
    val cwd = File(System.getProperty("user.dir") ?: ".")
    return if (File(cwd, "settings.gradle.kts").exists()) cwd else cwd.parentFile
  }

  private fun createBrowserViewModel(): BrowserUiViewModel = BrowserUiViewModel(
    allFilesAccessGate = AllFilesAccessGate { AllFilesAccessStatus.GRANTED },
    storageVolumeProvider = StorageVolumeProvider { emptyList<StorageVolumeDescriptor>() },
    directDirectoryBrowser = DirectDirectoryBrowser { _, _ -> emptyList<BrowserEntry>() },
    safTreeBrowser = object : SafTreeBrowser {
      override fun resolveTreeLabel(treeUriString: String): String = "Folder"
      override fun resolveRootDocumentId(treeUriString: String): String? = null
      override fun listChildDocuments(treeUriString: String, parentDocumentId: String): List<BrowserEntry> = emptyList()
      override fun reconcilePersistedGrantUris(savedGrants: List<SafTreeGrant>): List<SafTreeGrant> = savedGrants
    },
    safTreeGrantStore = object : SafTreeGrantStore {
      override fun readGrants(): List<SafTreeGrant> = emptyList()
      override fun saveGrant(grant: SafTreeGrant) = Unit
      override fun removeGrant(treeUriString: String) = Unit
    },
  )

  private class InMemoryVaultCatalogRepository : VaultCatalogRepository {
    private val folders = MutableStateFlow<Map<String, VaultFolder>>(emptyMap())
    private val items = MutableStateFlow<Map<String, VaultItemRecord>>(emptyMap())

    override fun observeFolders(): Flow<List<VaultFolder>> = folders.map { it.values.toList() }
    override fun observeItemsInFolder(folderId: String, includeTrashed: Boolean): Flow<List<VaultItemRecord>> =
      items.map { map -> map.values.filter { it.folderId == folderId && (includeTrashed || !it.isTrashed) } }
    override fun observeTagsForItem(itemId: String): Flow<List<VaultTag>> = MutableStateFlow(emptyList())
    override suspend fun upsertFolder(folder: VaultFolder) {
      folders.value = folders.value + (folder.id to folder)
    }
    override suspend fun upsertItem(item: VaultItemRecord) {
      items.value = items.value + (item.id to item)
    }
    override suspend fun markItemTrashed(itemId: String, trashedAtEpochMs: Long) = Unit
    override suspend fun upsertTag(tag: VaultTag) = Unit
    override suspend fun attachTagToItem(itemId: String, tagId: String) = Unit
    override suspend fun deleteFolder(folderId: String) {
      folders.value = folders.value - folderId
    }
    override suspend fun deleteItem(itemId: String) {
      items.value = items.value - itemId
    }
  }

  private class FakeVaultSession(
    val catalog: VaultCatalogRepository,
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

  @Test
  fun appShell_managesFlagSecureAndVaultVisibilityCentrallyWithoutDestinationRace() {
    val appShell = File(
      repoRoot(),
      "app/src/main/java/com/theperfectfilemanager/AppShell.kt",
    ).readText()

    val vaultDestinationStart = appShell.indexOf("private fun VaultDestination(")
    val browserDestinationStart = appShell.indexOf("private fun BrowserDestination(")
    assertTrue("AppShell.kt must define BrowserDestination", browserDestinationStart >= 0)
    assertTrue("AppShell.kt must define VaultDestination", vaultDestinationStart > browserDestinationStart)

    val topLevelShellSource = appShell.substring(0, browserDestinationStart)
    val browserDestinationSource = appShell.substring(browserDestinationStart, vaultDestinationStart)
    val vaultDestinationSource = appShell.substring(vaultDestinationStart)

    assertTrue(
      "ThePerfectAppShell must compute FLAG_SECURE via shouldApplyWindowFlagSecure covering Vault and unlocked Browser",
      topLevelShellSource.contains("shouldApplyWindowFlagSecure") &&
        topLevelShellSource.contains("FLAG_SECURE"),
    )
    assertFalse(
      "VaultDestination must not clear FLAG_SECURE on its own onDispose (causes unprotected Browser & nav race)",
      vaultDestinationSource.contains("clearFlags(WindowManager.LayoutParams.FLAG_SECURE)"),
    )
    assertTrue(
      "ThePerfectAppShell must sync Browser Vault visibility at top level so locking from any tab clears unlockedVaultItems immediately",
      topLevelShellSource.contains("syncBrowserVaultVisibility"),
    )
    assertFalse(
      "BrowserDestination must not be the sole place updating Browser Vault visibility",
      browserDestinationSource.contains("updateVaultVisibility"),
    )
    assertTrue(
      "ThePerfectAppShell must refresh Vault idle-timeout state on Lifecycle.Event.ON_RESUME",
      topLevelShellSource.contains("Lifecycle.Event.ON_RESUME") &&
        topLevelShellSource.contains("vaultViewModel.refreshState()"),
    )
  }

  @Test
  fun shouldApplyWindowFlagSecure_protectsVaultAlwaysAndBrowserWhenUnlockedOrHoldingItems() {
    // Vault destination is ALWAYS protected regardless of lock state (passphrase & previews).
    assertTrue(
      shouldApplyWindowFlagSecure(
        currentRoute = AppShellRoutes.VAULT,
        isVaultUnlocked = false,
        hasBrowserUnlockedVaultItems = false,
      ),
    )
    assertTrue(
      shouldApplyWindowFlagSecure(
        currentRoute = AppShellRoutes.VAULT,
        isVaultUnlocked = true,
        hasBrowserUnlockedVaultItems = false,
      ),
    )

    // Browser destination MUST be protected while Vault is unlocked or while any Vault items remain in state.
    assertTrue(
      shouldApplyWindowFlagSecure(
        currentRoute = AppShellRoutes.BROWSER,
        isVaultUnlocked = true,
        hasBrowserUnlockedVaultItems = false,
      ),
    )
    assertTrue(
      shouldApplyWindowFlagSecure(
        currentRoute = AppShellRoutes.BROWSER,
        isVaultUnlocked = false,
        hasBrowserUnlockedVaultItems = true,
      ),
    )
    assertFalse(
      shouldApplyWindowFlagSecure(
        currentRoute = AppShellRoutes.BROWSER,
        isVaultUnlocked = false,
        hasBrowserUnlockedVaultItems = false,
      ),
    )

    // Non-vault destinations do not display Vault secrets or passphrase input.
    for (route in listOf(AppShellRoutes.SEARCH, AppShellRoutes.SETTINGS, AppShellRoutes.PRIVACY, null)) {
      assertFalse(
        "Route '$route' should not require FLAG_SECURE",
        shouldApplyWindowFlagSecure(
          currentRoute = route,
          isVaultUnlocked = true,
          hasBrowserUnlockedVaultItems = true,
        ),
      )
    }
  }

  @Test
  fun applyWindowFlagSecure_delegatesCorrectlyForSecureAndUnsecureTransitions() {
    val events = mutableListOf<String>()

    applyWindowFlagSecure(
      shouldSecure = true,
      addSecureFlag = { events.add("add") },
      clearSecureFlag = { events.add("clear") },
    )
    applyWindowFlagSecure(
      shouldSecure = false,
      addSecureFlag = { events.add("add") },
      clearSecureFlag = { events.add("clear") },
    )

    assertEquals(listOf("add", "clear"), events)
  }

  @Test
  fun syncBrowserVaultVisibility_clearsBrowserItemsImmediatelyWhenControllerLocksEvenBeforeVaultUiCatchesUp() {
    val browserVm = createBrowserViewModel()
    val secretItem = VaultItemRecord(
      id = "vault-1",
      folderId = VaultUiViewModel.DEFAULT_FOLDER_ID,
      displayName = "medical_records.txt",
      mimeType = "text/plain",
      sizeBytes = 256L,
      storageRelativePath = "vault-1.tpvb",
      contentSha256 = "a".repeat(64),
      createdAtEpochMs = 1_000L,
      updatedAtEpochMs = 1_000L,
    )
    val unlockedState = VaultState.Unlocked(
      authMethod = VaultAuthMethod.PASSPHRASE_KDF,
      unlockedAtElapsedMs = 1_000L,
      lastActivityElapsedMs = 1_000L,
    )
    val lockedState = VaultState.Locked(
      hasKeystoreWrap = false,
      hasPassphraseWrap = true,
      lockoutStatus = VaultLockoutStatus(
        failedAttempts = 0,
        lockedUntilEpochMs = null,
        remainingLockoutMs = 0L,
        autoWipeEnabled = false,
      ),
    )

    // Unlocked in both controller and UI -> Browser shows unlocked Vault item.
    syncBrowserVaultVisibility(
      browserViewModel = browserVm,
      controllerState = unlockedState,
      vaultUiState = VaultUiState(vaultState = unlockedState, items = listOf(secretItem)),
    )
    assertTrue(browserVm.uiState.value.isVaultUnlocked)
    assertEquals(listOf(secretItem), browserVm.uiState.value.unlockedVaultItems)

    // Controller locks synchronously (e.g., Settings auto-lock reduction) while VaultUiState
    // hasn't finished emitting yet -> Browser MUST clear unlockedVaultItems immediately.
    syncBrowserVaultVisibility(
      browserViewModel = browserVm,
      controllerState = lockedState,
      vaultUiState = VaultUiState(vaultState = unlockedState, items = listOf(secretItem)),
    )
    assertFalse(browserVm.uiState.value.isVaultUnlocked)
    assertTrue(browserVm.uiState.value.unlockedVaultItems.isEmpty())
  }

  @Test
  fun endToEndVaultUnlockAndIdleTimeoutOnResume_clearsBrowserVisibilityAndUpdatesFlagSecure() = runBlocking {
    val root = tempFolder.newFolder("aud03_vault")
    val securityDir = File(root, "vault_security").apply { mkdirs() }
    val vaultBlobsDir = File(root, "vault").apply { mkdirs() }
    var elapsedMs = 10_000L

    val catalogRepo = InMemoryVaultCatalogRepository()
    val keyManager = VaultKeyManager(
      keystoreKekProvider = FakeKeystoreKekProvider(),
      passphraseKeyWrapper = PassphraseKeyWrapper(iterations = 10_000),
      envelopeStore = FileVaultKeyEnvelopeStore(File(securityDir, "key_envelopes.properties")),
      lockoutController = PersistedVaultLockoutController(
        store = FileLockoutStateStore(File(securityDir, "lockout_state.properties")),
        monotonicClock = { elapsedMs },
      ),
    )
    val sessionController = VaultSessionController(
      keyManager = keyManager,
      sessionOpener = { FakeVaultSession(catalogRepo) },
      idleTimeoutMs = 60_000L,
      monotonicClock = { elapsedMs },
    )
    val vaultVm = VaultUiViewModel(
      sessionController = sessionController,
      catalogExtractor = { it.catalog },
      blobCipher = VaultBlobCipher(),
      vaultBlobsDir = vaultBlobsDir,
      ioDispatcher = Dispatchers.IO,
      idGenerator = { "aud03-note-1" },
    )
    val browserVm = createBrowserViewModel()

    try {
      assertTrue(
        vaultVm.setupPassphrase(
          "crystal-harbor-92-pass!".toCharArray(),
          "crystal-harbor-92-pass!".toCharArray(),
        ),
      )
      val added = vaultVm.addEncryptedNote(
        displayName = "bank_recovery_codes",
        plaintextContent = "alpha-beta-gamma",
      )
      assertNotNull(added)
      val populatedVaultUi = withTimeout(5_000L) {
        vaultVm.uiState.first { it.items.any { item -> item.id == "aud03-note-1" } }
      }

      syncBrowserVaultVisibility(
        browserViewModel = browserVm,
        controllerState = sessionController.state.value,
        vaultUiState = populatedVaultUi,
      )
      assertTrue(browserVm.uiState.value.isVaultUnlocked)
      assertEquals(1, browserVm.uiState.value.unlockedVaultItems.size)
      assertTrue(
        "Unlocked Browser displaying Vault items must require FLAG_SECURE",
        shouldApplyWindowFlagSecure(
          currentRoute = AppShellRoutes.BROWSER,
          isVaultUnlocked = sessionController.state.value is VaultState.Unlocked,
          hasBrowserUnlockedVaultItems = browserVm.uiState.value.isVaultUnlocked ||
            browserVm.uiState.value.unlockedVaultItems.isNotEmpty(),
        ),
      )

      // Advance monotonic clock beyond 60s idle timeout and simulate ON_RESUME refreshState().
      elapsedMs += 65_000L
      vaultVm.refreshState()

      assertTrue(sessionController.state.value is VaultState.Locked)
      assertTrue(vaultVm.uiState.value.items.isEmpty())

      syncBrowserVaultVisibility(
        browserViewModel = browserVm,
        controllerState = sessionController.state.value,
        vaultUiState = vaultVm.uiState.value,
      )
      assertFalse(browserVm.uiState.value.isVaultUnlocked)
      assertTrue(browserVm.uiState.value.unlockedVaultItems.isEmpty())
      assertFalse(
        "Locked Browser with zero Vault items must cleanly release FLAG_SECURE",
        shouldApplyWindowFlagSecure(
          currentRoute = AppShellRoutes.BROWSER,
          isVaultUnlocked = sessionController.state.value is VaultState.Unlocked,
          hasBrowserUnlockedVaultItems = browserVm.uiState.value.isVaultUnlocked ||
            browserVm.uiState.value.unlockedVaultItems.isNotEmpty(),
        ),
      )
    } finally {
      vaultVm.close()
    }
  }
}
