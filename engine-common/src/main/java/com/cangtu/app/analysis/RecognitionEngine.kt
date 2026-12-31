package com.cangtu.app.analysis

import android.content.ContentResolver
import com.cangtu.app.data.MediaItem

/**
 * 图片分组识别引擎接口：宿主只依赖这份接口，具体实现由可下载的「识别引擎插件」提供
 * （插件里是 ONNX Runtime、ML Kit 和 MobileCLIP 等模型），未安装插件时宿主使用轻量实现。
 *
 * 插件通过独立 ClassLoader 加载，但共享的接口 / 模型类都来自宿主，因此这里的类与成员名
 * 在 R8 中必须保留（见 engine-common/consumer-rules.pro）。
 */
interface RecognitionEngine : AutoCloseable {

    /** 创建一个可在独立线程上运行的分析 worker；用完需 close */
    fun newWorker(): RecognitionWorker
}

/** 单张照片分析 worker：持有自己的 ML Kit 检测器 / 识别器实例，可与其他 worker 并发运行 */
interface RecognitionWorker : AutoCloseable {

    /** 完整分析：混淆图识别、人脸、零样本分类、OCR 校验与相似向量 */
    suspend fun analyze(resolver: ContentResolver, item: MediaItem): AnalysisResult

    /**
     * 只计算图片特征向量（fp16 BLOB），给历史照片补建相似索引；不做人脸/OCR。
     * 图片无法解码时返回 null。
     */
    suspend fun embedPhoto(
        resolver: ContentResolver,
        uri: String,
        width: Int,
        height: Int,
        obfuscated: Boolean,
    ): ByteArray?
}
