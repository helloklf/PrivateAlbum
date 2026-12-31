package com.cangtu.app.analysis

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import kotlin.math.max
import kotlin.math.roundToInt

object BitmapLoader {

    /**
     * 解码为软件位图并把长边限制在 maxSide 以内（ImageDecoder 会自动处理 EXIF 方向）。
     * 解码失败返回 null。
     */
    fun decode(resolver: ContentResolver, uri: Uri, maxSide: Int): Bitmap? {
        return try {
            val source = ImageDecoder.createSource(resolver, uri)
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                // ML Kit 与像素读取都需要软件位图，不能用 HARDWARE 分配器
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val w = info.size.width
                val h = info.size.height
                if (w > 0 && h > 0) {
                    val longest = max(w, h)
                    if (longest > maxSide) {
                        val scale = maxSide.toFloat() / longest
                        decoder.setTargetSize(
                            max(1, (w * scale).roundToInt()),
                            max(1, (h * scale).roundToInt()),
                        )
                    }
                }
            }
        } catch (e: Throwable) {
            null
        }
    }

    /** 把位图等比缩放到长边不超过 maxSide；会回收传入的 source，返回缩放后的位图 */
    fun scaleToMaxSide(source: Bitmap, maxSide: Int): Bitmap {
        val w = source.width
        val h = source.height
        val longest = max(w, h)
        if (longest <= maxSide) return source
        val scale = maxSide.toFloat() / longest
        val scaled = Bitmap.createScaledBitmap(
            source,
            max(1, (w * scale).roundToInt()),
            max(1, (h * scale).roundToInt()),
            true,
        )
        if (scaled !== source) source.recycle()
        return scaled
    }
}
