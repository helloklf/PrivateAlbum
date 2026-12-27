package com.cangtu.app.data

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale

/**
 * 内容寻址命名：隐私相册里的文件统一命名为 <sha256>.<扩展名>。
 * 同一张图片无论来自哪台设备、原文件名是什么，只要内容相同就会得到同一个文件名，
 * 本地隐私相册和 139 云端都可以据此去重。
 */
object HashName {

    private val HASH_RE = Regex("^[0-9a-f]{64}$")

    data class MediaHash(val sha256: String, val ext: String)

    /** 从哈希文件名里取出 SHA-256；不是哈希命名返回 null */
    fun shaFromName(name: String): String? {
        val i = name.lastIndexOf('.')
        if (i <= 0) return null
        val stem = name.substring(0, i).lowercase(Locale.ROOT)
        return stem.takeIf { HASH_RE.matches(it) }
    }

    fun isHashName(name: String): Boolean = shaFromName(name) != null

    /** 从原文件名取扩展名（小写，jpeg 归一为 jpg）；取不到返回 null */
    fun extFromName(name: String): String? {
        val i = name.lastIndexOf('.')
        if (i <= 0 || i == name.length - 1) return null
        var ext = name.substring(i + 1).lowercase(Locale.ROOT)
        if (ext == "jpeg") ext = "jpg"
        if (ext.isEmpty() || ext.length > 5 || !ext.all { it in 'a'..'z' || it in '0'..'9' }) return null
        return ext
    }

    fun extFromMime(mime: String?): String? = when (mime?.lowercase(Locale.ROOT)?.substringBefore(';')?.trim()) {
        "image/jpeg" -> "jpg"
        "image/png" -> "png"
        "image/webp" -> "webp"
        "image/gif" -> "gif"
        "image/heic" -> "heic"
        "image/heif" -> "heif"
        "image/bmp", "image/x-ms-bmp" -> "bmp"
        "image/avif" -> "avif"
        else -> null
    }

    /** 按文件头识别图片格式（比原文件名可靠，保证同一份字节跨设备命名一致） */
    fun extFromHeader(header: ByteArray): String? {
        fun b(i: Int) = if (i < header.size) header[i].toInt() and 0xFF else -1
        fun ascii(off: Int, len: Int): String {
            if (off + len > header.size) return ""
            return String(header, off, len, Charsets.ISO_8859_1)
        }
        if (header.size >= 3 && b(0) == 0xFF && b(1) == 0xD8 && b(2) == 0xFF) return "jpg"
        if (header.size >= 8 && b(0) == 0x89 && b(1) == 0x50 && b(2) == 0x4E && b(3) == 0x47 &&
            b(4) == 0x0D && b(5) == 0x0A && b(6) == 0x1A && b(7) == 0x0A) return "png"
        if (ascii(0, 4) == "GIF8") return "gif"
        if (ascii(0, 4) == "RIFF" && ascii(8, 4) == "WEBP") return "webp"
        if (header.size >= 2 && b(0) == 0x42 && b(1) == 0x4D) return "bmp"
        if (ascii(4, 4) == "ftyp") {
            val brand = ascii(8, 4).lowercase(Locale.ROOT)
            return when {
                brand.startsWith("avi") -> "avif"
                brand.startsWith("hei") || brand.startsWith("hev") || brand.startsWith("hvc") ||
                    brand.startsWith("mif") || brand.startsWith("msf") -> "heic"
                else -> null
            }
        }
        return null
    }

    fun fileName(sha256: String, ext: String?): String {
        var e = ext?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (e == "jpeg") e = "jpg"
        if (e.isEmpty()) e = "jpg"
        return "${sha256.lowercase(Locale.ROOT)}.$e"
    }

    /** 计算流内容的 SHA-256，同时保留前 16 字节用于识别格式 */
    private fun digestStream(input: InputStream): Pair<String, ByteArray> {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(128 * 1024)
        val header = ByteArray(16)
        var headerLen = 0
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            if (headerLen < header.size && n > 0) {
                val take = minOf(header.size - headerLen, n)
                System.arraycopy(buf, 0, header, headerLen, take)
                headerLen += take
            }
            md.update(buf, 0, n)
        }
        val hex = md.digest().joinToString("") { String.format(Locale.ROOT, "%02x", it) }
        return hex to header.copyOf(headerLen)
    }

    fun sha256File(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(128 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { String.format(Locale.ROOT, "%02x", it) }
    }

    /**
     * 计算 MediaStore 图片的 SHA-256 与扩展名：content URI → 直接路径 → root sha256sum。
     * 扩展名优先按文件头判断，其次原文件名、MIME、最后兜底 jpg。
     */
    fun hashMedia(
        context: Context,
        uri: Uri,
        fallbackPath: String?,
        originalName: String,
        mime: String?,
    ): MediaHash? {
        fun toResult(sha: String, header: ByteArray?): MediaHash {
            val ext = header?.let { extFromHeader(it) }
                ?: extFromName(originalName)
                ?: extFromMime(mime)
                ?: "jpg"
            return MediaHash(sha.lowercase(Locale.ROOT), ext)
        }
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val (sha, header) = digestStream(input)
                return toResult(sha, header)
            }
        } catch (_: Exception) {
        }
        if (fallbackPath != null) {
            try {
                val f = File(fallbackPath)
                if (f.exists() && f.canRead()) {
                    f.inputStream().use { input ->
                        val (sha, header) = digestStream(input)
                        return toResult(sha, header)
                    }
                }
            } catch (_: Exception) {
            }
            if (RootHelper.peek() == true) {
                val r = runCatching { RootHelper.run("sha256sum ${shQuote(fallbackPath)} 2>/dev/null") }.getOrNull()
                val sha = r?.second?.trim()?.substringBefore(' ')?.lowercase(Locale.ROOT)
                if (sha != null && HASH_RE.matches(sha)) return toResult(sha, null)
            }
        }
        return null
    }

    private fun shQuote(s: String): String = "'" + s.replace("'", "'\\''") + "'"
}
