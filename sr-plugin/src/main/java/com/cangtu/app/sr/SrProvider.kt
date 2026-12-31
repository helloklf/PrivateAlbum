package com.cangtu.app.sr

import android.content.Context
import com.cangtu.app.image.ImageTool

/**
 * 超分插件入口：宿主通过反射按类名调用 [create] 拿到 [ImageTool] 实现。
 * ONNX Runtime 来自运行时插件（由宿主作为父 ClassLoader 传入，此模块不打包 ORT）。
 */
object SrProvider {

    @JvmStatic
    fun create(context: Context): ImageTool = RealEsrganUpscaler(context)
}
