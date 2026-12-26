package com.cangtu.app.data

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface PhotoDao {

    @Query("SELECT * FROM photos ORDER BY dateModified DESC")
    fun observeAll(): Flow<List<PhotoEntity>>

    @Query("SELECT mediaId, signature FROM photos")
    suspend fun getSignatures(): List<PhotoSignature>

    @Query("SELECT * FROM photos")
    suspend fun getAll(): List<PhotoEntity>

    @Upsert
    suspend fun upsert(photo: PhotoEntity)

    @Upsert
    suspend fun upsertAll(photos: List<PhotoEntity>)

    @Query("DELETE FROM photos WHERE mediaId IN (:ids)")
    suspend fun deleteByIds(ids: List<Long>)

    @Query("DELETE FROM photos")
    suspend fun clear()

    @Query("UPDATE photos SET userLabel = :label, userLabelAt = :at WHERE mediaId = :mediaId")
    suspend fun setUserLabel(mediaId: Long, label: String?, at: Long?)

    // ---- 隐私相册（已隐藏的照片） ----

    @Query("SELECT * FROM hidden_photos ORDER BY hiddenAt DESC")
    fun observeHidden(): Flow<List<HiddenPhotoEntity>>

    @Query("SELECT * FROM hidden_photos")
    suspend fun getHidden(): List<HiddenPhotoEntity>

    @Upsert
    suspend fun upsertHidden(items: List<HiddenPhotoEntity>)

    @Query("DELETE FROM hidden_photos WHERE hiddenPath IN (:paths)")
    suspend fun deleteHidden(paths: List<String>)
}
