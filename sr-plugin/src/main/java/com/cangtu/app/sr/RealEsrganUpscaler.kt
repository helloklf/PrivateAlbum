package com.cangtu.app.sr

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import com.cangtu.app.image.ImageTool
import com.cangtu.app.image.ImageToolResult
import java.io.FileOutputStream
import java.nio.FloatBuffer
import java.util.Collections
import java.util.concurrent.CancellationException
import kotlin.math.min

/**
 * 超分实现：CPU 上支持三个 ONNX 模型（均为 SRVGGNetCompact，输入 [1,3,H,W] float32 0..1，输出 [1,3,4H,4W]）：
 * - 标准降噪：Real-ESRGAN general-x4v3（约 4.9MB，BSD-3-Clause）
 * - 弱降噪：general-x4v3-dn50（约 4.9MB，BSD-3-Clause）
 * - 动漫专用：realesr-animevideov3（约 2.5MB，BSD-3-Clause，来自官方 v0.2.5.0 权重的动态输入 ONNX 导出），
 *   输出后按 80% AI + 20% 原图（双线性放大）混合，保留瞳孔渐变/衣褶等原图细节，减弱“过度干净”的扁平感
 *
 * 大图按 256×256 分块（带 16px 重叠）逐块推理后拼回输出位图，控制单次推理的内存占用；
 * 请求 2× 时把 4× 输出按 2×2 均值缩小后再写入，避免生成整张 4× 中间图导致内存爆炸。
 * 单次输出控制在 1600 万像素以内，超出直接拒绝。
 */
class RealEsrganUpscaler(private val context: Context) : ImageTool {

    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val sessionLock = Any()
    private val sessionCache = HashMap<String, LoadedSession>()

    private class LoadedSession(val session: OrtSession, val inputName: String, val outputName: String)

    /** 按模型模式懒加载对应会话（标准 / 弱降噪 dn50 / 动漫专用），同一进程内复用 */
    private fun loadedSession(denoiseMode: String): LoadedSession = synchronized(sessionLock) {
        val key = when (denoiseMode) {
            ImageTool.DENOISE_WEAK -> ImageTool.DENOISE_WEAK
            ImageTool.DENOISE_ANIME -> ImageTool.DENOISE_ANIME
            else -> ImageTool.DENOISE_STANDARD
        }
        sessionCache[key]?.let { return it }
        val asset = when (key) {
            ImageTool.DENOISE_WEAK -> MODEL_ASSET_WEAK
            ImageTool.DENOISE_ANIME -> MODEL_ASSET_ANIME
            else -> MODEL_ASSET
        }
        val bytes = context.assets.open(asset).use { it.readBytes() }
        val options = OrtSession.SessionOptions().apply {
            // 超分是纯计算密集任务，给到 4 线程（但不抢满所有核）
            setIntraOpNumThreads(min(4, Runtime.getRuntime().availableProcessors().coerceAtLeast(1)))
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        }
        val s = env.createSession(bytes, options)
        LoadedSession(s, s.inputNames.first(), s.outputNames.first()).also { sessionCache[key] = it }
    }

