package com.cangtu.app.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.os.Environment
import android.os.Process
import android.provider.MediaStore
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.roundToInt

/** 聊天图片数据来源 */
enum class ChatImageSource(
    val shortName: String,
    val title: String,
    val rootDir: String,
    val thumbDirName: String,
    val workDirName: String,
    val prefsName: String,
) {
    QQ(
        shortName = "QQ",
        title = "QQ聊天图片",
        rootDir = "/storage/emulated/0/Android/data/com.tencent.mobileqq/Tencent/MobileQQ/chatpic",
        thumbDirName = "qq_chat_thumbs",
        workDirName = "qq_chat_work",
        prefsName = "qq_chat_images_settings",
    ),
    WECHAT(
        shortName = "微信",
        title = "微信聊天图片",
        rootDir = "/storage/emulated/0/Android/data/com.tencent.mm/MicroMsg",
        thumbDirName = "wechat_chat_thumbs",
        workDirName = "wechat_chat_work",
        prefsName = "wechat_chat_images_settings",
    ),
    WECHAT_MP(
        shortName = "微信",
        title = "微信公众号图片",
        rootDir = "/data/data/com.tencent.mm/cache/webview_com_tencent_mm",
        thumbDirName = "wechat_mp_thumbs",
        workDirName = "wechat_mp_work",
        prefsName = "wechat_mp_images_settings",
    ),
    TELEGRAM(
        shortName = "Telegram",
        title = "Telegram聊天图片",
        // Telegram 缓存的完整尺寸聊天图片（明文 JPEG），cache 目录里的小图是头像/贴纸/视频预览，不展示
        rootDir = "/storage/emulated/0/Android/data/org.telegram.messenger/files/Telegram/Telegram Images",
        thumbDirName = "telegram_chat_thumbs",
        workDirName = "telegram_chat_work",
        prefsName = "telegram_chat_images_settings",
    ),
    TELEGRAM_VIDEO(
        shortName = "Telegram",
        title = "Telegram聊天视频",
        // Telegram 缓存的聊天视频（mp4）
        rootDir = "/storage/emulated/0/Android/data/org.telegram.messenger/files/Telegram/Telegram Video",
        thumbDirName = "telegram_video_thumbs",
        workDirName = "telegram_video_work",
        prefsName = "telegram_video_settings",
    ),
}

/** 常见图片扩展名（Telegram 缓存目录里可能混有非图片文件，按扩展名过滤） */
private val CHAT_IMAGE_EXTS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif")

/** 常见视频扩展名（Telegram 视频目录按扩展名过滤） */
private val CHAT_VIDEO_EXTS = setOf("mp4", "mkv", "mov", "webm", "3gp", "m4v", "avi")

/** 聊天目录里的一张图片（多无扩展名，按文件内容识别格式） */
data class QqChatImage(
    val path: String,
    val name: String,
    /** 修改时间（毫秒），用于按时间倒序展示 */
    val modifiedMs: Long,
    val size: Long,
    /** 图片宽高（通过 root 的 file 命令读取文件头得到；未知为 0） */
    val width: Int = 0,
    val height: Int = 0,
    /** 是否为视频（目前仅 Telegram 视频目录） */
    val isVideo: Boolean = false,
)

/**
 * 聊天图片读取（需要 root）：
 * QQ 的 chatpic 目录被设为 0700，微信 MicroMsg 目录普通 App 也无法直接读取，统一通过 root 复制出来。
 * QQ 只扫描 chatraw（原图）和 chatimg（聊天图），不展示 chatthumb 缩略图；微信扫描 MicroMsg 下所有 image 目录。
 */
object QqChatManager {

    val CHATPIC_DIR = ChatImageSource.QQ.rootDir

    private val DIM_RE = Regex("(\\d+)\\s*x\\s*(\\d+)")

    /** 每个来源最近一次扫描到的列表快照：仅用于旋转屏幕等配置变化时直接恢复，不跳过重新进入时的扫描 */
    private val cachedImages = ConcurrentHashMap<ChatImageSource, List<QqChatImage>>()

    /** 公众号图片提取文件路径 -> 原始 WebView 缓存条目路径，删除时一并清掉 */
    private val mpOrigins = ConcurrentHashMap<String, String>()

    /**
     * root 列出全部聊天图片，按修改时间倒序。
     * 每次进入页面都会重新扫描文件列表，同时清理已不存在文件的缩略图/识别缓存（同文件仍直接复用缓存）。
     */
    fun listImages(context: Context, source: ChatImageSource = ChatImageSource.QQ): List<QqChatImage> {
        val scanned = when {
            source == ChatImageSource.WECHAT_MP -> scanWechatMp(context, source)
            // Telegram 图片页同时合并图片与视频，界面用「视频」分辨率标签筛选
            source == ChatImageSource.TELEGRAM ->
                scanImages(ChatImageSource.TELEGRAM) + scanImages(ChatImageSource.TELEGRAM_VIDEO)
            else -> scanImages(source)
        }
        cachedImages[source] = scanned
        // 与当前文件列表对齐：删掉已不存在文件的缩略图、识别标记、内存缓存与临时导出文件
        QqChatImageLoader.get(context, source).retainOnly(scanned.mapTo(HashSet()) { it.path })
        return scanned
    }

