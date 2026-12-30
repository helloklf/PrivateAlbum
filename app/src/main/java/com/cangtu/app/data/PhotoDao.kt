package com.cangtu.app.data

import androidx.room.Dao
import androidx.room.Insert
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
    suspend fun deletePhotoRows(ids: List<Long>)

    @Query("DELETE FROM photo_group_items WHERE mediaId IN (:ids)")
    suspend fun deletePhotoGroupItemsByIds(ids: List<Long>)

    @Query("DELETE FROM photo_groups WHERE id NOT IN (SELECT DISTINCT groupId FROM photo_group_items)")
    suspend fun deleteEmptyPhotoGroups()

    /** 删除照片时同步清理手动分组成员关系，并移除空了的分组 */
    @Transaction
    suspend fun deleteByIds(ids: List<Long>) {
        if (ids.isEmpty()) return
        ids.chunked(500).forEach { chunk ->
            deletePhotoRows(chunk)
            deletePhotoGroupItemsByIds(chunk)
        }
        deleteEmptyPhotoGroups()
    }

    /** 隐藏分批落库（事务内写入隐藏记录并从主相册表删除），批量提交减少 UI 刷新与中途丢失风险 */
    @Transaction
    suspend fun commitHidden(rows: List<HiddenPhotoEntity>, removedPhotoIds: List<Long>) {
        rows.chunked(500).forEach { upsertHidden(it) }
        removedPhotoIds.chunked(500).forEach { deleteByIds(it) }
    }

    @Query("DELETE FROM photos")
    suspend fun clear()

    /** 只取当前自定义标签：再次点击同一分类时用来判断是否取消自定义，避免整表读取 */
    @Query("SELECT userLabel FROM photos WHERE mediaId = :mediaId LIMIT 1")
    suspend fun getUserLabelOf(mediaId: Long): String?

    @Query("UPDATE photos SET userLabel = :label, userLabelAt = :at WHERE mediaId = :mediaId")
    suspend fun setUserLabel(mediaId: Long, label: String?, at: Long?)

    /** 批量设置自定义分组（多选后统一指定分类） */
    @Query("UPDATE photos SET userLabel = :label, userLabelAt = :at WHERE mediaId IN (:ids)")
    suspend fun setUserLabels(ids: List<Long>, label: String?, at: Long?)

    // ---- 相似图片特征索引 ----

    /** 还没有特征向量的图片（视频不参与）；签名变化时重新分析会顺带重算 */
    @Query("SELECT * FROM photos WHERE isVideo = 0 AND embedding IS NULL")
    suspend fun getPhotosMissingEmbedding(): List<PhotoEntity>

    /** 写入特征向量；只在照片文件签名未变化时更新，避免覆盖并发重新分析写出的新结果 */
    @Query("UPDATE photos SET embedding = :embedding WHERE mediaId = :mediaId AND signature = :signature")
    suspend fun setEmbeddingIfUnchanged(mediaId: Long, signature: String, embedding: ByteArray?)

    /** 补齐历史照片的拍摄地点（扫描时从媒体库经纬度同步） */
    @Query("UPDATE photos SET latitude = :latitude, longitude = :longitude WHERE mediaId = :mediaId")
    suspend fun setLocation(mediaId: Long, latitude: Double?, longitude: Double?)

    // ---- 内容哈希（相册瘦身比对云端副本复用） ----

    @Query("SELECT mediaId, signature, sha256 FROM photos")
    suspend fun getPhotoHashInfos(): List<PhotoHashInfo>

    /** 回写内容哈希；只在照片签名未变化时更新，避免覆盖并发重新分析写出的新结果 */
    @Query("UPDATE photos SET sha256 = :sha256 WHERE mediaId = :mediaId AND signature = :signature")
    suspend fun setSha256IfUnchanged(mediaId: Long, signature: String, sha256: String?)

    @Transaction
    suspend fun setSha256Batch(items: List<PhotoHashUpdate>) {
        for (item in items) setSha256IfUnchanged(item.mediaId, item.signature, item.sha256)
    }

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

    /** 移动分组后在同一事务里删除旧路径记录、写入更新后的新路径/新分类记录 */
    @Transaction
    suspend fun replaceHiddenPhotos(oldPaths: List<String>, updated: List<HiddenPhotoEntity>) {
        if (oldPaths.isNotEmpty()) oldPaths.chunked(500).forEach { deleteHidden(it) }
        if (updated.isNotEmpty()) updated.chunked(500).forEach { upsertHidden(it) }
    }

    // ---- 中移云盘备份记录 ----

    @Query("SELECT * FROM cloud_backups")
    fun observeCloudBackups(): Flow<List<CloudBackupEntity>>

    @Query("SELECT * FROM cloud_backups")
    suspend fun getCloudBackups(): List<CloudBackupEntity>

    /** 云备份记录里最小的 mediaId：外部导入隐私相册分配负数 id 时避开，防止撞上历史遗留记录 */
    @Query("SELECT MIN(mediaId) FROM cloud_backups")
    suspend fun minCloudBackupMediaId(): Long?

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

    /** 隐私相册移动分组后，把本地备份记录的分类同步改成新分组 */
    @Query("UPDATE cloud_backups SET category = :category WHERE mediaId IN (:ids)")
    suspend fun updateCloudBackupCategory(ids: List<Long>, category: String)

    // ---- 手动分组 ----

    @Query("SELECT * FROM photo_groups ORDER BY createdAt ASC, id ASC")
    fun observePhotoGroups(): Flow<List<PhotoGroupEntity>>

    @Query("SELECT * FROM photo_group_items")
    fun observePhotoGroupItems(): Flow<List<PhotoGroupItemEntity>>

    @Query("SELECT name FROM photo_groups")
    suspend fun getPhotoGroupNames(): List<String>

    /** 旧版自动命名的「套图 N」迁移成「图集 N」（仅纯数字后缀，用户自定义名称不动） */
    @Query(
        "UPDATE photo_groups SET name = '图集 ' || substr(name, 4) " +
            "WHERE substr(name, 1, 3) = '套图 ' AND substr(name, 4) <> '' AND substr(name, 4) NOT GLOB '*[^0-9]*'",
    )
    suspend fun renameLegacyAutoGroupNames()

    @Insert
    suspend fun insertPhotoGroup(group: PhotoGroupEntity): Long

    @Upsert
    suspend fun upsertPhotoGroupItems(items: List<PhotoGroupItemEntity>)

    @Query("DELETE FROM photo_group_items WHERE groupId = :groupId")
    suspend fun deletePhotoGroupItemsByGroup(groupId: Long)

    @Query("DELETE FROM photo_groups WHERE id = :groupId")
    suspend fun deletePhotoGroupRow(groupId: Long)

    @Transaction
    suspend fun dissolvePhotoGroup(groupId: Long) {
        deletePhotoGroupItemsByGroup(groupId)
        deletePhotoGroupRow(groupId)
    }

    /**
     * 创建手动分组：把选中的照片归入新组；已在其它组的照片会被移到新组，
     * 因此变空的原分组会一起清理掉。
     */
    @Transaction
    suspend fun createPhotoGroup(name: String, mediaIds: List<Long>, coverMediaId: Long?): Long {
        val groupId = insertPhotoGroup(
            PhotoGroupEntity(name = name, coverMediaId = coverMediaId, createdAt = System.currentTimeMillis()),
        )
        mediaIds.chunked(500).forEach { chunk ->
            upsertPhotoGroupItems(chunk.map { PhotoGroupItemEntity(it, groupId) })
        }
        deleteEmptyPhotoGroups()
        return groupId
    }

    /**
     * 把照片移入已有图集：已在其它图集的照片会从原套移出（mediaId 是主键，直接覆盖归属），
     * 变空的原图集会一并清理。
     */
    @Transaction
    suspend fun addPhotosToPhotoGroup(groupId: Long, mediaIds: List<Long>) {
        if (mediaIds.isEmpty()) return
        mediaIds.chunked(500).forEach { chunk ->
            upsertPhotoGroupItems(chunk.map { PhotoGroupItemEntity(it, groupId) })
        }
        deleteEmptyPhotoGroups()
    }

    @Query("SELECT name FROM photo_groups WHERE id = :groupId LIMIT 1")
    suspend fun getPhotoGroupName(groupId: Long): String?

    @Query("UPDATE photo_groups SET name = :name WHERE id = :groupId")
    suspend fun renamePhotoGroup(groupId: Long, name: String)

    /** 把照片移出所在图集（不删除照片）；空掉的图集一起清理 */
    @Transaction
    suspend fun removePhotosFromPhotoGroup(mediaIds: List<Long>) {
        if (mediaIds.isEmpty()) return
        mediaIds.chunked(500).forEach { deletePhotoGroupItemsByIds(it) }
        deleteEmptyPhotoGroups()
    }
}
