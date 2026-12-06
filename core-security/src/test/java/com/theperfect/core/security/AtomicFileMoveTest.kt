package com.theperfect.core.security

import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.CopyOption
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AtomicFileMoveTest {

  @get:Rule
  val tempFolder: TemporaryFolder = TemporaryFolder()

  @Test
  fun moveFileAtomicallyWithFallback_retriesWithoutAtomicMove_updatesDestinationAndLeavesNoTempFile() {
    val dir = tempFolder.newFolder("atomic-fallback-success")
    val destination = File(dir, "vault.props").apply { writeText("old-content") }
    val tempFile = File(dir, ".vault.props.tmp").apply { writeText("new-content") }

    val recordedOptions = mutableListOf<List<CopyOption>>()
    val mover = PathMover { source, target, options ->
      recordedOptions += options.toList()
      if (recordedOptions.size == 1) {
        throw AtomicMoveNotSupportedException(source.toString(), target.toString(), "unsupported")
      }
      Files.move(source, target, *options)
    }

    moveFileAtomicallyWithFallback(tempFile, destination, mover)

    assertEquals(2, recordedOptions.size)
    assertEquals(
      listOf<CopyOption>(StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE),
      recordedOptions[0],
    )
    assertEquals(
      listOf<CopyOption>(StandardCopyOption.REPLACE_EXISTING),
      recordedOptions[1],
    )
    assertTrue(destination.exists())
    assertEquals("new-content", destination.readText())
    assertFalse(tempFile.exists())
  }

  @Test
  fun moveFileAtomicallyWithFallback_whenBothMovesFail_deletesTempFileAndRethrows() {
    val dir = tempFolder.newFolder("atomic-fallback-both-fail")
    val destination = File(dir, "vault.props").apply { writeText("existing-content") }
    val tempFile = File(dir, ".vault.props.tmp").apply { writeText("staged-content") }

    var attempts = 0
    val mover = PathMover { source, target, _ ->
      attempts++
      if (attempts == 1) {
        throw AtomicMoveNotSupportedException(source.toString(), target.toString(), "unsupported")
      }
      throw IOException("simulated fallback move failure")
    }

    try {
      moveFileAtomicallyWithFallback(tempFile, destination, mover)
      fail("Expected IOException to be rethrown when fallback move fails.")
    } catch (expected: IOException) {
      assertEquals("simulated fallback move failure", expected.message)
    }

    assertEquals(2, attempts)
    assertFalse(tempFile.exists())
    assertEquals("existing-content", destination.readText())
  }

  @Test
  fun moveFileAtomicallyWithFallback_whenFirstMoveFailsWithNonAtomicError_deletesTempFileWithoutRetry() {
    val dir = tempFolder.newFolder("atomic-first-io-error")
    val destination = File(dir, "vault.props").apply { writeText("existing-content") }
    val tempFile = File(dir, ".vault.props.tmp").apply { writeText("staged-content") }

    var attempts = 0
    val mover = PathMover { _, _, _ ->
      attempts++
      throw IOException("simulated non-atomic I/O failure")
    }

    try {
      moveFileAtomicallyWithFallback(tempFile, destination, mover)
      fail("Expected IOException to be rethrown.")
    } catch (expected: IOException) {
      assertEquals("simulated non-atomic I/O failure", expected.message)
    }

    assertEquals(1, attempts)
    assertFalse(tempFile.exists())
    assertEquals("existing-content", destination.readText())
  }

  @Test
  fun moveFileAtomicallyWithFallback_whenAtomicMoveSucceeds_movesInSingleAttempt() {
    val dir = tempFolder.newFolder("atomic-first-success")
    val destination = File(dir, "vault.props").apply { writeText("old-content") }
    val tempFile = File(dir, ".vault.props.tmp").apply { writeText("new-content") }

    val recordedOptions = mutableListOf<List<CopyOption>>()
    val mover = PathMover { source, target, options ->
      recordedOptions += options.toList()
      Files.move(source, target, *options)
    }

    moveFileAtomicallyWithFallback(tempFile, destination, mover)

    assertEquals(1, recordedOptions.size)
    assertEquals(
      listOf<CopyOption>(StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE),
      recordedOptions[0],
    )
    assertEquals("new-content", destination.readText())
    assertFalse(tempFile.exists())
  }
}
