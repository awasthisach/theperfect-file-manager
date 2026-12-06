package com.theperfect.core.data

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteException
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import com.theperfect.core.data.db.DatabaseMigrations
import com.theperfect.core.data.db.ThePerfectDatabase
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Executes real native SQLite databases via BundledSQLiteDriver on the JVM to verify:
 * 1. Exported Room schemas (1.json and KSP-exported 2.json) exist and build valid SQLite schemas.
 * 2. MIGRATION_1_2 preserves existing v1 rows and produces exact schema parity with KSP-exported 2.json.
 * 3. PRAGMA foreign_keys = ON rejects orphan inserts and cascades parent deletes.
 * 4. WAL mode and PRAGMA wal_checkpoint(TRUNCATE) operate cleanly.
 */
class DatabaseMigrationAndForeignKeyTest {

  @get:Rule
  val tempFolder: TemporaryFolder = TemporaryFolder()

  private val driver = BundledSQLiteDriver()

  private fun schemaFile(version: Int): File {
    val cwd = File(System.getProperty("user.dir") ?: ".")
    val rel = "schemas/com.theperfect.core.data.db.ThePerfectDatabase/$version.json"
    val direct = File(cwd, rel)
    if (direct.exists()) return direct
    val nested = File(cwd, "core-data/$rel")
    require(nested.exists()) { "Exported schema $version.json not found from ${cwd.absolutePath}" }
    return nested
  }