    /** 清空列表缓存（需要强制重新扫描时调用） */
    fun invalidateListCache(source: ChatImageSource? = null) {
        if (source == null) cachedImages.clear() else cachedImages.remove(source)
    }

    /** 最近一次扫描的列表快照；还没扫描过返回 null */
    fun peekCachedImages(source: ChatImageSource = ChatImageSource.QQ): List<QqChatImage>? =
        cachedImages[source]

    private fun findPathsCommand(source: ChatImageSource): String = when (source) {
        ChatImageSource.QQ ->
            "find ${source.rootDir}/chatraw ${source.rootDir}/chatimg -type f 2>/dev/null"
        ChatImageSource.WECHAT ->
            "find ${source.rootDir} -type f 2>/dev/null | grep -E '/(image|web_preload_image)/'"
        ChatImageSource.WECHAT_MP -> ""
        // 路径含空格（Telegram Images / Telegram Video），必须加引号
        ChatImageSource.TELEGRAM,
        ChatImageSource.TELEGRAM_VIDEO ->
            "find '${source.rootDir}' -maxdepth 1 -type f 2>/dev/null"
    }

    /** 以 NUL 分隔输出路径，供 xargs -0 批量交给 stat/file，避免每张图各起两个外部进程 */
    private fun findPathsNullCommand(source: ChatImageSource): String = when (source) {
        ChatImageSource.QQ ->
            "find ${source.rootDir}/chatraw ${source.rootDir}/chatimg -type f -print0 2>/dev/null"
        ChatImageSource.WECHAT ->
            "find ${source.rootDir} -type f \\( -path '*/image/*' -o -path '*/web_preload_image/*' \\) -print0 2>/dev/null"
        ChatImageSource.WECHAT_MP -> ""
        ChatImageSource.TELEGRAM,
        ChatImageSource.TELEGRAM_VIDEO ->
            "find '${source.rootDir}' -maxdepth 1 -type f -print0 2>/dev/null"
    }

    private fun isValidPath(source: ChatImageSource, path: String): Boolean = when (source) {
        ChatImageSource.QQ ->
            path.startsWith("${source.rootDir}/chatraw/") || path.startsWith("${source.rootDir}/chatimg/")
        ChatImageSource.WECHAT ->
            path.startsWith(source.rootDir) &&
                (path.contains("/image/") || path.contains("/web_preload_image/"))
        ChatImageSource.WECHAT_MP -> false
        ChatImageSource.TELEGRAM ->
            path.startsWith("${source.rootDir}/") &&
                path.substringAfterLast('/').substringAfterLast('.', "").lowercase() in CHAT_IMAGE_EXTS
        ChatImageSource.TELEGRAM_VIDEO ->
            path.startsWith("${source.rootDir}/") &&
                path.substringAfterLast('/').substringAfterLast('.', "").lowercase() in CHAT_VIDEO_EXTS
    }

    private fun scanImages(source: ChatImageSource): List<QqChatImage> {
        val findNull = findPathsNullCommand(source)
        // 批量调用 stat/file：xargs 每次传 100 个路径，880 张图从上千次进程启动降到十几次
        val statOut = RootHelper.run(
            "$findNull | xargs -0 -r -n 100 stat -c '%Y|%s|%n' 2>/dev/null",
        )?.second.orEmpty()
        val fileOut = RootHelper.run(
            "$findNull | xargs -0 -r -n 100 file 2>/dev/null",
        )?.second.orEmpty()
        val dims = HashMap<String, Pair<Int, Int>>()
        for (line in fileOut.lineSequence()) {
            val colon = line.indexOf(": ")
            if (colon <= 0) continue
            val path = line.substring(0, colon)
            if (!isValidPath(source, path)) continue
            val dim = DIM_RE.find(line.substring(colon + 2)) ?: continue
            val width = dim.groupValues.getOrNull(1)?.toIntOrNull() ?: 0
            val height = dim.groupValues.getOrNull(2)?.toIntOrNull() ?: 0
            dims[path] = width to height
        }
        val parsed = ArrayList<QqChatImage>()
        for (line in statOut.lineSequence()) {
            val parts = line.split('|', limit = 3)
            if (parts.size < 3) continue
            val sec = parts[0].toLongOrNull() ?: continue
            val size = parts[1].toLongOrNull() ?: 0L
            val path = parts[2]
            if (!isValidPath(source, path)) continue
            val wh = dims[path]
            parsed += QqChatImage(
                path = path,
                name = path.substringAfterLast('/'),
                modifiedMs = sec * 1000L,
                size = size,
                width = wh?.first ?: 0,
                height = wh?.second ?: 0,
                isVideo = source == ChatImageSource.TELEGRAM_VIDEO,
            )
        }
        if (parsed.isNotEmpty()) return parsed.sortedByDescending { it.modifiedMs }

        // stat/file 不可用时的兜底：只列路径
        val listOut = RootHelper.run(findPathsCommand(source))?.second.orEmpty()
        return listOut.lineSequence()
            .map { it.trim() }
            .filter { isValidPath(source, it) }
            .map { path -> QqChatImage(path, path.substringAfterLast('/'), 0L, 0L, isVideo = source == ChatImageSource.TELEGRAM_VIDEO) }
            .toList()
            .sortedByDescending { it.name }
    }

