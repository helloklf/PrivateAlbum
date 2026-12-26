package com.cangtu.app.analysis

import android.content.Context
import android.graphics.Bitmap
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer
import java.util.Collections

/**
 * 动漫 / 实拍二分类模型（deepghs/anime_real_cls · mobilenetv3_v1.4_dist，约 16.8MB）。
 * 专门训练于"实拍照片 vs 动漫插画"，用来裁决"检测到人脸且 CLIP 偏向动漫"的冲突：
 * 宝宝/儿童/化妆等真人照片常被零样本模型打成动漫高分，而真正有人脸的动漫图也会触发人脸检测。
 *
 * 输入 384×384 RGB（直接拉伸），像素归一化到 [-1, 1]，输出 softmax [anime, real]。
 * 注意：它对截图、海报等平面图容易误判成动漫，只用于上述冲突裁决，不作为通用分类器。
 */
class AnimeRealClassifier(context: Context) : AutoCloseable {

    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val session: OrtSession
    private val inputName: String
    private val outputName: String

    init {
        val bytes = context.assets.open(MODEL_ASSET).use { it.readBytes() }
        val options = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(2)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        }
        session = env.createSession(bytes, options)
        inputName = session.inputNames.first()
        outputName = session.outputNames.first()
    }

    /** 返回“动漫”概率 0..1 */
    fun animeProbability(bitmap: Bitmap): Float {
        val scaled = if (bitmap.width == SIZE && bitmap.height == SIZE) bitmap
        else Bitmap.createScaledBitmap(bitmap, SIZE, SIZE, true)
        val pixels = IntArray(SIZE * SIZE)
        scaled.getPixels(pixels, 0, SIZE, 0, 0, SIZE, SIZE)
        if (scaled !== bitmap) scaled.recycle()

        val plane = SIZE * SIZE
        val data = FloatArray(3 * plane)
        for (i in pixels.indices) {
            val c = pixels[i]
            data[i] = (((c shr 16) and 0xFF) / 255f - 0.5f) / 0.5f
            data[plane + i] = (((c shr 8) and 0xFF) / 255f - 0.5f) / 0.5f
            data[2 * plane + i] = ((c and 0xFF) / 255f - 0.5f) / 0.5f
        }

        val shape = longArrayOf(1, 3, SIZE.toLong(), SIZE.toLong())
        OnnxTensor.createTensor(env, FloatBuffer.wrap(data), shape).use { tensor ->
            session.run(Collections.singletonMap(inputName, tensor)).use { result ->
                @Suppress("UNCHECKED_CAST")
                val probs = result.get(0).value as Array<FloatArray>
                val p = probs[0][0]
                if (!p.isFinite()) throw IllegalStateException("二分类模型输出异常（NaN/Infinity）")
                return p.coerceIn(0f, 1f)
            }
        }
    }

    override fun close() {
        session.close()
    }

    companion object {
        const val SIZE = 384
        private const val MODEL_ASSET = "models/anime_real_mobilenetv3.onnx"
    }
}
