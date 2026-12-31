package com.cangtu.app.wm

import android.graphics.Bitmap
import android.graphics.Rect
import com.cangtu.app.image.NormalizedRect
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import java.util.concurrent.TimeUnit

/**
 * 借助识别引擎插件里的 ML Kit 中文 OCR 定位右下角文字类水印。
 * 只有宿主把识别引擎插件的 ClassLoader 作为父加载器时本类才能加载（由 LamaWatermarkTool 反射调用），
 * 因此未安装识别引擎时整体跳过，自动识别返回 null。
 */
internal object OcrDetector {

    @JvmStatic
    fun detect(bitmap: Bitmap): NormalizedRect? {
        val recognizer = TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
        try {
            val result = Tasks.await(
                recognizer.process(InputImage.fromBitmap(bitmap, 0)),
                20,
                TimeUnit.SECONDS,
            )
            val w = bitmap.width.toFloat()
            val h = bitmap.height.toFloat()
            class Candidate(val rect: Rect, val score: Float)
            val candidates = ArrayList<Candidate>()
            for (block in result.textBlocks) {
                for (line in block.lines) {
                    val r = line.boundingBox ?: continue
                    if (r.width() <= 0 || r.height() <= 0) continue
                    val cx = (r.left + r.right) / 2f / w
                    val cy = (r.top + r.bottom) / 2f / h
                    // 只考虑右下角区域（右侧 55% × 底部 28%）的文字
                    if (cx < 0.45f || cy < 0.72f) continue
                    // 排除面积过大的文字（正文段落等），水印通常较小
                    if (r.width() > w * 0.6f || r.height() > h * 0.25f) continue
                    val score = (1f - cx) + (1f - cy)
                    candidates += Candidate(r, score)
                }
            }
            android.util.Log.i("CangTu", "水印OCR候选数=${candidates.size}（图 ${bitmap.width}×${bitmap.height}）")
            if (candidates.isEmpty()) return null
            val best = candidates.minByOrNull { it.score } ?: return null
            var l = best.rect.left
            var t = best.rect.top
            var rr = best.rect.right
            var b = best.rect.bottom
            val nearMargin = maxOf(best.rect.width(), best.rect.height()) * 0.15f + 10f
            for (c in candidates) {
                if (c === best) continue
                val near = c.rect.left >= best.rect.left - nearMargin &&
                    c.rect.right <= best.rect.right + nearMargin &&
                    c.rect.top >= best.rect.top - nearMargin &&
                    c.rect.bottom <= best.rect.bottom + nearMargin
                if (near) {
                    l = minOf(l, c.rect.left)
                    t = minOf(t, c.rect.top)
                    rr = maxOf(rr, c.rect.right)
                    b = maxOf(b, c.rect.bottom)
                }
            }
            // 只按文字高度留一点边距（原先按较长的宽度算 12% 导致框比水印大很多）
            val margin = maxOf(4f, (b - t) * 0.2f)
            val normalized = NormalizedRect.of(
                (l - margin).coerceAtLeast(0f) / w,
                (t - margin).coerceAtLeast(0f) / h,
                (rr + margin).coerceAtMost(w) / w,
                (b + margin).coerceAtMost(h) / h,
            )
            android.util.Log.i("CangTu", "水印OCR命中区域=$normalized")
            return normalized
        } finally {
            runCatching { recognizer.close() }
        }
    }
}
