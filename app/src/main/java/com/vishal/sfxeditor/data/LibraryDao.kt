package com.vishal.sfxeditor.data

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface LibraryDao {

    // Audio assets
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAsset(asset: AudioAssetEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAssets(assets: List<AudioAssetEntity>)

    @Update
    suspend fun updateAsset(asset: AudioAssetEntity)

    @Update
    suspend fun updateAssets(assets: List<AudioAssetEntity>)

    @Delete
    suspend fun deleteAsset(asset: AudioAssetEntity)

    @Query("DELETE FROM audio_assets WHERE id IN (:ids)")
    suspend fun deleteAssetsByIds(ids: List<String>)

    @Query("UPDATE audio_assets SET categoryId = :categoryId WHERE id IN (:ids)")
    suspend fun moveAssetsToCategory(ids: List<String>, categoryId: String?)

    @Query("UPDATE audio_assets SET isFavorite = :fav WHERE id IN (:ids)")
    suspend fun setFavoritesForIds(ids: List<String>, fav: Boolean)

    @Query("SELECT * FROM audio_assets ORDER BY fileName COLLATE NOCASE ASC")
    fun getAllAssets(): Flow<List<AudioAssetEntity>>

    @Query("SELECT * FROM audio_assets ORDER BY fileName COLLATE NOCASE ASC")
    suspend fun getAllAssetsSnapshot(): List<AudioAssetEntity>

    @Query("SELECT sha256 FROM audio_assets")
    suspend fun getAllHashes(): List<String>

    /**
     * 10,000-file Zero-Lag SQLite Paginated Query:
     * Filtering, duration bounds, favorites, search, and LIMIT all execute in SQLite C++
     * so Compose only ever renders the active page window.
     */
    @Query("""
        SELECT * FROM audio_assets
        WHERE assetType = :type
        AND (:filterByCategory = 0 OR categoryId IN (:categoryIds))
        AND (:favoritesOnly = 0 OR isFavorite = 1)
        AND (:query = '' OR fileName LIKE '%' || :query || '%' OR tagsJson LIKE '%' || :query || '%')
        AND durationMs >= :minDurationMs
        AND (:maxDurationMs <= 0 OR durationMs <= :maxDurationMs)
        ORDER BY
            CASE WHEN :sortBy = 'newest' THEN importedAt END DESC,
            CASE WHEN :sortBy = 'duration' THEN durationMs END DESC,
            fileName COLLATE NOCASE ASC
        LIMIT :limit
    """)
    fun queryAssetsPaged(
        type: String,
        filterByCategory: Int,
        categoryIds: List<String>,
        favoritesOnly: Int,
        query: String,
        minDurationMs: Long,
        maxDurationMs: Long,
        sortBy: String,
        limit: Int
    ): Flow<List<AudioAssetEntity>>

    @Query("""
        SELECT COUNT(*) FROM audio_assets
        WHERE assetType = :type
        AND (:filterByCategory = 0 OR categoryId IN (:categoryIds))
        AND (:favoritesOnly = 0 OR isFavorite = 1)
        AND (:query = '' OR fileName LIKE '%' || :query || '%' OR tagsJson LIKE '%' || :query || '%')
        AND durationMs >= :minDurationMs
        AND (:maxDurationMs <= 0 OR durationMs <= :maxDurationMs)
    """)
    fun countAssetsFiltered(
        type: String,
        filterByCategory: Int,
        categoryIds: List<String>,
        favoritesOnly: Int,
        query: String,
        minDurationMs: Long,
        maxDurationMs: Long
    ): Flow<Int>

    @Query("SELECT COUNT(*) FROM audio_assets WHERE assetType = :type")
    fun countByType(type: String): Flow<Int>

    @Query("SELECT * FROM audio_assets WHERE sha256 = :hash LIMIT 1")
    suspend fun findByHash(hash: String): AudioAssetEntity?

    @Query("SELECT * FROM audio_assets WHERE id = :id LIMIT 1")
    suspend fun getAssetById(id: String): AudioAssetEntity?

    @Query("SELECT COUNT(*) FROM audio_assets")
    suspend fun getAssetCount(): Int

    // Categories
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertCategory(category: AudioCategoryEntity)

    @Update
    suspend fun updateCategory(category: AudioCategoryEntity)

    @Delete
    suspend fun deleteCategory(category: AudioCategoryEntity)

    @Query("SELECT * FROM audio_categories ORDER BY sortOrder ASC, name COLLATE NOCASE ASC")
    fun getAllCategories(): Flow<List<AudioCategoryEntity>>

    @Query("SELECT * FROM audio_categories ORDER BY sortOrder ASC, name COLLATE NOCASE ASC")
    suspend fun getAllCategoriesSnapshot(): List<AudioCategoryEntity>

    @Query("SELECT * FROM audio_categories WHERE assetType = :type ORDER BY sortOrder ASC, name COLLATE NOCASE ASC")
    fun getCategoriesByType(type: String): Flow<List<AudioCategoryEntity>>

    @Query("SELECT * FROM audio_categories WHERE parentId = :parentId ORDER BY sortOrder ASC, name COLLATE NOCASE ASC")
    fun getChildCategories(parentId: String): Flow<List<AudioCategoryEntity>>

    @Query("SELECT * FROM audio_categories WHERE id = :id LIMIT 1")
    suspend fun getCategoryById(id: String): AudioCategoryEntity?
}
