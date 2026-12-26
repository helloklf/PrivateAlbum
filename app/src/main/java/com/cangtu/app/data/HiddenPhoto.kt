package com.cangtu.app.data

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * 已隐藏到私密目录的照片（.nomedia 目录，不被媒体库索引）。
 * 记录原始路径，恢复时挪回原位；分类是隐藏时的分组，保持不变。
 */
@Entity(tableName = "hidden_photos")
data class HiddenPhotoEntity(
    @PrimaryKey val hiddenPath: String,
    val originalPath: String,
    val displayName: String,
    val category: String,
    val mediaId: Long,
    val size: Long,
    val dateModified: Long,
    val hiddenAt: Long,
) {
    val photoCategory: PhotoCategory get() = PhotoCategory.fromKey(category)
}
