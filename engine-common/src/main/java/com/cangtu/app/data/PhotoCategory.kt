package com.cangtu.app.data

/** 照片分类。顺序即 UI 中展示顺序。宿主与识别引擎插件共用，不能混淆/改名 */
enum class PhotoCategory(val key: String, val label: String) {
    ID_PHOTO("ID_PHOTO", "证件照"),
    ANIME("ANIME", "动漫"),
    PERSON("PERSON", "人物"),
    SCREENSHOT("SCREENSHOT", "截图"),
    OTHER("OTHER", "其它"),
    /** 视频：不参与图片模型分类，单独成组（主界面标签末尾、隐私相册 / 云端「视频」分组） */
    VIDEO("VIDEO", "视频");

    companion object {
        fun fromKey(key: String?): PhotoCategory = entries.firstOrNull { it.key == key } ?: OTHER
    }
}
