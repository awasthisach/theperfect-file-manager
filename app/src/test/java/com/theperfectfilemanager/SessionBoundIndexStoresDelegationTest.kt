package com.theperfectfilemanager

import com.theperfect.core.model.search.EmbeddingIndexStore
import com.theperfect.core.model.search.EmbeddingModality
import com.theperfect.core.model.search.EmbeddingVectorRecord
import com.theperfect.core.model.search.ExcludedFolderRecord
import com.theperfect.core.model.search.FileInventoryStore
import com.theperfect.core.model.search.IndexCheckpointRecord
import com.theperfect.core.model.search.IndexControlStore
import com.theperfect.core.model.search.IndexedFileMetadata
import com.theperfect.core.model.search.OcrReadinessState
import com.theperfect.core.model.search.OcrTextRecord
import com.theperfect.core.model.search.OcrTextStore
import com.theperfect.core.model.security.VaultLockedException
import com.theperfect.core.model.security.VaultUnlockOutcome
import com.theperfect.core.security.FileLockoutStateStore
import com.theperfect.core.security.FileVaultKeyEnvelopeStore
import com.theperfect.core.security.KeystoreKekProvider
import com.theperfect.core.security.KeystoreWrappedDek
import com.theperfect.core.security.PassphraseKeyWrapper
import com.theperfect.core.security.PersistedVaultLockoutController
import com.theperfect.core.security.VaultKeyManager
import com.theperfect.feature.vault.VaultSessionController
import java.io.Closeable
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Verifies SessionBoundIndexStores delegates all optimized store methods directly to the
 * active session's underlying store (instead of falling through to full-table getAll*() defaults)
 * and enforces VaultLockedException after lock, session replacement, and concurrent lock.
 */
class SessionBoundIndexStoresDelegationTest {

  @get:Rule
  val tempFolder: TemporaryFolder = TemporaryFolder()

  @Test
  fun sessionBoundStores_delegateQueryAndCountMethodsWithoutFullTableScans_andRejectAfterLock() =
    runBlocking {
      val env = newPassphraseController("b2_security")

      try {
        env.controller.initializeWithPassphraseOnly(env.passphrase.copyOf(), nowElapsedMs = env.clock.get())
        val session = env.sessions.single()
        val stores = sessionBoundIndexStores(env.controller, session) { it.indexStores }

        assertEquals(7, stores.fileInventoryStore.countIndexedFiles())
        assertEquals(1, session.inventoryStore.countCalls)

        val expectedPaths = listOf("/storage/a.pdf", "/storage/b.pdf")
        assertEquals(
          session.inventoryStore.byPathsResult,
          stores.fileInventoryStore.getIndexedFilesByPaths(expectedPaths),
        )
        assertEquals(expectedPaths, session.inventoryStore.lastByPathsArg)

        assertEquals(
          session.inventoryStore.searchResult,
          stores.fileInventoryStore.searchByDisplayName("report", 25, "/storage/0.pdf"),
        )
        assertEquals(
          Triple("report", 25, "/storage/0.pdf"),
          session.inventoryStore.lastSearchArgs,
        )

        assertEquals(
          session.ocrStore.searchResult,
          stores.ocrTextStore.searchReadyByExtractedText("invoice", 10, "/storage/a.pdf"),
        )
        assertEquals(
          Triple("invoice", 10, "/storage/a.pdf"),
          session.ocrStore.lastSearchArgs,
        )

        assertEquals(3, stores.embeddingIndexStore.countEmbeddedFiles())
        assertEquals(1, session.embeddingStore.countCalls)

        env.controller.lock(nowElapsedMs = env.clock.incrementAndGet())

        assertVaultLocked { stores.fileInventoryStore.countIndexedFiles() }
        assertVaultLocked { stores.fileInventoryStore.getIndexedFilesByPaths(expectedPaths) }
        assertVaultLocked { stores.fileInventoryStore.searchByDisplayName("report", 25, "") }
        assertVaultLocked { stores.ocrTextStore.searchReadyByExtractedText("invoice", 10, "") }
        assertVaultLocked { stores.embeddingIndexStore.countEmbeddedFiles() }

        assertEquals(1, session.inventoryStore.countCalls)
        assertEquals(1, session.embeddingStore.countCalls)
      } finally {
        env.controller.close()
        env.passphrase.fill('\u0000')
      }
    }

