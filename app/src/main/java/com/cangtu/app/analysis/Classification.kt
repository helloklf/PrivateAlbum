package com.cangtu.app.analysis

import com.cangtu.app.data.PhotoCategory

data class ClassificationInput(
    /** ClipClassifier.classify 输出的 7 类概率，顺序见 ClipClassifier.CLASS_NAMES */
    val clipProbs: FloatArray,
    val faceCount: Int,
    /** 从文件名 / 相册名 / 屏幕分辨率看像手机截图 */
    val screenshotHint: Boolean,
    /** 仅当视觉模型给出证件/证书候选时才做了 OCR 关键词校验；其它情况为 null */
    val documentEvidence: DocumentEvidence? = null,
)

data class Decision(
    val category: PhotoCategory,
    val confidence: Float,
    val reasons: List<String>,
)

/**
 * 把各路信号融合成最终分类（纯逻辑，可单元测试）。
 *
 * 视觉模型是 MobileCLIP 零样本分类：
 * 动漫 / 截图UI / 图文海报 / 实拍人物 / 实拍其它 / 证件卡片 / 证书文书。
 * 证件/证书类候选还要再过一道 OCR 关键词校验（[DocumentKeywords]），
 * 因为零样本模型会把新闻文字截图、二维码海报、包装盒等也判成"证书/文档"。
 *
 * 业务映射：
 * - 证件卡片、证书文书（且 OCR 校验通过）→ 证件照（身份证、护照、银行卡、毕业证、奖状、合同、票据等）
 * - 动漫 → 动漫
 * - 实拍人物（或检测到人脸）→ 人物
 * - 界面截图（以及带截图特征的图文页面）→ 截图
 * - 海报图文、实拍场景 → 其它
 */
object ClassifierLogic {

    /** 动漫概率达到该阈值且为最高类才判为动漫 */
    const val ANIME_MIN = 0.50f
    /** 实拍人物概率达到该阈值且为最高类才仅凭模型判为人物 */
    const val REAL_PERSON_MIN = 0.45f
    /** 截图像素/文件名特征 + 界面概率达到该值：即使模型偏向动漫也归为截图 */
    const val SCREENSHOT_UI_MIN = 0.15f
    /** 证件卡片 + 证书文书的概率和达到该值才启动 OCR 校验 */
    const val OCR_TRIGGER_SUM = 0.25f

    val CLIP_NAMES: List<String> get() = ClipClassifier.CLASS_NAMES

