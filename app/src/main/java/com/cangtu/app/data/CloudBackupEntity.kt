package com.cangtu.app.data

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * 已备份到 139 云盘的照片记录（按隐藏照片的 mediaId 记录）。
 * 云端保留原文件；恢复/删除隐藏照片不会删云端备份，只用于本地做增量跳过。
 */
@Entity(tableName = "cloud_backups")
data class CloudBackupEntity(
    @PrimaryKey val mediaId: Long,
    val name: String,
    val size: Long,
    val sha256: String,
    val category: String,
    val remoteFileId: String,
    val remoteName: String,
    val backedUpAt: Long,
)