  @Test
  fun sessionBoundStores_rejectStaleSessionAfterReunlock_withoutTouchingNewSession() =
    runBlocking {
      val env = newPassphraseController("b2_session_invalidation")

      try {
        env.controller.initializeWithPassphraseOnly(env.passphrase.copyOf(), nowElapsedMs = env.clock.get())
        val session1 = env.sessions[0]
        val staleStores = sessionBoundIndexStores(env.controller, session1) { it.indexStores }

        env.controller.lock(nowElapsedMs = env.clock.incrementAndGet())
        assertTrue(session1.closed.get())

        val unlockOutcome = env.controller.unlockWithPassphrase(
          env.passphrase.copyOf(),
          nowElapsedMs = env.clock.incrementAndGet(),
        )
        assertTrue(unlockOutcome is VaultUnlockOutcome.Success)
        val session2 = env.sessions[1]
        val activeStores = sessionBoundIndexStores(env.controller, session2) { it.indexStores }

        assertVaultLocked("Vault session changed") { staleStores.fileInventoryStore.countIndexedFiles() }
        assertVaultLocked("Vault session changed") { staleStores.fileInventoryStore.getIndexedFilesByPaths(listOf("/a")) }
        assertVaultLocked("Vault session changed") { staleStores.fileInventoryStore.searchByDisplayName("report", 10, "") }
        assertVaultLocked("Vault session changed") { staleStores.ocrTextStore.searchReadyByExtractedText("invoice", 10, "") }
        assertVaultLocked("Vault session changed") { staleStores.embeddingIndexStore.countEmbeddedFiles() }

        assertEquals(0, session2.inventoryStore.countCalls)
        assertEquals(null, session2.inventoryStore.lastByPathsArg)
        assertEquals(null, session2.inventoryStore.lastSearchArgs)
        assertEquals(null, session2.ocrStore.lastSearchArgs)
        assertEquals(0, session2.embeddingStore.countCalls)

        assertEquals(7, activeStores.fileInventoryStore.countIndexedFiles())
        assertEquals(1, session2.inventoryStore.countCalls)
      } finally {
        env.controller.close()
        env.passphrase.fill('\u0000')
      }
    }

  @Test
  fun sessionBoundStores_concurrentQueryAndLock_drainsInFlightAndRejectsSubsequentCalls() =
    runBlocking {
      val env = newPassphraseController("b2_concurrent_lock")

      try {
        env.controller.initializeWithPassphraseOnly(env.passphrase.copyOf(), nowElapsedMs = env.clock.get())
        val session = env.sessions.single()
        val stores = sessionBoundIndexStores(env.controller, session) { it.indexStores }

        val queryEntered = CountDownLatch(1)
        val allowQueryFinish = CountDownLatch(1)
        val generationBeforeLock = env.controller.sessionGeneration.value
        session.inventoryStore.onCountIndexedFiles = {
          queryEntered.countDown()
          assertTrue(
            "Timed out waiting to release in-flight query.",
            allowQueryFinish.await(5, TimeUnit.SECONDS),
          )
        }

        val inFlightQuery = async(Dispatchers.IO) {
          stores.fileInventoryStore.countIndexedFiles()
        }
        assertTrue(
          "In-flight query never entered underlying store.",
          queryEntered.await(5, TimeUnit.SECONDS),
        )

        val lockFinished = CompletableDeferred<Unit>()
        val lockJob = async(Dispatchers.IO) {
          env.controller.lock(nowElapsedMs = env.clock.incrementAndGet())
          lockFinished.complete(Unit)
        }

        withTimeout(5_000L) {
          while (env.controller.sessionGeneration.value == generationBeforeLock) {
            Thread.yield()
          }
        }
        assertFalse("Session must not close while in-flight query is running.", session.closed.get())
        assertFalse("lock() must wait for in-flight query to drain.", lockFinished.isCompleted)

        val subsequentQuery = async(Dispatchers.IO) {
          assertVaultLocked { stores.fileInventoryStore.searchByDisplayName("report", 10, "") }
        }

        allowQueryFinish.countDown()
        assertEquals(7, inFlightQuery.await())
        lockJob.await()
        subsequentQuery.await()
        assertTrue("Session must close after in-flight query drains.", session.closed.get())
        assertEquals(null, session.inventoryStore.lastSearchArgs)

        assertVaultLocked { stores.fileInventoryStore.countIndexedFiles() }
        assertEquals(1, session.inventoryStore.countCalls)
      } finally {
        env.controller.close()
        env.passphrase.fill('\u0000')
      }
    }