    private data class MpImage(val bytes: ByteArray, val ext: String)

    /**
     * 微信公众号文章图片：解析微信 WebView(Chromium Simple Cache) 的 HTTP Cache 条目。
     * 条目结构：24 字节头（魔数/版本/key 长度）→ key（1/0/https://mmbiz.qpic.cn/...）→ 图片正文（WebP/PNG/JPEG）。
     * 提取出正文按内容 MD5 去重保存到 App cache，条目本身不加密。
     */
    private fun scanWechatMp(context: Context, source: ChatImageSource): List<QqChatImage> {
        val cacheDir = context.cacheDir
        val mirror = File(cacheDir, "wechat_mp_mirror")
        runCatching { mirror.deleteRecursively() }
        mirror.mkdirs()
        val srcDirs = listOf(
            "/data/data/com.tencent.mm/cache/webview_com_tencent_mm/Profile 1/HTTP Cache/Cache_Data",
            "/data/data/com.tencent.mm/cache/webview_com_tencent_mm/Default/HTTP Cache/Cache_Data",
            "/data/data/com.tencent.mm/cache/xweb_cache/main/Profile 1/HTTP Cache/Cache_Data",
            "/data/data/com.tencent.mm/cache/xweb_cache/main/Default/HTTP Cache/Cache_Data",
        )
        val uid = Process.myUid()
        val cmds = ArrayList<String>()
        srcDirs.forEachIndexed { i, src ->
            val dst = File(mirror, "c$i").apply { mkdirs() }
            cmds += "if [ -d ${shQuote(src)} ]; then cp -rp ${shQuote(src)}/. ${shQuote(dst.absolutePath)}/ 2>/dev/null; fi"
        }
        cmds += "chown -R $uid:$uid ${shQuote(mirror.absolutePath)} 2>/dev/null; chmod -R u+rwX ${shQuote(mirror.absolutePath)} 2>/dev/null"
        RootHelper.run(*cmds.toTypedArray())

        val outDir = File(cacheDir, "wechat_mp_images").apply { mkdirs() }
        val byName = LinkedHashMap<String, QqChatImage>()
        val kept = HashSet<String>()
        srcDirs.forEachIndexed { i, srcDir ->
            val dir = File(mirror, "c$i")
            dir.walkTopDown().filter { it.isFile }.forEach { f ->
                val data = runCatching { f.readBytes() }.getOrNull() ?: return@forEach
                val img = parseChromiumCacheImage(data) ?: return@forEach
                val md5 = md5Bytes(img.bytes)
                val name = "$md5.${img.ext}"
                if (name in byName) return@forEach
                val out = File(outDir, name)
                if (!out.exists() || out.length() != img.bytes.size.toLong()) {
                    runCatching { out.writeBytes(img.bytes) }
                }
                if (!out.exists()) return@forEach
                kept += name
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                runCatching { BitmapFactory.decodeFile(out.absolutePath, opts) }
                mpOrigins[out.absolutePath] = "$srcDir/${f.name}"
                byName[name] = QqChatImage(
                    path = out.absolutePath,
                    name = name,
                    modifiedMs = f.lastModified(),
                    size = img.bytes.size.toLong(),
                    width = opts.outWidth.coerceAtLeast(0),
                    height = opts.outHeight.coerceAtLeast(0),
                )
            }
        }
        runCatching {
            outDir.listFiles()?.forEach { if (it.name !in kept) it.delete() }
        }
        val alivePaths = byName.values.mapTo(HashSet()) { it.path }
        mpOrigins.keys.filter { it !in alivePaths }.forEach { mpOrigins.remove(it) }
        runCatching { mirror.deleteRecursively() }
        return byName.values.sortedByDescending { it.modifiedMs }
    }

