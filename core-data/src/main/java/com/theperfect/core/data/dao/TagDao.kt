package com.theperfect.core.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.theperfect.core.data.entity.ItemTagCrossRefEntity
import com.theperfect.core.data.entity.TagEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface TagDao {
  @Query(
    """
    SELECT t.* FROM tags t
    INNER JOIN item_tag_cross_ref ref ON ref.tag_id = t.id
    WHERE ref.item_id = :itemId
    ORDER BY t.name ASC
    """
  )
  fun observeTagsForItem(itemId: String): Flow<List<TagEntity>>

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertTag(tag: TagEntity)

  @Insert(onConflict = OnConflictStrategy.IGNORE)
  suspend fun attachTag(crossRef: ItemTagCrossRefEntity)

  @Query("DELETE FROM item_tag_cross_ref WHERE item_id = :itemId AND tag_id = :tagId")
  suspend fun detachTag(
    itemId: String,
    tagId: String,
  )
}
