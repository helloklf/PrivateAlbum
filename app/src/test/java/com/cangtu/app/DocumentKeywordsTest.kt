package com.cangtu.app

import com.cangtu.app.analysis.DocumentKeywords
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DocumentKeywordsTest {

    @Test
    fun `id card front passes`() {
        val r = DocumentKeywords.evaluate(
            "姓名 张三\n性别 男 民族 汉\n出生 1990 年 1 月 1 日\n住址 某省某市某区某路 1 号\n公民身份号码 110101199001011234",
        )
        assertTrue(r.accepted)
        assertTrue(r.strongHits.contains("公民身份号码"))
    }

    @Test
    fun `id card back passes`() {
        val r = DocumentKeywords.evaluate("中华人民共和国\n居民身份证\n签发机关 某某市公安局\n有效期限 2020.01.01-2040.01.01")
        assertTrue(r.accepted)
    }

    @Test
    fun `graduation certificate passes`() {
        val r = DocumentKeywords.evaluate(
            "毕业证书 学生张三 性别男 一九九零年一月生 于二零一二年九月至二零一六年六月在本校计算机科学与技术专业四年制本科学习 " +
                "修完教学计划规定的全部课程 成绩合格 准予毕业 校名 某大学 校长 某某 证书编号 12345678",
        )
        assertTrue(r.accepted)
    }

    @Test
    fun `business license passes`() {
        val r = DocumentKeywords.evaluate("营业执照 统一社会信用代码 91330000MA2XXXXXX1 名称 某某科技有限公司 法定代表人 李四 经营范围 软件开发")
        assertTrue(r.accepted)
    }

    @Test
    fun `long news article mentioning certificate is rejected`() {
        val news = "近日，某高校发布通知，对毕业证书、学位证书的发放流程进行了调整。".repeat(12)
        val r = DocumentKeywords.evaluate(news)
        assertFalse(r.accepted)
        assertTrue(r.strongHits.isNotEmpty())
    }

    @Test
    fun `short promo with a single weak word is rejected`() {
        val r = DocumentKeywords.evaluate("限时活动 扫码领取精美证书")
        assertFalse(r.accepted)
    }

    @Test
    fun `empty text is rejected`() {
        val r = DocumentKeywords.evaluate("   \n ")
        assertFalse(r.accepted)
        assertTrue(r.summary.contains("未识别到文字"))
    }
}