    private fun parseChromiumCacheImage(data: ByteArray): MpImage? {
        if (data.size < 32) return null
        // 魔数 0xfcfb6d1ba7725c30（小端）
        if (data[0] != 0x30.toByte() || data[1] != 0x5C.toByte() || data[2] != 0x72.toByte() ||
            data[3] != 0xA7.toByte() || data[4] != 0x1B.toByte() || data[5] != 0x6D.toByte() ||
            data[6] != 0xFB.toByte() || data[7] != 0xFC.toByte()
        ) return null
        val keyLen = readLeInt(data, 12)
        if (keyLen <= 0 || 24 + keyLen >= data.size) return null
        val key = runCatching { String(data, 24, keyLen, Charsets.UTF_8) }.getOrNull() ?: return null
        if (!key.contains("http://") && !key.contains("https://")) return null
        val start = 24 + keyLen
        if (data.size >= start + 12 &&
            asciiEq(data, start, "RIFF") && asciiEq(data, start + 8, "WEBP")
        ) {
            val size = readLeInt(data, start + 4)
            val total = size.toLong() + 8
            if (size > 0 && start + total <= data.size) {
                return MpImage(data.copyOfRange(start, start + total.toInt()), "webp")
            }
        }
        if (data.size >= start + 8 &&
            data[start] == 0x89.toByte() && data[start + 1] == 0x50.toByte() &&
            data[start + 2] == 0x4E.toByte() && data[start + 3] == 0x47.toByte()
        ) {
            var pos = start + 8L
            while (pos + 12 <= data.size) {
                val len = readBeInt(data, pos.toInt()).toLong() and 0xFFFFFFFFL
                if (pos + 12 + len > data.size) break
                val type = String(data, pos.toInt() + 4, 4, Charsets.US_ASCII)
                pos += 12 + len
                if (type == "IEND") {
                    return MpImage(data.copyOfRange(start, pos.toInt()), "png")
                }
            }
        }
        if (data.size >= start + 3 &&
            data[start] == 0xFF.toByte() && data[start + 1] == 0xD8.toByte() && data[start + 2] == 0xFF.toByte()
        ) {
            var pos = start + 2
            while (pos + 1 < data.size) {
                if (data[pos] == 0xFF.toByte() && data[pos + 1] == 0xD9.toByte()) {
                    return MpImage(data.copyOfRange(start, pos + 2), "jpg")
                }
                pos++
            }
        }
        return null
    }

    private fun readLeInt(data: ByteArray, off: Int): Int =
        (data[off].toInt() and 0xFF) or
            ((data[off + 1].toInt() and 0xFF) shl 8) or
            ((data[off + 2].toInt() and 0xFF) shl 16) or
            ((data[off + 3].toInt() and 0xFF) shl 24)

    private fun readBeInt(data: ByteArray, off: Int): Int =
        ((data[off].toInt() and 0xFF) shl 24) or
            ((data[off + 1].toInt() and 0xFF) shl 16) or
            ((data[off + 2].toInt() and 0xFF) shl 8) or
            (data[off + 3].toInt() and 0xFF)

    private fun asciiEq(data: ByteArray, off: Int, s: String): Boolean {
        if (off + s.length > data.size) return false
        for (i in s.indices) if (data[off + i] != s[i].code.toByte()) return false
        return true
    }

