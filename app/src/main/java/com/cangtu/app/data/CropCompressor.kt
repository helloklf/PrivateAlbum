package com.cangtu.app.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Rect
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import com.cangtu.app.image.NormalizedRect
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 本地裁剪压缩工具：按归一化裁剪框（相对已按 EXIF 方向纠正后的显示画面）
 * 解码原图、裁剪并编码为 PNG / JPG 输出，同时提供保存前的体积估算。
 */
object CropCompressor {
    const val FORMAT_JPG = "jpg"
    const val FORMAT_PNG = "png"

    /** 估算用的最长边采样尺寸（越大估算越准，越小越快） */
    private const val ESTIMATE_SAMPLE_SIDE = 1024

    /** 把归一化裁剪框换算成原图像素矩形（至少 1×1 像素） */
    fun pixelRect(srcW: Int, srcH: Int, crop: NormalizedRect): Rect {
        val l = (crop.left * srcW).roundToInt().coerceIn(0, max(0, srcW - 1))
        val t = (crop.top * srcH).roundToInt().coerceIn(0, max(0, srcH - 1))
        val r = (crop.right * srcW).roundToInt().coerceIn(l + 1, srcW)
        val b = (crop.bottom * srcH).roundToInt().coerceIn(t + 1, srcH)
        return Rect(l, t, r, b)
    }

    /** 读取图片 EXIF 方向（读不到按正常方向处理） */
    private fun readOrientation(context: Context, uri: Uri): Int = runCatching {
        context.contentResolver.openInputStream(uri)?.use { input ->
            ExifInterface(input).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        } ?: ExifInterface.ORIENTATION_NORMAL
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

    /** 读取未旋转的原始尺寸 */
    private fun readRawSize(context: Context, uri: Uri): Pair<Int, Int> {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IOException("无法读取图片")
        return bounds.outWidth to bounds.outHeight
    }

    /** 该 EXIF 方向是否交换宽高（90°/270° 及转置/反转置） */
    private fun swapsSize(orientation: Int): Boolean = orientation == ExifInterface.ORIENTATION_TRANSPOSE ||
        orientation == ExifInterface.ORIENTATION_ROTATE_90 ||
        orientation == ExifInterface.ORIENTATION_TRANSVERSE ||
        orientation == ExifInterface.ORIENTATION_ROTATE_270

    /** 按 EXIF 方向换算显示尺寸 */
    private fun orientedSize(rawW: Int, rawH: Int, orientation: Int): Pair<Int, Int> =
        if (swapsSize(orientation)) rawH to rawW else rawW to rawH

    /** 把显示坐标系下的裁剪矩形映射回未旋转的原始坐标系 */
    private fun mapToRawRect(rect: Rect, rawW: Int, rawH: Int, orientation: Int): Rect {
        val mapped = when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL ->
                Rect(rawW - rect.right, rect.top, rawW - rect.left, rect.bottom)
            ExifInterface.ORIENTATION_ROTATE_180 ->
                Rect(rawW - rect.right, rawH - rect.bottom, rawW - rect.left, rawH - rect.top)
            ExifInterface.ORIENTATION_FLIP_VERTICAL ->
                Rect(rect.left, rawH - rect.bottom, rect.right, rawH - rect.top)
            ExifInterface.ORIENTATION_TRANSPOSE ->
                Rect(rect.top, rect.left, rect.bottom, rect.right)
            ExifInterface.ORIENTATION_ROTATE_90 ->
                Rect(rect.top, rawH - rect.right, rect.bottom, rawH - rect.left)
            ExifInterface.ORIENTATION_TRANSVERSE ->
                Rect(rawW - rect.bottom, rawH - rect.right, rawW - rect.top, rawH - rect.left)
            ExifInterface.ORIENTATION_ROTATE_270 ->
                Rect(rawW - rect.bottom, rect.left, rawW - rect.top, rect.right)
            else -> Rect(rect)
        }
        // 防止浮点误差导致越界
        mapped.left = mapped.left.coerceIn(0, rawW - 1)
        mapped.top = mapped.top.coerceIn(0, rawH - 1)
        mapped.right = mapped.right.coerceIn(mapped.left + 1, rawW)
        mapped.bottom = mapped.bottom.coerceIn(mapped.top + 1, rawH)
        return mapped
    }

