package com.cangtu.app

import com.cangtu.app.data.HashName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HashNameTest {

    private val sha = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"

    @Test
    fun parsesHashFileName() {
        assertEquals(sha, HashName.shaFromName("$sha.jpg"))
        assertEquals(sha, HashName.shaFromName("${sha.uppercase()}.png"))
        assertTrue(HashName.isHashName("$sha.webp"))
        assertFalse(HashName.isHashName("IMG_20240101.jpg"))
        assertFalse(HashName.isHashName("$sha"))
        assertFalse(HashName.isHashName("${sha.dropLast(1)}.jpg"))
        assertNull(HashName.shaFromName(".jpg"))
    }

    @Test
    fun normalizesExtension() {
        assertEquals("jpg", HashName.extFromName("IMG_0001.JPEG"))
        assertEquals("jpg", HashName.extFromName("a.Jpg"))
        assertEquals("png", HashName.extFromName("a.b.PNG"))
        assertNull(HashName.extFromName("noext"))
        assertNull(HashName.extFromName("bad.ext!"))
        assertEquals("$sha.jpg", HashName.fileName(sha.uppercase(), "jpeg"))
        assertEquals("$sha.jpg", HashName.fileName(sha, null))
    }

    @Test
    fun detectsExtensionFromHeader() {
        assertEquals("jpg", HashName.extFromHeader(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())))
        assertEquals(
            "png",
            HashName.extFromHeader(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)),
        )
        assertEquals("gif", HashName.extFromHeader("GIF89a".toByteArray()))
        assertEquals("webp", HashName.extFromHeader("RIFF\$\$\$\$WEBPVP8 ".toByteArray()))
        assertEquals("bmp", HashName.extFromHeader(byteArrayOf(0x42, 0x4D, 0, 0)))
        assertEquals("heic", HashName.extFromHeader(byteArrayOf(0, 0, 0, 0) + "ftypheic".toByteArray()))
        assertEquals("avif", HashName.extFromHeader(byteArrayOf(0, 0, 0, 0) + "ftypavif".toByteArray()))
        assertNull(HashName.extFromHeader(byteArrayOf(1, 2, 3)))
    }
}