    private fun md5Bytes(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("MD5").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    /** 用 root 删除聊天图片文件，返回成功删除的路径集合（公众号提取图同时删掉原始 WebView 缓存条目） */
    fun deleteFiles(paths: List<String>): Set<String> {
        if (paths.isEmpty()) return emptySet()
        val deleted = HashSet<String>()
        for (chunk in paths.chunked(50)) {
            val cmd = "rm -f " + chunk.joinToString(" ") { shQuote(it) } + " && echo __QQ_DELETED__"
            val res = RootHelper.run(cmd) ?: continue
            if (res.first && res.second.contains("__QQ_DELETED__")) {
                deleted += chunk
            }
        }
        if (deleted.isNotEmpty()) {
            val origins = deleted.mapNotNull { mpOrigins.remove(it) }
            for (chunk in origins.chunked(50)) {
                val cmd = "rm -f " + chunk.joinToString(" ") { shQuote(it) } + " 2>/dev/null"
                RootHelper.run(cmd)
            }
            for ((src, list) in cachedImages) {
                if (list.any { it.path in deleted }) {
                    cachedImages[src] = list.filterNot { it.path in deleted }
                }
            }
        }
        return deleted
    }

    /**
     * 保存到相册时使用的哈希文件名（带 .jpg）：
     * 优先取文件名里的哈希部分（QQ 的 Cache_<hash>、微信的 md5 文件名 / reader_xx_<md5>），
     * 都不像哈希时退化为路径 MD5。
     */
    fun savedHash(item: QqChatImage): String {
        fun isHex(s: String) = s.length >= 8 && s.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
        val base = item.name.substringBeforeLast('.')
        val cleaned = base.removePrefix("Cache_").removeSuffix("_hd").trimStart('-')
        if (isHex(cleaned)) return cleaned.lowercase()
        base.split('_').lastOrNull { it.length >= 16 && isHex(it) }?.let { return it.lowercase() }
        val bytes = java.security.MessageDigest.getInstance("MD5")
            .digest(item.path.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }

    fun savedFileName(item: QqChatImage, ext: String = "jpg"): String = "${savedHash(item)}.$ext"

    /** 一次性取出 Pictures/藏图 里按哈希命名保存过的图片哈希集合（用于列表批量显示「已保存」） */
    fun loadSavedHashes(context: Context): Set<String> = runCatching {
        val out = HashSet<String>()
        context.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.Images.Media.DISPLAY_NAME),
            "${MediaStore.Images.Media.RELATIVE_PATH} LIKE ?",
            arrayOf("${Environment.DIRECTORY_PICTURES}/藏图%"),
            null,
        )?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(0) ?: continue
                val base = name.substringBefore('.').lowercase()
                // 只收纯哈希文件名（<hash>.jpg/png…），排除带 _混淆/_解混淆 后缀的转换结果
                if (base.length >= 8 && base.all { it in '0'..'9' || it in 'a'..'f' }) out += base
            }
        }
        out
    }.getOrDefault(emptySet())

    /** 校验同名视频文件是否已经保存到系统相册 Movies/藏图 */
    fun isVideoSaved(context: Context, fileName: String): Boolean = runCatching {
        val resolver = context.contentResolver
        val selection = "${MediaStore.Video.Media.DISPLAY_NAME} = ? AND " +
            "${MediaStore.Video.Media.RELATIVE_PATH} LIKE ?"
        val args = arrayOf(fileName, "${Environment.DIRECTORY_MOVIES}/藏图%")
        resolver.query(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.Video.Media._ID),
            selection,
            args,
            null,
        )?.use { it.moveToFirst() } == true
    }.getOrDefault(false)

    /** 校验这张 QQ 图片是否已经保存到相册（按哈希文件名前缀 + Pictures/藏图 目录查询，不限于扩展名） */
    fun isSaved(context: Context, item: QqChatImage): Boolean = runCatching {
        val resolver = context.contentResolver
        val selection = "${MediaStore.Images.Media.DISPLAY_NAME} LIKE ? AND " +
            "${MediaStore.Images.Media.RELATIVE_PATH} LIKE ?"
        val args = arrayOf(
            "${savedHash(item)}.%",
            "${Environment.DIRECTORY_PICTURES}/藏图%",
        )
        resolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.Images.Media._ID),
            selection,
            args,
            null,
        )?.use { it.moveToFirst() } == true
    }.getOrDefault(false)

    /** 图片文件格式（扩展名 + MIME），按文件头魔数判断 */
    data class ImageFormat(val ext: String, val mime: String)

    fun probeImageFormat(file: File): ImageFormat {
        val head = ByteArray(16)
        val n = runCatching { file.inputStream().use { it.read(head) } }.getOrDefault(0)
        fun at(i: Int): Int = if (i < n) head[i].toInt() and 0xFF else -1
        return when {
            at(0) == 0xFF && at(1) == 0xD8 -> ImageFormat("jpg", "image/jpeg")
            at(0) == 0x89 && at(1) == 0x50 && at(2) == 0x4E && at(3) == 0x47 -> ImageFormat("png", "image/png")
            at(0) == 0x47 && at(1) == 0x49 && at(2) == 0x46 -> ImageFormat("gif", "image/gif")
            at(0) == 0x42 && at(1) == 0x4D -> ImageFormat("bmp", "image/bmp")
            at(0) == 0x52 && at(1) == 0x49 && at(2) == 0x46 && at(3) == 0x46 &&
                at(8) == 0x57 && at(9) == 0x45 && at(10) == 0x42 && at(11) == 0x50 ->
                ImageFormat("webp", "image/webp")
            at(4) == 0x66 && at(5) == 0x74 && at(6) == 0x79 && at(7) == 0x70 -> ImageFormat("heic", "image/heic")
            else -> ImageFormat("jpg", "image/jpeg")
        }
    }

    /** 用 root 把 QQ 私有目录里的文件复制到 App 可读的位置，并改回 App 自己的 uid/权限 */
    fun copyToLocal(srcPath: String, dst: File): Boolean {
        return try {
            dst.parentFile?.mkdirs()
            if (dst.exists()) dst.delete()
            val uid = Process.myUid()
            val qSrc = shQuote(srcPath)
            val qDst = shQuote(dst.absolutePath)
            RootHelper.run("cp $qSrc $qDst && chmod 644 $qDst && chown $uid:$uid $qDst")
            dst.exists() && dst.length() > 0L
        } catch (_: Throwable) {
            false
        }
    }

    private fun shQuote(s: String): String = "'" + s.replace("'", "'\\''") + "'"
}

/**
 * QQ 聊天图片的缩略图/大图加载：
 * root 复制到缓存 → 识别是否混淆（混淆图先解混淆）→ 解码 → 缩略图落盘缓存；
 * 混淆识别结果以 .flag 文件记录，后续打开直接复用，不做重复检测。
 */
class QqChatImageLoader(context: Context, private val source: ChatImageSource) {

    private val thumbDir = File(context.cacheDir, source.thumbDirName).apply { mkdirs() }
    private val workDir = File(context.cacheDir, source.workDirName).apply { mkdirs() }

    private val memory = object : LruCache<String, Bitmap>(48 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }
    /** 详情大图内存缓存：key = "路径#模式(raw/deob/obf)"，旋转屏幕后重开详情直接复用，不再 root 复制/解码 */
    private val fullMemory = object : LruCache<String, Bitmap>(32 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }
    private val obfuscated = ConcurrentHashMap<String, Boolean>()

    /** 原始文件内容 SHA-256 缓存（key 带路径/大小/修改时间）：隐私相册按内容哈希查重 */
    private val originalShaCache = ConcurrentHashMap<String, String>()

