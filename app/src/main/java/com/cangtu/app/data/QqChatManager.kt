package com.cangtu.app.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.os.Process
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import kotlin.math.max
import kotlin.math.roundToInt

/** QQ 聊天目录里的一张图片（无扩展名，按文件内容识别格式） */
data class QqChatImage(
    val path: String,
    val name: String,
    /** 修改时间（毫秒），用于按时间倒序展示 */
    val modifiedMs: Long,
    val size: Long,
)

/**
 * QQ 聊天图片读取（需要 root）：
 * chatpic 目录被 QQ 设成了 0700，普通 App / Shizuku / adb shell 都进不去，只能通过 root 复制出来。
 * 只扫描 chatraw（原图）和 chatimg（聊天图），不展示 chatthumb 缩略图。
 */
object QqChatManager {

    const val CHATPIC_DIR = "/storage/emulated/0/Android/data/com.tencent.mobileqq/Tencent/MobileQQ/chatpic"

    /** 用于展示的子目录：原图 + 聊天图（排除 chatthumb 缩略图与 Temp） */
    private val SCAN_DIRS = listOf("chatraw", "chatimg")

    /** root 列出全部 QQ 聊天图片，按修改时间倒序 */
    fun listImages(): List<QqChatImage> {
        val dirs = SCAN_DIRS.joinToString(" ") { "$CHATPIC_DIR/$it" }
        // 先尝试带 mtime/size；stat 输出格式：秒|字节数|路径
        val statCmd = "find $dirs -type f 2>/dev/null | while IFS= read -r p; do stat -c '%Y|%s|%n' \"\$p\" 2>/dev/null; done"
        val statOut = RootHelper.run(statCmd)?.second.orEmpty()
        val parsed = ArrayList<QqChatImage>()
        for (line in statOut.lineSequence()) {
            val parts = line.split('|', limit = 3)
            if (parts.size < 3) continue
            val sec = parts[0].toLongOrNull() ?: continue
            val size = parts[1].toLongOrNull() ?: 0L
            val path = parts[2]
            if (!path.startsWith(CHATPIC_DIR)) continue
            parsed += QqChatImage(path, path.substringAfterLast('/'), sec * 1000L, size)
        }
        if (parsed.isNotEmpty()) return parsed.sortedByDescending { it.modifiedMs }

        // stat 不可用时的兜底：只列路径
        val listOut = RootHelper.run("find $dirs -type f 2>/dev/null")?.second.orEmpty()
        return listOut.lineSequence()
            .map { it.trim() }
            .filter { it.startsWith(CHATPIC_DIR) }
            .map { path -> QqChatImage(path, path.substringAfterLast('/'), 0L, 0L) }
            .toList()
            .sortedByDescending { it.name }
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

/** QQ 聊天图片的缩略图/大图加载：root 复制到缓存 → 解码 → 缩略图落盘缓存 */
class QqChatImageLoader(context: Context) {

    private val thumbDir = File(context.cacheDir, "qq_chat_thumbs").apply { mkdirs() }
    private val workDir = File(context.cacheDir, "qq_chat_work").apply { mkdirs() }

    private val memory = object : LruCache<String, Bitmap>(48 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    /** 串行化 root 复制，避免同一时间并发请求多条 root 命令 */
    private val copyMutex = Mutex()

    fun cached(path: String): Bitmap? = memory.get(path)

    suspend fun loadThumb(item: QqChatImage): Bitmap? = withContext(Dispatchers.IO) {
        memory.get(item.path)?.let { return@withContext it }
        val key = md5(item.path)
        val thumbFile = File(thumbDir, "$key.jpg")
        var bmp = if (thumbFile.exists() && thumbFile.length() > 0L) {
            runCatching { BitmapFactory.decodeFile(thumbFile.absolutePath) }.getOrNull()
        } else {
            null
        }
        if (bmp == null) {
            val tmp = File(workDir, key)
            val copied = copyMutex.withLock { QqChatManager.copyToLocal(item.path, tmp) }
            if (!copied) return@withContext null
            try {
                bmp = decodeScaled(tmp, THUMB_MAX_SIDE)
                if (bmp != null) {
                    runCatching {
                        thumbFile.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }
                    }
                }
            } finally {
                runCatching { tmp.delete() }
            }
        }
        if (bmp != null) memory.put(item.path, bmp)
        bmp
    }

    /** 查看大图：root 复制原文件到临时缓存后按屏幕尺寸解码，解码完删除临时文件 */
    suspend fun loadFull(item: QqChatImage): Bitmap? = withContext(Dispatchers.IO) {
        val key = md5(item.path) + "_full"
        val tmp = File(workDir, key)
        val copied = copyMutex.withLock { QqChatManager.copyToLocal(item.path, tmp) }
        if (!copied) return@withContext null
        try {
            decodeScaled(tmp, FULL_MAX_SIDE)
        } finally {
            runCatching { tmp.delete() }
        }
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

    private companion object {
        const val THUMB_MAX_SIDE = 480
        const val FULL_MAX_SIDE = 2048
    }
}
