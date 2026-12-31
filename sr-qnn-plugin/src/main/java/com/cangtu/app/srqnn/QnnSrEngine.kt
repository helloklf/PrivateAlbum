package com.cangtu.app.srqnn

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.Log
import com.cangtu.app.image.ImageTool
import com.cangtu.app.image.ImageToolResult
import com.qualcomm.qti.QnnDelegate
import org.tensorflow.lite.Interpreter
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CancellationException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 骁龙 Hexagon NPU 超分实现（Real-ESRGAN General-x4v3，固定 128×128 输入 → 512×512 输出）。
 *
 * - 模型：Qualcomm AI Hub 导出的 TFLite float 模型（与 CPU 插件的 general-x4v3 同权重，标准降噪）
 * - 每个 128 输入块两侧各留 16px 上下文，核心 96×96；4× 模型输出按 2×2 均值缩小用于 2× 请求
 * - QNN Delegate 首次初始化会编译模型并缓存到宿主 cacheDir（modelToken 固定）
 * - 大图支持：单次输出上限 2.16 亿像素（JPEG 最长边≤32766），覆盖 12MP 4×、50MP 2×；
 *   输入/输出都按分块直接读写 Bitmap，不在 Java 堆保留整图 int[]，峰值主要取决于输出 Bitmap（每像素 4B）
 */
class QnnSrEngine(private val context: Context) : ImageTool {

    @Volatile
    private var interpreter: Interpreter? = null

    @Volatile
    private var delegate: QnnDelegate? = null

    private fun interpreter(): Interpreter {
        interpreter?.let { return it }
        synchronized(this) {
            interpreter?.let { return it }
            requireFp16Npu()
            val modelBytes = context.assets.open(MODEL_ASSET).use { it.readBytes() }
            val modelBuffer = ByteBuffer.allocateDirect(modelBytes.size).order(ByteOrder.nativeOrder())
            modelBuffer.put(modelBytes)
            modelBuffer.rewind()

            val qopt = QnnDelegate.Options()
            // 插件解压出的 lib 目录通过宿主 PluginContext 的 applicationInfo.nativeLibraryDir 提供
            qopt.setSkelLibraryDir(context.applicationInfo.nativeLibraryDir)
            qopt.setLogLevel(QnnDelegate.Options.LogLevel.LOG_LEVEL_WARN)
            qopt.setCacheDir(context.cacheDir.absolutePath)
            qopt.setModelToken(MODEL_TOKEN)
            qopt.setBackendType(QnnDelegate.Options.BackendType.HTP_BACKEND)
            qopt.setHtpUseConvHmx(QnnDelegate.Options.HtpUseConvHmx.HTP_CONV_HMX_ON)
            qopt.setHtpPerformanceMode(QnnDelegate.Options.HtpPerformanceMode.HTP_PERFORMANCE_BURST)
            qopt.setHtpPrecision(QnnDelegate.Options.HtpPrecision.HTP_PRECISION_FP16)
            val started = System.currentTimeMillis()
            val qnn = QnnDelegate(qopt)
            val options = Interpreter.Options()
            options.setRuntime(org.tensorflow.lite.InterpreterApi.Options.TfLiteRuntime.FROM_APPLICATION_ONLY)
            options.setAllowBufferHandleOutput(true)
            options.setUseNNAPI(false)
            options.setNumThreads(4)
            options.setUseXNNPACK(true)
            options.addDelegate(qnn)
            val itp = Interpreter(modelBuffer, options)
            itp.allocateTensors()
            delegate = qnn
            interpreter = itp
            Log.i(TAG, "NPU 超分引擎初始化完成，用时 ${System.currentTimeMillis() - started}ms")
            return itp
        }
    }

