package com.cangtu.app

import com.cangtu.app.analysis.ClassificationInput
import com.cangtu.app.analysis.ClassifierLogic
import com.cangtu.app.analysis.DocumentEvidence
import com.cangtu.app.data.PhotoCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClassifierLogicTest {

    // 顺序：动漫, 截图UI, 图文海报, 实拍人物, 实拍其它, 证件卡片, 证书文书
    private fun probs(
        anime: Float = 0f,
        ui: Float = 0f,
        doc: Float = 0f,
        realPerson: Float = 0f,
        realOther: Float = 0f,
        idCard: Float = 0f,
        cert: Float = 0f,
    ) = floatArrayOf(anime, ui, doc, realPerson, realOther, idCard, cert)

    private fun evidence(raw: String) = com.cangtu.app.analysis.DocumentKeywords.evaluate(raw)

    private fun decide(
        clipProbs: FloatArray,
        faceCount: Int = 0,
        screenshotHint: Boolean = false,
        docEvidence: DocumentEvidence? = null,
        faceAnimeVerdict: Boolean? = null,
    ) = ClassifierLogic.decide(
        ClassificationInput(
            clipProbs = clipProbs,
            faceCount = faceCount,
            screenshotHint = screenshotHint,
            documentEvidence = docEvidence,
            faceAnimeVerdict = faceAnimeVerdict,
        ),
    )

    private val idCardText = "姓名 张三 性别 男 民族 汉 出生 1990 年 1 月 1 日 住址 某省某市某路 公民身份号码 110101199001011234"
    private val certText = "毕业证书 学生 张三 性别 男 一九九零年一月生 于二零一二年九月至二零一六年六月在本校 计算机科学与技术 专业四年制本科学习 修完教学计划规定的全部课程 成绩合格 准予毕业 校名 某大学 校长 某某 证书编号 12345678"

    @Test
    fun `id card with ocr keyword wins`() {
        val d = decide(probs(anime = 0.05f, realOther = 0.15f, idCard = 0.80f), docEvidence = evidence(idCardText))
        assertEquals(PhotoCategory.ID_PHOTO, d.category)
        assertTrue(d.confidence > 0.8f)
        assertTrue(d.reasons.any { it.contains("OCR 校验通过") })
        assertTrue(d.reasons.any { it.contains("公民身份号码") })
    }

    @Test
    fun `certificate with ocr keyword wins even with detected face`() {
        val d = decide(probs(realPerson = 0.10f, cert = 0.85f), faceCount = 1, docEvidence = evidence(certText))
        assertEquals(PhotoCategory.ID_PHOTO, d.category)
    }

    @Test
    fun `doc candidate rejected by ocr falls to text page other`() {
        val news = "公司新闻 近日某大学发布通知 毕业证书 学位 专业 学校 均有调整 ".repeat(20)
        val ev = evidence(news)
        assertFalse(ev.accepted)
        val d = decide(probs(anime = 0.02f, cert = 0.93f, doc = 0.02f, realOther = 0.01f), docEvidence = ev)
        assertEquals(PhotoCategory.OTHER, d.category)
        assertTrue(d.reasons.any { it.contains("OCR 校验未通过") })
    }

    @Test
    fun `doc candidate rejected by ocr with screenshot hint becomes screenshot`() {
        val ev = evidence("点击领取 优惠券 二维码 ")
        assertFalse(ev.accepted)
        val d = decide(probs(anime = 0.02f, cert = 0.85f, ui = 0.05f), screenshotHint = true, docEvidence = ev)
        assertEquals(PhotoCategory.SCREENSHOT, d.category)
    }

    @Test
    fun `ocr evidence does not override when doc probability is negligible`() {
        val d = decide(probs(anime = 0.95f, cert = 0.03f, idCard = 0.02f), docEvidence = evidence(idCardText))
        assertEquals(PhotoCategory.ANIME, d.category)
    }

    @Test
    fun `confidence rule boundary - direct pass at 09 and margin pass at exactly 05`() {
        assertTrue(ClassifierLogic.isConfident(top = 0.90f, second = 0.60f))
        // 0.8 vs 0.3：领先 0.5，刚好通过
        assertTrue(ClassifierLogic.isConfident(top = 0.80f, second = 0.30f))
        assertFalse(ClassifierLogic.isConfident(top = 0.79f, second = 0.30f))
        assertFalse(ClassifierLogic.isConfident(top = 0.89f, second = 0.42f))
    }

    @Test
    fun `anime wins when top at least 09`() {
        val d = decide(probs(anime = 0.97f, realOther = 0.03f))
        assertEquals(PhotoCategory.ANIME, d.category)
        assertEquals(0.97f, d.confidence, 0.001f)
    }

    @Test
    fun `anime passes with clear margin below 09`() {
        // 动漫 0.80，次高 0.12：领先 0.68 ≥ 0.5 → 通过
        val d = decide(probs(anime = 0.80f, realPerson = 0.12f, realOther = 0.08f))
        assertEquals(PhotoCategory.ANIME, d.category)
    }

    @Test
    fun `anime without enough margin falls into other`() {
        // 动漫 0.72，次高 0.26：领先 0.46 < 0.5 且未达 0.9 → 不命中
        val d = decide(probs(anime = 0.72f, realPerson = 0.26f, realOther = 0.02f))
        assertEquals(PhotoCategory.OTHER, d.category)
        assertTrue(d.reasons.first().contains("置信条件"))
    }

    @Test
    fun `real photo of a child with high anime score goes to person when tie-breaker says real`() {
        // 宝宝/儿童照片常被零样本模型以 0.9+ 判成动漫；冲突区由实拍/动漫二分类模型裁决为实拍 → 人物
        val d = decide(
            probs(anime = 0.92f, realPerson = 0.06f, realOther = 0.02f),
            faceCount = 1,
            faceAnimeVerdict = false,
        )
        assertEquals(PhotoCategory.PERSON, d.category)
    }

    @Test
    fun `anime illustration with detected face goes to anime when tie-breaker says anime`() {
        val d = decide(
            probs(anime = 0.80f, realPerson = 0.15f, realOther = 0.05f),
            faceCount = 1,
            faceAnimeVerdict = true,
        )
        assertEquals(PhotoCategory.ANIME, d.category)
        assertTrue(d.reasons.any { it.contains("二分类模型判定为动漫") })
    }

    @Test
    fun `tie-breaker anime but clip not confident falls into other`() {
        // 微博截图：动漫 0.55、界面 0.29、人物 0.14，检测到 2 张脸（表情/头像），二分类模型倾向动漫；
        // 不满足 0.9/0.5 置信条件且不是截图特征 → 其它
        val d = decide(
            probs(anime = 0.55f, ui = 0.29f, realPerson = 0.14f, idCard = 0.02f),
            faceCount = 2,
            faceAnimeVerdict = true,
        )
        assertEquals(PhotoCategory.OTHER, d.category)
    }

    @Test
    fun `tie-breaker anime with screenshot hint and ui goes to screenshot`() {
        val d = decide(
            probs(anime = 0.55f, ui = 0.29f, realPerson = 0.14f, idCard = 0.02f),
            faceCount = 2,
            screenshotHint = true,
            faceAnimeVerdict = true,
        )
        assertEquals(PhotoCategory.SCREENSHOT, d.category)
    }

    @Test
    fun `face photo where clip does not think anime goes to person`() {
        val d = decide(probs(anime = 0.20f, realPerson = 0.60f, realOther = 0.20f), faceCount = 1, faceAnimeVerdict = null)
        assertEquals(PhotoCategory.PERSON, d.category)
    }

    @Test
    fun `screenshot with anime tendency becomes screenshot when anime is confident`() {
        val d = decide(probs(anime = 0.90f, ui = 0.28f, doc = 0.02f), screenshotHint = true)
        assertEquals(PhotoCategory.SCREENSHOT, d.category)
    }

    @Test
    fun `ui mockup at or above 085 is screenshot`() {
        val d = decide(probs(ui = 0.96f, doc = 0.02f, anime = 0.01f, realOther = 0.01f))
        assertEquals(PhotoCategory.SCREENSHOT, d.category)
        assertTrue(d.confidence > 0.9f)
    }

    @Test
    fun `ui screenshot passes with clear margin below 09`() {
        val d = decide(probs(ui = 0.80f, doc = 0.15f, realOther = 0.05f))
        assertEquals(PhotoCategory.SCREENSHOT, d.category)
    }

    @Test
    fun `ui screenshot without enough margin falls into other`() {
        val d = decide(probs(ui = 0.70f, doc = 0.27f, realOther = 0.03f))
        assertEquals(PhotoCategory.OTHER, d.category)
    }

    @Test
    fun `ui mockup with false positive face is still screenshot`() {
        val d = decide(probs(ui = 1.00f), faceCount = 1)
        assertEquals(PhotoCategory.SCREENSHOT, d.category)
    }

    @Test
    fun `poster page at 085 is other and screenshot page is screenshot`() {
        val docProbs = probs(doc = 0.90f, ui = 0.06f, anime = 0.01f, realOther = 0.03f)
        assertEquals(PhotoCategory.OTHER, decide(docProbs, screenshotHint = false).category)
        assertEquals(PhotoCategory.SCREENSHOT, decide(docProbs, screenshotHint = true).category)
    }

    @Test
    fun `real person with face`() {
        val d = decide(probs(realPerson = 0.90f, realOther = 0.09f, anime = 0.01f), faceCount = 1)
        assertEquals(PhotoCategory.PERSON, d.category)
    }

    @Test
    fun `real person from clip needs confidence rule when no face`() {
        assertEquals(PhotoCategory.PERSON, decide(probs(realPerson = 0.90f, realOther = 0.09f, anime = 0.01f)).category)
        assertEquals(PhotoCategory.OTHER, decide(probs(realPerson = 0.60f, realOther = 0.39f, anime = 0.01f)).category)
    }

    @Test
    fun `crowd photo with many faces stays person even if ui score is moderate`() {
        val d = decide(probs(anime = 0.06f, ui = 0.53f, doc = 0.28f, realPerson = 0.01f, realOther = 0.12f), faceCount = 16)
        assertEquals(PhotoCategory.PERSON, d.category)
    }

    @Test
    fun `real scene photo is other`() {
        val d = decide(probs(realOther = 0.93f, anime = 0.03f, doc = 0.02f, realPerson = 0.02f))
        assertEquals(PhotoCategory.OTHER, d.category)
        assertTrue(d.confidence > 0.85f)
    }
}
