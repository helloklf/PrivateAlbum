package com.cangtu.app.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import java.io.File
import java.io.InputStream
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * 「小番茄混淆」（xiaofanqiehunxiao.com）同款图片混淆/解混淆算法。
 *
 * 用 Gilbert 空间填充曲线把图片像素排成一维序列，再按黄金比例偏移量
 * L = round((sqrt(5)-1)/2 * 像素总数) 做循环移位：
 *   混淆：out[order[(s+L)%d]] = in[order[s]]
 *   解混淆：out[order[s]] = in[order[(s+L)%d]]
 * 与网页版「混淆 / 解混淆」按钮完全一致，可互相还原。
 */
object ImageObfuscator {

    /** 混淆输出的元数据标记：写入 JPEG COM 注释段，便于 App 下次打开时自动识别并解混淆 */
    const val OBFUSCATE_META_PREFIX = "cangtu:obfuscated:"
    const val OBFUSCATE_META_DESC = "${OBFUSCATE_META_PREFIX}xfq-v1"

    private const val MAX_PIXELS = 8_000_000L
    private const val MAX_SIDE = 4000

    /** 生成 Gilbert 曲线经过的像素下标序列（长度 width*height，每个像素出现一次） */
    fun gilbertOrder(width: Int, height: Int): IntArray {
        val out = IntArray(width * height)
        val pos = IntArray(1)
        if (width >= height) {
            p(0, 0, width, 0, 0, height, out, width, pos)
        } else {
            p(0, 0, 0, height, width, 0, out, width, pos)
        }
        return out
    }

    private fun sgn(v: Int): Int = if (v > 0) 1 else if (v < 0) -1 else 0

    // 对应网页版里的 Math.floor(v / 2)（负数向负无穷取整）
    private fun floorHalf(v: Int): Int = floor(v / 2.0).toInt()

    private fun p(
        t0: Int,
        n0: Int,
        e: Int,
        o: Int,
        c: Int,
        a: Int,
        out: IntArray,
        width: Int,
        pos: IntArray,
    ) {
        var t = t0
        var n = n0
        val m = abs(e + o)
        val l = abs(c + a)
        val u = sgn(e)
        val d = sgn(o)
        val bigL = sgn(c)
        val s = sgn(a)
        if (l == 1) {
            for (i in 0 until m) {
                out[pos[0]++] = t + n * width
                t += u
                n += d
            }
            return
        }
        if (m == 1) {
            for (i in 0 until l) {
                out[pos[0]++] = t + n * width
                t += bigL
                n += s
            }
            return
        }
        var h = floorHalf(e)
        var g = floorHalf(o)
        var i = floorHalf(c)
        var f = floorHalf(a)
        val sm = abs(h + g)
        val sl = abs(i + f)
        if (2 * m > 3 * l) {
            if (sm % 2 != 0 && m > 2) {
                h += u
                g += d
            }
            p(t, n, h, g, c, a, out, width, pos)
            p(t + h, n + g, e - h, o - g, c, a, out, width, pos)
        } else {
            if (sl % 2 != 0 && l > 2) {
                i += bigL
                f += s
            }
            p(t, n, i, f, h, g, out, width, pos)
            p(t + i, n + f, e, o, c - i, a - f, out, width, pos)
            p(
                t + (e - u) + (i - bigL),
                n + (o - d) + (f - s),
                -i,
                -f,
                -(e - h),
                -(o - g),
                out,
                width,
                pos,
            )
        }
    }

    /**
     * 像素置换。decode=false 为混淆（网页「混淆」按钮），decode=true 为解混淆（网页「解混淆」按钮）。
     * 两者互为逆操作。
     */
    fun transformPixels(pixels: IntArray, width: Int, height: Int, decode: Boolean): IntArray {
        val d = width * height
        require(pixels.size == d) { "pixel count mismatch" }
        val order = gilbertOrder(width, height)
        val shift = ((sqrt(5.0) - 1) / 2 * d).roundToInt()
        val out = IntArray(d)
        if (!decode) {
            for (s in 0 until d) {
                val src = order[s]
                val dst = order[(s + shift) % d]
                out[dst] = pixels[src]
            }
        } else {
            for (s in 0 until d) {
                val dst = order[s]
                val src = order[(s + shift) % d]
                out[dst] = pixels[src]
            }
        }
        return out
    }

    /** 与网页版一致：超过 800 万像素或单边超 4000 时等比缩小 */
    private fun targetSize(w: Int, h: Int): Pair<Int, Int> {
        val pixels = w.toLong() * h
        if (pixels <= MAX_PIXELS && w <= MAX_SIDE && h <= MAX_SIDE) return w to h
        val ratio = minOf(
            sqrt(MAX_PIXELS.toDouble() / pixels.toDouble()),
            MAX_SIDE.toDouble() / w,
            MAX_SIDE.toDouble() / h,
            1.0,
        )
        val tw = maxOf(1, Math.round(w * ratio).toInt())
        val th = maxOf(1, Math.round(h * ratio).toInt())
        return tw to th
    }

