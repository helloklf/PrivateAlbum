package com.cangtu.app.analysis

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.util.Log
import com.cangtu.app.data.ImageObfuscator
import com.cangtu.app.data.MediaItem
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

/**
 * 单张照片分析流水线：
 * 混淆图识别（元数据/像素特征，命中时先解混淆）-> 解码 -> 人脸检测（ML Kit，只需要数量）
 * -> MobileCLIP 零样本分类 -> 证件/证书候选时用中文 OCR 做关键词校验 -> 融合判定
 *
 * [PhotoAnalyzer] 本身只持有共享的 CLIP 模型（ONNX Runtime 的 Session.run 线程安全）；
 * 多线程分析时每个线程通过 [newWorker] 拿到自己的 [AnalyzerWorker]（各自持有 ML Kit 检测器/识别器实例）。
 */
class PhotoAnalyzer(context: Context) : RecognitionEngine {

    private val appContext = context.applicationContext
    private val clipClassifierHolder = lazy { ClipClassifier(appContext) }
    private val clipClassifier: ClipClassifier by clipClassifierHolder
    private val animeRealHolder = lazy { AnimeRealClassifier(appContext) }
    private val animeRealClassifier: AnimeRealClassifier by animeRealHolder

    /** 用于判断截图的本机屏幕尺寸 */
    private val screenWidth: Int
    private val screenHeight: Int

    init {
        val dm = appContext.resources.displayMetrics
        screenWidth = dm.widthPixels
        screenHeight = dm.heightPixels
    }

    /** 创建一个可在独立线程上运行的分析 worker；用完需 close */
    override fun newWorker(): AnalyzerWorker = AnalyzerWorker(clipClassifier, animeRealClassifier, screenWidth, screenHeight)

    override fun close() {
        if (clipClassifierHolder.isInitialized()) clipClassifier.close()
        if (animeRealHolder.isInitialized()) animeRealClassifier.close()
    }

    companion object {
        /** 分析用位图长边上限：足够人脸检测与风格判断，又控制内存与耗时 */
        const val MAX_SIDE = 1024
        /** OCR 用的位图长边上限：证件上的小字需要更高的分辨率 */
        const val OCR_MAX_SIDE = 2048
    }
}

