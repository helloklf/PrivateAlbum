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
    ) = ClassifierLogic.decide(
        ClassificationInput(
            clipProbs = clipProbs,
            faceCount = faceCount,
            screenshotHint = screenshotHint,
            documentEvidence = docEvidence,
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
        val d = decide(probs(anime = 0.70f, cert = 0.10f, idCard = 0.05f), docEvidence = evidence(idCardText))
        assertEquals(PhotoCategory.ANIME, d.category)
    }

    @Test
    fun `anime wins when top and above threshold`() {
        val d = decide(probs(anime = 0.97f, realOther = 0.03f))
        assertEquals(PhotoCategory.ANIME, d.category)
        assertEquals(0.97f, d.confidence, 0.001f)
    }

    @Test
    fun `screenshot with anime tendency becomes screenshot`() {
        val d = decide(probs(anime = 0.70f, ui = 0.28f, doc = 0.02f), screenshotHint = true)
        assertEquals(PhotoCategory.SCREENSHOT, d.category)
    }

    @Test
    fun `ui mockup is screenshot`() {
        val d = decide(probs(ui = 0.96f, doc = 0.02f, anime = 0.01f, realOther = 0.01f))
        assertEquals(PhotoCategory.SCREENSHOT, d.category)
        assertTrue(d.confidence > 0.9f)
    }

    @Test
    fun `ui mockup with false positive face is still screenshot`() {
        val d = decide(probs(ui = 1.00f), faceCount = 1)
        assertEquals(PhotoCategory.SCREENSHOT, d.category)
    }

    @Test
    fun `poster page is other and screenshot page is screenshot`() {
        val docProbs = probs(doc = 0.90f, ui = 0.06f, anime = 0.01f, realOther = 0.03f)
        assertEquals(PhotoCategory.OTHER, decide(docProbs, screenshotHint = false).category)
        assertEquals(PhotoCategory.SCREENSHOT, decide(docProbs, screenshotHint = true).category)
    }

    @Test
    fun `doc top below trigger falls into other with hint`() {
        val d = decide(probs(anime = 0.30f, cert = 0.22f, idCard = 0.02f, realOther = 0.46f))
        assertEquals(PhotoCategory.OTHER, d.category)
    }

    @Test
    fun `real person with face`() {
        val d = decide(probs(realPerson = 0.90f, realOther = 0.09f, anime = 0.01f), faceCount = 1)
        assertEquals(PhotoCategory.PERSON, d.category)
    }

    @Test
    fun `real person from clip even without detected face`() {
        val d = decide(probs(realPerson = 0.82f, realOther = 0.17f, anime = 0.01f))
        assertEquals(PhotoCategory.PERSON, d.category)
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
