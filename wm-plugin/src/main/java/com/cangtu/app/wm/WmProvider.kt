package com.cangtu.app.wm

import android.content.Context
import com.cangtu.app.image.WatermarkTool

/**
 * 去水印插件入口：宿主通过反射按类名调用 [create] 拿到 [WatermarkTool] 实现。
 * ONNX Runtime 来自运行时插件（由宿主作为父 ClassLoader 传入，此模块不打包 ORT）。
 */
object WmProvider {

    @JvmStatic
    fun create(context: Context): WatermarkTool = LamaWatermarkTool(context)
}
