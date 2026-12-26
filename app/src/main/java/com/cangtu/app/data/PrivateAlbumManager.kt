package com.cangtu.app.data

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaScannerConnection
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import com.cangtu.app.analysis.BitmapLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import java.util.concurrent.atomic.AtomicInteger
import java.io.File
import java.io.InputStream
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 隐私相册（无 root、无 shell，纯 Android API）：
 *
 * - 隐藏：`MediaStore.createWriteRequest` 拿到系统写授权后，`update(RELATIVE_PATH)` 把照片挪进
 *   `Pictures/.PrivateAlbum/<分类>/`。以 "." 开头的目录媒体库不索引，移动完成后该条记录会自动从
 *   MediaStore 消失（其他 App 的相册/选图器都看不到）。重名我们自己按 "name (1).ext" 顺延，
 *   与 MediaProvider 的自动改名规则一致。
 * - 恢复：需要用户一次性用 SAF 授权 `Pictures` 目录（只为读取隐藏目录里的原文件）；
 *   恢复时把文件内容读出来，通过 MediaStore 插回原目录（Pictures/DCIM/Download 等标准相册目录），
 *   再删掉隐藏文件。原目录是根目录自建相册（如 /sdcard/QQ）的，回退恢复到 Pictures/。
 * - 预览图：网格/详情显示 App 私有目录里的 800px 预览（隐藏后 App 无法按路径读隐藏文件）。
 */
