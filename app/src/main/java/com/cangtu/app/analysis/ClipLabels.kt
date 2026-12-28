package com.cangtu.app.analysis

/**
 * 视觉模型零样本类别定义（被完整版识别引擎与共享分类逻辑使用）。
 * 拆到公共源码集，lite 版不包含 ClipClassifier 也能编译共享代码与单元测试。
 */
object ClipLabels {
    /** 必须与 tools/proto/export_protos.py 导出的顺序一致 */
    val CLASS_NAMES = listOf("动漫", "截图UI", "图文海报", "实拍人物", "实拍其它", "证件卡片", "证书文书")
    const val IDX_ANIME = 0
    const val IDX_UI = 1
    const val IDX_DOC = 2
    const val IDX_REAL_PERSON = 3
    const val IDX_REAL_OTHER = 4
    const val IDX_ID_CARD = 5
    const val IDX_CERTIFICATE = 6
}