    private fun shaCacheKey(item: QqChatImage): String = "${item.path}#${item.modifiedMs}#${item.size}"

    /** 把已复制到临时文件的原始内容哈希写入缓存；已缓存过则跳过 */
    private fun cacheOriginalSha(item: QqChatImage, file: File) {
        val key = shaCacheKey(item)
        if (originalShaCache.containsKey(key)) return
        runCatching { HashName.sha256File(file) }.getOrNull()?.let { originalShaCache[key] = it }
    }

    /** 计算聊天原始文件内容 SHA-256，用于判断该内容是否已保存进隐私相册 */
    suspend fun originalSha256(item: QqChatImage): String? = withContext(Dispatchers.IO) {
        originalShaCache[shaCacheKey(item)]?.let { return@withContext it }
        val key = md5(item.path)
        val tmp = File(workDir, key + "_sha")
        if (!copySourceToWork(item, tmp)) return@withContext null
        try {
            runCatching { HashName.sha256File(tmp) }.getOrNull()?.also { originalShaCache[shaCacheKey(item)] = it }
        } finally {
            runCatching { tmp.delete() }
        }
    }

    /** 串行化 root 复制，避免同一时间并发请求多条 root 命令 */
    private val copyMutex = Mutex()

    /** 把来源图片拷到工作临时文件：公众号图片是已提取到 App cache 的本地文件，其它来源通过 root 复制 */
    private suspend fun copySourceToWork(item: QqChatImage, tmp: File): Boolean {
        if (source == ChatImageSource.WECHAT_MP) {
            val src = File(item.path)
            if (!src.exists()) return false
            return runCatching {
                tmp.parentFile?.mkdirs()
                src.copyTo(tmp, overwrite = true)
                tmp.length() > 0L
            }.getOrDefault(false)
        }
        return copyMutex.withLock { QqChatManager.copyToLocal(item.path, tmp) }
    }

    fun cached(path: String): Bitmap? = memory.get(path)

    /** 该图是否已识别为混淆图；还没检测过返回 null（视频不参与混淆识别） */
    fun isObfuscated(item: QqChatImage): Boolean? {
        if (item.isVideo) return false
        return isObfuscated(item.path)
    }

    fun isObfuscated(path: String): Boolean? = obfuscated[path] ?: readFlag(path)

    /** 把 Telegram 视频通过 root 复制到 App 缓存目录，返回可交给 VideoView 播放的本地文件 */
    suspend fun prepareVideo(item: QqChatImage): File? = withContext(Dispatchers.IO) {
        val key = md5(item.path)
        val dst = File(workDir, "$key.mp4")
        if (dst.exists() && dst.length() > 0L) return@withContext dst
        if (copySourceToWork(item, dst)) dst else null
    }

