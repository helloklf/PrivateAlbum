package com.cangtu.app.srqnn

import android.content.Context
import com.cangtu.app.image.ImageTool

/**
 * 骁龙超分 NPU 加速插件入口：宿主通过反射按类名调用 [create] 拿到 [ImageTool] 实现。
 * 使用 Qualcomm AI Hub 的 Real-ESRGAN General-x4v3 TFLite 模型 + QNN Hexagon NPU delegate。
 */
object QnnSrProvider {

    @JvmStatic
    fun create(context: Context): ImageTool = QnnSrEngine(context)
}