    /** 按 EXIF 方向生成变换矩阵 */
    private fun orientationMatrix(orientation: Int): Matrix = Matrix().apply {
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> postScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> postRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> postScale(1f, -1f)
            // 转置 = 顺时针 90° 再水平翻转
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                postRotate(90f)
                postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> postRotate(90f)
            // 反转置 = 顺时针 90° 再垂直翻转
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                postRotate(90f)
                postScale(1f, -1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> postRotate(270f)
        }
    }

    /** 把位图按 EXIF 方向摆正（会回收不再需要的入参位图） */
    private fun applyOrientation(src: Bitmap, orientation: Int): Bitmap {
        val matrix = orientationMatrix(orientation)
        if (matrix.isIdentity) return src
        val out = Bitmap.createBitmap(src, 0, 0, src.width, src.height, matrix, true)
        if (out !== src) src.recycle()
        return out
    }

    /** 整图解码并按 EXIF 方向摆正（区域解码不可用时的兜底） */
    private fun decodeFullOriented(context: Context, uri: Uri, orientation: Int): Bitmap {
        val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
        val raw = context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, opts)
        } ?: throw IOException("无法解码图片")
        return applyOrientation(raw, orientation)
    }

    /** 解码指定归一化裁剪区域的位图（返回按 EXIF 方向摆正后的裁剪结果） */
    private fun decodeOrientedCrop(context: Context, uri: Uri, crop: NormalizedRect): Bitmap {
        val orientation = readOrientation(context, uri)
        val (rawW, rawH) = readRawSize(context, uri)
        val (orientedW, orientedH) = orientedSize(rawW, rawH, orientation)
        val displayRect = pixelRect(orientedW, orientedH, crop)

        // 优先用区域解码，只解码裁剪框内的像素，避免整张大图进内存
        if (orientation != ExifInterface.ORIENTATION_UNDEFINED) {
            var regionDecoder: BitmapRegionDecoder? = null
            try {
                context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                    regionDecoder = BitmapRegionDecoder.newInstance(pfd.fileDescriptor, false)
                    val rawRect = mapToRawRect(displayRect, rawW, rawH, orientation)
                    val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
                    val rawRegion = regionDecoder?.decodeRegion(rawRect, opts)
                    if (rawRegion != null) {
                        return applyOrientation(rawRegion, orientation)
                    }
                }
            } catch (_: Throwable) {
                // 不支持的格式/解码失败时走整图兜底
            } finally {
                runCatching { regionDecoder?.recycle() }
            }
        }

        val full = decodeFullOriented(context, uri, orientation)
        try {
            // 摆正后的尺寸与 orientedW/orientedH 一致，按同一条归一化裁剪框取像素
            val actualW = full.width
            val actualH = full.height
            val rect = pixelRect(actualW, actualH, crop)
            val cropped = Bitmap.createBitmap(full, rect.left, rect.top, rect.width(), rect.height())
            return cropped
        } finally {
            full.recycle()
        }
    }

    /** 透明像素铺白底，避免 JPG 把透明区域压成黑色 */
    private fun flattenOnWhite(src: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.WHITE)
        canvas.drawBitmap(src, 0f, 0f, null)
        return out
    }

    /** 按格式编码位图到输出流 */
    private fun compress(bitmap: Bitmap, format: String, quality: Int, out: java.io.OutputStream) {
        val ok = if (format == FORMAT_PNG) {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        } else {
            val src = if (bitmap.hasAlpha()) flattenOnWhite(bitmap) else bitmap
            try {
                src.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(1, 100), out)
            } finally {
                if (src !== bitmap) src.recycle()
            }
        }
        if (!ok) throw IOException("图片编码失败")
    }

    /** 按缩放百分比生成输出尺寸（至少 1 像素；缩放比例限制在 1%–100%） */
    fun scaledSize(width: Int, height: Int, scalePercent: Int): Pair<Int, Int> {
        val percent = scalePercent.coerceIn(1, 100)
        if (percent == 100) return width to height
        val factor = percent / 100.0
        return max(1, (width * factor).roundToInt()) to max(1, (height * factor).roundToInt())
    }

    /** 按缩放百分比缩放位图（100% 或尺寸未变化时直接返回原图） */
    private fun scaleBitmap(src: Bitmap, scalePercent: Int): Bitmap {
        val (tw, th) = scaledSize(src.width, src.height, scalePercent)
        if (tw == src.width && th == src.height) return src
        return Bitmap.createScaledBitmap(src, tw, th, true)
    }

    /** 解码 → 裁剪 → 按缩放百分比缩放 → 编码写入临时文件（format：CropCompressor.FORMAT_PNG / FORMAT_JPG） */
    fun encodeToFile(
        context: Context,
        uri: Uri,
        crop: NormalizedRect,
        format: String,
        quality: Int,
        outFile: File,
        scalePercent: Int = 100,
    ) {
        val bitmap = decodeOrientedCrop(context, uri, crop)
        val scaled = try {
            scaleBitmap(bitmap, scalePercent.coerceIn(1, 100))
        } catch (e: Throwable) {
            bitmap.recycle()
            throw e
        }
        try {
            outFile.parentFile?.mkdirs()
            FileOutputStream(outFile).use { out -> compress(scaled, format, quality, out) }
        } finally {
            if (scaled !== bitmap) scaled.recycle()
            bitmap.recycle()
        }
    }

    /**
     * 估算裁剪并编码后的文件大小：把原图采样到最长边不超过 [ESTIMATE_SAMPLE_SIDE]，
     * 按相同格式/质量编码后按像素数等比放大到完整裁剪区域。
     */
    fun estimateSize(
        context: Context,
        uri: Uri,
        crop: NormalizedRect,
        format: String,
        quality: Int,
        scalePercent: Int = 100,
    ): Long {
        val orientation = readOrientation(context, uri)
        val (rawW, rawH) = readRawSize(context, uri)
        val (orientedW, orientedH) = orientedSize(rawW, rawH, orientation)
        val maxSide = max(rawW, rawH)
        val fullRect = pixelRect(orientedW, orientedH, crop)

        var sample = 1
        while (maxSide / (sample * 2) >= ESTIMATE_SAMPLE_SIDE) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inSampleSize = sample
        }
        val raw = context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, opts)
        } ?: throw IOException("无法解码图片")
        var bitmap = applyOrientation(raw, orientation)
        val longest = max(bitmap.width, bitmap.height)
        if (longest > ESTIMATE_SAMPLE_SIDE) {
            val scale = ESTIMATE_SAMPLE_SIDE.toFloat() / longest
            val tw = max(1, (bitmap.width * scale).roundToInt())
            val th = max(1, (bitmap.height * scale).roundToInt())
            val scaled = Bitmap.createScaledBitmap(bitmap, tw, th, true)
            if (scaled !== bitmap) bitmap.recycle()
            bitmap = scaled
        }
        try {
            val sampleRect = pixelRect(bitmap.width, bitmap.height, crop)
            val cropped = Bitmap.createBitmap(
                bitmap,
                sampleRect.left,
                sampleRect.top,
                sampleRect.width(),
                sampleRect.height(),
            )
            try {
                val baos = ByteArrayOutputStream()
                compress(cropped, format, quality, baos)
                val sampleBytes = baos.size().toLong()
                val samplePixels = sampleRect.width().toLong() * sampleRect.height()
                // 输出尺寸按缩放百分比换算后再作为等比放大的目标像素数
                val (outW, outH) = scaledSize(
                    fullRect.width(),
                    fullRect.height(),
                    scalePercent.coerceIn(1, 100),
                )
                val fullPixels = outW.toLong() * outH
                return (sampleBytes.toDouble() * fullPixels / samplePixels).toLong()
            } finally {
                cropped.recycle()
            }
        } finally {
            bitmap.recycle()
        }
    }
}
