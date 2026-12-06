package com.theperfect.core.data.db

import androidx.room.Database
import androidx.room.RoomDatabase
import com.theperfect.core.data.dao.EmbeddingVectorDao
import com.theperfect.core.data.dao.FolderDao
import com.theperfect.core.data.dao.IndexControlDao
import com.theperfect.core.data.dao.IndexedFileDao
import com.theperfect.core.data.dao.OcrTextDao
import com.theperfect.core.data.dao.TagDao
import com.theperfect.core.data.dao.VaultItemDao
import com.theperfect.core.data.entity.EmbeddingVectorEntity
import com.theperfect.core.data.entity.ExcludedFolderEntity
import com.theperfect.core.data.entity.FolderEntity
import com.theperfect.core.data.entity.IndexCheckpointEntity
import com.theperfect.core.data.entity.IndexedFileEntity
import com.theperfect.core.data.entity.ItemTagCrossRefEntity
import com.theperfect.core.data.entity.OcrTextEntity
import com.theperfect.core.data.entity.TagEntity
import com.theperfect.core.data.entity.VaultItemEntity

@Database(
  entities = [
    FolderEntity::class,
    VaultItemEntity::class,
    TagEntity::class,
    ItemTagCrossRefEntity::class,
    IndexedFileEntity::class,
    OcrTextEntity::class,
    EmbeddingVectorEntity::class,
    IndexCheckpointEntity::class,
    ExcludedFolderEntity::class,
  ],
  version = ThePerfectDatabase.SCHEMA_VERSION,
  exportSchema = true,
)
abstract class ThePerfectDatabase : RoomDatabase() {
  abstract fun folderDao(): FolderDao

  abstract fun vaultItemDao(): VaultItemDao

  abstract fun tagDao(): TagDao

  abstract fun indexedFileDao(): IndexedFileDao

  abstract fun ocrTextDao(): OcrTextDao

  abstract fun embeddingVectorDao(): EmbeddingVectorDao

  abstract fun indexControlDao(): IndexControlDao

  companion object {
    const val DATABASE_NAME: String = "the_perfect_vault.db"
    const val SCHEMA_VERSION: Int = 6
  }
}