class PrivateAlbumManager(
    private val context: Context,
    private val dao: PhotoDao,
) {
    data class OpResult(val moved: Int, val failed: Int, val message: String)

    // ---------------- 预览图 ----------------

    /** 某张隐藏照片的预览图文件（App 私有目录，按原 mediaId 命名） */
    fun previewFile(mediaId: Long): File {
        val dir = File(context.filesDir, "hidden_previews")
        if (!dir.exists()) dir.mkdirs()
        return File(dir, "$mediaId.jpg")
    }

    /** 隐藏前：通过 MediaStore content URI 解一张缩小的预览图存到私有目录 */
    private suspend fun generatePreviewFromUri(mediaId: Long): Boolean = withContext(Dispatchers.IO) {
        try {
            val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, mediaId)
            val bmp = BitmapLoader.decode(context.contentResolver, uri, PREVIEW_MAX_SIDE) ?: return@withContext false
            previewFile(mediaId).outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 82, it) }
            bmp.recycle()
            true
        } catch (e: Exception) {
            false
        }
    }

    /** 给缺预览图的隐藏照片补生成预览（需要已授权 Pictures 目录，走 SAF 读取隐藏文件） */
    suspend fun ensurePreviews(items: List<HiddenPhotoEntity>): Int {
        if (savedTreeUri() == null) return 0
        val missing = items.filter { !previewFile(it.mediaId).exists() }
        if (missing.isEmpty()) return 0
        return withContext(Dispatchers.IO) {
            var ok = 0
            for (item in missing) {
                val docUri = hiddenDocUri(item) ?: continue
                try {
                    context.contentResolver.openInputStream(docUri)?.use { input ->
                        if (savePreviewFromStream(input, previewFile(item.mediaId))) ok++
                    }
                } catch (_: Exception) {
                }
            }
            ok
        }
    }

    private fun savePreviewFromStream(input: InputStream, dst: File): Boolean {
        // 先读成字节再解码（SAF 流不支持重复读取）
        return try {
            val bytes = input.readBytes()
            if (bytes.isEmpty()) return false
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val longest = max(bounds.outWidth, bounds.outHeight)
            if (longest <= 0) return false
            var sample = 1
            while (longest / (sample * 2) >= PREVIEW_MAX_SIDE) sample *= 2
            val decoded = BitmapFactory.decodeByteArray(
                bytes, 0, bytes.size,
                BitmapFactory.Options().apply { inSampleSize = sample },
            ) ?: return false
            val bmp = if (max(decoded.width, decoded.height) > PREVIEW_MAX_SIDE) {
                val scale = PREVIEW_MAX_SIDE.toFloat() / max(decoded.width, decoded.height)
                val scaled = Bitmap.createScaledBitmap(
                    decoded,
                    max(1, (decoded.width * scale).roundToInt()),
                    max(1, (decoded.height * scale).roundToInt()),
                    true,
                )
                if (scaled !== decoded) decoded.recycle()
                scaled
            } else {
                decoded
            }
            dst.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 82, it) }
            bmp.recycle()
            true
        } catch (e: Throwable) {
            false
        }
    }

    // ---------------- SAF 目录授权（恢复/补预览用） ----------------

    fun hasSafTree(): Boolean = savedTreeUri() != null

    fun savedTreeUri(): Uri? = prefs().getString(KEY_TREE_URI, null)?.let { Uri.parse(it) }

    /** 保存用户通过系统目录选择器授权的 Pictures 目录（持久授权） */
    fun saveSafTree(uri: Uri) {
        try {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            context.contentResolver.takePersistableUriPermission(uri, flags)
        } catch (_: Exception) {
            try {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Exception) {
            }
        }
        prefs().edit().putString(KEY_TREE_URI, uri.toString()).apply()
    }

    private fun prefs() = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 隐藏照片对应的 SAF 文档 URI（位于已授权的 Pictures 目录树下） */
    private fun hiddenDocUri(item: HiddenPhotoEntity): Uri? {
        val tree = savedTreeUri() ?: return null
        val rel = item.hiddenPath.removePrefix(ROOT_PREFIX)
        if (!rel.startsWith("Pictures/")) return null
        return try {
            DocumentsContract.buildDocumentUriUsingTree(tree, "primary:$rel")
        } catch (_: Exception) {
            null
        }
    }

    // ---------------- 隐藏 ----------------

    /**
     * 把选中的照片挪进隐私相册（调用前界面已通过 createWriteRequest 拿到系统写授权）。
     * 按分类进 Pictures/.PrivateAlbum/<分类名>/，记录原路径。
     */
    suspend fun hide(ids: List<Long>): OpResult {
        if (ids.isEmpty()) return OpResult(0, 0, "没有选中照片")
        val photoMap = dao.getAll().associateBy { it.mediaId }
        // 目标目录里已占用的文件名（含之前隐藏的）→ 用于生成不冲突的新名字
        val takenNames = HashMap<String, MutableSet<String>>()
        dao.getHidden().forEach { h ->
            val rel = h.hiddenPath.removePrefix(ROOT_PREFIX)
            val dir = rel.substringBeforeLast('/', "")
            val name = rel.substringAfterLast('/')
            if (dir.isNotEmpty() && name.isNotEmpty()) takenNames.getOrPut(dir) { HashSet() }.add(name)
        }

        val now = System.currentTimeMillis()
        val rows = ArrayList<HiddenPhotoEntity>()
        val okIds = ArrayList<Long>()
        var failed = 0

        withContext(Dispatchers.IO) {
            for (id in ids) {
                val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
                var relPath = ""
                var name = ""
                var size = 0L
                var dateModified = 0L
                try {
                    context.contentResolver.query(
                        uri,
                        arrayOf(
                            MediaStore.MediaColumns.RELATIVE_PATH,
                            MediaStore.MediaColumns.DISPLAY_NAME,
                            MediaStore.MediaColumns.SIZE,
                            MediaStore.MediaColumns.DATE_MODIFIED,
                        ),
                        null, null, null,
                    )?.use { c ->
                        if (c.moveToFirst()) {
                            relPath = c.getString(0) ?: ""
                            name = c.getString(1) ?: ""
                            size = c.getLong(2)
                            dateModified = c.getLong(3) * 1000L
                        }
                    }
                } catch (e: Exception) {
                    android.util.Log.w("CangTu", "hide 查询原信息失败 id=$id: $e")
                }
                if (name.isEmpty()) {
                    android.util.Log.w("CangTu", "hide 原信息为空 id=$id rel=$relPath name=$name")
                    failed++
                    continue
                }
                val category = photoMap[id]?.effectiveCategory ?: PhotoCategory.OTHER
                val targetRelNoSlash = "$HIDDEN_ROOT_REL/${category.label}"
                val taken = takenNames.getOrPut(targetRelNoSlash) { HashSet() }
                val uniqueName = uniqueName(taken, name)

                runCatching { generatePreviewFromUri(id) }

                val moved = try {
                    val cv = ContentValues().apply { put(MediaStore.MediaColumns.RELATIVE_PATH, "$targetRelNoSlash/") }
                    context.contentResolver.update(uri, cv, null, null) > 0
                } catch (e: Exception) {
                    android.util.Log.w("CangTu", "hide update 失败 id=$id -> $targetRelNoSlash/", e)
                    false
                }
                if (!moved) {
                    failed++
                    continue
                }
                taken.add(uniqueName)
                rows += HiddenPhotoEntity(
                    hiddenPath = "$ROOT_PREFIX$targetRelNoSlash/$uniqueName",
                    originalPath = "$ROOT_PREFIX$relPath$name",
                    displayName = uniqueName,
                    category = category.key,
                    mediaId = id,
                    size = size,
                    dateModified = dateModified,
                    hiddenAt = now,
                )
                okIds += id
            }
            if (rows.isNotEmpty()) {
                dao.upsertHidden(rows)
                dao.deleteByIds(okIds)
            }
        }
        val moved = rows.size
        val message = when {
            moved == 0 -> "隐藏失败：$failed 张照片无法移动"
            failed > 0 -> "已隐藏 $moved 张，$failed 张失败"
            else -> "已隐藏 $moved 张到隐私相册"
        }
        return OpResult(moved, failed, message)
    }

    // ---------------- 恢复 ----------------

    /**
     * 恢复隐藏照片到原位置（按能力优先级）：
     * 1. 有 root（libsu）→ 直接 mv 回原路径（任意目录、原文件名）；
     * 2. 没有 root 但 Shizuku 在运行且已授权 → 用 Shizuku UserService 在特权进程里用 File API 搬回原路径；
     * 3. 都没有 → SAF + MediaStore 插入（仅能恢复到 Pictures/DCIM，其它目录回退到 Pictures/）。
     */
    suspend fun restore(items: List<HiddenPhotoEntity>): OpResult {
        if (items.isEmpty()) return OpResult(0, 0, "没有选中照片")
        val useRoot = withContext(Dispatchers.IO) { RootHelper.isRootAvailable() }
        if (useRoot) return restoreWithRoot(items)
        if (ShizukuHelper.canUse()) {
            val r = restoreWithShizuku(items)
            if (r != null && (r.moved > 0 || savedTreeUri() == null)) return r
        }
        if (savedTreeUri() == null) return OpResult(0, items.size, "恢复需要 root、Shizuku 或先授权 Pictures 目录")
        return restoreWithSaf(items)
    }

    /** Shizuku：UserService 特权进程里用纯 File API 把隐藏文件挪回原路径，成功后通知媒体库扫描 */
    private suspend fun restoreWithShizuku(items: List<HiddenPhotoEntity>): OpResult? = withContext(Dispatchers.IO) {
        if (!ShizukuHelper.canUse()) return@withContext null
        val removedKeys = ArrayList<String>()
        val restoredPaths = ArrayList<String>()
        var relocated = 0
        val bound = ShizukuHelper.runWithMover { mover ->
            for (item in items) {
                val dst: String? = try {
                    mover.moveBack(item.hiddenPath, item.originalPath)
                } catch (e: Exception) {
                    null
                }
                if (!dst.isNullOrEmpty()) {
                    restoredPaths += dst
                    removedKeys += item.hiddenPath
                    previewFile(item.mediaId).delete()
                    if (dst != item.originalPath) relocated++
                }
            }
            true
        }
        if (bound != true) return@withContext null
        val moved = restoredPaths.size
        val failed = items.size - moved
        if (removedKeys.isNotEmpty()) {
            dao.deleteHidden(removedKeys)
            scanFilesAndWait(restoredPaths)
        }
        val message = when {
            moved == 0 -> "恢复失败：隐藏文件不存在（$failed 张）"
            failed > 0 -> "已恢复 $moved 张，$failed 张失败"
            relocated > 0 -> "已恢复 $moved 张（其中 $relocated 张原位置已有同名文件，已加序号）"
            else -> "已恢复 $moved 张到原位置"
        }
        OpResult(moved, failed, message)
    }

    /** 有 root：直接 mv 回原路径，再通知媒体库重新索引 */
    private suspend fun restoreWithRoot(items: List<HiddenPhotoEntity>): OpResult = withContext(Dispatchers.IO) {
        var moved = 0
        var failed = 0
        var relocated = 0
        val removedKeys = ArrayList<String>()
        val restoredPaths = ArrayList<String>()
        for (item in items) {
            val src = item.hiddenPath
            val orig = item.originalPath
            if (!rootExists(src)) {
                failed++
                continue
            }
            val dir = orig.substringBeforeLast('/')
            val origName = orig.substringAfterLast('/')
            var dst = orig
            if (rootExists(dst)) {
                val (base, ext) = splitNameExt(origName)
                var i = 1
                while (true) {
                    val candidate = "$dir/$base ($i)$ext"
                    if (!rootExists(candidate)) {
                        dst = candidate
                        break
                    }
                    i++
                }
            }
            val res = RootHelper.run(
                "mkdir -p ${shQuote(dir)}",
                "mv ${shQuote(src)} ${shQuote(dst)} && echo __MOVED__",
            )
            if (res != null && res.first && res.second.contains("__MOVED__")) {
                restoredPaths += dst
                removedKeys += item.hiddenPath
                previewFile(item.mediaId).delete()
                moved++
                if (dst != orig) relocated++
            } else {
                failed++
            }
        }
        if (removedKeys.isNotEmpty()) {
            dao.deleteHidden(removedKeys)
            // 等媒体库扫描完成后再返回，这样调用方紧接着的增量分析能立刻看到恢复的照片
            scanFilesAndWait(restoredPaths)
        }
        val message = when {
            moved == 0 -> "恢复失败：隐藏文件不存在（$failed 张）"
            failed > 0 -> "已恢复 $moved 张，$failed 张失败"
            relocated > 0 -> "已恢复 $moved 张（其中 $relocated 张原位置已有同名文件，已加序号）"
            else -> "已恢复 $moved 张到原位置"
        }
        OpResult(moved, failed, message)
    }

    /** 触发媒体库扫描并等待完成（最多 5 秒） */
    private suspend fun scanFilesAndWait(paths: List<String>) {
        if (paths.isEmpty()) return
        withTimeoutOrNull(5_000) {
            suspendCancellableCoroutine<Unit> { cont ->
                val remaining = AtomicInteger(paths.size)
                MediaScannerConnection.scanFile(context, paths.toTypedArray(), null) { _, _ ->
                    if (remaining.decrementAndGet() == 0 && cont.isActive) cont.resume(Unit)
                }
            }
        }
    }

    private fun rootExists(path: String): Boolean {
        val res = RootHelper.run("[ -e ${shQuote(path)} ] && echo __YES__ || true") ?: return false
        return res.second.contains("__YES__")
    }

    private fun shQuote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    /** 没有 root：经 SAF 读取隐藏文件 → MediaStore 插入到原目录（重名自动加序号）→ 删除隐藏文件 */
    private suspend fun restoreWithSaf(items: List<HiddenPhotoEntity>): OpResult {
        var moved = 0
        var failed = 0
        var relocated = 0
        val removedKeys = ArrayList<String>()

        withContext(Dispatchers.IO) {
            for (item in items) {
                val docUri = hiddenDocUri(item)
                if (docUri == null) {
                    failed++
                    continue
                }
                val origRel = item.originalPath.removePrefix(ROOT_PREFIX)
                val origDirRel = origRel.substringBeforeLast('/', "")
                val origName = origRel.substringAfterLast('/')
                val topDir = origDirRel.substringBefore('/')
                val useDirRel = if (topDir in STANDARD_TOP_DIRS) origDirRel else "Pictures"
                val displayName = uniqueMediaName(useDirRel, origName)
                val ext = displayName.substringAfterLast('.', "").lowercase()
                val mime = MIME_BY_EXT[ext] ?: "image/*"

                var inserted: Uri? = null
                try {
                    val values = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                        put(MediaStore.MediaColumns.MIME_TYPE, mime)
                        put(MediaStore.MediaColumns.RELATIVE_PATH, "$useDirRel/")
                        put(MediaStore.MediaColumns.IS_PENDING, 1)
                        if (item.dateModified > 0) {
                            runCatching { put(MediaStore.MediaColumns.DATE_TAKEN, item.dateModified) }
                        }
                    }
                    inserted = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                        ?: throw IllegalStateException("insert 失败")
                    var copied = false
                    context.contentResolver.openInputStream(docUri)?.use { input ->
                        context.contentResolver.openOutputStream(inserted)?.use { output ->
                            input.copyTo(output)
                            copied = true
                        }
                    }
                    if (!copied) throw IllegalStateException("读取隐藏文件失败")
                    val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                    context.contentResolver.update(inserted, done, null, null)

                    // 删除隐藏文件和预览图
                    runCatching { DocumentsContract.deleteDocument(context.contentResolver, docUri) }
                    previewFile(item.mediaId).delete()

                    removedKeys += item.hiddenPath
                    moved++
                    if (useDirRel != origDirRel) relocated++
                } catch (e: Exception) {
                    android.util.Log.w("CangTu", "restore 失败: ${item.displayName} -> $useDirRel/$displayName", e)
                    if (inserted != null) runCatching { context.contentResolver.delete(inserted, null, null) }
                    failed++
                }
            }
            if (removedKeys.isNotEmpty()) dao.deleteHidden(removedKeys)
        }
        val message = when {
            moved == 0 -> "恢复失败：隐藏文件不存在或没有 Pictures 目录授权（$failed 张）"
            failed > 0 -> "已恢复 $moved 张，$failed 张失败"
            relocated > 0 -> "已恢复 $moved 张；其中 $relocated 张原目录不是标准相册目录，已放到 Pictures/"
            else -> "已恢复 $moved 张到原位置"
        }
        return OpResult(moved, failed, message)
    }

    // ---------------- 工具 ----------------

    private fun splitNameExt(name: String): Pair<String, String> {
        val i = name.lastIndexOf('.')
        return if (i > 0) name.substring(0, i) to name.substring(i) else name to ""
    }

    /** 目标目录里不冲突的文件名："name.ext"、"name (1).ext"… */
    private fun uniqueName(taken: Set<String>, name: String): String {
        if (name !in taken) return name
        val (base, ext) = splitNameExt(name)
        var i = 1
        while (true) {
            val candidate = "$base ($i)$ext"
            if (candidate !in taken) return candidate
            i++
        }
    }

    /** 查询 MediaStore 里该目录下是否已有同名文件，避免插回时冲突 */
    private fun uniqueMediaName(dirRel: String, name: String): String {
        val (base, ext) = splitNameExt(name)
        var i = 0
        while (true) {
            val candidate = if (i == 0) name else "$base ($i)$ext"
            val exists = try {
                context.contentResolver.query(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    arrayOf(MediaStore.MediaColumns._ID),
                    "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.DISPLAY_NAME} = ?",
                    arrayOf("$dirRel/", candidate),
                    null,
                )?.use { it.moveToFirst() } ?: false
            } catch (_: Exception) {
                false
            }
            if (!exists) return candidate
            i++
        }
    }

    companion object {
        /** 隐私相册预览图的最大边长（像素） */
        const val PREVIEW_MAX_SIDE = 800
        /** 隐藏目录（相对 /storage/emulated/0/），以 "." 开头的目录媒体库不索引 */
        const val HIDDEN_ROOT_REL = "Pictures/.PrivateAlbum"
        const val ROOT_PREFIX = "/storage/emulated/0/"
        /**
         * 能插回 Images 集合的顶层目录。Android 17 上 Images 只允许 DCIM 和 Pictures
         * （插 Download 会报 "Primary directory Download not allowed for content://media/external/images/media"），
         * 其它原目录（Download、根目录自建相册等）统一回退恢复到 Pictures/。
         */
        private val STANDARD_TOP_DIRS = setOf("Pictures", "DCIM")
        private val MIME_BY_EXT = mapOf(
            "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "png" to "image/png", "webp" to "image/webp",
            "gif" to "image/gif", "heic" to "image/heic", "heif" to "image/heif", "bmp" to "image/bmp",
        )
        private const val PREFS = "private_album"
        private const val KEY_TREE_URI = "saf_tree_uri"
    }
}