    private fun requireFp16Npu() {
        val fp16 = runCatching { QnnDelegate.checkCapability(QnnDelegate.Capability.HTP_RUNTIME_FP16) }.getOrDefault(false)
        if (!fp16) throw IllegalStateException("当前设备不支持 Qualcomm Hexagon NPU FP16")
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
        if (isCancelled()) throw CancellationException("已取消")
        // 解码前先用图片头尺寸拦截超大输出，避免解码出几百 MB 的输入位图后才发现超限
        val bounds = queryBounds(inputUri)
        if (bounds.first > 0 && bounds.second > 0) {
            checkOutputFits(bounds.first.toLong() * scale, bounds.second.toLong() * scale)
        }
        val itp = interpreter()
        val src = decode(inputUri) ?: throw IllegalArgumentException("无法解码图片")
        try {
            val w = src.width
            val h = src.height
            val outW = w * scale
            val outH = h * scale
            checkOutputFits(outW.toLong(), outH.toLong())

            val out = try {
                Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
            } catch (oom: OutOfMemoryError) {
                throw IllegalStateException("内存不足，无法创建 ${outW}×${outH} 输出位图", oom)
            }
            try {
                val started = System.currentTimeMillis()
                val inBuf = ByteBuffer.allocateDirect(IN * IN * 3 * 4).order(ByteOrder.nativeOrder())
                val outBuf = ByteBuffer.allocateDirect(OUT * OUT * 3 * 4).order(ByteOrder.nativeOrder())
                val inF = inBuf.asFloatBuffer()
                val outF = outBuf.asFloatBuffer()
                val tileOut = FloatArray(OUT * OUT * 3)
                // 单块输入像素缓存（128×128）与单块输出区域缓存（最大 384×384），避免整图 int[]
                val tilePixels = IntArray(IN * IN)
                val coreBuf = IntArray(CORE * 4 * CORE * 4)
                val mapX = IntArray(IN)
                val mapY = IntArray(IN)
                val cols = (w + CORE - 1) / CORE
                val rows = (h + CORE - 1) / CORE
                val total = cols * rows
                val factor = 4 / scale
                var done = 0
                for (ty in 0 until rows) {
                    for (tx in 0 until cols) {
                        if (isCancelled()) throw CancellationException("已取消")
                        val cx = tx * CORE
                        val cy = ty * CORE
                        val cw = min(CORE, w - cx)
                        val ch = min(CORE, h - cy)
                        // 从源 Bitmap 只取本块与上下文相交的区域，边缘像素用块内复制实现 clamp
                        val srcX0 = cx - PAD
                        val srcY0 = cy - PAD
                        val rx0 = max(0, srcX0)
                        val ry0 = max(0, srcY0)
                        val rx1 = min(w, srcX0 + IN)
                        val ry1 = min(h, srcY0 + IN)
                        val rw = rx1 - rx0
                        val rh = ry1 - ry0
                        val ix0 = rx0 - srcX0
                        val iy0 = ry0 - srcY0
                        if (rw > 0 && rh > 0) {
                            src.getPixels(tilePixels, iy0 * IN + ix0, IN, rx0, ry0, rw, rh)
                        }
                        for (i in 0 until IN) {
                            val sx = srcX0 + i
                            mapX[i] = when {
                                sx < rx0 -> ix0
                                sx >= rx1 -> ix0 + rw - 1
                                else -> i
                            }
                            val sy = srcY0 + i
                            mapY[i] = when {
                                sy < ry0 -> iy0
                                sy >= ry1 -> iy0 + rh - 1
                                else -> i
                            }
                        }
                        inF.clear()
                        for (iy in 0 until IN) {
                            val rowBase = mapY[iy] * IN
                            for (ix in 0 until IN) {
                                val c = tilePixels[rowBase + mapX[ix]]
                                inF.put(((c shr 16) and 0xFF) / 255f)
                                inF.put(((c shr 8) and 0xFF) / 255f)
                                inF.put((c and 0xFF) / 255f)
                            }
                        }
                        inBuf.rewind()
                        outBuf.rewind()
                        itp.run(inBuf, outBuf)
                        outBuf.rewind()
                        outF.position(0)
                        outF.get(tileOut)

                        val rawStart = PAD * 4
                        val coreOutW = cw * scale
                        val coreOutH = ch * scale
                        val inv = 1f / (factor * factor)
                        for (oy in 0 until coreOutH) {
                            val ry = rawStart + oy * factor
                            val rowBase = oy * coreOutW
                            for (ox in 0 until coreOutW) {
                                val rx = rawStart + ox * factor
                                var rr = 0f
                                var gg = 0f
                                var bb = 0f
                                for (yy in 0 until factor) {
                                    for (xx in 0 until factor) {
                                        val pi = ((ry + yy) * OUT + (rx + xx)) * 3
                                        rr += tileOut[pi]
                                        gg += tileOut[pi + 1]
                                        bb += tileOut[pi + 2]
                                    }
                                }
                                coreBuf[rowBase + ox] = pack(rr * inv, gg * inv, bb * inv)
                            }
                        }
                        // 直接把本块核心区写进输出 Bitmap（减少 Java 堆整图缓冲）
                        out.setPixels(coreBuf, 0, coreOutW, cx * scale, cy * scale, coreOutW, coreOutH)
                        done++
                        onProgress(done.toFloat() / total)
                    }
                }
                if (isCancelled()) throw CancellationException("已取消")
                try {
                    FileOutputStream(outputPath).use { fos ->
                        if (!out.compress(Bitmap.CompressFormat.JPEG, 95, fos)) {
                            throw IllegalStateException("保存超分结果失败")
                        }
                    }
                } catch (oom: OutOfMemoryError) {
                    throw IllegalStateException("内存不足，保存超分结果失败", oom)
                }
                Log.i(TAG, "NPU 超分完成 ${w}x${h}->${outW}x${outH} tiles=$total 耗时=${System.currentTimeMillis() - started}ms")
                return ImageToolResult(outputPath, outW, outH)
            } finally {
                out.recycle()
            }
        } finally {
            src.recycle()
        }
    }

