package com.cangtu.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * 运行时特性开关：识别引擎、超分等能力改为应用内下载的插件（模型 + 识别/推理组件都在插件包里），
 * 插件加载成功后界面切换为完整功能（智能分组 / 查找相似 / 超分等），未安装时退化为轻量模式。
 * 用 Compose 状态保存，界面读取后引擎安装/移除时会自动重组。
 */
object AppFeatures {
    /** 是否可用图片分组识别引擎（插件已安装并成功加载）；由 PluginManager 更新 */
    var hasRecognitionEngine: Boolean by mutableStateOf(false)
        internal set

    /** 是否可用超分增强（超分插件已安装并成功加载）；由 PluginManager 更新 */
    var hasSuperResolution: Boolean by mutableStateOf(false)
        internal set

    /** 是否可用去水印（去水印插件已安装并成功加载）；由 PluginManager 更新 */
    var hasWatermarkRemoval: Boolean by mutableStateOf(false)
        internal set
}