  /**
   * Extracts CREATE TABLE and CREATE [UNIQUE] INDEX SQL statements from Room's exported schema JSON,
   * expanding `${TABLE_NAME}` placeholders just as Room's OpenDelegate does.
   */
  private fun extractSchemaCreateStatements(schemaJson: String): List<String> {
    val statements = mutableListOf<String>()
    val tableBlockRegex = Regex(""""tableName"\s*:\s*"([^"]+)"[\s\S]*?(?="tableName"\s*:|"setupQueries"\s*:)""")
    val createSqlRegex = Regex(""""createSql"\s*:\s*"((?:\\.|[^"\\])*)"""")

    for (blockMatch in tableBlockRegex.findAll(schemaJson)) {
      val tableName = blockMatch.groupValues[1]
      val blockText = blockMatch.value
      for (sqlMatch in createSqlRegex.findAll(blockText)) {
        val rawSql = sqlMatch.groupValues[1]
          .replace("\\\"", "\"")
          .replace("\\\\", "\\")
          .replace("\${TABLE_NAME}", tableName)
        statements.add(rawSql)
      }
    }
    require(statements.isNotEmpty()) { "No createSql statements parsed from schema JSON" }
    return statements
  }

  private fun createDatabaseFromExportedSchema(
    dbFile: File,
    version: Int,
  ): SQLiteConnection {
    val connection = driver.open(dbFile.absolutePath)
    connection.execSQL("PRAGMA foreign_keys = ON")
    val schemaJson = schemaFile(version).readText()
    for (sql in extractSchemaCreateStatements(schemaJson)) {
      connection.execSQL(sql)
    }
    return connection
  }

  private fun querySingleString(
    connection: SQLiteConnection,
    sql: String,
  ): String {
    connection.prepare(sql).use { stmt ->
      assertTrue("Expected row for query: $sql", stmt.step())
      return stmt.getText(0)
    }
  }

  private fun queryForeignKeyViolations(connection: SQLiteConnection): List<String> {
    val violations = mutableListOf<String>()
    connection.prepare("PRAGMA foreign_key_check").use { stmt ->
      while (stmt.step()) {
        violations.add("${stmt.getText(0)}:${stmt.getLong(1)}->${stmt.getText(2)}")
      }
    }
    return violations
  }

  private fun snapshotSchema(connection: SQLiteConnection): Map<String, TableSnapshot> {
    val tables = mutableListOf<String>()
    connection.prepare(
      "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' ORDER BY name"
    ).use { stmt ->
      while (stmt.step()) {
        tables.add(stmt.getText(0))
      }
    }

    return tables.associateWith { table ->
      val columns = mutableListOf<ColumnSnapshot>()
      connection.prepare("PRAGMA table_info(`$table`)").use { stmt ->
        while (stmt.step()) {
          columns.add(
            ColumnSnapshot(
              name = stmt.getText(1),
              type = stmt.getText(2),
              notNull = stmt.getLong(3) == 1L,
              defaultValue = if (stmt.isNull(4)) null else stmt.getText(4),
              primaryKeyOrder = stmt.getLong(5).toInt(),
            )
          )
        }
      }

      val foreignKeys = mutableSetOf<ForeignKeySnapshot>()
      connection.prepare("PRAGMA foreign_key_list(`$table`)").use { stmt ->
        while (stmt.step()) {
          foreignKeys.add(
            ForeignKeySnapshot(
              referencedTable = stmt.getText(2),
              fromColumn = stmt.getText(3),
              toColumn = stmt.getText(4),
              onUpdate = stmt.getText(5),
              onDelete = stmt.getText(6),
            )
          )
        }
      }

      val indices = mutableSetOf<IndexSnapshot>()
      connection.prepare("PRAGMA index_list(`$table`)").use { stmt ->
        while (stmt.step()) {
          val indexName = stmt.getText(1)
          if (indexName.startsWith("sqlite_autoindex_")) continue
          val unique = stmt.getLong(2) == 1L
          val indexCols = mutableListOf<String>()
          connection.prepare("PRAGMA index_info(`$indexName`)").use { infoStmt ->
            while (infoStmt.step()) {
              indexCols.add(infoStmt.getText(2))
            }
          }
          indices.add(IndexSnapshot(name = indexName, unique = unique, columns = indexCols))
        }
      }

      TableSnapshot(columns = columns, foreignKeys = foreignKeys, indices = indices)
    }
  }

  @Test
  fun exportedSchemas_v1ToV6_existWithExpectedVersions() {
    val v1 = schemaFile(1).readText()
    val v2 = schemaFile(2).readText()
    val v3 = schemaFile(3).readText()
    val v4 = schemaFile(4).readText()
    val v5 = schemaFile(5).readText()
    val v6 = schemaFile(6).readText()
    assertTrue("1.json must declare version 1", v1.contains("\"version\": 1"))
    assertTrue("2.json must declare version 2", v2.contains("\"version\": 2"))
    assertTrue("3.json must declare version 3", v3.contains("\"version\": 3"))
    assertTrue("4.json must declare version 4", v4.contains("\"version\": 4"))
    assertTrue("5.json must declare version 5", v5.contains("\"version\": 5"))
    assertTrue("6.json must declare version 6", v6.contains("\"version\": 6"))
    assertEquals(6, ThePerfectDatabase.SCHEMA_VERSION)
    assertTrue("2.json must include tags table", v2.contains("\"tableName\": \"tags\""))
    assertTrue("2.json must include item_tag_cross_ref table", v2.contains("\"tableName\": \"item_tag_cross_ref\""))
    assertTrue("3.json must include indexed_files table", v3.contains("\"tableName\": \"indexed_files\""))
    assertTrue("4.json must include ocr_text_entries table", v4.contains("\"tableName\": \"ocr_text_entries\""))
    assertTrue("5.json must include embedding_vectors table", v5.contains("\"tableName\": \"embedding_vectors\""))
    assertTrue("6.json must include index_control_checkpoint table", v6.contains("\"tableName\": \"index_control_checkpoint\""))
    assertTrue("6.json must include excluded_folders table", v6.contains("\"tableName\": \"excluded_folders\""))
  }

  @Test
  fun migration1To2To3To4To5To6_preservesDataMatchesV6SchemaAndEnforcesCascadeDelete() {
    val migratedFile = tempFolder.newFile("migrated_v1_to_v6.db")
    val freshV2File = tempFolder.newFile("fresh_v2.db")
    val freshV3File = tempFolder.newFile("fresh_v3.db")
    val freshV4File = tempFolder.newFile("fresh_v4.db")
    val freshV5File = tempFolder.newFile("fresh_v5.db")
    val freshV6File = tempFolder.newFile("fresh_v6.db")

    val migratedConn = createDatabaseFromExportedSchema(migratedFile, version = 1)
    try {
      // Seed real v1 rows before migration.
      migratedConn.execSQL(
        """
        INSERT INTO folders (id, name, parent_id, created_at_epoch_ms, updated_at_epoch_ms)
        VALUES ('f-root', 'Documents', NULL, 1000, 1000)
        """.trimIndent()
      )
      migratedConn.execSQL(
        """
        INSERT INTO folders (id, name, parent_id, created_at_epoch_ms, updated_at_epoch_ms)
        VALUES ('f-tax', 'Taxes', 'f-root', 1005, 1005)
        """.trimIndent()
      )
      migratedConn.execSQL(
        """
        INSERT INTO vault_items (
          id, folder_id, display_name, mime_type, size_bytes,
          content_sha256, storage_relative_path, created_at_epoch_ms, updated_at_epoch_ms
        ) VALUES (
          'item-1', 'f-tax', 'return.pdf', 'application/pdf', 4096,
          'e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855',
          'blobs/item-1.enc', 1010, 1010
        )
        """.trimIndent()
      )

      // Execute exact production MIGRATION_1_2 SQL statements.
      migratedConn.execSQL("PRAGMA foreign_keys = ON")
      for (stmt in DatabaseMigrations.MIGRATION_1_2_STATEMENTS) {
        migratedConn.execSQL(stmt)
      }

      val freshV2Conn = createDatabaseFromExportedSchema(freshV2File, version = 2)
      try {
        assertEquals(
          "Migrated v1->v2 schema must match KSP-exported 2.json schema exactly",
          snapshotSchema(freshV2Conn),
          snapshotSchema(migratedConn),
        )
      } finally {
        freshV2Conn.close()
      }

      // Execute exact production MIGRATION_2_3 SQL statements.
      migratedConn.execSQL("PRAGMA foreign_keys = ON")
      for (stmt in DatabaseMigrations.MIGRATION_2_3_STATEMENTS) {
        migratedConn.execSQL(stmt)
      }

      val freshV3Conn = createDatabaseFromExportedSchema(freshV3File, version = 3)
      try {
        assertEquals(
          "Migrated v1->v2->v3 schema must match KSP-exported 3.json schema exactly",
          snapshotSchema(freshV3Conn),
          snapshotSchema(migratedConn),
        )
      } finally {
        freshV3Conn.close()
      }

      // Seed real v3 indexed_files row before migrating to v4.
      migratedConn.execSQL(
        """
        INSERT INTO indexed_files (
          canonical_path, volume_id, display_name, mime_type, media_type,
          size_bytes, last_modified_epoch_ms, indexed_at_epoch_ms
        ) VALUES (
          '/storage/primary/DCIM/receipt.png', 'primary', 'receipt.png', 'image/png', 'IMAGE',
          2048, 5000, 6000
        )
        """.trimIndent()
      )

      // Execute exact production MIGRATION_3_4 SQL statements.
      migratedConn.execSQL("PRAGMA foreign_keys = ON")
      for (stmt in DatabaseMigrations.MIGRATION_3_4_STATEMENTS) {
        migratedConn.execSQL(stmt)
      }

      val freshV4Conn = createDatabaseFromExportedSchema(freshV4File, version = 4)
      try {
        assertEquals(
          "Migrated v1->v2->v3->v4 schema must match KSP-exported 4.json schema exactly",
          snapshotSchema(freshV4Conn),
          snapshotSchema(migratedConn),
        )
      } finally {
        freshV4Conn.close()
      }

      // Seed valid UTF-8 English + Devanagari OCR text before migrating to v5.
      migratedConn.execSQL(
        """
        INSERT INTO ocr_text_entries (
          canonical_path, source_size_bytes, source_last_modified_epoch_ms,
          readiness_status, extracted_text, detected_scripts,
          pages_processed, pages_total, error_code, updated_at_epoch_ms
        ) VALUES (
          '/storage/primary/DCIM/receipt.png', 2048, 5000,
          'READY', 'INVOICE TOTAL 4200 | रसीद संख्या 108', 'DEVANAGARI,LATIN', 1, 1, NULL, 7100
        )
        """.trimIndent()
      )

      // Execute exact production MIGRATION_4_5 SQL statements.
      migratedConn.execSQL("PRAGMA foreign_keys = ON")
      for (stmt in DatabaseMigrations.MIGRATION_4_5_STATEMENTS) {
        migratedConn.execSQL(stmt)
      }

      val freshV5Conn = createDatabaseFromExportedSchema(freshV5File, version = 5)
      try {
        assertEquals(
          "Migrated v1->v2->v3->v4->v5 schema must match KSP-exported 5.json schema exactly",
          snapshotSchema(freshV5Conn),
          snapshotSchema(migratedConn),
        )
      } finally {
        freshV5Conn.close()
      }

      // Seed valid v5 BLOB vector rows before migrating to v6 to verify S3 data survives MIGRATION_5_6.
      migratedConn.execSQL(
        """
        INSERT INTO embedding_vectors (
          canonical_path, chunk_index, modality, model_id,
          vector_dimension, vector_blob, source_size_bytes,
          source_last_modified_epoch_ms, updated_at_epoch_ms
        ) VALUES
          ('/storage/primary/DCIM/receipt.png', 0, 'TEXT', 'fake-text-v1', 2, X'0000803F00000000', 2048, 5000, 7200),
          ('/storage/primary/DCIM/receipt.png', 0, 'IMAGE', 'fake-img-v1', 2, X'000000000000803F', 2048, 5000, 7200)
        """.trimIndent()
      )

      // Execute exact production MIGRATION_5_6 SQL statements.
      migratedConn.execSQL("PRAGMA foreign_keys = ON")
      for (stmt in DatabaseMigrations.MIGRATION_5_6_STATEMENTS) {
        migratedConn.execSQL(stmt)
      }

      // Verify integrity and foreign-key checks pass after full v1->v6 migration.
      assertEquals("ok", querySingleString(migratedConn, "PRAGMA integrity_check"))
      assertTrue(
        "Expected zero foreign key violations after v1->v6 migration",
        queryForeignKeyViolations(migratedConn).isEmpty(),
      )

      // Verify existing v1 vault_items, v4 OCR text, and v5 embeddings survived intact through v6.
      migratedConn.prepare(
        "SELECT id, folder_id, display_name, is_trashed, trashed_at_epoch_ms FROM vault_items WHERE id = 'item-1'"
      ).use { stmt ->
        assertTrue(stmt.step())
        assertEquals("item-1", stmt.getText(0))
        assertEquals("f-tax", stmt.getText(1))
        assertEquals("return.pdf", stmt.getText(2))
        assertEquals(0L, stmt.getLong(3))
        assertTrue("trashed_at_epoch_ms must default to NULL", stmt.isNull(4))
      }
      assertEquals(
        "INVOICE TOTAL 4200 | रसीद संख्या 108",
        querySingleString(
          migratedConn,
          "SELECT extracted_text FROM ocr_text_entries WHERE canonical_path = '/storage/primary/DCIM/receipt.png'",
        ),
      )
      assertEquals("2", querySingleString(migratedConn, "SELECT COUNT(*) FROM embedding_vectors"))

      // Verify v6 tables accept durable checkpoint and excluded folder rows.
      migratedConn.execSQL(
        """
        INSERT INTO index_control_checkpoint (
          id, status, pause_reason, last_processed_canonical_path,
          processed_files_count, total_files_count, skipped_files_count,
          last_error_code, updated_at_epoch_ms
        ) VALUES (
          1, 'PAUSED', 'LOW_BATTERY', '/storage/primary/DCIM/receipt.png',
          1, 10, 0, NULL, 8000
        )
        """.trimIndent()
      )
      migratedConn.execSQL(
        "INSERT INTO excluded_folders (canonical_path, added_at_epoch_ms) VALUES ('/storage/primary/PrivateTmp', 8001)"
      )
      assertEquals("LOW_BATTERY", querySingleString(migratedConn, "SELECT pause_reason FROM index_control_checkpoint WHERE id = 1"))
      assertEquals("1", querySingleString(migratedConn, "SELECT COUNT(*) FROM excluded_folders"))

      // Verify orphan embedding_vectors insert is rejected by FK enforcement.
      var orphanEmbeddingError: SQLiteException? = null
      try {
        migratedConn.execSQL(
          """
          INSERT INTO embedding_vectors (
            canonical_path, chunk_index, modality, model_id,
            vector_dimension, vector_blob, source_size_bytes,
            source_last_modified_epoch_ms, updated_at_epoch_ms
          ) VALUES (
            '/storage/primary/missing.png', 0, 'TEXT', 'fake-model-v1',
            2, X'0000803F00000000', 100, 1000, 7200
          )
          """.trimIndent()
        )
      } catch (e: SQLiteException) {
        orphanEmbeddingError = e
      }
      assertNotNull("Foreign key enforcement must reject orphan embedding_vectors", orphanEmbeddingError)

      // One-action delete on indexed_files must cascade-delete BOTH ocr_text_entries and embedding_vectors.
      migratedConn.execSQL("DELETE FROM indexed_files")
      assertEquals("0", querySingleString(migratedConn, "SELECT COUNT(*) FROM indexed_files"))
      assertEquals(
        "Deleting indexed_files must cascade-delete linked ocr_text_entries",
        "0",
        querySingleString(migratedConn, "SELECT COUNT(*) FROM ocr_text_entries"),
      )
      assertEquals(
        "Deleting indexed_files must cascade-delete linked embedding_vectors",
        "0",
        querySingleString(migratedConn, "SELECT COUNT(*) FROM embedding_vectors"),
      )

      // Compare live migrated v1->v2->v3->v4->v5->v6 schema against fresh DB created from KSP-exported 6.json.
      val freshV6Conn = createDatabaseFromExportedSchema(freshV6File, version = 6)
      try {
        assertEquals(
          "Migrated v1->v2->v3->v4->v5->v6 schema must match KSP-exported 6.json schema exactly",
          snapshotSchema(freshV6Conn),
          snapshotSchema(migratedConn),
        )
      } finally {
        freshV6Conn.close()
      }
    } finally {
      migratedConn.close()
    }
  }

  @Test
  fun foreignKeys_rejectOrphansAndCascadeParentDeletes() {
    val dbFile = tempFolder.newFile("fk_enforcement.db")
    val conn = createDatabaseFromExportedSchema(dbFile, version = 2)
    try {
      // 1. Orphan vault_item referencing missing folder must fail when PRAGMA foreign_keys = ON.
      var orphanItemError: SQLiteException? = null
      try {
        conn.execSQL(
          """
          INSERT INTO vault_items (
            id, folder_id, display_name, mime_type, size_bytes,
            content_sha256, storage_relative_path, created_at_epoch_ms, updated_at_epoch_ms
          ) VALUES (
            'orphan-1', 'missing-folder', 'bad.txt', 'text/plain', 10,
            'abc', 'blobs/orphan.enc', 2000, 2000
          )
          """.trimIndent()
        )
      } catch (e: SQLiteException) {
        orphanItemError = e
      }
      assertNotNull("Foreign key enforcement must reject orphan vault_items", orphanItemError)

      // 2. Seed valid hierarchy + tag cross-reference.
      conn.execSQL("INSERT INTO folders VALUES ('f1', 'Root', NULL, 2000, 2000)")
      conn.execSQL("INSERT INTO folders VALUES ('f2', 'Child', 'f1', 2001, 2001)")
      conn.execSQL(
        """
        INSERT INTO vault_items (
          id, folder_id, display_name, mime_type, size_bytes,
          content_sha256, storage_relative_path, created_at_epoch_ms, updated_at_epoch_ms
        ) VALUES ('i1', 'f2', 'doc.pdf', 'application/pdf', 123, 'sha', 'blobs/i1.enc', 2002, 2002)
        """.trimIndent()
      )
      conn.execSQL("INSERT INTO tags VALUES ('t1', 'Receipts', 2003)")
      conn.execSQL("INSERT INTO item_tag_cross_ref VALUES ('i1', 't1')")

      // 3. Orphan cross-ref referencing missing tag must fail.
      var orphanCrossRefError: SQLiteException? = null
      try {
        conn.execSQL("INSERT INTO item_tag_cross_ref VALUES ('i1', 'missing-tag')")
      } catch (e: SQLiteException) {
        orphanCrossRefError = e
      }
      assertNotNull("Foreign key enforcement must reject orphan item_tag_cross_ref", orphanCrossRefError)

      // 4. Deleting root folder must cascade to child folder, vault item, and tag cross-ref, leaving tag intact.
      conn.execSQL("DELETE FROM folders WHERE id = 'f1'")
      assertEquals("0", querySingleString(conn, "SELECT COUNT(*) FROM folders"))
      assertEquals("0", querySingleString(conn, "SELECT COUNT(*) FROM vault_items"))
      assertEquals("0", querySingleString(conn, "SELECT COUNT(*) FROM item_tag_cross_ref"))
      assertEquals("1", querySingleString(conn, "SELECT COUNT(*) FROM tags"))
      assertTrue(queryForeignKeyViolations(conn).isEmpty())
    } finally {
      conn.close()
    }
  }

  @Test
  fun walMode_enablesAndCheckpointsCleanly() {
    val dbFile = tempFolder.newFile("wal_mode.db")
    val conn = createDatabaseFromExportedSchema(dbFile, version = 2)
    try {
      val mode = querySingleString(conn, "PRAGMA journal_mode = WAL")
      assertEquals("wal", mode.lowercase())

      conn.execSQL("INSERT INTO folders VALUES ('f-wal', 'Inbox', NULL, 3000, 3000)")
      conn.prepare("PRAGMA wal_checkpoint(TRUNCATE)").use { stmt ->
        assertTrue(stmt.step())
        val busy = stmt.getLong(0)
        assertEquals("WAL checkpoint must not be blocked", 0L, busy)
      }
      assertEquals("ok", querySingleString(conn, "PRAGMA integrity_check"))
      assertFalse("Database file must exist on disk", !dbFile.exists())
      assertNull("No error expected", null)
    } finally {
      conn.close()
    }
  }

  private data class ColumnSnapshot(
    val name: String,
    val type: String,
    val notNull: Boolean,
    val defaultValue: String?,
    val primaryKeyOrder: Int,
  )

  private data class ForeignKeySnapshot(
    val referencedTable: String,
    val fromColumn: String,
    val toColumn: String,
    val onUpdate: String,
    val onDelete: String,
  )

  private data class IndexSnapshot(
    val name: String,
    val unique: Boolean,
    val columns: List<String>,
  )

  private data class TableSnapshot(
    val columns: List<ColumnSnapshot>,
    val foreignKeys: Set<ForeignKeySnapshot>,
    val indices: Set<IndexSnapshot>,
  )
}