    /** 视频缩略图：取视频首帧（1 秒处），落盘缓存复用 */
    private suspend fun loadVideoThumb(item: QqChatImage, key: String, thumbFile: File): Bitmap? {
        memory.get(item.path)?.let { return it }
        if (thumbFile.exists() && thumbFile.length() > 0L) {
            runCatching { BitmapFactory.decodeFile(thumbFile.absolutePath) }.getOrNull()?.let {
                memory.put(item.path, it)
                return it
            }
        }
        val tmp = File(workDir, key)
        if (!copySourceToWork(item, tmp)) return null
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(tmp.absolutePath)
            val frame = retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: return null
            val bitmap = scaleBitmapToMax(frame, THUMB_MAX_SIDE)
            if (bitmap != null) {
                runCatching {
                    thumbFile.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it) }
                }
                memory.put(item.path, bitmap)
            }
            return bitmap
        } catch (_: Throwable) {
            return null
        } finally {
            runCatching { retriever.release() }
            runCatching { tmp.delete() }
        }
    }

    suspend fun loadThumb(item: QqChatImage): Bitmap? = withContext(Dispatchers.IO) {
        memory.get(item.path)?.let { return@withContext it }
        if (item.isVideo) {
            val vKey = md5(item.path)
            return@withContext loadVideoThumb(item, vKey, File(thumbDir, "$vKey.jpg"))
        }
        val key = md5(item.path)
        val thumbFile = File(thumbDir, "$key.jpg")
        val known = readFlag(item.path)
        val diskBitmap = if (known != null && thumbFile.exists() && thumbFile.length() > 0L) {
            runCatching { BitmapFactory.decodeFile(thumbFile.absolutePath) }.getOrNull()
        } else {
            null
        }
        if (diskBitmap != null) {
            memory.put(item.path, diskBitmap)
            return@withContext diskBitmap
        }
        // 需要重新生成：复制原图 → 识别混淆图（命中时拿到解混淆后的位图）
        val tmp = File(workDir, key)
        if (!copySourceToWork(item, tmp)) return@withContext null
        try {
            val check = ImageObfuscator.detectObfuscated(tmp, restore = true)
            writeFlag(item.path, check.obfuscated)
            val restored = check.restored
            val bitmap = if (check.obfuscated && restored != null) {
                scaleBitmapToMax(restored, THUMB_MAX_SIDE)
            } else {
                restored?.recycle()
                decodeScaled(tmp, THUMB_MAX_SIDE)
            }
            if (bitmap != null) {
                runCatching {
                    thumbFile.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it) }
                }
                memory.put(item.path, bitmap)
            }
            bitmap
        } finally {
            runCatching { tmp.delete() }
        }
    }

    /** 查看大图：root 复制原文件到临时缓存后按屏幕尺寸解码（混淆图先解混淆），解码完删除临时文件 */
    suspend fun loadFull(item: QqChatImage): Bitmap? = withContext(Dispatchers.IO) {
        val known = readFlag(item.path)
        if (known != null) {
            return@withContext if (known) {
                loadFullTransformed(item, decode = true)
            } else {
                loadFullTransformed(item, decode = null)
            }
        }
        val key = md5(item.path)
        val tmp = File(workDir, key + "_full")
        if (!copySourceToWork(item, tmp)) return@withContext null
        try {
            cacheOriginalSha(item, tmp)
            val check = ImageObfuscator.detectObfuscated(tmp, restore = true)
            writeFlag(item.path, check.obfuscated)
            if (check.obfuscated) {
                val restored = check.restored ?: return@withContext null
                val scaled = scaleBitmapToMax(restored, FULL_MAX_SIDE)
                fullMemory.put(fullCacheKey(item.path, "deob"), scaled)
                scaled
            } else {
                check.restored?.recycle()
                val bmp = decodeScaled(tmp, FULL_MAX_SIDE) ?: return@withContext null
                fullMemory.put(fullCacheKey(item.path, "raw"), bmp)
                bmp
            }
        } finally {
            runCatching { tmp.delete() }
        }
    }

    /**
     * 按指定方向重新加载大图：decode=null 看原图（不处理），true 解混淆，false 混淆。
     * 用于详情弹窗左上角混淆/解混淆菜单切换。
     */
    suspend fun loadFullTransformed(item: QqChatImage, decode: Boolean?): Bitmap? = withContext(Dispatchers.IO) {
        val tag = when (decode) {
            null -> "raw"
            true -> "deob"
            false -> "obf"
        }
        fullMemory.get(fullCacheKey(item.path, tag))?.let { return@withContext it }
        val key = md5(item.path)
        val tmp = File(workDir, key + "_trans")
        if (!copySourceToWork(item, tmp)) return@withContext null
        try {
            cacheOriginalSha(item, tmp)
            val bmp = if (decode == null) {
                decodeScaled(tmp, FULL_MAX_SIDE)
            } else {
                val source = ImageObfuscator.decodeBitmap(tmp) ?: return@withContext null
                val transformed = try {
                    ImageObfuscator.transformBitmap(source, decode = decode)
                } finally {
                    source.recycle()
                }
                scaleBitmapToMax(transformed, FULL_MAX_SIDE)
            } ?: return@withContext null
            fullMemory.put(fullCacheKey(item.path, tag), bmp)
            bmp
        } finally {
            runCatching { tmp.delete() }
        }
    }

    private fun fullCacheKey(path: String, tag: String): String = "$path#$tag"

    /** 按指定方向导出 JPEG：decode=null 保留原图画面，true 解混淆，false 混淆 */
    suspend fun exportJpegTransformed(item: QqChatImage, outFile: File, decode: Boolean?): Boolean =
        withContext(Dispatchers.IO) {
            val key = md5(item.path)
            val tmp = File(workDir, key + "_export_trans")
            if (!copySourceToWork(item, tmp)) return@withContext false
            var bmp: Bitmap? = null
            try {
                bmp = if (decode == null) {
                    decodeScaled(tmp, EXPORT_MAX_SIDE) ?: return@withContext false
                } else {
                    val source = ImageObfuscator.decodeBitmap(tmp) ?: return@withContext false
                    try {
                        ImageObfuscator.transformBitmap(source, decode = decode)
                    } finally {
                        source.recycle()
                    }
                }
                outFile.parentFile?.mkdirs()
                runCatching {
                    outFile.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
                }.getOrDefault(false)
            } finally {
                bmp?.recycle()
                runCatching { tmp.delete() }
            }
        }

    /** 导出原始文件（不处理像素，保留原格式），用于底部「保存」保存原图 */
    suspend fun exportOriginal(item: QqChatImage, outFile: File): Boolean = withContext(Dispatchers.IO) {
        val key = md5(item.path)
        val tmp = File(workDir, key + "_orig")
        if (!copySourceToWork(item, tmp)) return@withContext false
        try {
            cacheOriginalSha(item, tmp)
            outFile.parentFile?.mkdirs()
            runCatching { tmp.copyTo(outFile, overwrite = true) }.isSuccess && outFile.length() > 0L
        } finally {
            runCatching { tmp.delete() }
        }
    }

    /** 导出为 JPEG 文件（用于保存到系统相册）：混淆图导出解混淆后的画面 */
    suspend fun exportJpeg(item: QqChatImage, outFile: File): Boolean = withContext(Dispatchers.IO) {
        val key = md5(item.path)
        val tmp = File(workDir, key + "_export")
        if (!copySourceToWork(item, tmp)) return@withContext false
        var bmp: Bitmap? = null
        try {
            val obf = readFlag(item.path) ?: run {
                val check = ImageObfuscator.detectObfuscated(tmp, restore = false)
                writeFlag(item.path, check.obfuscated)
                check.obfuscated
            }
            bmp = if (obf) {
                val source = ImageObfuscator.decodeBitmap(tmp) ?: return@withContext false
                try {
                    ImageObfuscator.transformBitmap(source, decode = true)
                } finally {
                    source.recycle()
                }
            } else {
                decodeScaled(tmp, EXPORT_MAX_SIDE) ?: return@withContext false
            }
            outFile.parentFile?.mkdirs()
            runCatching {
                outFile.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
            }.getOrDefault(false)
        } finally {
            bmp?.recycle()
            runCatching { tmp.delete() }
        }
    }

    /** 删除/移除某个条目的缩略图缓存、大图缓存与识别标记 */
    fun evict(path: String) {
        memory.remove(path)
        fullMemory.remove(fullCacheKey(path, "raw"))
        fullMemory.remove(fullCacheKey(path, "deob"))
        fullMemory.remove(fullCacheKey(path, "obf"))
        obfuscated.remove(path)
        val key = md5(path)
        runCatching { File(thumbDir, "$key.jpg").delete() }
        runCatching { File(thumbDir, "$key.flag").delete() }
        runCatching { File(workDir, "$key.mp4").delete() }
    }

    /**
     * 扫描结果与缓存对齐：
     * 保留仍在列表里的文件的缩略图/识别标记/内存大图；清理已不在 QQ 目录中的旧缓存与临时文件，
     * 避免长期使用后 cacheDir 里堆满无效数据。
     */
    fun retainOnly(currentPaths: Set<String>) {
        val currentKeys = currentPaths.mapTo(HashSet()) { md5(it) }
        runCatching {
            thumbDir.listFiles()?.forEach { f ->
                val base = f.name.substringBeforeLast('.')
                if (base !in currentKeys) f.delete()
            }
        }
        runCatching {
            workDir.listFiles()?.forEach { it.delete() }
            File(contextCacheDir(), "qq_chat_export").listFiles()?.forEach { it.delete() }
        }
        memory.snapshot().keys.filter { it !in currentPaths }.forEach { memory.remove(it) }
        fullMemory.snapshot().keys
            .filter { it.substringBeforeLast('#') !in currentPaths }
            .forEach { fullMemory.remove(it) }
        obfuscated.keys.filter { it !in currentPaths }.forEach { obfuscated.remove(it) }
    }

    private fun contextCacheDir(): File = thumbDir.parentFile ?: thumbDir

    private fun flagFile(path: String): File = File(thumbDir, md5(path) + ".flag")

    private fun readFlag(path: String): Boolean? {
        obfuscated[path]?.let { return it }
        return runCatching {
            val f = flagFile(path)
            if (!f.exists()) return@runCatching null
            val v = f.readText().trim() == "1"
            obfuscated[path] = v
            v
        }.getOrNull()
    }

    private fun writeFlag(path: String, value: Boolean) {
        obfuscated[path] = value
        runCatching { flagFile(path).writeText(if (value) "1" else "0") }
    }

    private fun scaleBitmapToMax(source: Bitmap, maxSide: Int): Bitmap {
        val w = source.width
        val h = source.height
        val longest = max(w, h)
        if (longest <= maxSide) return source
        val scale = maxSide.toFloat() / longest
        val scaled = Bitmap.createScaledBitmap(
            source,
            max(1, (w * scale).roundToInt()),
            max(1, (h * scale).roundToInt()),
            true,
        )
        if (scaled !== source) source.recycle()
        return scaled
    }

    private fun decodeScaled(file: File, maxSide: Int): Bitmap? = runCatching {
        val source = ImageDecoder.createSource(file)
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val w = info.size.width
            val h = info.size.height
            val longest = max(w, h)
            if (w > 0 && h > 0 && longest > maxSide) {
                val scale = maxSide.toFloat() / longest
                decoder.setTargetSize(
                    max(1, (w * scale).roundToInt()),
                    max(1, (h * scale).roundToInt()),
                )
            }
        }
    }.getOrNull()

    private fun md5(s: String): String {
        val bytes = MessageDigest.getInstance("MD5").digest(s.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }

    companion object {
        const val THUMB_MAX_SIDE = 480
        const val FULL_MAX_SIDE = 2048
        const val EXPORT_MAX_SIDE = 4096

        private val instances = ConcurrentHashMap<ChatImageSource, QqChatImageLoader>()

        /** 进程级单例（按来源区分缓存）：旋转屏幕/重开页面复用内存缩略图和大图缓存 */
        fun get(context: Context, source: ChatImageSource = ChatImageSource.QQ): QqChatImageLoader =
            instances[source] ?: synchronized(this) {
                instances.getOrPut(source) { QqChatImageLoader(context.applicationContext, source) }
            }
    }
}