  private data class TestEnv(
    val controller: VaultSessionController<RecordingSession>,
    val sessions: MutableList<RecordingSession>,
    val passphrase: CharArray,
    val clock: AtomicLong,
  )

  private fun newPassphraseController(dirName: String): TestEnv {
    val securityDir = tempFolder.newFolder(dirName)
    val clock = AtomicLong(10_000L)
    val keyManager = VaultKeyManager(
      keystoreKekProvider = NoOpKeystoreKekProvider(),
      passphraseKeyWrapper = PassphraseKeyWrapper(),
      envelopeStore = FileVaultKeyEnvelopeStore(File(securityDir, "key_envelopes.properties")),
      lockoutController = PersistedVaultLockoutController(
        store = FileLockoutStateStore(File(securityDir, "lockout_state.properties")),
      ),
    )
    val sessions = mutableListOf<RecordingSession>()
    val controller = VaultSessionController(
      keyManager = keyManager,
      sessionOpener = { _ ->
        RecordingSession().also(sessions::add)
      },
      monotonicClock = { clock.get() },
    )
    return TestEnv(controller, sessions, "b2-delegation-test-passphrase".toCharArray(), clock)
  }

  private suspend fun assertVaultLocked(
    expectedMessageFragment: String? = null,
    block: suspend () -> Unit,
  ) {
    try {
      block()
      fail("Expected VaultLockedException after vault lock.")
    } catch (e: VaultLockedException) {
      if (expectedMessageFragment != null) {
        assertTrue(
          "Expected VaultLockedException containing '$expectedMessageFragment', got '${e.message}'.",
          e.message.orEmpty().contains(expectedMessageFragment),
        )
      }
    }
  }

  private class RecordingSession : Closeable {
    val closed = AtomicBoolean(false)
    val inventoryStore = RecordingFileInventoryStore()
    val ocrStore = RecordingOcrTextStore()
    val embeddingStore = RecordingEmbeddingIndexStore()
    val indexStores = SearchIndexStores(
      fileInventoryStore = inventoryStore,
      ocrTextStore = ocrStore,
      embeddingIndexStore = embeddingStore,
      indexControlStore = NoOpIndexControlStore(),
    )

    override fun close() {
      closed.set(true)
    }
  }

  private class RecordingFileInventoryStore : FileInventoryStore {
    var countCalls = 0
    var onCountIndexedFiles: (() -> Unit)? = null
    var lastByPathsArg: Collection<String>? = null
    var lastSearchArgs: Triple<String, Int, String>? = null

    val byPathsResult = listOf(
      IndexedFileMetadata(
        canonicalPath = "/storage/a.pdf",
        volumeId = "primary",
        displayName = "a.pdf",
        mimeType = "application/pdf",
        mediaType = com.theperfect.core.model.search.IndexableMediaType.PDF,
        sizeBytes = 100L,
        lastModifiedEpochMs = 1L,
        indexedAtEpochMs = 10L,
      ),
    )
    val searchResult = byPathsResult

    override fun observeIndexedFiles(): Flow<List<IndexedFileMetadata>> = emptyFlow()

    override suspend fun getAllIndexedFiles(): List<IndexedFileMetadata> =
      throw AssertionError("Must delegate directly instead of calling getAllIndexedFiles()")

    override suspend fun countIndexedFiles(): Int {
      countCalls += 1
      onCountIndexedFiles?.invoke()
      return 7
    }

    override suspend fun getIndexedFilesByPaths(
      canonicalPaths: Collection<String>,
    ): List<IndexedFileMetadata> {
      lastByPathsArg = canonicalPaths
      return byPathsResult
    }

    override suspend fun searchByDisplayName(
      query: String,
      limit: Int,
      afterCanonicalPath: String,
    ): List<IndexedFileMetadata> {
      lastSearchArgs = Triple(query, limit, afterCanonicalPath)
      return searchResult
    }

