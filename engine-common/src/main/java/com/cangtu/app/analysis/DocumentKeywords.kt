package com.cangtu.app.analysis

/** OCR 文字里是否包含"证件 / 证书"类特征 */
data class DocumentEvidence(
    val textLength: Int,
    val strongHits: List<String>,
    val weakHits: List<String>,
    /** 是否通过关键词校验（结合文字量上限，过滤掉大段文章/新闻截图） */
    val accepted: Boolean,
    /** 给用户看的校验说明 */
    val summary: String,
)

/**
 * 证件 / 证书类照片的 OCR 关键词校验（纯逻辑，可单元测试）。
 *
 * 思路：零样本视觉模型会把新闻文字截图、二维码海报、包装盒等也判成"证书/文档"，
 * 用 OCR 关键词 + 文字量上限做二次把关：
 * - 强关键词单独命中即可（如 "公民身份号码"、"毕业证书"、"营业执照"），但文字量不能太多；
 * - 弱关键词（姓名/证书/合同…）需同时命中多个且文字量很少。
 */
object DocumentKeywords {

    /** 强特征词：出现在证件/证书上的标志性字段 */
    val STRONG = listOf(
        // 身份证 / 护照 / 驾照 / 社保卡 / 银行卡
        "公民身份号码", "居民身份证", "签发机关", "有效期限", "机动车驾驶证", "机动车行驶证",
        "驾驶证", "行驶证", "护照", "社会保障卡", "社保卡",
        // 注意：不要把"信用卡/储蓄卡/借记卡/银联"当强关键词——付款页面、购物截图里到处都是，会误报
        // 证书 / 证明
        "毕业证书", "学位证书", "结业证书", "肄业证书", "荣誉证书", "获奖证书", "资格证书",
        "执业证书", "职称证书", "准入类资格", "准予毕业", "学士学位", "硕士学位", "博士学位",
        "特发此证", "特颁此证", "录取通知书", "结婚证", "离婚证", "不动产权", "房地产权证", "房产证",
        // 单位/经营类
        "营业执照", "统一社会信用代码",
    )

    /** 弱特征词：证件/证书常见字段，但文章里也可能出现，需要多个同时命中且文字量很少 */
    val WEAK = listOf(
        "姓名", "性别", "民族", "出生", "住址", "身份证", "证书", "证号", "编号", "合同", "协议",
        "发票", "收据", "票据", "盖章", "有效期", "颁发", "授予", "奖状", "荣誉", "毕业", "学位",
        "专业", "学校", "登记", "注册", "法定代表人", "经营范围", "许可", "认证", "检验", "等级",
        "学号", "工号", "卡号", "公章", "签章", "发证", "持证人", "照片",
    )

    /** 含强关键词时允许的最大文字量（字符）：真实证件/证书的 OCR 文字量通常不超过两三百字 */
    const val MAX_LEN_STRONG = 280
    /** 仅弱关键词命中时允许的最大文字量 */
    const val MAX_LEN_WEAK = 200
    /** 仅弱关键词命中时至少需要的不同关键词数 */
    const val MIN_WEAK_HITS = 5

    fun evaluate(rawText: String): DocumentEvidence {
        val compact = rawText.replace(Regex("[\\s\\u3000]+"), "")
        val len = compact.length
        if (len == 0) {
            return DocumentEvidence(0, emptyList(), emptyList(), false, "未识别到文字")
        }
        val strongHits = STRONG.filter { compact.contains(it) }.distinct()
        val weakHits = WEAK.filter { compact.contains(it) }.distinct()
        val acceptedByStrong = strongHits.isNotEmpty() && len <= MAX_LEN_STRONG
        val acceptedByWeak = strongHits.isEmpty() && weakHits.size >= MIN_WEAK_HITS && len <= MAX_LEN_WEAK
        val accepted = acceptedByStrong || acceptedByWeak
        val summary = buildString {
            append("共识别 ${len} 字")
            if (strongHits.isNotEmpty()) append("，命中关键词：${strongHits.joinToString("、")}")
            else if (weakHits.isNotEmpty()) append("，常见字段：${weakHits.take(6).joinToString("、")}${if (weakHits.size > 6) "等" else ""}")
            append(if (accepted) " → 通过" else " → 未通过")
        }
        return DocumentEvidence(len, strongHits, weakHits, accepted, summary)
    }
}
