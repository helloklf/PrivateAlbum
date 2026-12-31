package com.cangtu.app.data

import android.net.Uri

/** 相册中的一张图片（来自 MediaStore）。宿主与识别引擎插件共用，不能混淆/改名 */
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
