package com.cangtu.app.analysis

import com.cangtu.app.data.PhotoEntity
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** 相似图片按三个维度分别匹配的结果（界面用标签页分别展示） */
data class SimilarResults(
    /** 拍摄时间：前后 4 小时内拍摄的照片 id，按时间差从近到远 */
    val time: List<Long> = emptyList(),
    /** 拍摄地点：距离源图 500 米内的照片 id，按距离从近到远 */
    val place: List<Long> = emptyList(),
    /** 画面内容：CLIP 特征向量相似的照片 id，按相似度从高到低 */
    val content: List<Long> = emptyList(),
)

/**
 * 相似图片检索（纯逻辑，可单元测试），三个维度互相独立：
 * - 拍摄时间：源图与候选图都有拍摄时间（dateTaken > 0），相差在前后 4 小时内；
 * - 拍摄地点：源图与候选图都有有效 GPS 坐标，球面距离在 500 米内；
 * - 画面内容：MobileCLIP 图像特征向量余弦相似度达到阈值。
 * 源图自身与视频不参与；源图缺少对应维度信息时该维度结果为空。
 */
object SimilarSearch {
    /** 拍摄时间相近窗口：前后 4 小时 */
    const val TIME_WINDOW_MS = 4L * 60 * 60 * 1000
    /** 拍摄地点匹配半径：同一地点 500 米内（GPS 定位误差 + 同一景点走动范围） */
    const val PLACE_RADIUS_METERS = 500.0
    /**
     * 画面相似度阈值（余弦相似度）。
     * 按测试机 3228 张真实相册校准：不相关图片中位数约 0.60，99% 分位约 0.86；
     * 0.90 时平均每张命中约 12 张（中位数 3 张），既不会满屏泛相似，也能覆盖同场景/同主体。
     */
    const val SIMILARITY_THRESHOLD = 0.90f
    /** 每个维度最多返回的张数（排序后截断，避免一次列出整本相册） */
    const val MAX_RESULTS = 300

    fun findSimilar(
        source: PhotoEntity,
        candidates: List<PhotoEntity>,
        threshold: Float = SIMILARITY_THRESHOLD,
        maxResults: Int = MAX_RESULTS,
        timeWindowMs: Long = TIME_WINDOW_MS,
        placeRadiusMeters: Double = PLACE_RADIUS_METERS,
    ): SimilarResults {
        val base = candidates.filter { it.mediaId != source.mediaId && !it.isVideo }
        val time = findTimeMatches(source, base, maxResults, timeWindowMs)
        val place = findPlaceMatches(source, base, maxResults, placeRadiusMeters)
        val content = findContentMatches(source, base, threshold, maxResults)
        return SimilarResults(time = time, place = place, content = content)
    }

    /** 拍摄时间前后 [timeWindowMs] 内拍摄的照片，按时间差升序 */
    fun findTimeMatches(
        source: PhotoEntity,
        candidates: List<PhotoEntity>,
        maxResults: Int = MAX_RESULTS,
        timeWindowMs: Long = TIME_WINDOW_MS,
    ): List<Long> {
        val sourceTime = source.dateTaken.takeIf { it > 0L } ?: return emptyList()
        return candidates.asSequence()
            .filter { !it.isVideo && it.dateTaken > 0L }
            .filter { it.mediaId != source.mediaId }
            .map { it to abs(it.dateTaken - sourceTime) }
            .filter { it.second <= timeWindowMs }
            .sortedBy { it.second }
            .take(maxResults)
            .map { it.first.mediaId }
            .toList()
    }

    /** 拍摄地点在 [placeRadiusMeters] 米内的照片，按球面距离升序 */
    fun findPlaceMatches(
        source: PhotoEntity,
        candidates: List<PhotoEntity>,
        maxResults: Int = MAX_RESULTS,
        placeRadiusMeters: Double = PLACE_RADIUS_METERS,
    ): List<Long> {
        if (!source.hasLocation) return emptyList()
        val sLat = source.latitude ?: return emptyList()
        val sLon = source.longitude ?: return emptyList()
        return candidates.asSequence()
            .filter { !it.isVideo && it.hasLocation }
            .map { it to distanceMeters(sLat, sLon, it.latitude!!, it.longitude!!) }
            .filter { it.second <= placeRadiusMeters }
            .sortedBy { it.second }
            .take(maxResults)
            .map { it.first.mediaId }
            .toList()
    }

    /** 画面内容相似的照片，按余弦相似度降序 */
    fun findContentMatches(
        source: PhotoEntity,
        candidates: List<PhotoEntity>,
        threshold: Float = SIMILARITY_THRESHOLD,
        maxResults: Int = MAX_RESULTS,
    ): List<Long> {
        val sourceVec = EmbeddingCodec.decode(source.embedding) ?: return emptyList()
        return candidates.asSequence()
            .filter { !it.isVideo }
            .mapNotNull { c ->
                val vec = EmbeddingCodec.decode(c.embedding) ?: return@mapNotNull null
                val sim = cosine(sourceVec, vec)
                if (sim >= threshold) c.mediaId to sim else null
            }
            .sortedByDescending { it.second }
            .take(maxResults)
            .map { it.first }
            .toList()
    }

    /** 余弦相似度：入库向量已 L2 归一化，直接点积即可 */
    internal fun cosine(a: FloatArray, b: FloatArray): Float {
        var dot = 0f
        for (i in a.indices) dot += a[i] * b[i]
        return dot
    }

    /** 地球表面两点间球面距离（Haversine 公式，米） */
    internal fun distanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6371000.0
        val phi1 = Math.toRadians(lat1)
        val phi2 = Math.toRadians(lat2)
        val dPhi = Math.toRadians(lat2 - lat1)
        val dLambda = Math.toRadians(lon2 - lon1)
        val a = sin(dPhi / 2) * sin(dPhi / 2) +
            cos(phi1) * cos(phi2) * sin(dLambda / 2) * sin(dLambda / 2)
        return 2 * r * asin(min(1.0, sqrt(a)))
    }
}
