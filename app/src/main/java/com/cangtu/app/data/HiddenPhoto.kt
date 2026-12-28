package com.cangtu.app.data

import androidx.room.ColumnInfo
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
    /** 来源：本机隐藏 or 从云端下载 */
    @ColumnInfo(defaultValue = "0") val source: Int = SOURCE_LOCAL,
    /** > 0 表示已移入 App 内回收站（保留文件，隐私相册里不再显示），值为移入时间 */
    @ColumnInfo(defaultValue = "0") val trashedAt: Long = 0,
    /** 原图是自动识别出的混淆图（隐私相册网格显示解混淆预览并带「混淆」标签） */
    @ColumnInfo(defaultValue = "0") val obfuscated: Boolean = false,
) {
    val photoCategory: PhotoCategory get() = PhotoCategory.fromKey(category)

    companion object {
        const val SOURCE_LOCAL = 0
        const val SOURCE_CLOUD = 1
    }
}
