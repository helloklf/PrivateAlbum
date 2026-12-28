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

    /** 只取模型判断的类别：改标签时用来判断是否等价于撤销校正，避免整表读取 */
    @Query("SELECT category FROM photos WHERE mediaId = :mediaId LIMIT 1")
    suspend fun getCategoryOf(mediaId: Long): String?

    @Query("UPDATE photos SET userLabel = :label, userLabelAt = :at WHERE mediaId = :mediaId")
    suspend fun setUserLabel(mediaId: Long, label: String?, at: Long?)

    // ---- 隐私相册（已隐藏的照片） ----

    @Query("SELECT * FROM hidden_photos WHERE trashedAt = 0 ORDER BY hiddenAt DESC")
    fun observeHidden(): Flow<List<HiddenPhotoEntity>>

    @Query("SELECT * FROM hidden_photos WHERE trashedAt = 0")
    suspend fun getHidden(): List<HiddenPhotoEntity>

    /** 隐私相册回收站（App 内回收站，文件仍保留在隐藏目录） */
    @Query("SELECT * FROM hidden_photos WHERE trashedAt > 0 ORDER BY trashedAt DESC")
    fun observeHiddenTrash(): Flow<List<HiddenPhotoEntity>>

    @Query("SELECT * FROM hidden_photos WHERE trashedAt > 0 ORDER BY trashedAt DESC")
    suspend fun getHiddenTrash(): List<HiddenPhotoEntity>

    /** 静默移入隐私相册回收站（保留文件与记录，隐私相册不再显示） */
    @Query("UPDATE hidden_photos SET trashedAt = :at WHERE hiddenPath IN (:paths) AND trashedAt = 0")
    suspend fun markHiddenTrashed(paths: List<String>, at: Long)

    /** 从隐私相册回收站恢复回隐私相册；恢复后视为本机照片，不再参与云端删除自动清理 */
    @Query("UPDATE hidden_photos SET trashedAt = 0, source = 0 WHERE hiddenPath IN (:paths) AND trashedAt > 0")
    suspend fun restoreHiddenFromTrash(paths: List<String>)

    /** 更新照片来源（本机 / 云端下载） */
    @Query("UPDATE hidden_photos SET source = :source WHERE hiddenPath IN (:paths)")
    suspend fun setHiddenSource(paths: List<String>, source: Int)

    @Upsert
    suspend fun upsertHidden(items: List<HiddenPhotoEntity>)

    @Query("DELETE FROM hidden_photos WHERE hiddenPath IN (:paths)")
    suspend fun deleteHidden(paths: List<String>)

    // ---- 中移云盘备份记录 ----

    @Query("SELECT * FROM cloud_backups")
    fun observeCloudBackups(): Flow<List<CloudBackupEntity>>

    @Query("SELECT * FROM cloud_backups")
    suspend fun getCloudBackups(): List<CloudBackupEntity>

    @Upsert
    suspend fun upsertCloudBackup(item: CloudBackupEntity)

    @Upsert
    suspend fun upsertCloudBackups(items: List<CloudBackupEntity>)

    /** 云端批量下载落库：一次事务写入隐藏照片记录和对应云端备份记录，减少逐张触发的界面刷新 */
    @Transaction
    suspend fun commitCloudDownloads(hidden: List<HiddenPhotoEntity>, backups: List<CloudBackupEntity>) {
        hidden.chunked(500).forEach { upsertHidden(it) }
        backups.chunked(500).forEach { upsertCloudBackups(it) }
    }

    @Query("DELETE FROM cloud_backups WHERE mediaId IN (:ids)")
    suspend fun deleteCloudBackups(ids: List<Long>)
}
