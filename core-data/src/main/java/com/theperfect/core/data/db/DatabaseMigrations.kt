package com.theperfect.core.data.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Explicit, non-destructive Room database migrations.
 * Every migration listed in [ALL] must have an automated migration verification test.
 */
object DatabaseMigrations {

  val MIGRATION_1_2_STATEMENTS: List<String> = listOf(
    "ALTER TABLE `vault_items` ADD COLUMN `is_trashed` INTEGER NOT NULL DEFAULT 0",
    "ALTER TABLE `vault_items` ADD COLUMN `trashed_at_epoch_ms` INTEGER DEFAULT NULL",
    "CREATE INDEX IF NOT EXISTS `index_vault_items_folder_id_is_trashed` ON `vault_items` (`folder_id`, `is_trashed`)",
    "CREATE TABLE IF NOT EXISTS `tags` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `created_at_epoch_ms` INTEGER NOT NULL, PRIMARY KEY(`id`))",
    "CREATE UNIQUE INDEX IF NOT EXISTS `index_tags_name` ON `tags` (`name`)",
    "CREATE TABLE IF NOT EXISTS `item_tag_cross_ref` (`item_id` TEXT NOT NULL, `tag_id` TEXT NOT NULL, PRIMARY KEY(`item_id`, `tag_id`), FOREIGN KEY(`item_id`) REFERENCES `vault_items`(`id`) ON UPDATE CASCADE ON DELETE CASCADE , FOREIGN KEY(`tag_id`) REFERENCES `tags`(`id`) ON UPDATE CASCADE ON DELETE CASCADE )",
    "CREATE INDEX IF NOT EXISTS `index_item_tag_cross_ref_item_id` ON `item_tag_cross_ref` (`item_id`)",
    "CREATE INDEX IF NOT EXISTS `index_item_tag_cross_ref_tag_id` ON `item_tag_cross_ref` (`tag_id`)",
  )

  val MIGRATION_2_3_STATEMENTS: List<String> = listOf(
    "CREATE TABLE IF NOT EXISTS `indexed_files` (`canonical_path` TEXT NOT NULL, `volume_id` TEXT NOT NULL, `display_name` TEXT NOT NULL, `mime_type` TEXT NOT NULL, `media_type` TEXT NOT NULL, `size_bytes` INTEGER NOT NULL, `last_modified_epoch_ms` INTEGER NOT NULL, `indexed_at_epoch_ms` INTEGER NOT NULL, PRIMARY KEY(`canonical_path`))",
    "CREATE INDEX IF NOT EXISTS `index_indexed_files_volume_id` ON `indexed_files` (`volume_id`)",
    "CREATE INDEX IF NOT EXISTS `index_indexed_files_media_type` ON `indexed_files` (`media_type`)",
    "CREATE INDEX IF NOT EXISTS `index_indexed_files_last_modified_epoch_ms` ON `indexed_files` (`last_modified_epoch_ms`)",
  )

  val MIGRATION_3_4_STATEMENTS: List<String> = listOf(
    "CREATE TABLE IF NOT EXISTS `ocr_text_entries` (`canonical_path` TEXT NOT NULL, `source_size_bytes` INTEGER NOT NULL, `source_last_modified_epoch_ms` INTEGER NOT NULL, `readiness_status` TEXT NOT NULL, `extracted_text` TEXT NOT NULL, `detected_scripts` TEXT NOT NULL, `pages_processed` INTEGER NOT NULL, `pages_total` INTEGER NOT NULL, `error_code` TEXT, `updated_at_epoch_ms` INTEGER NOT NULL, PRIMARY KEY(`canonical_path`), FOREIGN KEY(`canonical_path`) REFERENCES `indexed_files`(`canonical_path`) ON UPDATE CASCADE ON DELETE CASCADE )",
    "CREATE INDEX IF NOT EXISTS `index_ocr_text_entries_readiness_status` ON `ocr_text_entries` (`readiness_status`)",
    "CREATE INDEX IF NOT EXISTS `index_ocr_text_entries_updated_at_epoch_ms` ON `ocr_text_entries` (`updated_at_epoch_ms`)",
  )

