package com.cangtu.app.data

import androidx.room.Entity
import androidx.room.PrimaryKey

/** 照片分类。顺序即 UI 中展示顺序。 */
enum class PhotoCategory(val key: String, val label: String) {
    ID_PHOTO("ID_PHOTO", "证件照"),
    ANIME("ANIME", "动漫"),
    PERSON("PERSON", "人物"),
    SCREENSHOT("SCREENSHOT", "截图"),
    OTHER("OTHER", "其它");

    companion object {
        fun fromKey(key: String?): PhotoCategory = entries.firstOrNull { it.key == key } ?: OTHER
    }
}

@Entity(tableName = "photos")
data class PhotoEntity(
    @PrimaryKey val mediaId: Long,
    val uri: String,
    val displayName: String,
    val bucketName: String?,
    val dateModified: Long,
    val dateTaken: Long,
    val size: Long,
    val width: Int,
    val height: Int,
    /** 用于判断文件是否变化：修改时间 + 大小 + 宽高 */
    val signature: String,
    val analyzedAt: Long,
    /** 模型判断的类别 key */
    val category: String,
    /** 0..1，对本次判断的把握程度 */
    val confidence: Float,
    /** 判断依据，每行一条 */
    val reasons: String,
    val faceCount: Int,
    val animeScore: Float,
    val realScore: Float,
    val aspectRatio: Float,
    /** 视觉模型各类别概率，形如 "动漫=0.98;截图UI=0.01;..." */
    val clipProbs: String = "",
    /** 人工校正后的类别 key；null 表示未校正 */
    val userLabel: String? = null,
    val userLabelAt: Long? = null,
    /** 分析失败时的原因 */
    val error: String? = null,
) {
    /** 最终生效的类别：人工校正优先 */
    val effectiveCategory: PhotoCategory get() = PhotoCategory.fromKey(userLabel ?: category)

    val machineCategory: PhotoCategory get() = PhotoCategory.fromKey(category)

    val corrected: Boolean get() = userLabel != null && userLabel != category

    val reasonsList: List<String> get() = if (reasons.isBlank()) emptyList() else reasons.split('\n')
}

/** Room 投影：只取判断文件是否变化所需的字段 */
data class PhotoSignature(val mediaId: Long, val signature: String)
