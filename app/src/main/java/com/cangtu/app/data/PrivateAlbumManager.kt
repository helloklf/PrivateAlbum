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
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import java.util.Collections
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
    data class OpResult(
        val moved: Int,
        val failed: Int,
        val message: String,
        /** 隐藏目录被系统改名（.PrivateAlbum → _.PrivateAlbum）且当前没有能力写 .nomedia，需要用户授权 Pictures 目录收尾 */
        val needsSafForNomedia: Boolean = false,
    )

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
    private fun hiddenDocUriForPath(path: String): Uri? {
        val tree = savedTreeUri() ?: return null
        val rel = path.removePrefix(ROOT_PREFIX)
        if (!rel.startsWith("Pictures/")) return null
        return try {
            DocumentsContract.buildDocumentUriUsingTree(tree, "primary:$rel")
        } catch (_: Exception) {
            null
        }
    }

    /**
     * 旧记录兜底：部分系统（实测 vivo Android 16）的 MediaProvider 会把隐藏目录名开头的 "."
     * 改写成 "_."，文件实际落在 Pictures/_.PrivateAlbum/…，而历史记录里写的是 Pictures/.PrivateAlbum/…。
     */
    private fun alternateHiddenPath(path: String): String? {
        val dotDir = "/$HIDDEN_ROOT_REL/"
        val underDir = "/Pictures/_.PrivateAlbum/"
        return when {
            path.contains(dotDir) -> path.replace(dotDir, underDir)
            path.contains(underDir) -> path.replace(underDir, dotDir)
            else -> null
        }
    }

    /** 先按记录路径找，不存在时再试旧路径的另一种目录名写法；返回能打开的第一个文档 URI */
    private fun hiddenDocUri(item: HiddenPhotoEntity): Uri? {
        for (p in listOfNotNull(item.hiddenPath, alternateHiddenPath(item.hiddenPath))) {
            val u = hiddenDocUriForPath(p) ?: continue
            val ok = runCatching { context.contentResolver.openInputStream(u)?.use { true } ?: false }.getOrDefault(false)
            if (ok) return u
        }
        return null
    }

    // ---------------- 隐藏 ----------------

    /**
     * 把选中的照片挪进隐私相册（调用前界面已通过 createWriteRequest 拿到系统写授权）。
     * 按分类进 Pictures/.PrivateAlbum/<分类名>/，记录原路径。
     *
     * 上千张时逐张顺序解预览图 + update 太慢，这里拆成两步：
     * 1. 顺序查元数据并预分配不冲突的目标文件名（很快）；
     * 2. 多协程并发生成预览图并 update 移动（每张完成回调一次 onProgress）。
     */
    suspend fun hide(ids: List<Long>, onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }): OpResult {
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
        var failed = 0
        var nomediaFailed = 0
        val rows = Collections.synchronizedList(ArrayList<HiddenPhotoEntity>())
        val movedIds = Collections.synchronizedList(ArrayList<Long>())

        withContext(Dispatchers.IO) {
            data class HidePlan(
                val id: Long,
                val uri: Uri,
                val originalRelPath: String,
                val originalName: String,
                val size: Long,
                val dateModified: Long,
                val category: PhotoCategory,
                val targetRelNoSlash: String,
                val uniqueName: String,
            )
            val plans = ArrayList<HidePlan>(ids.size)
            // 第一步：查原信息 + 预分配唯一目标文件名（顺序、轻量）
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
                taken.add(uniqueName)
                plans += HidePlan(id, uri, relPath, name, size, dateModified, category, targetRelNoSlash, uniqueName)
            }

            // 第二步：并发生成预览图 + update 移动
            val total = plans.size
            val failedCount = AtomicInteger(failed)
            onProgress(0, total)
            val finished = AtomicInteger(0)
            val parallel = 6
            val semaphore = Semaphore(parallel)
            coroutineScope {
                for (plan in plans) {
                    launch {
                        semaphore.withPermit {
                            try {
                                runCatching { generatePreviewFromUri(plan.id) }
                                val moved = try {
                                    val cv = ContentValues().apply {
                                        put(MediaStore.MediaColumns.RELATIVE_PATH, "${plan.targetRelNoSlash}/")
                                    }
                                    context.contentResolver.update(plan.uri, cv, null, null) > 0
                                } catch (e: Exception) {
                                    android.util.Log.w("CangTu", "hide update 失败 id=${plan.id} -> ${plan.targetRelNoSlash}/", e)
                                    false
                                }
                                if (moved) {
                                    // 回读实际落盘路径/文件名：部分系统（vivo）会把 .PrivateAlbum 改写成 _.PrivateAlbum，
                                    // 还可能自动改名，记录实际路径才能保证以后恢复找得到
                                    var actualRel = plan.targetRelNoSlash
                                    var actualName = plan.uniqueName
                                    try {
                                        context.contentResolver.query(
                                            plan.uri,
                                            arrayOf(MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.DISPLAY_NAME),
                                            null, null, null,
                                        )?.use { c ->
                                            if (c.moveToFirst()) {
                                                val rp = c.getString(0)?.trimEnd('/') ?: ""
                                                val dn = c.getString(1) ?: ""
                                                if (rp.isNotEmpty()) actualRel = rp
                                                if (dn.isNotEmpty()) actualName = dn
                                            }
                                        }
                                    } catch (e: Exception) {
                                        android.util.Log.w("CangTu", "hide 回读实际路径失败 id=${plan.id}: $e")
                                    }
                                    if (actualRel != plan.targetRelNoSlash || actualName != plan.uniqueName) {
                                        android.util.Log.i("CangTu", "hide 实际路径与预期不同 id=${plan.id}: ${plan.targetRelNoSlash}/${plan.uniqueName} -> $actualRel/$actualName")
                                    }
                                    rows += HiddenPhotoEntity(
                                        hiddenPath = "$ROOT_PREFIX$actualRel/$actualName",
                                        originalPath = "$ROOT_PREFIX${plan.originalRelPath}${plan.originalName}",
                                        displayName = actualName,
                                        category = plan.category.key,
                                        mediaId = plan.id,
                                        size = plan.size,
                                        dateModified = plan.dateModified,
                                        hiddenAt = now,
                                    )
                                    movedIds += plan.id
                                } else {
                                    failedCount.incrementAndGet()
                                    // 没挪成功就把预占的名字还回去，避免后续同名照片被无故加序号
                                    synchronized(takenNames) {
                                        takenNames[plan.targetRelNoSlash]?.remove(plan.uniqueName)
                                    }
                                }
                            } finally {
                                onProgress(finished.incrementAndGet(), total)
                            }
                        }
                    }
                }
            }
            if (rows.isNotEmpty()) {
                val rowList = rows.toList()
                val idList = movedIds.toList()
                // 部分系统（实测 vivo Android 16）不认 "." 开头的目录：会把 .PrivateAlbum 改写成 _.PrivateAlbum，
                // 而且 update 之后媒体库记录仍然留在索引里（其他 App 相册/选图器还能看到）。
                // 判断方法：update 完成后看这些媒体记录是否还查得到。还查得到就说明没真正隐藏，
                // 需要在隐藏根目录补 .nomedia 并重新扫描这些文件，让媒体库把记录删掉。
                var finalRows = rowList
                if (findStillIndexed(idList).isNotEmpty()) {
                    Thread.sleep(300) // 给个别系统一点异步清理时间，避免误判
                }
                val survivors = findStillIndexed(idList)
                if (survivors.isNotEmpty()) {
                    val actualRootDirs = survivors.values
                        .map { (rel, _) -> ROOT_PREFIX + rel.split('/').filter { it.isNotEmpty() }.take(2).joinToString("/") }
                        .toSet()
                    val nmOk = ensureNomediaInAny(actualRootDirs)
                    if (nmOk) {
                        android.util.Log.i("CangTu", "hide: 媒体库仍索引 ${survivors.size} 张，已在 $actualRootDirs 写入 .nomedia 并重扫")
                        survivors.values.map { (rel, name) -> "$ROOT_PREFIX$rel$name" }
                            .chunked(400).forEach { scanFilesAndWait(it, 15_000) }
                        // 把记录里的隐藏路径改成媒体库回报的实际路径（vivo 上实际目录是 _.PrivateAlbum）
                        finalRows = rowList.map { r ->
                            survivors[r.mediaId]?.let { (rel, name) ->
                                r.copy(hiddenPath = "$ROOT_PREFIX$rel$name", displayName = name)
                            } ?: r
                        }
                    } else {
                        nomediaFailed = rowList.size
                        android.util.Log.w("CangTu", "hide: 媒体库仍索引 ${survivors.size} 张且无法写入 .nomedia（缺少 root/Shizuku/Pictures 授权）")
                    }
                }
                // 分批写，避免 SQLite 单条语句变量数上限
                finalRows.chunked(500).forEach { dao.upsertHidden(it) }
                idList.chunked(500).forEach { dao.deleteByIds(it) }
            }
            failed = failedCount.get()
        }
        val moved = rows.size
        val message = when {
            moved == 0 -> "隐藏失败：$failed 张照片无法移动"
            nomediaFailed > 0 -> "已隐藏 $moved 张，但当前系统需要再授权一次 Pictures 目录才能真正隐藏"
            failed > 0 -> "已隐藏 $moved 张，$failed 张失败"
            else -> "已隐藏 $moved 张到隐私相册"
        }
        return OpResult(moved, failed, message, needsSafForNomedia = nomediaFailed > 0)
    }

    /** 查询这些 mediaId 是否仍在 MediaStore 索引里；返回 id → (RELATIVE_PATH, DISPLAY_NAME) */
    private fun findStillIndexed(ids: List<Long>): Map<Long, Pair<String, String>> {
        if (ids.isEmpty()) return emptyMap()
        val out = HashMap<Long, Pair<String, String>>()
        for (chunk in ids.chunked(300)) {
            val placeholders = chunk.joinToString(",") { "?" }
            try {
                context.contentResolver.query(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    arrayOf(
                        MediaStore.MediaColumns._ID,
                        MediaStore.MediaColumns.RELATIVE_PATH,
                        MediaStore.MediaColumns.DISPLAY_NAME,
                    ),
                    "${MediaStore.MediaColumns._ID} IN ($placeholders)",
                    chunk.map { it.toString() }.toTypedArray(),
                    null,
                )?.use { c ->
                    while (c.moveToNext()) {
                        val id = c.getLong(0)
                        val rel = c.getString(1) ?: ""
                        val name = c.getString(2) ?: ""
                        if (rel.isNotEmpty() && name.isNotEmpty()) out[id] = rel to name
                    }
                }
            } catch (e: Exception) {
                android.util.Log.w("CangTu", "findStillIndexed 失败: $e")
            }
        }
        return out
    }

    // ---------------- .nomedia（兼容把 "." 目录改名的系统） ----------------

    /**
     * 在隐藏根目录（Pictures/.PrivateAlbum 或 Pictures/_.PrivateAlbum）写一个 .nomedia。
     * 任一候选目录成功即可。依次尝试 root（已授权时）→ Shizuku → 已授权的 SAF Pictures 目录。
     */
    private suspend fun ensureNomediaInAny(dirs: Collection<String>): Boolean {
        if (dirs.isEmpty()) return true
        val targets = dirs.toList()
        // 1. root（libsu 已授权时直接 touch，不弹窗）
        if (RootHelper.peek() == true) {
            val cmds = targets.map { d ->
                "if [ -d ${shQuote(d)} ]; then touch ${shQuote("$d/.nomedia")} && echo __NM_OK__ || echo __NM_FAIL__; else echo __NM_SKIP__; fi"
            }
            val r = RootHelper.run(*cmds.toTypedArray())
            if (r != null) {
                val out = r.second
                if (!out.contains("__NM_FAIL__") && out.contains("__NM_OK__")) return true
            }
        }
        // 2. Shizuku（特权进程里 File API 创建空文件）
        if (ShizukuHelper.canUse()) {
            val ok = ShizukuHelper.runWithMover { mover -> targets.any { mover.touch("$it/.nomedia") } }
            if (ok == true) return true
        }
        // 3. SAF（用户授权过 Pictures 目录）
        val tree = savedTreeUri()
        if (tree != null) {
            for (d in targets) {
                if (safEnsureNomedia(tree, d.removePrefix(ROOT_PREFIX))) return true
            }
        }
        return false
    }

    private fun safDirExists(tree: Uri, relDir: String): Boolean {
        return try {
            val dirUri = DocumentsContract.buildDocumentUriUsingTree(tree, "primary:$relDir")
            context.contentResolver.query(
                dirUri,
                arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID),
                null, null, null,
            )?.use { it.moveToFirst() } ?: false
        } catch (_: Exception) {
            false
        }
    }

    private fun safEnsureNomedia(tree: Uri, relDir: String): Boolean {
        return try {
            val resolver = context.contentResolver
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, "primary:$relDir")
            val has = resolver.query(
                childrenUri,
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null, null, null,
            )?.use { c ->
                var found = false
                val nameCol = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                while (c.moveToNext()) {
                    if (nameCol >= 0 && c.getString(nameCol) == ".nomedia") {
                        found = true
                        break
                    }
                }
                found
            } ?: false
            if (has) return true
            val dirUri = DocumentsContract.buildDocumentUriUsingTree(tree, "primary:$relDir")
            val created = DocumentsContract.createDocument(resolver, dirUri, "application/octet-stream", ".nomedia")
            android.util.Log.i("CangTu", "safEnsureNomedia relDir=$relDir created=${created != null}")
            created != null
        } catch (e: Exception) {
            android.util.Log.w("CangTu", "safEnsureNomedia 失败 relDir=$relDir: $e")
            false
        }
    }

    /**
     * 授权 Pictures 目录后收尾：对已有隐藏照片补 .nomedia，并重新扫描这些文件，
     * 让媒体库把残留的索引记录删掉（之后其他 App 就看不到了）。
     */
    suspend fun ensureNomediaForHidden(): Boolean = withContext(Dispatchers.IO) {
        val hidden = dao.getHidden()
        if (hidden.isEmpty()) return@withContext true
        fun rootDirOf(path: String): String = path.substringBeforeLast('/').substringBeforeLast('/')
        val candidates = LinkedHashSet<String>()
        hidden.forEach { h ->
            val root = rootDirOf(h.hiddenPath)
            candidates += root
            alternateHiddenPath("$root/_")?.substringBeforeLast('/')?.let { candidates += it }
        }
        val tree = savedTreeUri()
        val existingRoots = LinkedHashSet<String>()
        if (tree != null) {
            for (d in candidates) {
                if (safDirExists(tree, d.removePrefix(ROOT_PREFIX))) existingRoots += d
            }
            for (d in existingRoots) {
                safEnsureNomedia(tree, d.removePrefix(ROOT_PREFIX))
            }
        }
        val ok = if (existingRoots.isNotEmpty()) {
            true
        } else {
            ensureNomediaInAny(candidates)
        }
        if (ok) {
            // 只扫描实际存在的那个路径（旧记录可能写的是 .PrivateAlbum，实际在 _.PrivateAlbum）
            val toScan = hidden.mapNotNull { h ->
                if (existingRoots.isEmpty()) return@mapNotNull h.hiddenPath
                listOfNotNull(h.hiddenPath, alternateHiddenPath(h.hiddenPath))
                    .firstOrNull { rootDirOf(it) in existingRoots }
            }
            android.util.Log.i("CangTu", "ensureNomediaForHidden ok=$ok existingRoots=$existingRoots 重扫=${toScan.size}")
            toScan.chunked(400).forEach { scanFilesAndWait(it, 15_000) }
        } else {
            android.util.Log.w("CangTu", "ensureNomediaForHidden 失败 existingRoots=$existingRoots candidates=$candidates")
        }
        ok
    }

    // ---------------- 恢复 ----------------

    /**
     * 恢复隐藏照片到原位置（按能力优先级）：
     * 1. 有 root（libsu）→ 直接 mv 回原路径（任意目录、原文件名）；
     * 2. 没有 root 但 Shizuku 在运行且已授权 → 用 Shizuku UserService 在特权进程里用 File API 搬回原路径；
     * 3. 都没有 → SAF + MediaStore 插入（仅能恢复到 Pictures/DCIM，其它目录回退到 Pictures/）。
     */
    suspend fun restore(
        items: List<HiddenPhotoEntity>,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): OpResult {
        if (items.isEmpty()) return OpResult(0, 0, "没有选中照片")
        val useRoot = withContext(Dispatchers.IO) { RootHelper.isRootAvailable() }
        if (useRoot) return restoreWithRoot(items, onProgress)
        if (ShizukuHelper.canUse()) {
            val r = restoreWithShizuku(items, onProgress)
            if (r != null && (r.moved > 0 || savedTreeUri() == null)) return r
        }
        if (savedTreeUri() == null) return OpResult(0, items.size, "恢复需要 root、Shizuku 或先授权 Pictures 目录")
        return restoreWithSaf(items, onProgress)
    }

    /** 分批删除隐藏记录，避免 SQLite 单条语句变量数上限（一次恢复上千张时） */
    private suspend fun deleteHiddenChunked(paths: List<String>) {
        paths.chunked(500).forEach { dao.deleteHidden(it) }
    }

    /** Shizuku：UserService 特权进程里用纯 File API 把隐藏文件挪回原路径，成功后通知媒体库扫描 */
    private suspend fun restoreWithShizuku(
        items: List<HiddenPhotoEntity>,
        onProgress: (done: Int, total: Int) -> Unit,
    ): OpResult? = withContext(Dispatchers.IO) {
        if (!ShizukuHelper.canUse()) return@withContext null
        val removedKeys = ArrayList<String>()
        val restoredPaths = ArrayList<String>()
        var relocated = 0
        var done = 0
        onProgress(0, items.size)
        val bound = ShizukuHelper.runWithMover { mover ->
            for (item in items) {
                var dst: String? = null
                for (srcPath in listOfNotNull(item.hiddenPath, alternateHiddenPath(item.hiddenPath))) {
                    val d = try {
                        mover.moveBack(srcPath, item.originalPath)
                    } catch (e: Exception) {
                        null
                    }
                    if (!d.isNullOrEmpty()) {
                        dst = d
                        break
                    }
                }
                if (!dst.isNullOrEmpty()) {
                    restoredPaths += dst
                    removedKeys += item.hiddenPath
                    previewFile(item.mediaId).delete()
                    if (dst != item.originalPath) relocated++
                }
                done++
                onProgress(done, items.size)
            }
            true
        }
        if (bound != true) return@withContext null
        val moved = restoredPaths.size
        val failed = items.size - moved
        if (removedKeys.isNotEmpty()) {
            deleteHiddenChunked(removedKeys)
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
    private suspend fun restoreWithRoot(
        items: List<HiddenPhotoEntity>,
        onProgress: (done: Int, total: Int) -> Unit,
    ): OpResult = withContext(Dispatchers.IO) {
        var moved = 0
        var failed = 0
        var relocated = 0
        var done = 0
        val removedKeys = ArrayList<String>()
        val restoredPaths = ArrayList<String>()
        onProgress(0, items.size)
        for (item in items) {
            val src = listOfNotNull(item.hiddenPath, alternateHiddenPath(item.hiddenPath))
                .firstOrNull { rootExists(it) }
            if (src == null) {
                failed++
                done++
                onProgress(done, items.size)
                continue
            }
            val orig = item.originalPath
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
            done++
            onProgress(done, items.size)
        }
        if (removedKeys.isNotEmpty()) {
            deleteHiddenChunked(removedKeys)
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

    /** 触发媒体库扫描并等待完成（默认最多 5 秒） */
    private suspend fun scanFilesAndWait(paths: List<String>, timeoutMs: Long = 5_000) {
        if (paths.isEmpty()) return
        withTimeoutOrNull(timeoutMs) {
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
    private suspend fun restoreWithSaf(
        items: List<HiddenPhotoEntity>,
        onProgress: (done: Int, total: Int) -> Unit,
    ): OpResult {
        var moved = 0
        var failed = 0
        var relocated = 0
        var done = 0
        val removedKeys = ArrayList<String>()

        withContext(Dispatchers.IO) {
            onProgress(0, items.size)
            for (item in items) {
                val docUri = hiddenDocUri(item)
                if (docUri == null) {
                    failed++
                    done++
                    onProgress(done, items.size)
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
                done++
                onProgress(done, items.size)
            }
            if (removedKeys.isNotEmpty()) deleteHiddenChunked(removedKeys)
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
