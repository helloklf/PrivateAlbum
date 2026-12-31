package com.cangtu.app.analysis

import android.content.Context
import com.google.mlkit.common.internal.CommonComponentRegistrar
import com.google.mlkit.common.sdkinternal.MlKitContext
import com.google.mlkit.vision.common.internal.VisionCommonRegistrar
import com.google.mlkit.vision.face.internal.FaceRegistrar
import com.google.mlkit.vision.text.internal.TextRegistrar

/**
 * 识别引擎插件入口：宿主通过反射按类名调用 [create]，拿到识别引擎实现。
 *
 * 引擎包只是普通 zip/APK 容器，不会作为独立 App 安装，manifest 里的 MlKitInitProvider /
 * MlKitComponentDiscoveryService 不会被系统拉起，所以这里手动初始化 ML Kit 上下文并注册组件
 * （Face / Text / VisionCommon / Common 四个 Registrar 与原本合并进宿主 manifest 的内容一致）。
 */
object EngineProvider {

    /** 与宿主约定的接口版本号，engine-plugin/build.gradle.kts 的 manifestPlaceholders 与之保持一致 */
    const val API_VERSION = 1

    @JvmStatic
    fun create(context: Context): RecognitionEngine {
        MlKitContext.initializeIfNeeded(
            context,
            listOf(
                CommonComponentRegistrar(),
                VisionCommonRegistrar(),
                FaceRegistrar(),
                TextRegistrar(),
            ),
        )
        return PhotoAnalyzer(context)
    }
}
