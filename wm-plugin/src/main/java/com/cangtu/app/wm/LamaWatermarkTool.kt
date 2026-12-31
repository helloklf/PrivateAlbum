package com.cangtu.app.wm

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.net.Uri
import android.util.Log
import com.cangtu.app.image.ImageToolResult
import com.cangtu.app.image.NormalizedRect
import com.cangtu.app.image.WatermarkTool
import java.io.FileOutputStream
import java.nio.FloatBuffer
import java.util.Collections
import java.util.concurrent.CancellationException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 去水印实现：LaMa 图像修复模型（lama_512_int8.onnx，约 62MB，Apache-2.0）。
 * 输入 [1,4,512,512]：前 3 通道为遮罩区域清零后的 RGB（0..1），第 4 通道为二值 mask（1=需要修复）；
 * 输出 [1,3,512,512] 修复后的 RGB。
 *
 * 做法：以水印选区为中心裁一块正方形区域（带上下文扩边）缩放到 512×512 推理，
 * 再把修复结果里 mask 区域缩放贴回原图（只覆盖选区，保留其余原图细节）。
 */
class LamaWatermarkTool(private val context: Context) : WatermarkTool {

    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    @Volatile
    private var session: OrtSession? = null

    private fun session(): OrtSession {
        session?.let { return it }
        synchronized(this) {
            session?.let { return it }
            val bytes = context.assets.open(MODEL_ASSET).use { it.readBytes() }
            val options = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(min(4, Runtime.getRuntime().availableProcessors().coerceAtLeast(1)))
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            }
            return env.createSession(bytes, options).also { session = it }
        }
    }

    override fun detectWatermark(inputUri: String): NormalizedRect? {
        val uri = Uri.parse(inputUri)
        // 先只解出右下角区域（右侧 55% × 底部 28%）按原分辨率做 OCR，水印文字太小在整图缩略图上识别不到
        val regionResult = runCatching { detectInBottomRightRegion(uri) }.getOrNull()
        if (regionResult != null) return regionResult
        // 兜底：整图缩小到 1280 再识别一次
        val bmp = decodeScaled(inputUri, MAX_DETECT_SIDE, mutable = false) ?: return null
        return try {
            ocr(bmp)
        } finally {
            bmp.recycle()
        }
    }

    private fun ocr(bitmap: Bitmap): NormalizedRect? {
        return try {
            // OcrDetector 依赖识别引擎插件里的 ML Kit 类，未安装引擎时类加载失败，直接视作未检测到
            val cls = Class.forName("com.cangtu.app.wm.OcrDetector", true, javaClass.classLoader)
            val method = cls.getMethod("detect", Bitmap::class.java)
            method.invoke(null, bitmap) as? NormalizedRect
        } catch (t: Throwable) {
            Log.w("CangTu", "水印自动识别 OCR 不可用或失败：${t.javaClass.simpleName}: ${t.message}", t)
            null
        }
    }

    private fun detectInBottomRightRegion(uri: Uri): NormalizedRect? {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val fullW = bounds.outWidth
        val fullH = bounds.outHeight
        if (fullW <= 0 || fullH <= 0) return null
        val rx = (fullW * 0.45f).toInt().coerceIn(0, fullW - 1)
        val ry = (fullH * 0.70f).toInt().coerceIn(0, fullH - 1)
        val rw = fullW - rx
        val rh = fullH - ry
        val decoder = resolver.openInputStream(uri)?.use {
            runCatching { BitmapRegionDecoder.newInstance(it, false) }.getOrNull()
        } ?: return null
        var region: Bitmap? = null
        try {
            region = decoder.decodeRegion(Rect(rx, ry, fullW, fullH), BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }) ?: return null
            // 区域太大时（如长截图）缩小到长边 1600，控制 OCR 耗时
            val longSide = maxOf(region.width, region.height)
            val bitmapForOcr = if (longSide > MAX_REGION_SIDE) {
                val ratio = MAX_REGION_SIDE.toFloat() / longSide
                Bitmap.createScaledBitmap(
                    region,
                    (region.width * ratio).roundToInt().coerceAtLeast(1),
                    (region.height * ratio).roundToInt().coerceAtLeast(1),
                    true,
                )
            } else {
                region
            }
            val rectInRegion = try {
                ocr(bitmapForOcr)
            } finally {
                if (bitmapForOcr !== region) bitmapForOcr.recycle()
            } ?: return null
            // 把区域内的归一化坐标换算回整图归一化坐标
            return NormalizedRect.of(
                (rx + rectInRegion.left * rw) / fullW,
                (ry + rectInRegion.top * rh) / fullH,
                (rx + rectInRegion.right * rw) / fullW,
                (ry + rectInRegion.bottom * rh) / fullH,
            )
        } finally {
            region?.recycle()
            decoder.recycle()
        }
    }

    override fun removeWatermark(
        inputUri: String,
        region: NormalizedRect,
        outputPath: String,
        onProgress: (Float) -> Unit,
        isCancelled: () -> Boolean,
    ): ImageToolResult {
        require(region.width > 0.001f && region.height > 0.001f) { "水印区域无效" }
        val src = decodeScaled(inputUri, MAX_SIDE, mutable = true)
            ?: throw IllegalArgumentException("无法解码图片")
        var crop: Bitmap? = null
        var crop512: Bitmap? = null
        var patch512: Bitmap? = null
        var patchCrop: Bitmap? = null
        try {
            val w = src.width
            val h = src.height
            val x0 = (region.left * w).roundToInt().coerceIn(0, w - 1)
            val y0 = (region.top * h).roundToInt().coerceIn(0, h - 1)
            val x1 = (region.right * w).roundToInt().coerceIn(x0 + 1, w)
            val y1 = (region.bottom * h).roundToInt().coerceIn(y0 + 1, h)
            val rw = x1 - x0
            val rh = y1 - y0

            // 正方形裁剪窗口：水印居中 + 周围留出上下文，方便模型补全背景
            val maxSide = min(w, h)
            val desired = (max(rw, rh) * 1.9f).roundToInt()
            val side = desired.coerceIn(max(rw, rh) + 2, maxSide)
            val cx = (x0 + x1) / 2f
            val cy = (y0 + y1) / 2f
            val left = (cx - side / 2f).roundToInt().coerceIn(0, w - side)
            val top = (cy - side / 2f).roundToInt().coerceIn(0, h - side)

            onProgress(0.08f)
            if (isCancelled()) throw CancellationException("已取消")

            crop = Bitmap.createBitmap(src, left, top, side, side)
            crop512 = Bitmap.createScaledBitmap(crop, 512, 512, true)

            // 把水印区域映射到 512 坐标系，并向外扩一点边缘，避免残留水印描边
            var ml = ((x0 - left).toFloat() / side * 512f).roundToInt().coerceIn(0, 512)
            var mt = ((y0 - top).toFloat() / side * 512f).roundToInt().coerceIn(0, 512)
            var mr = ((x1 - left).toFloat() / side * 512f).roundToInt().coerceIn(0, 512)
            var mb = ((y1 - top).toFloat() / side * 512f).roundToInt().coerceIn(0, 512)
            val expandX = max(3, ((mr - ml) * 0.04f).roundToInt())
            val expandY = max(3, ((mb - mt) * 0.15f).roundToInt())
            ml = (ml - expandX).coerceAtLeast(0)
            mt = (mt - expandY).coerceAtLeast(0)
            mr = (mr + expandX).coerceAtMost(512)
            mb = (mb + expandY).coerceAtMost(512)

            val plane = 512 * 512
            val input = FloatArray(4 * plane)
            val pixels = IntArray(plane)
            crop512.getPixels(pixels, 0, 512, 0, 0, 512, 512)
            for (y in 0 until 512) {
                val row = y * 512
                val inMaskY = y in mt until mb
                for (x in 0 until 512) {
                    val idx = row + x
                    val inMask = inMaskY && x in ml until mr
                    if (inMask) {
                        // 遮罩区域图像清零，只保留 mask=1
                        input[3 * plane + idx] = 1f
                    } else {
                        val c = pixels[idx]
                        input[idx] = ((c shr 16) and 0xFF) / 255f
                        input[plane + idx] = ((c shr 8) and 0xFF) / 255f
                        input[2 * plane + idx] = (c and 0xFF) / 255f
                    }
                }
            }

            onProgress(0.25f)
            if (isCancelled()) throw CancellationException("已取消")

            val s = session()
            val inputName = s.inputNames.first()
            val outputName = s.outputNames.first()
            val outPixels = IntArray(plane)
            OnnxTensor.createTensor(env, FloatBuffer.wrap(input), longArrayOf(1, 4, 512, 512)).use { tensor ->
                s.run(Collections.singletonMap(inputName, tensor)).use { result ->
                    @Suppress("UNCHECKED_CAST")
                    val o = result.get(0).value as Array<Array<Array<FloatArray>>>
                    val r0 = o[0][0]
                    val r1 = o[0][1]
                    val r2 = o[0][2]
                    for (y in 0 until 512) {
                        val y0f = r0[y]
                        val y1f = r1[y]
                        val y2f = r2[y]
                        val row = y * 512
                        for (x in 0 until 512) {
                            outPixels[row + x] = pack(y0f[x], y1f[x], y2f[x])
                        }
                    }
                }
            }
            onProgress(0.85f)
            if (isCancelled()) throw CancellationException("已取消")

            patch512 = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
            patch512.setPixels(outPixels, 0, 512, 0, 0, 512, 512)
            patchCrop = Bitmap.createScaledBitmap(patch512, side, side, true)

            // 只把修复后的遮罩区域贴回原图（与原图同分辨率，其它区域保持原样）
            val ox0 = (left + ml.toFloat() / 512f * side).roundToInt().coerceIn(left, left + side)
            val oy0 = (top + mt.toFloat() / 512f * side).roundToInt().coerceIn(top, top + side)
            val ox1 = (left + mr.toFloat() / 512f * side).roundToInt().coerceIn(ox0, left + side)
            val oy1 = (top + mb.toFloat() / 512f * side).roundToInt().coerceIn(oy0, top + side)
            val copyW = ox1 - ox0
            if (copyW > 0 && oy1 > oy0) {
                val rowBuf = IntArray(copyW)
                for (y in oy0 until oy1) {
                    patchCrop.getPixels(rowBuf, 0, copyW, ox0 - left, y - top, copyW, 1)
                    src.setPixels(rowBuf, 0, copyW, ox0, y, copyW, 1)
                }
            }
            if (isCancelled()) throw CancellationException("已取消")
            FileOutputStream(outputPath).use { fos ->
                if (!src.compress(Bitmap.CompressFormat.JPEG, 95, fos)) {
                    throw IllegalStateException("保存去水印结果失败")
                }
            }
            onProgress(1f)
            return ImageToolResult(outputPath, w, h)
        } finally {
            patchCrop?.recycle()
            patch512?.recycle()
            crop512?.recycle()
            crop?.recycle()
            src.recycle()
        }
    }

    private fun decodeScaled(inputUri: String, maxSide: Int, mutable: Boolean): Bitmap? = runCatching {
        val source = ImageDecoder.createSource(context.contentResolver, Uri.parse(inputUri))
        val bmp = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            if (mutable) decoder.isMutableRequired = true
            val longSide = maxOf(info.size.width, info.size.height)
            if (longSide > maxSide) {
                val ratio = maxSide.toFloat() / longSide
                decoder.setTargetSize(
                    (info.size.width * ratio).roundToInt().coerceAtLeast(1),
                    (info.size.height * ratio).roundToInt().coerceAtLeast(1),
                )
            }
        }
        if (mutable && !bmp.isMutable) {
            bmp.copy(Bitmap.Config.ARGB_8888, true).also { bmp.recycle() }
        } else {
            bmp
        }
    }.getOrNull()

    private fun pack(r: Float, g: Float, b: Float): Int {
        val rr = (r.coerceIn(0f, 1f) * 255f + 0.5f).toInt()
        val gg = (g.coerceIn(0f, 1f) * 255f + 0.5f).toInt()
        val bb = (b.coerceIn(0f, 1f) * 255f + 0.5f).toInt()
        return (0xFF shl 24) or (rr shl 16) or (gg shl 8) or bb
    }

    override fun close() {
        synchronized(this) {
            runCatching { session?.close() }
            session = null
        }
    }

    companion object {
        private const val MODEL_ASSET = "models/lama_512_int8.onnx"
        private const val MAX_DETECT_SIDE = 1280
        private const val MAX_REGION_SIDE = 1600
        private const val MAX_SIDE = 4096
    }
}
