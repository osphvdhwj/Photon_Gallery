package com.inferno.gallery.data.ai

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Entity(
    tableName = "aesthetic_scores",
    indices = [Index(value = ["score"]), Index(value = ["scoredAt"])]
)
data class AestheticScoreEntity(
    @androidx.room.PrimaryKey val mediaUri: String,
    val score: Float,
    val scoredAt: Long,
    val sourceDateModified: Long,
    val modelVersion: String
)

@Dao
interface AestheticScoreDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(score: AestheticScoreEntity)

    @Query("SELECT * FROM aesthetic_scores ORDER BY score DESC, scoredAt DESC LIMIT :limit")
    suspend fun getTop(limit: Int = 100): List<AestheticScoreEntity>

    @Query("SELECT * FROM aesthetic_scores")
    suspend fun getAll(): List<AestheticScoreEntity>

    @Query("SELECT COUNT(*) FROM aesthetic_scores")
    suspend fun getScoredCount(): Int
}