    fun decide(input: ClassificationInput): Decision {
        val p = input.clipProbs
        require(p.size == CLIP_NAMES.size) { "clipProbs 维度应为 ${CLIP_NAMES.size}" }
        val anime = p[ClipClassifier.IDX_ANIME]
        val ui = p[ClipClassifier.IDX_UI]
        val doc = p[ClipClassifier.IDX_DOC]
        val realPerson = p[ClipClassifier.IDX_REAL_PERSON]
        val realOther = p[ClipClassifier.IDX_REAL_OTHER]
        val idCard = p[ClipClassifier.IDX_ID_CARD]
        val certificate = p[ClipClassifier.IDX_CERTIFICATE]
        val docProb = maxOf(idCard, certificate)
        val clipLine = "视觉模型：" + CLIP_NAMES.mapIndexed { i, n -> "$n ${fmt2(p[i])}" }.joinToString(" · ")

        var topIdx = 0
        for (i in p.indices) if (p[i] > p[topIdx]) topIdx = i
        val topProb = p[topIdx]
        val docTop = topIdx == ClipClassifier.IDX_ID_CARD || topIdx == ClipClassifier.IDX_CERTIFICATE
        val ev = input.documentEvidence

        // 1. 证件照：视觉模型给出证件/证书候选，且 OCR 关键词校验通过
        if (ev != null && ev.accepted && docProb >= OCR_TRIGGER_SUM) {
            val kind = when {
                idCard >= certificate -> "证件 / 卡片（身份证、护照、银行卡等）"
                else -> "证书 / 文书（毕业证、奖状、合同、票据等）"
            }
            val reasons = buildList {
                add("• 分类线索：$kind")
                add("• OCR 校验通过：${ev.summary}")
                add("• $clipLine")
            }
            val conf = (0.55f + 0.44f * docProb).coerceIn(0.55f, 0.99f)
            return Decision(PhotoCategory.ID_PHOTO, conf, reasons)
        }

        // 2. 视觉模型偏向证件/证书，但 OCR 没通过（新闻文字截图、二维码海报、包装盒等）：
        //    按"图文/截图"处理，不按证件照算
        if (docTop && ev != null) {
            val isShot = input.screenshotHint || ui >= 0.50f
            val category = if (isShot) PhotoCategory.SCREENSHOT else PhotoCategory.OTHER
            val clue = if (isShot) "截图（文字 / 图文页面，OCR 未命中证件关键词）"
            else "图文 / 文字页面（OCR 未命中证件关键词）"
            val reasons = buildList {
                add("• 分类线索：$clue")
                add("• OCR 校验未通过：${ev.summary}")
                add("• $clipLine")
            }
            val conf = (0.60f + 0.35f * topProb).coerceIn(0.55f, 0.95f)
            return Decision(category, conf, reasons)
        }

        // 3. 动漫：动漫是最高类且过阈值
        if (topIdx == ClipClassifier.IDX_ANIME && anime >= ANIME_MIN) {
            // 截图（文件名/相册/分辨率）且界面概率不低：如微博帖、游戏画面截图，不按动漫算
            if (input.screenshotHint && ui >= SCREENSHOT_UI_MIN) {
                val reasons = buildList {
                    add("• 分类线索：截图（界面概率 ${fmt2(ui)} 不低，不按动漫算）")
                    add("• $clipLine")
                }
                return Decision(PhotoCategory.SCREENSHOT, (0.55f + 0.35f * ui).coerceIn(0.55f, 0.90f), reasons)
            }
            val reasons = buildList {
                add("• 分类线索：动漫 / 二次元插画")
                add("• $clipLine")
            }
            return Decision(PhotoCategory.ANIME, anime.coerceIn(0f, 0.99f), reasons)
        }

        // 4. 界面截图 / 海报图文 很明确时不再走人物/其它：界面类归"截图"，
        //    文图类如果带截图特征（文件名/相册/分辨率）也归"截图"，否则归"其它"。
        //    设计稿里的人像容易被人脸检测误报，但多人合影（faceCount >= 3）仍按人物处理。
        if ((topIdx == ClipClassifier.IDX_UI || topIdx == ClipClassifier.IDX_DOC) &&
            topProb >= 0.50f && input.faceCount < 3
        ) {
            val isScreenshot = topIdx == ClipClassifier.IDX_UI || input.screenshotHint
            val category = if (isScreenshot) PhotoCategory.SCREENSHOT else PhotoCategory.OTHER
            val clue = when {
                topIdx == ClipClassifier.IDX_UI -> "手机截图 / 界面设计"
                isScreenshot -> "截图（文字 / 图文页面）"
                else -> "海报 / 图文 / 文档"
            }
            val reasons = buildList {
                add("• 分类线索：$clue")
                if (input.faceCount > 0) add("• 人脸：检测到 ${input.faceCount} 张，但整体更像界面/图文，不按人物算")
                add("• $clipLine")
            }
            return Decision(category, (0.60f + 0.35f * topProb).coerceIn(0.55f, 0.95f), reasons)
        }

        // 5. 人物（实拍）：模型判为实拍人物，或检测到人脸
        val topIsPerson = topIdx == ClipClassifier.IDX_REAL_PERSON && realPerson >= REAL_PERSON_MIN
        if (topIsPerson || input.faceCount >= 1) {
            val reasons = buildList {
                if (input.faceCount >= 1) add("• 人脸：检测到 ${input.faceCount} 张")
                else add("• 未检测到人脸，视觉模型判断为实拍人物")
                add("• $clipLine")
            }
            val conf = maxOf(realPerson, 0.60f + 0.08f * minOf(input.faceCount, 4)).coerceAtMost(0.95f)
            return Decision(PhotoCategory.PERSON, conf, reasons)
        }

        // 6. 其它：界面/图文把握不足，或实拍场景与物体；或概率不足阈值
        val clue = when (topIdx) {
            ClipClassifier.IDX_ID_CARD, ClipClassifier.IDX_CERTIFICATE ->
                "疑似证件 / 证书，但把握不足（${fmt2(docProb)}）"
            ClipClassifier.IDX_UI -> "疑似手机截图 / 界面设计（把握不足）"
            ClipClassifier.IDX_DOC -> "海报 / 图文 / 文档"
            ClipClassifier.IDX_ANIME -> "疑似动漫，但概率 ${fmt2(anime)} 未达阈值 ${fmt2(ANIME_MIN)}"
            ClipClassifier.IDX_REAL_PERSON -> "疑似实拍人物，但概率 ${fmt2(realPerson)} 未达阈值 ${fmt2(REAL_PERSON_MIN)}"
            else -> "实拍场景 / 物体"
        }
        val conf = when (topIdx) {
            ClipClassifier.IDX_ANIME, ClipClassifier.IDX_REAL_PERSON,
            ClipClassifier.IDX_ID_CARD, ClipClassifier.IDX_CERTIFICATE -> (0.40f + 0.35f * topProb).coerceIn(0.40f, 0.75f)
            else -> (0.60f + 0.35f * topProb).coerceIn(0.55f, 0.95f)
        }
        val reasons = buildList {
            add("• 分类线索：$clue")
            if (input.faceCount == 0) add("• 未检测到人脸")
            if (ev != null) add("• OCR 校验未通过：${ev.summary}")
            add("• $clipLine")
        }
        return Decision(PhotoCategory.OTHER, conf, reasons)
    }
}
