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

  val MIGRATION_1_2: Migration = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
      db.execSQL("PRAGMA foreign_keys = ON")
      for (statement in MIGRATION_1_2_STATEMENTS) {
        db.execSQL(statement)
      }
    }
  }

  val ALL: Array<Migration> = arrayOf(
    MIGRATION_1_2,
  )
}
