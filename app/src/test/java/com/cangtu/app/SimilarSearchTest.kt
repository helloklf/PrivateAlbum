package com.cangtu.app

import com.cangtu.app.analysis.EmbeddingCodec
import com.cangtu.app.analysis.SimilarSearch
import com.cangtu.app.data.PhotoEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SimilarSearchTest {

    private fun photo(
        id: Long,
        dateTaken: Long = 0L,
        embedding: ByteArray? = null,
        isVideo: Boolean = false,
        latitude: Double? = null,
        longitude: Double? = null,
    ) = PhotoEntity(
        mediaId = id,
        uri = "content://media/external/images/media/$id",
        displayName = "$id.jpg",
        bucketName = "Camera",
        dateModified = dateTaken,
        dateTaken = dateTaken,
        size = 1000,
        width = 100,
        height = 100,
        signature = "sig$id",
        analyzedAt = 0,
        category = "OTHER",
        confidence = 1f,
        reasons = "",
        faceCount = 0,
        animeScore = 0f,
        realScore = 0f,
        aspectRatio = 1f,
        embedding = embedding,
        isVideo = isVideo,
        latitude = latitude,
        longitude = longitude,
    )

    /** 生成一个近似给定的方向向量并 L2 归一化（第二维越大与 vec(1f) 夹角越大、余弦越低） */
    private fun vec(first: Float, second: Float = 0f): FloatArray {
        val v = FloatArray(EmbeddingCodec.DIM)
        v[0] = first
        v[1] = second
        var norm = 0f
        for (x in v) norm += x * x
        norm = kotlin.math.sqrt(norm)
        for (i in v.indices) v[i] /= norm
        return v
    }

    @Test
    fun codecRoundTripKeepsCosine() {
        val a = vec(0.8f, 0.6f)
        val bytes = EmbeddingCodec.encode(a)
        assertEquals(EmbeddingCodec.BYTES, bytes.size)
        val decoded = EmbeddingCodec.decode(bytes)
        assertNotNull(decoded)
        val dot = SimilarSearch.cosine(a, decoded!!)
        assertTrue("fp16 往返后余弦应接近 1，实际 $dot", dot > 0.999f)
        assertNull(EmbeddingCodec.decode(ByteArray(0)))
        assertNull(EmbeddingCodec.decode(ByteArray(10)))
    }

    @Test
    fun timeMatchesOnlyWithinFourHoursAndRequiresBothDates() {
        val hour = 60 * 60 * 1000L
        val source = photo(1, dateTaken = 100 * hour)
        val before = photo(2, dateTaken = 96 * hour) // 刚好差 4 小时
        val after = photo(3, dateTaken = 104 * hour) // 刚好差 4 小时
        val tooFar = photo(4, dateTaken = 104 * hour + 1)
        val noDate = photo(5, dateTaken = 0L)
        val video = photo(6, dateTaken = 101 * hour, isVideo = true) // 视频不参与匹配
        val result = SimilarSearch.findSimilar(
            source = source,
            candidates = listOf(before, after, tooFar, noDate, video),
        ).time
        assertEquals(setOf(2L, 3L), result.toSet())

        // 源图没有拍摄时间时，时间维度为空
        val noDateSource = photo(9, dateTaken = 0L)
        assertTrue(SimilarSearch.findSimilar(noDateSource, listOf(photo(10, dateTaken = 100 * hour))).time.isEmpty())
    }

    @Test
    fun timeMatchesSortedByTimeDifferenceAndTruncated() {
        val hour = 60 * 60 * 1000L
        val source = photo(1, dateTaken = 100 * hour)
        val candidates = listOf(
            photo(2, dateTaken = 103 * hour),
            photo(3, dateTaken = 99 * hour),
            photo(4, dateTaken = 101 * hour),
            photo(5, dateTaken = 97 * hour),
        )
        assertEquals(listOf(3L, 4L, 2L, 5L), SimilarSearch.findTimeMatches(source, candidates))
        assertEquals(listOf(3L, 4L), SimilarSearch.findTimeMatches(source, candidates, maxResults = 2))
    }

    @Test
    fun placeMatchesWithinRadiusSortedByDistance() {
        // 纬度 0.001 度约 111 米
        val source = photo(1, latitude = 30.0, longitude = 120.0)
        val same = photo(2, latitude = 30.0002, longitude = 120.0) // 约 22 米
        val near = photo(3, latitude = 30.004, longitude = 120.0) // 约 445 米
        val outside = photo(4, latitude = 30.005, longitude = 120.0) // 约 556 米
        val noGps = photo(5)
        val zero = photo(6, latitude = 0.0, longitude = 0.0)
        val result = SimilarSearch.findPlaceMatches(source, listOf(same, near, outside, noGps, zero))
        assertEquals(listOf(2L, 3L), result)

        // 源图没有有效坐标时地点维度为空
        assertTrue(SimilarSearch.findPlaceMatches(noGps, listOf(same)).isEmpty())
        assertTrue(SimilarSearch.findPlaceMatches(zero, listOf(same)).isEmpty())
    }

    @Test
    fun contentMatchesSortedBySimilarityAndSkipMissingEmbedding() {
        val source = photo(1, embedding = EmbeddingCodec.encode(vec(1f)))
        val near = photo(2, embedding = EmbeddingCodec.encode(vec(0.98f, 0.2f)))
        val farther = photo(3, embedding = EmbeddingCodec.encode(vec(0.9f, 0.44f)))
        val different = photo(4, embedding = EmbeddingCodec.encode(vec(1f, 5f)))
        val empty = photo(5, embedding = ByteArray(0))
        val result = SimilarSearch.findContentMatches(
            source = source,
            candidates = listOf(farther, near, different, empty),
            threshold = 0.8f,
        )
        assertEquals(listOf(2L, 3L), result)
        assertTrue(SimilarSearch.findContentMatches(photo(9), listOf(near)).isEmpty())
    }

    @Test
    fun threeDimensionsAreIndependent() {
        val hour = 60 * 60 * 1000L
        val source = photo(
            1,
            dateTaken = 100 * hour,
            embedding = EmbeddingCodec.encode(vec(1f)),
            latitude = 30.0,
            longitude = 120.0,
        )
        val timeOnly = photo(2, dateTaken = 101 * hour)
        val placeOnly = photo(3, latitude = 30.0001, longitude = 120.0)
        val contentOnly = photo(4, embedding = EmbeddingCodec.encode(vec(1f)))
        val videoSameTime = photo(5, dateTaken = 101 * hour, isVideo = true)
        val groups = SimilarSearch.findSimilar(source, listOf(timeOnly, placeOnly, contentOnly, videoSameTime))
        assertEquals(listOf(2L), groups.time)
        assertEquals(listOf(3L), groups.place)
        assertEquals(listOf(4L), groups.content)
    }
}
