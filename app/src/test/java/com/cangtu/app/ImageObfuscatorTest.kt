package com.cangtu.app

import com.cangtu.app.data.ImageObfuscator
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class ImageObfuscatorTest {

    // 以下期望值由网页 xiaofanqiehunxiao.com 的原版 JS 算法直接跑出来
    @Test
    fun gilbertOrderMatchesWebsite() {
        assertArrayEquals(intArrayOf(0, 4, 5, 1, 2, 6, 7, 3), ImageObfuscator.gilbertOrder(4, 2))
        assertArrayEquals(intArrayOf(0, 3, 6, 7, 8, 5, 4, 1, 2), ImageObfuscator.gilbertOrder(3, 3))
        assertArrayEquals(
            intArrayOf(0, 5, 10, 11, 6, 1, 2, 7, 12, 13, 14, 9, 8, 3, 4),
            ImageObfuscator.gilbertOrder(5, 3),
        )
    }

    @Test
    fun transformMatchesWebsite() {
        val pixels = IntArray(8) { it }
        assertArrayEquals(
            intArrayOf(1, 7, 3, 5, 2, 6, 0, 4),
            ImageObfuscator.transformPixels(pixels, 4, 2, decode = false),
        )
        assertArrayEquals(
            intArrayOf(6, 0, 4, 2, 7, 3, 5, 1),
            ImageObfuscator.transformPixels(pixels, 4, 2, decode = true),
        )
        val pixels15 = IntArray(15) { it }
        assertArrayEquals(
            intArrayOf(2, 9, 8, 6, 1, 7, 14, 3, 11, 10, 12, 13, 4, 0, 5),
            ImageObfuscator.transformPixels(pixels15, 5, 3, decode = false),
        )
        assertArrayEquals(
            intArrayOf(13, 4, 0, 7, 12, 14, 3, 5, 2, 1, 9, 8, 10, 11, 6),
            ImageObfuscator.transformPixels(pixels15, 5, 3, decode = true),
        )
    }

    @Test
    fun obfuscateAndDeobfuscateAreInverse() {
        for ((w, h) in listOf(1 to 1, 2 to 3, 13 to 7, 17 to 9, 32 to 24)) {
            val pixels = IntArray(w * h) { i -> i * 2654435761.toInt() }
            val enc = ImageObfuscator.transformPixels(pixels, w, h, decode = false)
            val dec = ImageObfuscator.transformPixels(enc, w, h, decode = true)
            assertArrayEquals("${w}x$h 混淆后解混淆应还原", pixels, dec)
            val enc2 = ImageObfuscator.transformPixels(pixels, w, h, decode = true)
            val dec2 = ImageObfuscator.transformPixels(enc2, w, h, decode = false)
            assertArrayEquals("${w}x$h 解混淆后混淆应还原", pixels, dec2)
        }
    }

    @Test
    fun gilbertOrderCoversEveryPixelOnce() {
        for ((w, h) in listOf(1 to 1, 2 to 1, 1 to 2, 3 to 3, 13 to 7, 17 to 9, 64 to 48)) {
            val order = ImageObfuscator.gilbertOrder(w, h)
            assertEquals("${w}x$h 长度", w * h, order.size)
            val seen = BooleanArray(w * h)
            for (idx in order) {
                assertEquals("${w}x$h 越界", false, seen[idx])
                seen[idx] = true
            }
            assertEquals("${w}x$h 全覆盖", true, seen.all { it })
        }
    }
}