    override fun upscale(
        inputUri: String,
        scale: Int,
        outputPath: String,
        onProgress: (Float) -> Unit,
        isCancelled: () -> Boolean,
        denoiseMode: String,
    ): ImageToolResult {
        require(scale == 2 || scale == 4) { "不支持的放大倍数：$scale" }
        val loaded = loadedSession(denoiseMode)
        val session = loaded.session
        val inputName = loaded.inputName
        val outputName = loaded.outputName
        val isAnime = denoiseMode == ImageTool.DENOISE_ANIME
        val src = decode(inputUri) ?: throw IllegalArgumentException("无法解码图片")
        try {
            val w = src.width
            val h = src.height
            val outW = w * scale
            val outH = h * scale
            require(outW.toLong() * outH <= MAX_OUTPUT_PIXELS) {
                "图片过大：输出 ${outW}×${outH} 超出上限（约 ${MAX_OUTPUT_PIXELS / 1_000_000} 百万像素）"
            }
            val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
            // 动漫专用模式额外准备一份原图放大画面，用于 20% 细节叠加
            val origOverlay = if (isAnime) Bitmap.createScaledBitmap(src, outW, outH, true) else null
            try {
                val cols = (w + TILE - 1) / TILE
                val rows = (h + TILE - 1) / TILE
                val total = cols * rows
                var done = 0
                // 模型固定输出 4×；2× 时对每个 4× 结果做 2×2 平均缩小（factor = 2）
                val factor = 4 / scale
                for (ty in 0 until rows) {
                    for (tx in 0 until cols) {
                        // 每处理一个分块检查一次取消（约 0.3~1 秒响应），取消时不写半成品
                        if (isCancelled()) throw CancellationException("已取消")
                        val cx = tx * TILE
                        val cy = ty * TILE
                        val cw = min(TILE, w - cx)
                        val ch = min(TILE, h - cy)
                        val rx = maxOf(0, cx - PAD)
                        val ry = maxOf(0, cy - PAD)
                        val rw = min(w, cx + cw + PAD) - rx
                        val rh = min(h, cy + ch + PAD) - ry

                        val pixels = IntArray(rw * rh)
                        src.getPixels(pixels, 0, rw, rx, ry, rw, rh)
                        val plane = rw * rh
                        val input = FloatArray(3 * plane)
                        for (i in pixels.indices) {
                            val c = pixels[i]
                            input[i] = ((c shr 16) and 0xFF) / 255f
                            input[plane + i] = ((c shr 8) and 0xFF) / 255f
                            input[2 * plane + i] = (c and 0xFF) / 255f
                        }

                        val sW = rw * scale
                        val sH = rh * scale
                        val outPixels = IntArray(sW * sH)
                        val tileShape = longArrayOf(1, 3, rh.toLong(), rw.toLong())
                        OnnxTensor.createTensor(env, FloatBuffer.wrap(input), tileShape).use { tensor ->
                            session.run(Collections.singletonMap(inputName, tensor)).use { result ->
                                @Suppress("UNCHECKED_CAST")
                                val o = result.get(0).value as Array<Array<Array<FloatArray>>>
                                // o[0][channel] 是 [4rh][4rw]
                                val r0 = o[0][0]
                                val r1 = o[0][1]
                                val r2 = o[0][2]
                                if (factor == 1) {
                                    for (sy in 0 until sH) {
                                        val y0 = r0[sy]
                                        val y1 = r1[sy]
                                        val y2 = r2[sy]
                                        val outRow = sy * sW
                                        for (sx in 0 until sW) {
                                            outPixels[outRow + sx] = pack(y0[sx], y1[sx], y2[sx])
                                        }
                                    }
                                } else {
                                    for (sy in 0 until sH) {
                                        val ya0 = r0[sy * 2]
                                        val ya1 = r1[sy * 2]
                                        val ya2 = r2[sy * 2]
                                        val yb0 = r0[sy * 2 + 1]
                                        val yb1 = r1[sy * 2 + 1]
                                        val yb2 = r2[sy * 2 + 1]
                                        val outRow = sy * sW
                                        for (sx in 0 until sW) {
                                            val x0 = sx * 2
                                            val rr = (ya0[x0] + ya0[x0 + 1] + yb0[x0] + yb0[x0 + 1]) * 0.25f
                                            val gg = (ya1[x0] + ya1[x0 + 1] + yb1[x0] + yb1[x0 + 1]) * 0.25f
                                            val bb = (ya2[x0] + ya2[x0 + 1] + yb2[x0] + yb2[x0 + 1]) * 0.25f
                                            outPixels[outRow + sx] = pack(rr, gg, bb)
                                        }
                                    }
                                }
                            }
                        }
                        // 裁掉 tile 四周重叠的 padding，写回输出位图对应位置
                        val offX = (cx - rx) * scale
                        val offY = (cy - ry) * scale
                        val cropW = cw * scale
                        val cropH = ch * scale
                        if (origOverlay != null) {
                            // 动漫专用：核心区域按 80% AI + 20% 原图混合（4:1 整数加权）
                            val origPixels = IntArray(cropW * cropH)
                            origOverlay.getPixels(origPixels, 0, cropW, cx * scale, cy * scale, cropW, cropH)
                            var oi = 0
                            for (yy in 0 until cropH) {
                                var pi = (offY + yy) * sW + offX
                                for (xx in 0 until cropW) {
                                    val a = outPixels[pi]
                                    val b = origPixels[oi++]
                                    val r = (((a shr 16) and 0xFF) * 4 + ((b shr 16) and 0xFF) + 2) / 5
                                    val g = (((a shr 8) and 0xFF) * 4 + ((b shr 8) and 0xFF) + 2) / 5
                                    val bl = ((a and 0xFF) * 4 + (b and 0xFF) + 2) / 5
                                    outPixels[pi] = (0xFF shl 24) or (r shl 16) or (g shl 8) or bl
                                    pi++
                                }
                            }
                        }
                        out.setPixels(
                            outPixels,
                            offY * sW + offX,
                            sW,
                            cx * scale,
                            cy * scale,
                            cropW,
                            cropH,
                        )
                        done++
                        onProgress(done.toFloat() / total)
                    }
                }
                if (isCancelled()) throw CancellationException("已取消")
                FileOutputStream(outputPath).use { fos ->
                    if (!out.compress(Bitmap.CompressFormat.JPEG, 95, fos)) {
                        throw IllegalStateException("保存超分结果失败")
                    }
                }
                return ImageToolResult(outputPath, outW, outH)
            } finally {
                origOverlay?.recycle()
                out.recycle()
            }
        } finally {
            src.recycle()
        }
    }

    private fun decode(inputUri: String): Bitmap? = runCatching {
        val source = ImageDecoder.createSource(context.contentResolver, Uri.parse(inputUri))
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            // 原图过大时先降采样（输出上限 1600 万像素，输入超过 4096 长边没有意义）
            val longSide = maxOf(info.size.width, info.size.height)
            if (longSide > MAX_INPUT_SIDE) {
                val ratio = MAX_INPUT_SIDE.toFloat() / longSide
                decoder.setTargetSize(
                    (info.size.width * ratio).toInt().coerceAtLeast(1),
                    (info.size.height * ratio).toInt().coerceAtLeast(1),
                )
            }
        }
    }.getOrNull()

    private fun pack(r: Float, g: Float, b: Float): Int {
        val rr = (r.coerceIn(0f, 1f) * 255f + 0.5f).toInt()
        val gg = (g.coerceIn(0f, 1f) * 255f + 0.5f).toInt()
        val bb = (b.coerceIn(0f, 1f) * 255f + 0.5f).toInt()
        return (0xFF shl 24) or (rr shl 16) or (gg shl 8) or bb
    }

    override fun close() {
        synchronized(sessionLock) {
            sessionCache.values.forEach { runCatching { it.session.close() } }
            sessionCache.clear()
        }
    }

    companion object {
        private const val MODEL_ASSET = "models/realesr-general-x4v3.onnx"
        private const val MODEL_ASSET_WEAK = "models/realesr-general-x4v3-dn50.onnx"
        private const val MODEL_ASSET_ANIME = "models/realesr-animevideov3.onnx"
        private const val TILE = 256
        private const val PAD = 16
        private const val MAX_INPUT_SIDE = 4096
        const val MAX_OUTPUT_PIXELS = 16_000_000L
    }
}