    private fun queryBounds(inputUri: String): Pair<Int, Int> = runCatching {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(Uri.parse(inputUri))?.use {
            BitmapFactory.decodeStream(it, null, opts)
        }
        opts.outWidth to opts.outHeight
    }.getOrDefault(0 to 0)

    private fun checkOutputFits(outW: Long, outH: Long) {
        require(outW > 0 && outH > 0) { "图片尺寸无效" }
        require(outW <= MAX_OUTPUT_SIDE && outH <= MAX_OUTPUT_SIDE) {
            "图片过大：输出 ${outW}×${outH} 超出上限（最长边不超过 $MAX_OUTPUT_SIDE，约 2.16 亿像素）"
        }
        require(outW * outH <= MAX_OUTPUT_PIXELS) {
            "图片过大：输出 ${outW}×${outH} 超出上限（约 2.16 亿像素）"
        }
    }

    private fun decode(inputUri: String): Bitmap? = runCatching {
        val source = ImageDecoder.createSource(context.contentResolver, Uri.parse(inputUri))
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val longSide = maxOf(info.size.width, info.size.height)
            if (longSide > MAX_INPUT_SIDE) {
                val ratio = MAX_INPUT_SIDE.toFloat() / longSide
                decoder.setTargetSize(
                    (info.size.width * ratio).roundToInt().coerceAtLeast(1),
                    (info.size.height * ratio).roundToInt().coerceAtLeast(1),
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
        synchronized(this) {
            runCatching { interpreter?.close() }
            runCatching { delegate?.close() }
            interpreter = null
            delegate = null
        }
    }

    companion object {
        private const val TAG = "CangTu"
        private const val MODEL_ASSET = "models/real_esrgan_general_x4v3.tflite"
        private const val MODEL_TOKEN = "cangtu_esrgan_x4v3_v1"
        private const val IN = 128
        private const val OUT = 512
        private const val PAD = 16
        private const val CORE = IN - PAD * 2
        // 通过输出上限校验的输入最多 54MP（2×）或 13.5MP（4×），长边不会超过 16383，不会触发这里的缩放
        private const val MAX_INPUT_SIDE = 16384
        private const val MAX_OUTPUT_SIDE = 32766L
        const val MAX_OUTPUT_PIXELS = 216_000_000L
    }
}
