package com.cangtu.app

/** 构建特性开关：由 productFlavor 注入到 BuildConfig，界面据此切换完整版/lite 版文案与入口 */
object AppFeatures {
    /** 是否包含图片分组识别引擎（完整版 true；lite 版 false，仅手动分组） */
    const val HAS_RECOGNITION_ENGINE: Boolean = BuildConfig.HAS_RECOGNITION_ENGINE
}
