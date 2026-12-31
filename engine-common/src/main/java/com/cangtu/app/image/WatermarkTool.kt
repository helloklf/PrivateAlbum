package com.cangtu.app.image

/** 归一化矩形区域（相对整张图片宽高，取值 0..1） */
data class NormalizedRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)

    companion object {
        /** 按左上/右下坐标自动排序并夹到 0..1 */
        fun of(x1: Float, y1: Float, x2: Float, y2: Float): NormalizedRect = NormalizedRect(
            left = minOf(x1, x2).coerceIn(0f, 1f),
            top = minOf(y1, y2).coerceIn(0f, 1f),
            right = maxOf(x1, x2).coerceIn(0f, 1f),
            bottom = maxOf(y1, y2).coerceIn(0f, 1f),
        )
    }
}

/**
 * 去水印工具插件接口：宿主只依赖这份接口，具体实现由可下载的插件包提供。
 * 通过独立 ClassLoader 加载，共享类与成员名在 R8 中必须保留（见 engine-common/consumer-rules.pro）。
 */
interface WatermarkTool : AutoCloseable {

    /**
     * 自动检测图片中常见的水印区域（通常位于右下角），检测不到返回 null，由用户手动框选。
     */
    fun detectWatermark(inputUri: String): NormalizedRect?

    /**
     * 去除指定区域内的水印。
     *
     * @param inputUri 输入图片的 content:// URI
     * @param region 水印区域（归一化坐标）
     * @param outputPath 输出 JPEG 文件路径（由插件写入）
     * @param onProgress 进度回调 0..1
     * @param isCancelled 取消检查回调；返回 true 时应尽快中止并抛出 CancellationException
     */
    fun removeWatermark(
        inputUri: String,
        region: NormalizedRect,
        outputPath: String,
        onProgress: (Float) -> Unit,
        isCancelled: () -> Boolean,
    ): ImageToolResult
}