/** 一个分析 worker：持有自己的 ML Kit 人脸检测器与中文文字识别器，可与其他 worker 并发运行 */
class AnalyzerWorker internal constructor(
    private val clipClassifier: ClipClassifier,
    private val animeRealClassifier: AnimeRealClassifier,
    private val screenWidth: Int,
    private val screenHeight: Int,
) : RecognitionWorker {

    private val faceDetector = FaceDetection.getClient(
        FaceDetectorOptions.Builder()
            // 用 ACCURATE 模式才能检出多人合影里的所有脸（只需要数量，关掉关键点和轮廓后开销不大）
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
            .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_NONE)
            .setContourMode(FaceDetectorOptions.CONTOUR_MODE_NONE)
            .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_NONE)
            .setMinFaceSize(0.08f)
            .build(),
    )

    private val textRecognizer = TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())

    override suspend fun analyze(resolver: ContentResolver, item: MediaItem): AnalysisResult {
        // 扫描时顺便识别是否为混淆图：带拍摄时间/GPS 的相机原片跳过像素检测，其余走元数据标记/像素特征
        val check = if (item.looksLikeCameraOriginal) {
            ImageObfuscator.ObfuscationResult(false)
        } else {
            withContext(Dispatchers.IO) {
                ImageObfuscator.detectObfuscated(
                    resolver,
                    item.uri,
                    restore = true,
                    widthHint = item.width,
                    heightHint = item.height,
                    filePath = item.dataPath,
                )
            }
        }
        val restored = check.restored
        val bitmap = withContext(Dispatchers.IO) {
            if (restored != null) {
                BitmapLoader.scaleToMaxSide(restored, PhotoAnalyzer.MAX_SIDE)
            } else {
                BitmapLoader.decode(resolver, item.uri, PhotoAnalyzer.MAX_SIDE)
            }
        } ?: return AnalysisResult.error("无法解码图片")
        try {
            val image = InputImage.fromBitmap(bitmap, 0)
            val faces = faceDetector.process(image).await()

            val w = bitmap.width
            val h = bitmap.height
            val imgW = if (item.width > 0) item.width else w
            val imgH = if (item.height > 0) item.height else h

            val clipOutput = withContext(Dispatchers.Default) { clipClassifier.analyze(bitmap) }
            val clipProbs = clipOutput.probs

            // 证件/证书候选才跑 OCR 关键词校验（OCR 较慢，且用更高分辨率重解码以看清证件上的小字）
            val docSum = clipProbs[ClipLabels.IDX_ID_CARD] + clipProbs[ClipLabels.IDX_CERTIFICATE]
            val documentEvidence: DocumentEvidence? = if (docSum >= ClassifierLogic.OCR_TRIGGER_SUM) {
                val text = recognizeText(resolver, item)
                DocumentKeywords.evaluate(text)
            } else {
                null
            }

            val screenshotHint = item.isScreenshotLike(screenWidth, screenHeight)

            // 冲突区：检测到人脸且 CLIP 认为像动漫（真人宝宝照常被打高分；动漫图也会被误检出人脸）。
            // - CLIP 动漫概率 ≥0.97 且 人物概率 <0.03：极有把握（多为 AI 二次元图），直接判动漫；
            // - 其余交给二分类模型（实拍 vs 动漫）裁决。
            val animeP = clipProbs[ClipLabels.IDX_ANIME]
            val realPersonP = clipProbs[ClipLabels.IDX_REAL_PERSON]
            val faceAnimeVerdict: Boolean? = if (faces.isNotEmpty() && animeP >= 0.50f) {
                if (animeP >= 0.97f && realPersonP < 0.03f) {
                    true
                } else {
                    val p = withContext(Dispatchers.Default) { animeRealClassifier.animeProbability(bitmap) }
                    p >= 0.5f
                }
            } else {
                null
            }

            val decision = ClassifierLogic.decide(
                ClassificationInput(
                    clipProbs = clipProbs,
                    faceCount = faces.size,
                    screenshotHint = screenshotHint,
                    documentEvidence = documentEvidence,
                    faceAnimeVerdict = faceAnimeVerdict,
                ),
            )

            val reasons = if (check.obfuscated) {
                listOf("已识别为混淆图，按解混淆后的内容分析") + decision.reasons
            } else {
                decision.reasons
            }
            return AnalysisResult(
                category = decision.category,
                confidence = decision.confidence,
                reasons = reasons,
                faceCount = faces.size,
                animeScore = clipProbs[ClipLabels.IDX_ANIME],
                realScore = 1f - clipProbs[ClipLabels.IDX_ANIME],
                clipProbs = clipProbs.toList(),
                aspectRatio = if (imgH > 0) imgW.toFloat() / imgH else 0f,
                obfuscated = check.obfuscated,
                embedding = EmbeddingCodec.encode(clipOutput.embedding),
            )
        } catch (e: CancellationException) {
            throw e
        } finally {
            bitmap.recycle()
        }
    }

    /**
     * 只计算并返回图片特征向量（fp16 BLOB），用于给已有分析结果的历史照片补建相似索引；
     * 不做人脸/OCR，比完整分析快很多。图片无法解码时返回 null。
     */
    override suspend fun embedPhoto(
        resolver: ContentResolver,
        uri: String,
        width: Int,
        height: Int,
        obfuscated: Boolean,
    ): ByteArray? {
        val parsedUri = Uri.parse(uri)
        val bitmap = withContext(Dispatchers.IO) {
            val restored = if (obfuscated) {
                runCatching {
                    ImageObfuscator.detectObfuscated(
                        resolver,
                        parsedUri,
                        restore = true,
                        widthHint = width,
                        heightHint = height,
                    )
                }.getOrNull()?.restored
            } else {
                null
            }
            if (restored != null) {
                BitmapLoader.scaleToMaxSide(restored, PhotoAnalyzer.MAX_SIDE)
            } else {
                BitmapLoader.decode(resolver, parsedUri, PhotoAnalyzer.MAX_SIDE)
            }
        } ?: return null
        return try {
            val output = withContext(Dispatchers.Default) { clipClassifier.analyze(bitmap) }
            EmbeddingCodec.encode(output.embedding)
        } finally {
            bitmap.recycle()
        }
    }

    /** OCR：失败不影响主流程（当作没识别到文字，校验不通过） */
    private suspend fun recognizeText(resolver: ContentResolver, item: MediaItem): String {
        val ocrBitmap = withContext(Dispatchers.IO) { BitmapLoader.decode(resolver, item.uri, PhotoAnalyzer.OCR_MAX_SIDE) }
            ?: return ""
        return try {
            textRecognizer.process(InputImage.fromBitmap(ocrBitmap, 0)).await().text
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("CangTu", "OCR 失败：${item.displayName}", e)
            ""
        } finally {
            ocrBitmap.recycle()
        }
    }

    override fun close() {
        faceDetector.close()
        textRecognizer.close()
    }
}
