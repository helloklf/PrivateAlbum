package com.cangtu.app.data

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore

/** 回收站里的一张照片（由本 App 移入系统回收站） */
data class TrashedPhoto(
    val mediaId: Long,
    val uri: Uri,
    val displayName: String,
    val dateModified: Long,
    val size: Long,
    val width: Int,
    val height: Int,
    /** 恢复后预计回到的原路径（由回收站里的 .trashed-* 路径去掉前缀还原），用于恢复后主动触发媒体库扫描 */
    val originalPath: String? = null,
)

object TrashScanner {

    /**
     * 查询由本 App 移入系统回收站的照片（Android 11+）。
     * 其他 App 移入回收站的照片对我们不可见；系统会在 30 天后自动彻底清理。
     */
    fun queryTrashed(context: Context): List<TrashedPhoto> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return emptyList()
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.DATE_MODIFIED,
            MediaStore.Images.Media.SIZE,
            MediaStore.Images.Media.WIDTH,
            MediaStore.Images.Media.HEIGHT,
            @Suppress("DEPRECATION") MediaStore.Images.Media.DATA,
        )
        val args = Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_ONLY)
            putStringArray(ContentResolver.QUERY_ARG_SORT_COLUMNS, arrayOf(MediaStore.Images.Media.DATE_MODIFIED))
            putInt(ContentResolver.QUERY_ARG_SORT_DIRECTION, ContentResolver.QUERY_SORT_DIRECTION_DESCENDING)
        }
        val result = ArrayList<TrashedPhoto>()
        context.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            projection,
            args,
            null,
        )?.use { c ->
            val idCol = c.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
            val nameCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
            val modifiedCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_MODIFIED)
            val sizeCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)
            val widthCol = c.getColumnIndex(MediaStore.Images.Media.WIDTH)
            val heightCol = c.getColumnIndex(MediaStore.Images.Media.HEIGHT)
            val dataCol = c.getColumnIndex(MediaStore.Images.Media.DATA)
            while (c.moveToNext()) {
                val id = c.getLong(idCol)
                val data = if (dataCol >= 0) c.getString(dataCol) else null
                result += TrashedPhoto(
                    mediaId = id,
                    uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id),
                    displayName = c.getString(nameCol) ?: "IMG_$id",
                    dateModified = c.getLong(modifiedCol) * 1000L,
                    size = c.getLong(sizeCol),
                    width = if (widthCol >= 0) c.getInt(widthCol) else 0,
                    height = if (heightCol >= 0) c.getInt(heightCol) else 0,
                    originalPath = data?.let { stripTrashedPrefix(it) },
                )
            }
        }
        return result
    }

    /** 系统回收站文件 `.trashed-<过期时间>-<原文件名>` → 恢复后的原路径 */
    private fun stripTrashedPrefix(path: String): String? {
        val slash = path.lastIndexOf('/')
        if (slash <= 0) return null
        val dir = path.substring(0, slash + 1)
        val name = path.substring(slash + 1)
        if (!name.startsWith(".trashed-")) return null
        val rest = name.removePrefix(".trashed-")
        val dash = rest.indexOf('-')
        val origName = if (dash >= 0) rest.substring(dash + 1) else rest
        if (origName.isEmpty()) return null
        return dir + origName
    }
}
