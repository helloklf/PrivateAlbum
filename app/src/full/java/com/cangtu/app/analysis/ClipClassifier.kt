package com.cangtu.app.analysis

import android.content.Context
import android.graphics.Bitmap
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.Collections
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * 零样本图像分类：MobileCLIP-S0 图像编码器（Xenova/mobileclip_s0, fp16 权重 22.9MB；
 * CPU 上 ORT 会自动转 fp32 计算，实测输出与 fp32 模型余弦相似度 0.9999）
 * + PC 端预计算的文本原型向量（clip_text_protos.bin，7×512，已 L2 归一化）。
 *
 * 预处理与官方配置一致：RGB，短边缩放到 256 后中心裁剪 256×256，像素 /255，
 * 不做均值方差归一化；输出 image_embeds（512 维），与文本原型做点积 ×100 后 softmax。
 */
class ClipClassifier(context: Context) : AutoCloseable {

    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val session: OrtSession
    private val inputName: String
    private val outputName: String
    private val prototypes: Array<FloatArray>

    init {
        val modelBytes = context.assets.open(MODEL_ASSET).use { it.readBytes() }
        val options = OrtSession.SessionOptions().apply {
            // 多个 worker 会并发调用 Session.run（线程安全，共享该线程池）；
            // 单张增量分析时只有 1 个 worker，2 个 intra-op 线程可让单张更快。
            setIntraOpNumThreads(2)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        }
        session = env.createSession(modelBytes, options)
        inputName = session.inputNames.first()
        outputName = session.outputNames.first()
        prototypes = loadPrototypes(context)
        require(prototypes.size == ClipLabels.CLASS_NAMES.size) { "文本原型数量与类别数不一致" }
    }

    private fun loadPrototypes(context: Context): Array<FloatArray> {
        val raw = context.assets.open(PROTO_ASSET).use { it.readBytes() }
        val buf = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        val count = raw.size / (DIM * 4)
        return Array(count) { FloatArray(DIM) { buf.float } }
    }

    /** 一次推理的输出：各类别概率（顺序与 [ClipLabels.CLASS_NAMES] 一致）+ 512 维 L2 归一化图像特征向量 */
    class ClipOutput(val probs: FloatArray, val embedding: FloatArray)

    /** 返回各类别概率（softmax），顺序与 [ClipLabels.CLASS_NAMES] 一致 */
    fun classify(bitmap: Bitmap): FloatArray = analyze(bitmap).probs

    /**
     * 推理一次，同时给分类（零样本概率）和找相似（图像特征向量）用。
     * 特征向量已在 [0,1] 区间按 L2 归一化，两张图的余弦相似度可直接用点积计算。
     */
    fun analyze(bitmap: Bitmap): ClipOutput {
        val input = preprocess(bitmap)
        val embedding = FloatArray(DIM)
        val shape = longArrayOf(1, 3, SIZE.toLong(), SIZE.toLong())
        OnnxTensor.createTensor(env, FloatBuffer.wrap(input), shape).use { tensor ->
            session.run(Collections.singletonMap(inputName, tensor)).use { result ->
                @Suppress("UNCHECKED_CAST")
                val out = result.get(0).value as Array<FloatArray>
                out[0].copyInto(embedding)
            }
        }
        var norm = 0f
        for (v in embedding) norm += v * v
        norm = sqrt(norm).coerceAtLeast(1e-12f)
        for (i in embedding.indices) embedding[i] /= norm

        val logits = FloatArray(prototypes.size) { c ->
            var dot = 0f
            val p = prototypes[c]
            for (i in 0 until DIM) dot += p[i] * embedding[i]
            dot * LOGIT_SCALE
        }
        val probs = softmax(logits)
        // 某些推理后端/模型组合可能算出 NaN/Infinity；宁可让这张照片走"分析失败"，也不要写入非法数据
        if (probs.any { !it.isFinite() }) throw IllegalStateException("视觉模型输出异常（NaN/Infinity）")
        if (embedding.any { !it.isFinite() }) throw IllegalStateException("视觉模型输出异常（NaN/Infinity）")
        return ClipOutput(probs, embedding)
    }

    /** 短边缩放到 256 -> 中心裁剪 256×256 -> RGB /255 -> CHW */
    private fun preprocess(bitmap: Bitmap): FloatArray {
        val w = bitmap.width
        val h = bitmap.height
        val scale = SIZE.toFloat() / min(w, h)
        val nw = max(SIZE, (w * scale).roundToInt())
        val nh = max(SIZE, (h * scale).roundToInt())
        val scaled = Bitmap.createScaledBitmap(bitmap, nw, nh, true)
        val left = (nw - SIZE) / 2
        val top = (nh - SIZE) / 2
        val crop = if (left == 0 && top == 0 && nw == SIZE && nh == SIZE) scaled
        else Bitmap.createBitmap(scaled, left, top, SIZE, SIZE)
        if (scaled !== crop && scaled !== bitmap) scaled.recycle()

        val pixels = IntArray(SIZE * SIZE)
        crop.getPixels(pixels, 0, SIZE, 0, 0, SIZE, SIZE)
        if (crop !== bitmap) crop.recycle()

        val plane = SIZE * SIZE
        val data = FloatArray(3 * plane)
        for (i in pixels.indices) {
            val c = pixels[i]
            data[i] = ((c shr 16) and 0xFF) / 255f
            data[plane + i] = ((c shr 8) and 0xFF) / 255f
            data[2 * plane + i] = (c and 0xFF) / 255f
        }
        return data
    }

    override fun close() {
        session.close()
    }

    companion object {
        const val SIZE = 256
        const val DIM = 512
        private const val LOGIT_SCALE = 100f
        private const val MODEL_ASSET = "models/clip_vision_mobileclip_s0_fp16.onnx"
        private const val PROTO_ASSET = "models/clip_text_protos.bin"

        private fun softmax(logits: FloatArray): FloatArray {
            var maxV = Float.NEGATIVE_INFINITY
            for (v in logits) if (v > maxV) maxV = v
            var sum = 0f
            val out = FloatArray(logits.size)
            for (i in logits.indices) {
                out[i] = exp(logits[i] - maxV)
                sum += out[i]
            }
            for (i in out.indices) out[i] /= sum
            return out
        }
    }
}
