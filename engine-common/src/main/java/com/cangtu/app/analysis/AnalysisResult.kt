package com.cangtu.app.analysis

import com.cangtu.app.data.PhotoCategory

/** 单张照片的完整分析结果 */
data class AnalysisResult(
    val category: PhotoCategory,
    val confidence: Float,
    val reasons: List<String>,
    val faceCount: Int,
    /** 动漫概率（ClipClassifier 第 0 类） */
    val animeScore: Float,
    val realScore: Float,
    /** 各零样本类别概率，顺序见 ClipLabels.CLASS_NAMES */
    val clipProbs: List<Float>,
    val aspectRatio: Float,
    /** 扫描时识别为混淆图（元数据标记或像素特征），分类基于解混淆后的内容 */
    val obfuscated: Boolean = false,
    val error: String? = null,
    /** CLIP 图像特征向量（512 维 fp16，见 [EmbeddingCodec]），找相似图片用；未安装引擎插件/视频为 null */
    val embedding: ByteArray? = null,
) {
    /** 形如 "动漫=0.98;截图UI=0.01;..."，用于存储与导出 */
    val clipProbsText: String
        get() = if (clipProbs.isEmpty()) "" else
            ClipLabels.CLASS_NAMES.mapIndexed { i, n -> "$n=${fmt2(clipProbs.getOrElse(i) { 0f })}" }.joinToString(";")

    companion object {
        fun error(message: String) = AnalysisResult(
            category = PhotoCategory.OTHER,
            confidence = 0f,
            reasons = listOf("分析失败：$message"),
            faceCount = 0,
            animeScore = 0f,
            realScore = 0f,
            clipProbs = emptyList(),
            aspectRatio = 0f,
            error = message,
        )
    }
}
