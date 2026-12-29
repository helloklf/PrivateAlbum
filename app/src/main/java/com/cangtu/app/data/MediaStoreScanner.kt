package com.cangtu.app.data

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore

/** 相册中的一张图片（来自 MediaStore） */
data class MediaItem(
    val id: Long,
    val uri: Uri,
    val displayName: String,
    val bucketName: String?,
    val dateModified: Long,
    val dateTaken: Long,
    val size: Long,
    val width: Int,
    val height: Int,
    /** 媒体库里的实际文件路径；扫描时直接打开文件可省掉每张一次 ContentResolver 跨进程调用 */
    val dataPath: String? = null,
    /** 媒体库索引的 GPS 坐标；没有则为 null */
    val latitude: Double? = null,
    val longitude: Double? = null,
    /** 媒体库索引的 ISO 感光度；0 表示没有 */
    val iso: Int = 0,
    /** 是否为视频（视频 id 用负数编码，避免与图片表的 _ID 冲突） */
    val isVideo: Boolean = false,
    /** 视频时长（毫秒）；图片为 0 */
    val durationMs: Long = 0,
) {
    /** 是否像相机原片：带拍摄时间、ISO 或 GPS 位置（混淆工具输出会抹掉这些元数据） */
    val looksLikeCameraOriginal: Boolean
        get() = dateTaken > 0L || iso > 0 || (
            latitude != null && longitude != null && !(latitude == 0.0 && longitude == 0.0)
            )
    val signature: String
        get() = if (isVideo) {
            "$dateModified:$size:${width}x$height:v:$durationMs"
        } else {
            "$dateModified:$size:${width}x$height"
        }

    /** 从文件名 / 相册名 / 分辨率看像手机截图（含微信、微博、QQ 转存后重新压缩过的截图） */
    fun isScreenshotLike(screenWidth: Int, screenHeight: Int): Boolean {
        val bucket = bucketName?.lowercase().orEmpty()
        val name = displayName.lowercase()
        if (bucket.contains("screenshot") || bucket.contains("截屏") || bucket.contains("屏幕截图")) return true
        if (name.startsWith("screenshot") || name.contains("截屏") || name.contains("屏幕截图")) return true
        if (screenWidth > 0 && screenHeight > 0 && width > 0 && height > 0) {
            val sw = minOf(screenWidth, screenHeight)
            val sh = maxOf(screenWidth, screenHeight)
            val iw = minOf(width, height)
            val ih = maxOf(width, height)
            if (iw == sw && ih == sh) return true
            // 竖长图且宽高比接近本机屏幕（±0.08）：转存/压缩过的手机截图
            val imgRatio = ih.toFloat() / iw
            val screenRatio = sh.toFloat() / sw
            if (height > width && iw >= 900 && kotlin.math.abs(imgRatio - screenRatio) <= 0.08f) return true
        }
        return false
    }
}

object MediaStoreScanner {

