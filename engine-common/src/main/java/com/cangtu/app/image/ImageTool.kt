package com.cangtu.app.image

/**
 * 图像处理工具插件接口（如超分、去水印）：宿主只依赖这份接口，具体实现由可下载的插件包提供。
 * 通过独立 ClassLoader 加载，共享类与成员名在 R8 中必须保留（见 engine-common/consumer-rules.pro）。
 */
interface ImageTool : AutoCloseable {

    /**
     * 超分辨率放大。
     *
     * @param inputUri 输入图片的 content:// URI
     * @param scale 放大倍数（2 或 4）
     * @param outputPath 输出 JPEG 文件路径（由插件写入）
     * @param onProgress 进度回调 0..1（在调用线程上回调）
     * @param isCancelled 取消检查回调；返回 true 时应尽快中止并抛出 CancellationException
     * @param denoiseMode 降噪模式：标准 / 弱降噪（见 [DENOISE_STANDARD]、[DENOISE_WEAK]）
     * @return 输出图片路径与尺寸
     */
    fun upscale(
        inputUri: String,
        scale: Int,
        outputPath: String,
        onProgress: (Float) -> Unit,
        isCancelled: () -> Boolean,
        denoiseMode: String,
    ): ImageToolResult

    companion object {
        /** 标准降噪（realesr-general-x4v3） */
        const val DENOISE_STANDARD = "standard"
        /** 弱降噪（general-x4v3-dn50 预混合模型，保留更多纹理细节、去噪更轻） */
        const val DENOISE_WEAK = "weak"
    }
}

/** 图像处理结果 */
data class ImageToolResult(
    val outputPath: String,
    val width: Int,
    val height: Int,
)