    /** 按网站规则读取图片为 Bitmap（大图自动等比缩小），open 需要每次返回新的输入流 */
    fun decodeBitmap(open: () -> InputStream?): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { open()?.use { BitmapFactory.decodeStream(it, null, bounds) } }
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0) return null
        val (tw, th) = targetSize(w, h)
        var sample = 1
        while (w / (sample * 2) >= tw && h / (sample * 2) >= th) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inSampleSize = sample
        }
        val raw = open()?.use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
        if (raw.width == tw && raw.height == th) return raw
        val scaled = Bitmap.createScaledBitmap(raw, tw, th, true)
        if (scaled !== raw) raw.recycle()
        return scaled
    }

    fun decodeBitmap(file: File): Bitmap? = decodeBitmap { file.inputStream() }

    fun decodeBitmap(context: Context, uri: Uri): Bitmap? =
        decodeBitmap { context.contentResolver.openInputStream(uri) }

    /** 对 Bitmap 做一次混淆或解混淆，返回新的 Bitmap（不回收传入的 source） */
    fun transformBitmap(source: Bitmap, decode: Boolean): Bitmap {
        val w = source.width
        val h = source.height
        val pixels = IntArray(w * h)
        source.getPixels(pixels, 0, w, 0, 0, w, h)
        val outPixels = transformPixels(pixels, w, h, decode)
        val result = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        result.setPixels(outPixels, 0, w, 0, 0, w, h)
        return result
    }

    /** 与网页版一致：输出 JPEG，质量 0.95 */
    fun saveJpeg(bitmap: Bitmap, file: File): Boolean {
        file.parentFile?.mkdirs()
        return try {
            file.outputStream().use { out -> bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out) }
        } catch (_: Exception) {
            false
        }
    }

    /** 加载图片 → 混淆/解混淆 → 保存成 JPEG 文件。load 每次调用需返回新的 Bitmap */
    fun processToFile(load: () -> Bitmap?, outFile: File, decode: Boolean): Boolean {
        val src = try {
            load()
        } catch (_: Throwable) {
            null
        } ?: return false
        try {
            val transformed = transformBitmap(src, decode)
            val saved = try {
                saveJpeg(transformed, outFile)
            } finally {
                transformed.recycle()
            }
            // 只有混淆输出才写入标记；解混淆输出不写，避免被再次自动解混淆
            if (saved && !decode) writeObfuscateMetadata(outFile)
            return saved
        } catch (_: Throwable) {
            return false
        } finally {
            src.recycle()
        }
    }

    /**
     * 在混淆后的 JPEG 紧跟 SOI 插入 COM（0xFFFE）注释段写入标记；
     * 写入失败不影响图片本身。只写自己的标记，不复制原图任何 EXIF/定位信息。
     */
    private fun writeObfuscateMetadata(file: File) {
        val tmp = File(file.parentFile, file.name + ".com.tmp")
        try {
            var valid = false
            file.inputStream().use { input ->
                val soi = ByteArray(2)
                if (input.read(soi) == 2 && soi[0] == 0xFF.toByte() && soi[1] == 0xD8.toByte()) {
                    valid = true
                    val payload = OBFUSCATE_META_DESC.toByteArray(Charsets.US_ASCII)
                    val segLen = payload.size + 2
                    tmp.outputStream().use { out ->
                        out.write(soi)
                        out.write(0xFF)
                        out.write(0xFE)
                        out.write((segLen shr 8) and 0xFF)
                        out.write(segLen and 0xFF)
                        out.write(payload)
                        input.copyTo(out)
                    }
                }
            }
            if (valid) {
                if (!tmp.renameTo(file)) {
                    tmp.copyTo(file, overwrite = true)
                    tmp.delete()
                }
            } else {
                tmp.delete()
            }
        } catch (e: Throwable) {
            tmp.delete()
            Log.w("CangTu", "写入混淆元数据失败: ${file.name}", e)
        }
    }

    /** 扫描 JPEG 头部各段，判断是否存在我们的 COM 混淆标记 */
    private fun hasObfuscateCom(input: InputStream): Boolean {
        if (input.read() != 0xFF || input.read() != 0xD8) return false
        while (true) {
            var b = input.read()
            if (b == -1 || b != 0xFF) return false
            while (b == 0xFF) b = input.read()
            if (b == -1) return false
            val marker = b
            if (marker == 0xDA || marker == 0xD9) return false // SOS / EOI，图像数据开始
            if (marker == 0x01 || marker in 0xD0..0xD7) continue // 无长度字段的独立标记
            val hi = input.read()
            val lo = input.read()
            if (hi == -1 || lo == -1) return false
            val len = (hi shl 8) or lo
            if (len < 2) return false
            var remaining = len - 2
            if (marker == 0xFE && remaining > 0) {
                val take = minOf(remaining, 128)
                val buf = ByteArray(take)
                var read = 0
                while (read < take) {
                    val n = input.read(buf, read, take - read)
                    if (n < 0) break
                    read += n
                }
                remaining -= read
                if (String(buf, 0, read, Charsets.US_ASCII).startsWith(OBFUSCATE_META_PREFIX)) return true
            }
            while (remaining > 0) {
                val skipped = input.skip(remaining.toLong())
                if (skipped <= 0) {
                    if (input.read() == -1) return false
                    remaining--
                } else {
                    remaining -= skipped.toInt()
                }
            }
        }
    }

    /** 读取文件 JPEG COM 注释段判断是否为 App 混淆生成的图片 */
    fun isObfuscatedFile(file: File): Boolean = runCatching {
        file.inputStream().buffered().use { hasObfuscateCom(it) }
    }.getOrDefault(false)

    /** 读取 ContentResolver 图片流 JPEG COM 注释段判断是否为 App 混淆生成的图片 */
    fun isObfuscatedImage(context: Context, uri: Uri): Boolean = runCatching {
        context.contentResolver.openInputStream(uri)?.use { hasObfuscateCom(it) } ?: false
    }.getOrDefault(false)

    /** 混淆图片并保存（分享用） */
    fun obfuscateToFile(load: () -> Bitmap?, outFile: File): Boolean =
        processToFile(load, outFile, decode = false)
}
