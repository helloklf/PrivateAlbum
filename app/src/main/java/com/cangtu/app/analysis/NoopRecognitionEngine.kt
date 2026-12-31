package com.cangtu.app.analysis

import android.content.ContentResolver
import com.cangtu.app.data.ImageObfuscator
import com.cangtu.app.data.MediaItem
import com.cangtu.app.data.PhotoCategory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 未安装识别引擎插件时的轻量实现：不加载任何图片分组识别模型 / OCR，只做扫描入库时的混淆图检测。
 * 照片默认归入「其它」，分组完全由用户在详情页手动设置。
 */
class NoopRecognitionEngine : RecognitionEngine {

    /** 轻量实现无模型状态，worker 本身无资源需要释放 */
    override fun newWorker(): RecognitionWorker = Worker()

    override fun close() = Unit

    private class Worker : RecognitionWorker {

        override suspend fun analyze(resolver: ContentResolver, item: MediaItem): AnalysisResult {
            // 带拍摄时间/GPS 的照片通常是相机原片（混淆工具会抹掉这些元数据），跳过像素解码检测
            val obfuscated = if (item.looksLikeCameraOriginal) {
                false
            } else {
                withContext(Dispatchers.IO) {
                    ImageObfuscator.detectObfuscated(
                        resolver,
                        item.uri,
                        restore = false,
                        widthHint = item.width,
                        heightHint = item.height,
                        filePath = item.dataPath,
                    ).obfuscated
                }
            }
            val aspectRatio = if (item.height > 0) item.width.toFloat() / item.height else 0f
            return AnalysisResult(
                category = PhotoCategory.OTHER,
                confidence = 0f,
                reasons = emptyList(),
                faceCount = 0,
                animeScore = 0f,
                realScore = 0f,
                clipProbs = emptyList(),
                aspectRatio = aspectRatio,
                obfuscated = obfuscated,
            )
        }

        /** 没有视觉模型，不建立相似索引（界面也不提供「查找相似」内容标签页） */
        override suspend fun embedPhoto(
            resolver: ContentResolver,
            uri: String,
            width: Int,
            height: Int,
            obfuscated: Boolean,
        ): ByteArray? = null

        override fun close() = Unit
    }
}
