package com.cangtu.app.data

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import java.io.File
import java.io.FileInputStream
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

    /**
     * 无元数据时的像素检测阈值：逆置换后的邻域差要缩小到原来的 1/1.25 以下。
     * 实测混淆图约 1.9 倍（JPEG 二次压缩后 1.3~1.6 倍），自然照片逆置换只会变差（约 0.5 倍）。
     */
    private const val PIXEL_DETECT_RATIO = 1.25

    /**
     * 降采样初筛阈值：按「尺寸 / 2^k」的块边界网格统计梯度比，混淆图的边界梯度明显高于块内。
     * 实测混淆图（竖图、方图）约 5~6.4，自然照片/截图 ≤1.4，取 1.7 作为初筛门槛。
     */
    private const val PREFILTER_BLOCKINESS = 1.7f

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

    /** 取 RGB 亮度（0..255），用于邻域平滑度比较 */
    private fun lumaOf(color: Int): Int {
        val r = (color shr 16) and 0xFF
        val g = (color shr 8) and 0xFF
        val b = color and 0xFF
        return (r * 299 + g * 587 + b * 114) shr 10
    }

    /**
     * 像素特征检测：没有 COM 标记时（比如被社交软件抹掉元数据、或存成 PNG），
     * 按同一套 Gilbert 曲线 + 黄金比例偏移做一次逆置换，比较逆置换前后相邻像素的平滑度。
     *
     * 原理：自然图片空间连续，按曲线移位打乱后邻域差会变大；
     * 混淆图按正确偏移逆置换后会还原成自然图片，邻域差显著变小。
     * 由于曲线偏移由尺寸唯一确定，这里不需要额外参数；要求图片尺寸与混淆时一致（缩放/裁剪后就无法逆向）。
     */
    fun isObfuscatedByPixels(source: Bitmap): Boolean {
        val w = source.width
        val h = source.height
        val d = w * h
        if (w < 2 || h < 2 || d <= 0) return false
        val pixels = IntArray(d)
        source.getPixels(pixels, 0, w, 0, 0, w, h)

        // 全图亮度均值与标准差，用于归一化，避免不同照片对比度差异影响判定
        var sum = 0.0
        for (i in 0 until d) sum += lumaOf(pixels[i])
        val mean = sum / d
        var variance = 0.0
        for (i in 0 until d) {
            val v = lumaOf(pixels[i]) - mean
            variance += v * v
        }
        val std = sqrt(variance / d)
        if (std < 2.0) return false // 纯色/接近纯色图，没有平滑度可言

        // 原图归一化邻域差：水平 + 垂直所有相邻像素对的平均绝对差 / 标准差
        var diffBefore = 0L
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w - 1) {
                diffBefore += abs(lumaOf(pixels[row + x]) - lumaOf(pixels[row + x + 1])).toLong()
            }
            if (y < h - 1) {
                val nextRow = row + w
                for (x in 0 until w) {
                    diffBefore += abs(lumaOf(pixels[row + x]) - lumaOf(pixels[nextRow + x])).toLong()
                }
            }
        }
        val pairCount = 2L * d - w - h
        val beforeAvg = diffBefore.toDouble() / pairCount / std

        // 逆置换映射：out[order[s]] = in[order[(s+L)%d]]
        // 记 inv[p] 为空间下标 p 在曲线上的序号，则 out[p] 取自 in[order[(inv[p]+L)%d]]
        val order = gilbertOrder(w, h)
        val inv = IntArray(d)
        for (s in 0 until d) inv[order[s]] = s
        val shift = ((sqrt(5.0) - 1) / 2 * d).roundToInt() % d
        for (p in 0 until d) inv[p] = order[(inv[p] + shift) % d]

        // 逆置换后图的归一化邻域差（不真正生成 Bitmap，直接按映射取像素）
        var diffAfter = 0L
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w - 1) {
                val a = pixels[inv[row + x]]
                val b = pixels[inv[row + x + 1]]
                diffAfter += abs(lumaOf(a) - lumaOf(b)).toLong()
            }
            if (y < h - 1) {
                val nextRow = row + w
                for (x in 0 until w) {
                    val a = pixels[inv[row + x]]
                    val b = pixels[inv[nextRow + x]]
                    diffAfter += abs(lumaOf(a) - lumaOf(b)).toLong()
                }
            }
        }
        val afterAvg = diffAfter.toDouble() / pairCount / std
        if (afterAvg <= 0.0) return false
        return beforeAvg / afterAvg > PIXEL_DETECT_RATIO
    }

    /** 解码图片做像素特征检测；解码规则与混淆一致（大图按 targetSize 等比缩小） */
    private fun isObfuscatedByPixels(open: () -> InputStream?): Boolean = runCatching {
        val bitmap = decodeBitmap(open) ?: return@runCatching false
        try {
            isObfuscatedByPixels(bitmap)
        } finally {
            bitmap.recycle()
        }
    }.getOrDefault(false)

    /** 读取文件判断是否为混淆图：先查 JPEG COM 标记，没标记再走像素特征（用于隐私相册/云端详情） */
    fun isObfuscatedFile(file: File): Boolean {
        val marked = runCatching {
            file.inputStream().buffered().use { hasObfuscateCom(it) }
        }.getOrDefault(false)
        if (marked) return true
        if (!sampledLooksObfuscated { file.inputStream() }) return false
        return isObfuscatedByPixels { file.inputStream() }
    }

    /** 扫描/检测结果：是否混淆；restore=true 且命中时附带解混淆后的位图（调用方负责 recycle） */
    class ObfuscationResult(val obfuscated: Boolean, val restored: Bitmap? = null)

    /**
     * 扫描阶段识别 + 可选还原：
     * 1. 只做一次降采样解码（已知文件路径时直接用 decodeFile，省掉 ContentResolver 流打开）并计算块边界初筛；
     * 2. 初筛可疑时按原始尺寸解码做逆置换验证（带 COM 标记的混淆图像素特征同样会命中并在此确认）；
     * 3. restore=true 且确认混淆时返回解混淆后的完整位图，可直接用于内容分类。
     * [widthHint]/[heightHint] 可传入 MediaStore 已解析的宽高，省掉一次 bounds 解码。
     * [filePath] 传入相册扫描已知的文件路径，可直接打开文件；失败时自动退回 ContentResolver。
     */
    fun detectObfuscated(
        resolver: ContentResolver,
        uri: Uri,
        restore: Boolean = false,
        widthHint: Int = 0,
        heightHint: Int = 0,
        filePath: String? = null,
    ): ObfuscationResult {
        // 相册扫描已知文件路径时优先直接打开文件，省掉每张一次 ContentResolver 跨进程打开；
        // 没有路径或直接打开被存储策略拒绝时自动退回 ContentResolver
        val open: () -> InputStream? = {
            val direct = if (!filePath.isNullOrEmpty()) {
                runCatching { FileInputStream(filePath) }.getOrNull()
            } else {
                null
            }
            direct ?: resolver.openInputStream(uri)
        }
        return detectObfuscatedInternal(open, restore, widthHint, heightHint, filePath)
    }

    /** 本地已可读文件（如从 QQ 私有目录 root 复制出来的临时文件）的混淆识别 */
    fun detectObfuscated(file: File, restore: Boolean = false): ObfuscationResult =
        detectObfuscatedInternal({ file.inputStream() }, restore, 0, 0, null)

    private fun detectObfuscatedInternal(
        open: () -> InputStream?,
        restore: Boolean,
        widthHint: Int,
        heightHint: Int,
        filePath: String?,
    ): ObfuscationResult {
        var w = widthHint
        var h = heightHint
        if (w < 16 || h < 16) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            runCatching { open()?.use { BitmapFactory.decodeStream(it, null, bounds) } }
            w = bounds.outWidth
            h = bounds.outHeight
        }
        if (w < 16 || h < 16) return ObfuscationResult(false)
        val opts = sampleOptions(w, h)
        // 优先 decodeFile（可直接 seek，实测比 decodeStream 略快）；没有路径或失败时退回流解码
        val sampled = if (!filePath.isNullOrEmpty()) {
            runCatching { BitmapFactory.decodeFile(filePath, opts) }.getOrNull()
        } else {
            null
        } ?: runCatching { open()?.use { BitmapFactory.decodeStream(it, null, opts) } }.getOrNull()
            ?: return ObfuscationResult(false)
        val suspicious = try {
            blockinessScore(sampled) > PREFILTER_BLOCKINESS
        } finally {
            sampled.recycle()
        }
        if (!suspicious) return ObfuscationResult(false)
        val source = runCatching { decodeBitmap(open) }.getOrNull() ?: return ObfuscationResult(false)
        try {
            if (!isObfuscatedByPixels(source)) return ObfuscationResult(false)
            val restored = if (restore) transformBitmap(source, decode = true) else null
            return ObfuscationResult(true, restored)
        } catch (e: Throwable) {
            return ObfuscationResult(false)
        } finally {
            source.recycle()
        }
    }

    /**
     * 降采样解码参数：长边缩到 256~512 即可保留混淆图的 2^k 块边界特征
     * （实测混淆图比值仍约 3.0，自然照片 ≤1.5），像素数比 512~1024 再少 4 倍。
     */
    private fun sampleOptions(w: Int, h: Int): BitmapFactory.Options {
        var sample = 1
        val maxDim = maxOf(w, h)
        while (maxDim / (sample * 2) >= 256) sample *= 2
        return BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
            inDither = false
            inScaled = false
        }
    }

    /**
     * 降采样初筛（文件版，用于隐私相册/云端详情）：按 2 的幂次采样后，
     * 统计对齐到 2^k 网格的相邻行/列梯度 ÷ 块内梯度。
     * 混淆图的 Gilbert 曲线按块递归，块边界会出现明显对齐跳变；自然照片该比值接近 1。
     */
    private fun sampledLooksObfuscated(open: () -> InputStream?): Boolean {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { open()?.use { BitmapFactory.decodeStream(it, null, bounds) } }
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w < 16 || h < 16) return false
        val sampled = runCatching {
            open()?.use { BitmapFactory.decodeStream(it, null, sampleOptions(w, h)) }
        }.getOrNull() ?: return false
        return try {
            blockinessScore(sampled) > PREFILTER_BLOCKINESS
        } finally {
            sampled.recycle()
        }
    }

    /**
     * 块边界梯度比：Gilbert 曲线按长宽二分递归分块，块边界对齐在「尺寸 / 2^k」的整数倍位置
     * （如 1920×1920 对齐到 15/30/60… 的倍数，2048 高对齐到 2/4/8… 的倍数）。
     * 对宽、高分别按尺寸折半取尺度，比较边界位置与块内的平均相邻亮度差，取最大值。
     */
    private fun blockinessScore(bitmap: Bitmap): Float {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 16 || h < 16) return 0f
        val px = IntArray(w * h)
        bitmap.getPixels(px, 0, w, 0, 0, w, h)
        // 原地转成亮度，后续只读亮度值
        for (i in px.indices) px[i] = lumaOf(px[i])

        // colDiff[x]：x 与 x-1 两列之间所有行的亮度差之和（列边界位置 x = 1..w-1）
        val colDiff = LongArray(w)
        for (y in 0 until h) {
            val row = y * w
            var prev = px[row]
            for (x in 1 until w) {
                val cur = px[row + x]
                colDiff[x] += if (cur >= prev) cur - prev else prev - cur
                prev = cur
            }
        }
        // rowDiff[y]：y 与 y-1 两行之间所有列的亮度差之和（行边界位置 y = 1..h-1）
        val rowDiff = LongArray(h)
        for (y in 1 until h) {
            val row = y * w
            val prevRow = row - w
            var sum = 0L
            for (x in 0 until w) {
                val d = px[row + x] - px[prevRow + x]
                sum += if (d >= 0) d else -d
            }
            rowDiff[y] = sum
        }
        return maxOf(bestDimRatio(colDiff, w), bestDimRatio(rowDiff, h))
    }

    /**
     * 按 dim 等分 2^k 份的尺度统计边界位置均值 / 块内均值（边界线至少 3 条才计入，避免个别内容边缘误判）。
     * 尺寸不能被 2^k 整除时（如 1066×1783），递归分块的边界落在等分点取整后的位置，
     * 而不是固定步长的整数倍；因此每档等分同时尝试向下取整 / 四舍五入 / 向上取整三组边界位置。
     */
    private fun bestDimRatio(diff: LongArray, dim: Int): Float {
        var total = 0L
        for (i in 1 until dim) total += diff[i]
        if (total <= 0L) return 0f
        var best = 0f
        var parts = 2
        while (parts <= dim / 2) {
            // 0 = 向下取整，1 = 四舍五入，2 = 向上取整
            for (mode in 0..2) {
                var boundarySum = 0L
                var boundaryCount = 0
                for (k in 1 until parts) {
                    val scaled = k * dim
                    val pos = when (mode) {
                        0 -> scaled / parts
                        1 -> (scaled + parts / 2) / parts
                        else -> (scaled + parts - 1) / parts
                    }
                    if (pos in 1 until dim) {
                        boundarySum += diff[pos]
                        boundaryCount++
                    }
                }
                if (boundaryCount >= 3) {
                    val innerSum = total - boundarySum
                    val innerCount = (dim - 1) - boundaryCount
                    if (innerCount > 0 && innerSum > 0L) {
                        val ratio = (boundarySum.toDouble() / boundaryCount) / (innerSum.toDouble() / innerCount)
                        if (ratio > best) best = ratio.toFloat()
                    }
                }
            }
            parts *= 2
        }
        return best
    }

    /** 混淆图片并保存（分享用） */
    fun obfuscateToFile(load: () -> Bitmap?, outFile: File): Boolean =
        processToFile(load, outFile, decode = false)
}
