package com.theperfect.core.data

import com.theperfect.core.data.repository.RoomEmbeddingIndexStore
import com.theperfect.core.data.repository.RoomFileInventoryStore
import com.theperfect.core.data.repository.RoomIndexControlStore
import com.theperfect.core.data.repository.RoomOcrTextStore
import com.theperfect.core.data.repository.UnknownEnumFallback
import com.theperfect.core.data.repository.UnknownEnumWarningSink
import com.theperfect.core.data.repository.decodeEnumOrDefault
import com.theperfect.core.model.search.EmbeddingModality
import com.theperfect.core.model.search.IndexPauseReason
import com.theperfect.core.model.search.IndexRunStatus
import com.theperfect.core.model.search.IndexableMediaType
import com.theperfect.core.model.search.OcrReadinessState
import com.theperfect.core.model.search.OcrScript
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class UnknownEnumFallbackTest {

  private lateinit var previousSink: UnknownEnumWarningSink
  private val warnings = mutableListOf<String>()

  @Before
  fun setUp() {
    previousSink = UnknownEnumFallback.warningSink
    warnings.clear()
    UnknownEnumFallback.warningSink = UnknownEnumWarningSink { message ->
      warnings += message
    }
  }

  @After
  fun tearDown() {
    UnknownEnumFallback.warningSink = previousSink
  }

  @Test
  fun decodeEnumOrDefault_knownValue_returnsEnumAndEmitsNoWarning() {
    val result = decodeEnumOrDefault(
      raw = "IMAGE",
      default = EmbeddingModality.TEXT,
      field = "modality",
    )

    assertEquals(EmbeddingModality.IMAGE, result)
    assertTrue(warnings.isEmpty())
  }

  @Test
  fun decodeEnumOrDefault_unknownValue_returnsDefaultAndWarnsWithoutRawContent() {
    val secretRaw = "SECRET_RAW_123"

    val result = decodeEnumOrDefault(
      raw = secretRaw,
      default = EmbeddingModality.TEXT,
      field = "modality",
    )

    assertEquals(EmbeddingModality.TEXT, result)
    assertEquals(1, warnings.size)
    val warning = warnings.single()
    assertTrue(warning.contains("EmbeddingModality"))
    assertTrue(warning.contains("modality"))
    assertFalse(warning.contains(secretRaw))
  }

  @Test
  fun allRepositoryCallSites_knownValues_returnExactEnumAndEmitNoWarnings() {
    assertEquals(
      EmbeddingModality.IMAGE,
      RoomEmbeddingIndexStore.parseModalityOrDefault("IMAGE"),
    )
    assertEquals(
      IndexableMediaType.PDF,
      RoomFileInventoryStore.parseMediaTypeOrDefault("PDF"),
    )
    assertEquals(
      IndexRunStatus.PAUSED,
      RoomIndexControlStore.parseRunStatusOrDefault("PAUSED"),
    )
    assertEquals(
      IndexPauseReason.LOW_BATTERY,
      RoomIndexControlStore.parsePauseReasonOrDefault("LOW_BATTERY"),
    )
    assertEquals(
      OcrReadinessState.READY,
      RoomOcrTextStore.parseReadinessStateOrDefault("READY"),
    )
    assertEquals(
      setOf(OcrScript.LATIN, OcrScript.DEVANAGARI),
      RoomOcrTextStore.parseDetectedScripts("LATIN,DEVANAGARI"),
    )

    assertTrue(warnings.isEmpty())
  }

  @Test
  fun allRepositoryCallSites_unknownSecretInput_returnDefaultsAndNeverLogRawInput() {
    val secretRaw = "SECRET_RAW_123"

    assertEquals(
      RoomEmbeddingIndexStore.DEFAULT_MODALITY,
      RoomEmbeddingIndexStore.parseModalityOrDefault(secretRaw),
    )
    assertEquals(
      RoomFileInventoryStore.DEFAULT_MEDIA_TYPE,
      RoomFileInventoryStore.parseMediaTypeOrDefault(secretRaw),
    )
    assertEquals(
      RoomIndexControlStore.DEFAULT_RUN_STATUS,
      RoomIndexControlStore.parseRunStatusOrDefault(secretRaw),
    )
    assertEquals(
      RoomIndexControlStore.DEFAULT_PAUSE_REASON,
      RoomIndexControlStore.parsePauseReasonOrDefault(secretRaw),
    )
    assertEquals(
      RoomOcrTextStore.DEFAULT_READINESS_STATE,
      RoomOcrTextStore.parseReadinessStateOrDefault(secretRaw),
    )
    assertEquals(
      emptySet<OcrScript>(),
      RoomOcrTextStore.parseDetectedScripts(secretRaw),
    )

    assertEquals(6, warnings.size)
    val expectedPairs = listOf(
      "EmbeddingModality" to "modality",
      "IndexableMediaType" to "media_type",
      "IndexRunStatus" to "status",
      "IndexPauseReason" to "pause_reason",
      "OcrReadinessState" to "readiness_status",
      "OcrScript" to "detected_scripts",
    )
    expectedPairs.forEachIndexed { index, (enumName, field) ->
      val warning = warnings[index]
      assertTrue("Warning $index must include $enumName", warning.contains(enumName))
      assertTrue("Warning $index must include $field", warning.contains(field))
      assertFalse("Warning $index must not leak raw value", warning.contains(secretRaw))
    }
  }

  @Test
  fun parseDetectedScripts_preservesTrimNormalizationAndIgnoresBlankTokens() {
    val normalizedOnly = RoomOcrTextStore.parseDetectedScripts("  LATIN  , ,   , DEVANAGARI ")
    assertEquals(setOf(OcrScript.LATIN, OcrScript.DEVANAGARI), normalizedOnly)
    assertTrue(warnings.isEmpty())

    val secretRaw = "SECRET_RAW_123"
    val mixed = RoomOcrTextStore.parseDetectedScripts("  LATIN ,  $secretRaw  ,   , DEVANAGARI ")
    assertEquals(setOf(OcrScript.LATIN, OcrScript.DEVANAGARI), mixed)
    assertEquals(1, warnings.size)
    val warning = warnings.single()
    assertTrue(warning.contains("OcrScript"))
    assertTrue(warning.contains("detected_scripts"))
    assertFalse(warning.contains(secretRaw))
  }
}