    override suspend fun upsertFile(record: IndexedFileMetadata) = Unit
    override suspend fun deleteByCanonicalPath(canonicalPath: String) = Unit
    override suspend fun deleteAll() = Unit
  }

  private class RecordingOcrTextStore : OcrTextStore {
    var lastSearchArgs: Triple<String, Int, String>? = null
    val searchResult = listOf(
      OcrTextRecord(
        canonicalPath = "/storage/b.pdf",
        sourceSizeBytes = 200L,
        sourceLastModifiedEpochMs = 2L,
        status = OcrReadinessState.READY,
        extractedText = "invoice 123",
        detectedScripts = emptySet(),
        pagesProcessed = 1,
        pagesTotal = 1,
        errorCode = null,
        updatedAtEpochMs = 3L,
      ),
    )

    override fun observeAllOcrRecords(): Flow<List<OcrTextRecord>> = emptyFlow()
    override suspend fun getOcrRecord(canonicalPath: String): OcrTextRecord? = null

    override suspend fun getAllOcrRecords(): List<OcrTextRecord> =
      throw AssertionError("Must delegate directly instead of calling getAllOcrRecords()")

    override suspend fun searchReadyByExtractedText(
      query: String,
      limit: Int,
      afterCanonicalPath: String,
    ): List<OcrTextRecord> {
      lastSearchArgs = Triple(query, limit, afterCanonicalPath)
      return searchResult
    }

    override suspend fun upsertOcrRecord(record: OcrTextRecord) = Unit
    override suspend fun deleteByCanonicalPath(canonicalPath: String) = Unit
    override suspend fun deleteAll() = Unit
  }

  private class RecordingEmbeddingIndexStore : EmbeddingIndexStore {
    var countCalls = 0

    override fun observeEmbeddingCount(): Flow<Int> = emptyFlow()
    override suspend fun getEmbeddingsForFile(canonicalPath: String): List<EmbeddingVectorRecord> = emptyList()
    override suspend fun getEmbeddingsByModality(modality: EmbeddingModality): List<EmbeddingVectorRecord> = emptyList()

    override suspend fun getAllEmbeddings(): List<EmbeddingVectorRecord> =
      throw AssertionError("Must delegate directly instead of calling getAllEmbeddings()")

    override suspend fun countEmbeddedFiles(): Int {
      countCalls += 1
      return 3
    }

    override suspend fun replaceEmbeddingsForFile(
      canonicalPath: String,
      modality: EmbeddingModality,
      records: List<EmbeddingVectorRecord>,
    ) = Unit

    override suspend fun deleteByCanonicalPath(canonicalPath: String) = Unit
    override suspend fun deleteAll() = Unit
  }

  private class NoOpIndexControlStore : IndexControlStore {
    override fun observeCheckpoint(): Flow<IndexCheckpointRecord?> = emptyFlow()
    override suspend fun getCheckpoint(): IndexCheckpointRecord? = null
    override suspend fun saveCheckpoint(record: IndexCheckpointRecord) = Unit
    override suspend fun clearCheckpoint() = Unit
    override fun observeExcludedFolders(): Flow<List<ExcludedFolderRecord>> = emptyFlow()
    override suspend fun getExcludedFolders(): List<ExcludedFolderRecord> = emptyList()
    override suspend fun addExcludedFolder(record: ExcludedFolderRecord) = Unit
    override suspend fun removeExcludedFolder(canonicalPath: String) = Unit
  }

  private class NoOpKeystoreKekProvider : KeystoreKekProvider {
    override val keyAlias: String = "noop-test-kek"
    override val requiresUserAuthentication: Boolean = true
    override fun hasKey(): Boolean = false
    override fun generateAuthBoundKey() = Unit
    override fun createEncryptCipher(): Cipher = error("Not used in passphrase-only test")
    override fun createDecryptCipher(iv: ByteArray): Cipher = error("Not used")
    override fun wrapDek(authenticatedCipher: Cipher, dekBytes: ByteArray): KeystoreWrappedDek = error("Not used")
    override fun unwrapDek(authenticatedCipher: Cipher, wrapped: KeystoreWrappedDek): ByteArray = error("Not used")
    override fun deleteKey() = Unit
  }
}
