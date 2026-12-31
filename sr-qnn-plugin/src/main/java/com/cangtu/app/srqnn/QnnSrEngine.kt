package com.cangtu.app.srqnn

import android.content.Context
import android.graphics.Bitmap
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
        val caps = listOf(QnnDelegate.Capability.HTP_RUNTIME_FP16, QnnDelegate.Capability.HTP_RUNTIME_QUANTIZED)
        val fp16 = runCatching { QnnDelegate.checkCapability(QnnDelegate.Capability.HTP_RUNTIME_FP16) }.getOrDefault(false)
        if (!fp16) throw IllegalStateException("当前设备不支持 Qualcomm Hexagon NPU FP16（$caps）")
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
        val itp = interpreter()
        val src = decode(inputUri) ?: throw IllegalArgumentException("无法解码图片")
        try {
            val w = src.width
            val h = src.height
            val outW = w * scale
            val outH = h * scale
            require(outW.toLong() * outH <= MAX_OUTPUT_PIXELS) {
                "图片过大：输出 ${outW}×${outH} 超出上限（约 ${MAX_OUTPUT_PIXELS / 1_000_000} 百万像素）"
            }
            val srcPixels = IntArray(w * h)
            src.getPixels(srcPixels, 0, w, 0, 0, w, h)
            val outPixels = IntArray(outW * outH)
            val started = System.currentTimeMillis()

            val inBuf = ByteBuffer.allocateDirect(IN * IN * 3 * 4).order(ByteOrder.nativeOrder())
            val outBuf = ByteBuffer.allocateDirect(OUT * OUT * 3 * 4).order(ByteOrder.nativeOrder())
            val inF = inBuf.asFloatBuffer()
            val outF = outBuf.asFloatBuffer()
            val tileOut = FloatArray(OUT * OUT * 3)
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
                    inF.clear()
                    for (iy in 0 until IN) {
                        val sy = (cy - PAD + iy).coerceIn(0, h - 1)
                        val srcRow = sy * w
                        for (ix in 0 until IN) {
                            val sx = (cx - PAD + ix).coerceIn(0, w - 1)
                            val c = srcPixels[srcRow + sx]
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
                        val dy = cy * scale + oy
                        val ry = rawStart + oy * factor
                        val outRow = dy * outW
                        for (ox in 0 until coreOutW) {
                            val dx = cx * scale + ox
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
                            outPixels[outRow + dx] = pack(rr * inv, gg * inv, bb * inv)
                        }
                    }
                    done++
                    onProgress(done.toFloat() / total)
                }
            }
            if (isCancelled()) throw CancellationException("已取消")
            val out = Bitmap.createBitmap(outPixels, outW, outH, Bitmap.Config.ARGB_8888)
            try {
                FileOutputStream(outputPath).use { fos ->
                    if (!out.compress(Bitmap.CompressFormat.JPEG, 95, fos)) {
                        throw IllegalStateException("保存超分结果失败")
                    }
                }
            } finally {
                out.recycle()
            }
            Log.i(TAG, "NPU 超分完成 ${w}x${h}->${outW}x${outH} tiles=$total 耗时=${System.currentTimeMillis() - started}ms")
            return ImageToolResult(outputPath, outW, outH)
        } finally {
            src.recycle()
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
        private const val MAX_INPUT_SIDE = 4096
        const val MAX_OUTPUT_PIXELS = 16_000_000L
    }
}