    /** 查询设备相册中的全部图片，按修改时间倒序。需要已获得相册读取权限。 */
    fun queryImages(context: Context): List<MediaItem> {
        val projection = mutableListOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.DATE_MODIFIED,
            MediaStore.Images.Media.DATE_TAKEN,
            MediaStore.Images.Media.SIZE,
            MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Images.Media.LATITUDE,
            MediaStore.Images.Media.LONGITUDE,
            "iso",
        )
        @Suppress("DEPRECATION")
        projection += MediaStore.Images.Media.DATA
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            projection += MediaStore.Images.Media.WIDTH
            projection += MediaStore.Images.Media.HEIGHT
            projection += MediaStore.Images.Media.RELATIVE_PATH
        }

        // 排除未完成写入的和已移入系统回收站的照片
        val selectionParts = ArrayList<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            selectionParts += "${MediaStore.MediaColumns.IS_PENDING} = 0"
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            selectionParts += "${MediaStore.MediaColumns.IS_TRASHED} = 0"
        }
        val selection = selectionParts.joinToString(" AND ").ifEmpty { null }

        val result = ArrayList<MediaItem>()
        context.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            projection.toTypedArray(),
            selection,
            null,
            "${MediaStore.Images.Media.DATE_MODIFIED} DESC",
        )?.use { c ->
            val idCol = c.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
            val nameCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
            val modifiedCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_MODIFIED)
            val takenCol = c.getColumnIndex(MediaStore.Images.Media.DATE_TAKEN)
            val sizeCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)
            val bucketCol = c.getColumnIndex(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
            val widthCol = c.getColumnIndex("width")
            val heightCol = c.getColumnIndex("height")
            val dataCol = c.getColumnIndex(MediaStore.Images.Media.DATA)
            val latCol = c.getColumnIndex(MediaStore.Images.Media.LATITUDE)
            val lonCol = c.getColumnIndex(MediaStore.Images.Media.LONGITUDE)
            val isoCol = c.getColumnIndex("iso")
            val relPathCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                c.getColumnIndex(MediaStore.Images.Media.RELATIVE_PATH)
            } else {
                -1
            }

            while (c.moveToNext()) {
                val id = c.getLong(idCol)
                val size = c.getLong(sizeCol)
                if (size <= 0L) continue
                // 兜底：隐私相册目录里的文件绝不能被重新扫回主相册。
                // MediaProvider 可能把 ".PrivateAlbum" 改写成 "_.PrivateAlbum" 且仍保留索引
                // （实测 vivo 与 Motorola Android 16 均如此），这里统一兜底跳过。
                if (relPathCol >= 0) {
                    val rel = c.getString(relPathCol) ?: ""
                    if (rel.split('/').any { it == ".PrivateAlbum" || it == "_.PrivateAlbum" }) continue
                }
                result += MediaItem(
                    id = id,
                    uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id),
                    displayName = c.getString(nameCol) ?: "IMG_$id",
                    bucketName = if (bucketCol >= 0) c.getString(bucketCol) else null,
                    dateModified = c.getLong(modifiedCol) * 1000L,
                    dateTaken = if (takenCol >= 0) c.getLong(takenCol) else 0L,
                    size = size,
                    width = if (widthCol >= 0) c.getInt(widthCol) else 0,
                    height = if (heightCol >= 0) c.getInt(heightCol) else 0,
                    dataPath = if (dataCol >= 0) c.getString(dataCol) else null,
                    latitude = if (latCol >= 0 && !c.isNull(latCol)) c.getDouble(latCol) else null,
                    longitude = if (lonCol >= 0 && !c.isNull(lonCol)) c.getDouble(lonCol) else null,
                    iso = if (isoCol >= 0 && !c.isNull(isoCol)) c.getInt(isoCol) else 0,
                )
            }
        }
        return result
    }

    /**
     * 查询设备相册中的全部视频，按修改时间倒序。需要已获得视频读取权限。
     * 视频的 mediaId 取负数（-videoId），与图片表的主键空间隔离，避免两种媒体 _ID 冲突。
     */
    fun queryVideos(context: Context): List<MediaItem> {
        val projection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.DATE_MODIFIED,
            MediaStore.Video.Media.DATE_TAKEN,
            MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Video.Media.WIDTH,
            MediaStore.Video.Media.HEIGHT,
            MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.DATA,
            MediaStore.Video.Media.RELATIVE_PATH,
        )
        // 排除未完成写入的和已移入系统回收站的视频
        val selectionParts = ArrayList<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            selectionParts += "${MediaStore.MediaColumns.IS_PENDING} = 0"
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            selectionParts += "${MediaStore.MediaColumns.IS_TRASHED} = 0"
        }
        val selection = selectionParts.joinToString(" AND ").ifEmpty { null }

        val result = ArrayList<MediaItem>()
        context.contentResolver.query(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            projection,
            selection,
            null,
            "${MediaStore.Video.Media.DATE_MODIFIED} DESC",
        )?.use { c ->
            val idCol = c.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
            val nameCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
            val modifiedCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_MODIFIED)
            val takenCol = c.getColumnIndex(MediaStore.Video.Media.DATE_TAKEN)
            val sizeCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
            val bucketCol = c.getColumnIndex(MediaStore.Video.Media.BUCKET_DISPLAY_NAME)
            val widthCol = c.getColumnIndex(MediaStore.Video.Media.WIDTH)
            val heightCol = c.getColumnIndex(MediaStore.Video.Media.HEIGHT)
            val durationCol = c.getColumnIndex(MediaStore.Video.Media.DURATION)
            val dataCol = c.getColumnIndex(MediaStore.Video.Media.DATA)
            val relPathCol = c.getColumnIndex(MediaStore.Video.Media.RELATIVE_PATH)

            while (c.moveToNext()) {
                val videoId = c.getLong(idCol)
                val size = c.getLong(sizeCol)
                if (videoId <= 0L || size <= 0L) continue
                // 隐私相册目录里的视频同样不能被重新扫回主相册
                if (relPathCol >= 0) {
                    val rel = c.getString(relPathCol) ?: ""
                    if (rel.split('/').any { it == ".PrivateAlbum" || it == "_.PrivateAlbum" }) continue
                }
                result += MediaItem(
                    id = -videoId,
                    uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, videoId),
                    displayName = c.getString(nameCol) ?: "VID_$videoId",
                    bucketName = if (bucketCol >= 0) c.getString(bucketCol) else null,
                    dateModified = c.getLong(modifiedCol) * 1000L,
                    dateTaken = if (takenCol >= 0) c.getLong(takenCol) else 0L,
                    size = size,
                    width = if (widthCol >= 0) c.getInt(widthCol) else 0,
                    height = if (heightCol >= 0) c.getInt(heightCol) else 0,
                    dataPath = if (dataCol >= 0) c.getString(dataCol) else null,
                    isVideo = true,
                    durationMs = if (durationCol >= 0 && !c.isNull(durationCol)) c.getLong(durationCol) else 0L,
                )
            }
        }
        return result
    }
}
