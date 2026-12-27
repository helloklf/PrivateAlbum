package com.cangtu.app.data

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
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

    /** 隐藏分批落库（事务内写入隐藏记录并从主相册表删除），批量提交减少 UI 刷新与中途丢失风险 */
    @Transaction
    suspend fun commitHidden(rows: List<HiddenPhotoEntity>, removedPhotoIds: List<Long>) {
        rows.chunked(500).forEach { upsertHidden(it) }
        removedPhotoIds.chunked(500).forEach { deleteByIds(it) }
    }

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

    // ---- 139 云盘备份记录 ----

    @Query("SELECT * FROM cloud_backups")
    fun observeCloudBackups(): Flow<List<CloudBackupEntity>>

    @Query("SELECT * FROM cloud_backups")
    suspend fun getCloudBackups(): List<CloudBackupEntity>

    @Upsert
    suspend fun upsertCloudBackup(item: CloudBackupEntity)

    @Query("DELETE FROM cloud_backups WHERE mediaId IN (:ids)")
    suspend fun deleteCloudBackups(ids: List<Long>)
}
