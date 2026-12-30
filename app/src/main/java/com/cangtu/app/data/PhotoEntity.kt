package com.cangtu.app.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/** 照片分类。顺序即 UI 中展示顺序。 */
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
    /** 扫描时识别为混淆图（元数据标记或像素特征）：详情页打开时自动解混淆显示 */
    @ColumnInfo(defaultValue = "0") val obfuscated: Boolean = false,
    /** 是否为视频（视频不参与图片分类，仅展示与播放） */
    @ColumnInfo(defaultValue = "0") val isVideo: Boolean = false,
    /** 视频时长（毫秒）；图片为 0 */
    @ColumnInfo(defaultValue = "0") val durationMs: Long = 0,
    /**
     * 相似图片用的 CLIP 图像特征向量（512 维 fp16，L2 归一化，1024 字节，见 EmbeddingCodec）；
     * null = 尚未建立索引；空数组 = 尝试过但读取/解码失败（不再重复重试）；视频恒为 null。
     */
    @ColumnInfo(typeAffinity = ColumnInfo.BLOB) val embedding: ByteArray? = null,
    /** 拍摄地点（WGS84 经纬度，来自媒体库/EXIF GPS）；没有或无权限读取时为 null */
    val latitude: Double? = null,
    val longitude: Double? = null,
    /**
     * 照片文件内容的 SHA-256（小写 64 位），用于「相册瘦身」比对云端副本、免重复读文件计算；
     * 视频与尚未计算的旧记录为 null。
     */
    val sha256: String? = null,
) {
    /** 是否有有效的拍摄地点坐标（排除 0,0 占位和越界值） */
    val hasLocation: Boolean
        get() {
            val lat = latitude ?: return false
            val lon = longitude ?: return false
            if (lat == 0.0 && lon == 0.0) return false
            return lat in -90.0..90.0 && lon in -180.0..180.0
        }
    /** 最终生效的类别：人工校正优先 */
    val effectiveCategory: PhotoCategory get() = PhotoCategory.fromKey(userLabel ?: category)

    val machineCategory: PhotoCategory get() = PhotoCategory.fromKey(category)

    val reasonsList: List<String> get() = if (reasons.isBlank()) emptyList() else reasons.split('\n')

    /**
     * 是否"完全匹配"：视觉模型对当前分组对应类别的匹配度为 100%。
     * clipProbs 按两位小数存储（如 "动漫=1.00;截图UI=0.00;..."），按 >=0.995 判定。
     * 直接复用已有分析结果，不需要重新扫描。
     */
    val perfectMatch: Boolean
        get() {
            if (clipProbs.isBlank()) return false
            val probs = HashMap<String, Float>(8)
            clipProbs.split(';').forEach { seg ->
                val i = seg.indexOf('=')
                if (i > 0) {
                    seg.substring(i + 1).trim().toFloatOrNull()?.let { probs[seg.substring(0, i).trim()] = it }
                }
            }
            fun p(name: String) = probs[name] ?: 0f
            val target = when (effectiveCategory) {
                PhotoCategory.ID_PHOTO -> maxOf(p("证件卡片"), p("证书文书"))
                PhotoCategory.ANIME -> p("动漫")
                PhotoCategory.PERSON -> p("实拍人物")
                PhotoCategory.SCREENSHOT -> maxOf(p("截图UI"), p("图文海报"))
                PhotoCategory.OTHER -> maxOf(p("图文海报"), p("实拍其它"))
                PhotoCategory.VIDEO -> 0f
            }
            return target >= 0.995f
        }

    /**
     * 严格分组（"精准匹配"设置）下的归类：用户自定义分组始终优先保留；
     * 其余照片只有分组匹配度 100% 才留在原分组，其余非"其它"的统一归入"其它"；"全部"仍是全部照片。
     */
    val strictCategory: PhotoCategory
        get() = when {
            userLabel != null -> effectiveCategory
            effectiveCategory == PhotoCategory.OTHER ||
                effectiveCategory == PhotoCategory.VIDEO ||
                perfectMatch -> effectiveCategory
            else -> PhotoCategory.OTHER
        }
}

/** Room 投影：只取判断文件是否变化所需的字段 */
data class PhotoSignature(val mediaId: Long, val signature: String)

/** Room 投影：相册瘦身比对云端副本时复用已入库的内容哈希 */
data class PhotoHashInfo(val mediaId: Long, val signature: String, val sha256: String?)

/** Room 投影：批量回写已计算出的内容哈希参数 */
data class PhotoHashUpdate(val mediaId: Long, val signature: String, val sha256: String)