  val MIGRATION_4_5_STATEMENTS: List<String> = listOf(
    "CREATE TABLE IF NOT EXISTS `embedding_vectors` (`canonical_path` TEXT NOT NULL, `chunk_index` INTEGER NOT NULL, `modality` TEXT NOT NULL, `model_id` TEXT NOT NULL, `vector_dimension` INTEGER NOT NULL, `vector_blob` BLOB NOT NULL, `source_size_bytes` INTEGER NOT NULL, `source_last_modified_epoch_ms` INTEGER NOT NULL, `updated_at_epoch_ms` INTEGER NOT NULL, PRIMARY KEY(`canonical_path`, `chunk_index`, `modality`), FOREIGN KEY(`canonical_path`) REFERENCES `indexed_files`(`canonical_path`) ON UPDATE CASCADE ON DELETE CASCADE )",
    "CREATE INDEX IF NOT EXISTS `index_embedding_vectors_canonical_path` ON `embedding_vectors` (`canonical_path`)",
    "CREATE INDEX IF NOT EXISTS `index_embedding_vectors_modality_model_id` ON `embedding_vectors` (`modality`, `model_id`)",
    "CREATE INDEX IF NOT EXISTS `index_embedding_vectors_updated_at_epoch_ms` ON `embedding_vectors` (`updated_at_epoch_ms`)",
  )

  val MIGRATION_5_6_STATEMENTS: List<String> = listOf(
    "CREATE TABLE IF NOT EXISTS `index_control_checkpoint` (`id` INTEGER NOT NULL, `status` TEXT NOT NULL, `pause_reason` TEXT NOT NULL, `last_processed_canonical_path` TEXT, `processed_files_count` INTEGER NOT NULL, `total_files_count` INTEGER NOT NULL, `skipped_files_count` INTEGER NOT NULL, `last_error_code` TEXT, `updated_at_epoch_ms` INTEGER NOT NULL, PRIMARY KEY(`id`))",
    "CREATE TABLE IF NOT EXISTS `excluded_folders` (`canonical_path` TEXT NOT NULL, `added_at_epoch_ms` INTEGER NOT NULL, PRIMARY KEY(`canonical_path`))",
  )

  val MIGRATION_1_2: Migration = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
      db.execSQL("PRAGMA foreign_keys = ON")
      for (statement in MIGRATION_1_2_STATEMENTS) {
        db.execSQL(statement)
      }
    }
  }

  val MIGRATION_2_3: Migration = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
      db.execSQL("PRAGMA foreign_keys = ON")
      for (statement in MIGRATION_2_3_STATEMENTS) {
        db.execSQL(statement)
      }
    }
  }

  val MIGRATION_3_4: Migration = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
      db.execSQL("PRAGMA foreign_keys = ON")
      for (statement in MIGRATION_3_4_STATEMENTS) {
        db.execSQL(statement)
      }
    }
  }

  val MIGRATION_4_5: Migration = object : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
      db.execSQL("PRAGMA foreign_keys = ON")
      for (statement in MIGRATION_4_5_STATEMENTS) {
        db.execSQL(statement)
      }
    }
  }

  val MIGRATION_5_6: Migration = object : Migration(5, 6) {
    override fun migrate(db: SupportSQLiteDatabase) {
      db.execSQL("PRAGMA foreign_keys = ON")
      for (statement in MIGRATION_5_6_STATEMENTS) {
        db.execSQL(statement)
      }
    }
  }

  val ALL: Array<Migration> = arrayOf(
    MIGRATION_1_2,
    MIGRATION_2_3,
    MIGRATION_3_4,
    MIGRATION_4_5,
    MIGRATION_5_6,
  )
}
