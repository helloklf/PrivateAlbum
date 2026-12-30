package com.cangtu.app.data

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteConstraintException
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import kotlin.coroutines.resume
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.io.File
import java.io.InputStream
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 隐私相册（无 root、无 shell，纯 Android API）：
 *
 * - 隐藏（优先，有 root / Shizuku / 已授权 Pictures 目录时）：先把原图**复制**进
 *   `Pictures/.PrivateAlbum/<分类>/<sha256>.<ext>`，再由界面用 `MediaStore.createTrashRequest`
 *   走系统「移入回收站」确认把原图删掉，让系统/云同步看到一次正常的删除，避免小米等系统云相册
 *   误以为"本地还没同步下来"又把原图拉回来；用户取消回收站确认时回滚已复制的文件。
 * - 隐藏（兜底，无 root/Shizuku/SAF 时）：`MediaStore.createWriteRequest` 拿到系统写授权后，
 *   `update(RELATIVE_PATH)` 直接把照片挪进 `Pictures/.PrivateAlbum/<分类>/`。以 "." 开头的目录
 *   媒体库不索引，移动完成后该条记录会自动从 MediaStore 消失（其他 App 的相册/选图器都看不到）。
 *   重名我们自己按 "name (1).ext" 顺延，与 MediaProvider 的自动改名规则一致。
 * - 恢复：需要用户一次性用 SAF 授权 `Pictures` 目录（只为读取隐藏目录里的原文件）；
 *   恢复时把文件内容读出来，通过 MediaStore 插回原目录（Pictures/DCIM/Download 等标准相册目录），
 *   再删掉隐藏文件。原目录是根目录自建相册（如 /sdcard/QQ）的，回退恢复到 Pictures/。
 * - 预览图：网格/详情显示 App 私有目录里的正方形预览（最短边最多 400px，居中裁剪；隐藏后 App 无法按路径读隐藏文件）。
 */
internal enum class HideMoveMode { ROOT, SHIZUKU, MEDIASTORE, SAF }

/** root 批量恢复的并发 worker 数（每个 worker 持有独立 root shell） */
private const val RESTORE_ROOT_CONCURRENCY = 4

/** root 批量隐藏复制的并发 worker 数（每个 worker 持有独立 root shell） */
private const val HIDE_ROOT_CONCURRENCY = 4

/** 隐藏一张照片的计划；sha256 / hashName 在并发计算内容哈希后填上 */
private data class HidePlan(
    val id: Long,
    val uri: Uri,
    val originalRelPath: String,
    val originalName: String,
    val size: Long,
    val dateModified: Long,
    val category: PhotoCategory,
    val targetRelNoSlash: String,
    val mime: String,
    val obfuscated: Boolean = false,
) {
    var sha256: String? = null
    var hashName: String? = null
}

/** 批量查询得到的隐藏所需元数据 */
private data class HideMeta(
    val relPath: String,
    val name: String,
    val size: Long,
    val dateModified: Long,
    val mime: String,
    val width: Int,
    val height: Int,
)

class PrivateAlbumManager(
    private val context: Context,
    private val dao: PhotoDao,
) {
    /** SAF 创建隐藏文件时串行化目录创建/重名检查 */
    private val safWriteLock = Any()
    /** 隐藏照片元数据清单读写串行化 */
    private val manifestLock = Mutex()

    data class OpResult(
        val moved: Int,
        val failed: Int,
        val message: String,
        /** 本次操作成功处理的条目（恢复成功/删除成功的原记录），用于同步删除云端备份 */
        val succeededItems: List<HiddenPhotoEntity> = emptyList(),
        /** 恢复后回到相册的文件路径，由调用方在后台触发媒体库扫描，不阻塞恢复进度 */
        val restoredPaths: List<String> = emptyList(),
    )

    /**
     * 隐藏第一步（复制到隐私相册）完成、等待系统「移入回收站」确认的会话。
     * 确认后调用 [approveHideCopy] 落库；取消则调用 [discardHideCopy] 删除本次复制的文件与预览图。
     */
    class PendingHideCopy internal constructor(
        internal val mode: HideMoveMode,
        internal val rows: List<HiddenPhotoEntity>,
        internal val copiedPaths: List<String>,
        internal val copiedSafUris: List<Uri>,
        internal val previewIds: List<Long>,
        /** 复制成功 + 被合并的重复照片 id，确认后统一交给系统移入回收站并删除主相册记录 */
        val trashIds: List<Long>,
        /** 被合并（同内容已有一份隐藏文件）的张数 */
        val merged: Int,
        /** 失败张数（含发起前就已失效跳过的） */
        val failed: Int,
        val skippedInvalid: Int,
    ) {
        val movedCount: Int get() = rows.size + merged
    }

    data class HidePrepareResult(
        val pending: PendingHideCopy?,
        val error: String? = null,
    )

    // ---------------- 预览图 ----------------

    /** 某张隐藏照片的预览图文件（App 私有目录，按原 mediaId 命名） */
    fun previewFile(mediaId: Long): File {
        val dir = File(context.filesDir, "hidden_previews")
        if (!dir.exists()) dir.mkdirs()
        return File(dir, "$mediaId.jpg")
    }

    /** 照片表 mediaId → MediaStore URI：负数表示视频（-videoId），正数表示图片 */
    private fun mediaUriOf(mediaId: Long): Uri =
        if (mediaId < 0) {
            ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, -mediaId)
        } else {
            ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, mediaId)
        }

    /** 视频首帧生成正方形预览图（与图片预览同尺寸规则） */
    private fun saveVideoPreview(retriever: MediaMetadataRetriever, dst: File): Boolean {
        return try {
            val frame = retriever.getFrameAtTime(-1L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: return false
            val square = scaleToSquare(frame, PREVIEW_SIZE)
            dst.outputStream().use { square.compress(Bitmap.CompressFormat.JPEG, 82, it) }
            square.recycle()
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun saveVideoPreviewFromFile(src: File, dst: File): Boolean {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(src.absolutePath)
            saveVideoPreview(retriever, dst)
        } catch (_: Throwable) {
            false
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun saveVideoPreviewFromStream(input: InputStream, dst: File): Boolean {
        val tmp = File(context.cacheDir, "hidden_video_preview_${System.nanoTime()}.tmp")
        return try {
            tmp.outputStream().use { out -> input.copyTo(out) }
            saveVideoPreviewFromFile(tmp, dst)
        } catch (_: Throwable) {
            false
        } finally {
            runCatching { tmp.delete() }
        }
    }

    /**
     * 隐藏前：通过 MediaStore content URI 解码并生成正方形预览图存到私有目录。
     * 最短边缩到 min(400, 原最短边)，再居中裁成正方形：
     * 例如 800×1600 -> 0.5 倍后裁 400×400；200×800 不放大，裁 200×200。
     * 视频取首帧生成预览。
     */
    private suspend fun generatePreviewFromUri(
        mediaId: Long,
        obfuscated: Boolean = false,
        video: Boolean = false,
    ): Boolean = withContext(Dispatchers.IO) {
        generatePreviewFromUriBlocking(mediaId, obfuscated, video)
    }

    /** 同 [generatePreviewFromUri]，同步阻塞版本（供非 suspend 的回调里逐张生成预览） */
    private fun generatePreviewFromUriBlocking(
        mediaId: Long,
        obfuscated: Boolean = false,
        video: Boolean = false,
    ): Boolean {
        if (video) {
            val retriever = MediaMetadataRetriever()
            return try {
                retriever.setDataSource(context, mediaUriOf(mediaId))
                saveVideoPreview(retriever, previewFile(mediaId))
            } catch (_: Throwable) {
                false
            } finally {
                runCatching { retriever.release() }
            }
        }
        return try {
            val uri = mediaUriOf(mediaId)
            if (obfuscated) {
                // 混淆图：先完整解码做逆置换，再生成 400px 正方形预览
                return saveDeobfuscatedPreview(
                    { context.contentResolver.openInputStream(uri) },
                    previewFile(mediaId),
                )
            }
            val source = ImageDecoder.createSource(context.contentResolver, uri)
            var targetSide = PREVIEW_SIZE
            val bmp = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val w = info.size.width
                val h = info.size.height
                if (w > 0 && h > 0) {
                    val shortSide = minOf(w, h)
                    targetSide = minOf(PREVIEW_SIZE, shortSide)
                    val scale = targetSide.toFloat() / shortSide
                    decoder.setTargetSize(
                        max(1, (w * scale).roundToInt()),
                        max(1, (h * scale).roundToInt()),
                    )
                }
            } ?: return false
            val square = cropCenterSquare(bmp, targetSide)
            previewFile(mediaId).outputStream().use { square.compress(Bitmap.CompressFormat.JPEG, 82, it) }
            square.recycle()
            true
        } catch (e: Exception) {
            false
        }
    }

    /** 解码混淆原图并解混淆后保存正方形预览 */
    private fun saveDeobfuscatedPreview(open: () -> InputStream?, dst: File): Boolean {
        return try {
            val source = ImageObfuscator.decodeBitmap(open) ?: return false
            val restored = try {
                ImageObfuscator.transformBitmap(source, decode = true)
            } finally {
                source.recycle()
            }
            val square = scaleToSquare(restored, PREVIEW_SIZE)
            dst.outputStream().use { square.compress(Bitmap.CompressFormat.JPEG, 82, it) }
            square.recycle()
            true
        } catch (e: Throwable) {
            false
        }
    }

    /** 按最短边缩到 min(maxSide, 原最短边) 后居中裁成正方形；会回收传入位图 */
    private fun scaleToSquare(source: Bitmap, maxSide: Int): Bitmap {
        val w = source.width
        val h = source.height
        val shortSide = minOf(w, h)
        if (shortSide <= 0) return source
        val target = minOf(maxSide, shortSide)
        val scale = target.toFloat() / shortSide
        val scaled = if (scale < 1f) {
            Bitmap.createScaledBitmap(
                source,
                max(1, (w * scale).roundToInt()),
                max(1, (h * scale).roundToInt()),
                true,
            ).also { if (it !== source) source.recycle() }
        } else {
            source
        }
        return cropCenterSquare(scaled, target)
    }

    /** 从位图居中裁出正方形并缩放到 [target]×[target]；会回收传入的位图，返回新的位图 */
    private fun cropCenterSquare(source: Bitmap, target: Int): Bitmap {
        val w = source.width
        val h = source.height
        val side = minOf(w, h)
        val left = (w - side) / 2
        val top = (h - side) / 2
        val square = if (left == 0 && top == 0 && side == w && side == h) {
            source
        } else {
            Bitmap.createBitmap(source, left, top, side, side).also { source.recycle() }
        }
        if (square.width == target) return square
        val scaled = Bitmap.createScaledBitmap(square, target, target, true)
        if (scaled !== square) square.recycle()
        return scaled
    }

    /**
     * 给缺预览图的隐藏照片补生成预览（需要已授权 Pictures 目录，走 SAF 读取隐藏文件）。
     * 每生成 [PREVIEW_PROGRESS_STEP] 张回调一次进度，界面可以边生成边刷新缩略图。
     */
    suspend fun ensurePreviews(
        items: List<HiddenPhotoEntity>,
        onProgress: (suspend (generated: Int) -> Unit)? = null,
    ): Int {
        if (savedTreeUri() == null) return 0
        val missing = items.filter { !previewFile(it.mediaId).exists() }
        if (missing.isEmpty()) return 0
        return withContext(Dispatchers.IO) {
            val ok = AtomicInteger(0)
            val next = AtomicInteger(0)
            // 6 路并发补生成：隐藏阶段不再生成预览，首次进入隐私相册时并行补齐，按列表顺序（最新隐藏优先）开始
            val workers = minOf(6, missing.size).coerceAtLeast(1)
            coroutineScope {
                repeat(workers) {
                    launch {
                        while (true) {
                            val idx = next.getAndIncrement()
                            if (idx >= missing.size) break
                            val item = missing[idx]
                            val docUri = hiddenDocUri(item) ?: continue
                            val saved = try {
                                when {
                                    item.photoCategory == PhotoCategory.VIDEO -> {
                                        context.contentResolver.openInputStream(docUri)?.use { input ->
                                            saveVideoPreviewFromStream(input, previewFile(item.mediaId))
                                        } ?: false
                                    }
                                    item.obfuscated -> {
                                        saveDeobfuscatedPreview(
                                            { context.contentResolver.openInputStream(docUri) },
                                            previewFile(item.mediaId),
                                        )
                                    }
                                    else -> {
                                        context.contentResolver.openInputStream(docUri)?.use { input ->
                                            savePreviewFromStream(input, previewFile(item.mediaId))
                                        } ?: false
                                    }
                                }
                            } catch (_: Exception) {
                                false
                            }
                            if (saved) {
                                val n = ok.incrementAndGet()
                                if (n % PREVIEW_PROGRESS_STEP == 0) onProgress?.invoke(n)
                            }
                        }
                    }
                }
            }
            ok.get()
        }
    }

    private fun savePreviewFromStream(input: InputStream, dst: File): Boolean {
        // 先读成字节再解码（SAF 流不支持重复读取）
        return try {
            val bytes = input.readBytes()
            if (bytes.isEmpty()) return false
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val shortSide = minOf(bounds.outWidth, bounds.outHeight)
            if (shortSide <= 0) return false
            val targetSide = minOf(PREVIEW_SIZE, shortSide)
            // 按最短边采样，保证解码后的短边不小于目标尺寸
            var sample = 1
            while (shortSide / (sample * 2) >= targetSide) sample *= 2
            val decoded = BitmapFactory.decodeByteArray(
                bytes, 0, bytes.size,
                BitmapFactory.Options().apply { inSampleSize = sample },
            ) ?: return false
            val square = cropCenterSquare(decoded, targetSide)
            dst.outputStream().use { square.compress(Bitmap.CompressFormat.JPEG, 82, it) }
            square.recycle()
            true
        } catch (e: Throwable) {
            false
        }
    }

    // ---------------- SAF 目录授权（恢复/补预览用） ----------------

    /** 是否已经持久授权了 Pictures 目录本身（且授权仍有效） */
    fun hasSafTree(): Boolean {
        val uri = savedTreeUri() ?: return false
        if (!isPicturesTree(uri)) return false
        return try {
            context.contentResolver.persistedUriPermissions.any {
                it.uri == uri && it.isReadPermission && it.isWritePermission
            }
        } catch (_: Exception) {
            true
        }
    }

    fun savedTreeUri(): Uri? = prefs().getString(KEY_TREE_URI, null)?.let { Uri.parse(it) }

    /** 用户通过目录选择器授权的是否为 Pictures 目录本身（隐藏原图位于 Pictures/.PrivateAlbum 下） */
    fun isPicturesTree(uri: Uri): Boolean = try {
        DocumentsContract.getTreeDocumentId(uri).equals("primary:Pictures", ignoreCase = true)
    } catch (_: Exception) {
        false
    }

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
        for (p in hiddenPathCandidates(item)) {
            val u = hiddenDocUriForPath(p) ?: continue
            val ok = runCatching { context.contentResolver.openInputStream(u)?.use { true } ?: false }.getOrDefault(false)
            if (ok) return u
        }
        return null
    }

    /**
     * 隐藏文件所有可能的实际路径：
     * 1. 数据库记录路径；
     * 2. 旧系统把 .PrivateAlbum 改写成 _.PrivateAlbum 的路径；
     * 3. 原文件扩展名与内容格式不一致时，MediaStore 会按原 MIME 再追加扩展名
     *    （实测 PNG 内容、.jpg 文件名会被改成 hash.png.jpg），这里补上这种候选。
     */
    private fun hiddenPathCandidates(item: HiddenPhotoEntity): List<String> {
        val out = LinkedHashSet<String>()
        fun add(path: String?) {
            if (path.isNullOrEmpty()) return
            out += path
            val origExt = HashName.extFromName(item.displayName)
            if (origExt != null && !path.endsWith(".$origExt", ignoreCase = true)) {
                out += "$path.$origExt"
            }
        }
        add(item.hiddenPath)
        add(alternateHiddenPath(item.hiddenPath))
        return out.toList()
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
    suspend fun hide(
        ids: List<Long>,
        skippedInvalid: Int = 0,
        knownHashes: Map<Long, CloudBackupManager.LocalFileHash> = emptyMap(),
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): OpResult {
        if (ids.isEmpty()) return OpResult(0, 0, "没有选中照片")
        val hasRoot = RootHelper.peek() == true
        val hasShizuku = !hasRoot && ShizukuHelper.canUse()
        // 部分系统（实测 vivo、Motorola Android 16）的 MediaProvider 会把 "." 开头目录改写成 "_.PrivateAlbum"，
        // 移动后照片仍留在媒体库。先用兼容性探测确认，不能安全走 MediaStore 兜底时要求 root/Shizuku。
        if (!hasRoot && !hasShizuku && !isMediaStoreHiddenCompatible()) {
            return OpResult(0, ids.size, "当前系统需要给藏图 root 或 Shizuku 权限才能安全隐藏照片")
        }
        val moveMode = when {
            hasRoot -> HideMoveMode.ROOT
            hasShizuku -> HideMoveMode.SHIZUKU
            else -> HideMoveMode.MEDIASTORE
        }
        android.util.Log.i("CangTu", "hide 开始：${ids.size} 张，方式=$moveMode")

        val photoMap = dao.getAll().associateBy { it.mediaId }
        // 隐私相册里已占用的文件名（数据库记录 + 目录里实际残留的文件）：哈希命名后按文件名全局去重
        val takenNames = HashMap<String, MutableSet<String>>()
        dao.getHidden().forEach { h ->
            val rel = h.hiddenPath.removePrefix(ROOT_PREFIX)
            val dir = rel.substringBeforeLast('/', "")
            val name = rel.substringAfterLast('/')
            if (dir.isNotEmpty() && name.isNotEmpty()) takenNames.getOrPut(dir) { HashSet() }.add(name)
        }
        collectExistingHiddenNames(takenNames)
        val existingNames: MutableSet<String> = Collections.synchronizedSet(HashSet())
        takenNames.values.forEach { existingNames.addAll(it) }

        val now = System.currentTimeMillis()
        // 发起隐藏前已被系统判定不存在/无法访问而跳过的照片，也计入失败数
        var failed = skippedInvalid
        val rows = Collections.synchronizedList(ArrayList<HiddenPhotoEntity>())
        val mergedCount = AtomicInteger(0)

        withContext(Dispatchers.IO) {
            val plans = ArrayList<HidePlan>(ids.size)
            // 第一步：查原信息（顺序、轻量）
            for (id in ids) {
                val uri = mediaUriOf(id)
                var relPath = ""
                var name = ""
                var size = 0L
                var dateModified = 0L
                var mime = ""
                try {
                    context.contentResolver.query(
                        uri,
                        arrayOf(
                            MediaStore.MediaColumns.RELATIVE_PATH,
                            MediaStore.MediaColumns.DISPLAY_NAME,
                            MediaStore.MediaColumns.SIZE,
                            MediaStore.MediaColumns.DATE_MODIFIED,
                            MediaStore.MediaColumns.MIME_TYPE,
                        ),
                        null, null, null,
                    )?.use { c ->
                        if (c.moveToFirst()) {
                            relPath = c.getString(0) ?: ""
                            name = c.getString(1) ?: ""
                            size = c.getLong(2)
                            dateModified = c.getLong(3) * 1000L
                            mime = c.getString(4) ?: ""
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
                val category = if (id < 0) {
                    PhotoCategory.VIDEO
                } else {
                    photoMap[id]?.effectiveCategory ?: PhotoCategory.OTHER
                }
                val targetRelNoSlash = "$HIDDEN_ROOT_REL/${category.label}"
                val obfuscated = id >= 0 && photoMap[id]?.obfuscated == true
                val plan = HidePlan(id, uri, relPath, name, size, dateModified, category, targetRelNoSlash, mime, obfuscated)
                // 相册瘦身扫描时已算过哈希的照片直接复用，大小一致才信任
                knownHashes[id]?.takeIf {
                    it.size == size && it.sha256.length == 64 && it.sha256.all { c -> c in '0'..'9' || c in 'a'..'f' }
                }?.let {
                    plan.sha256 = it.sha256
                    plan.hashName = HashName.fileName(it.sha256, HashName.extFromName(name) ?: HashName.extFromMime(mime))
                }
                plans += plan
            }

            val total = plans.size
            val failedCount = AtomicInteger(failed)
            val finished = AtomicInteger(0)
            onProgress(0, total)
            val parallel = 6
            val semaphore = Semaphore(parallel)

            fun srcPathOf(plan: HidePlan): String = "$ROOT_PREFIX${plan.originalRelPath}${plan.originalName}"

            // 第二步之一：并发补算内容哈希与扩展名（隐藏文件按 <sha256>.<扩展名> 命名）；
            // 预览图不在隐藏阶段生成，等进入隐私相册时由 ensurePreviews 后台并发补齐，隐藏操作更快返回
            if (total > 0) {
                coroutineScope {
                    for (plan in plans) {
                        launch {
                            semaphore.withPermit {
                                if (plan.sha256 == null) {
                                    val h = runCatching {
                                        HashName.hashMedia(context, plan.uri, srcPathOf(plan), plan.originalName, plan.mime)
                                    }.getOrNull()
                                    if (h != null) {
                                        plan.sha256 = h.sha256
                                        plan.hashName = HashName.fileName(h.sha256, h.ext)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 按哈希文件名分组：同一内容只保留一份隐藏文件（已存在的或本批第一张成功的），其余源文件直接移除（合并）
            val groups = LinkedHashMap<String, MutableList<HidePlan>>()
            for (plan in plans) {
                val hashName = plan.hashName
                if (plan.sha256 == null || hashName == null) {
                    failedCount.incrementAndGet()
                    finished.incrementAndGet()
                    onProgress(finished.get(), total)
                    android.util.Log.w("CangTu", "hide 计算哈希失败 id=${plan.id} name=${plan.originalName}")
                } else {
                    groups.getOrPut(hashName) { ArrayList() }.add(plan)
                }
            }

            val pendingRows = ArrayList<HiddenPhotoEntity>()
            val pendingIds = ArrayList<Long>()
            val flushMutex = Mutex()
            val movedSrcPaths = Collections.synchronizedList(ArrayList<String>())
            // 被合并掉的重复源文件 id：收尾时确认媒体库记录已清除，并从主相册表删除对应分析记录
            val mergedIds = Collections.synchronizedList(ArrayList<Long>())

            suspend fun flushPending(force: Boolean) {
                flushMutex.withLock {
                    val batchRows: List<HiddenPhotoEntity>
                    val batchIds: List<Long>
                    synchronized(pendingRows) {
                        if (pendingRows.isEmpty() || (!force && pendingRows.size < 40)) return
                        batchRows = ArrayList(pendingRows)
                        batchIds = ArrayList(pendingIds)
                        pendingRows.clear()
                        pendingIds.clear()
                    }
                    try {
                        dao.commitHidden(batchRows, batchIds)
                    } catch (e: Exception) {
                        android.util.Log.w("CangTu", "hide 分批落库失败: $e", e)
                    }
                }
            }

            suspend fun recordMoved(plan: HidePlan, actualRel: String, actualName: String) {
                val row = HiddenPhotoEntity(
                    hiddenPath = "$ROOT_PREFIX$actualRel/$actualName",
                    originalPath = "$ROOT_PREFIX${plan.originalRelPath}${plan.originalName}",
                    // 隐藏文件本身叫 <sha256>.<扩展名>，展示与恢复仍沿用原文件名
                    displayName = plan.originalName,
                    category = plan.category.key,
                    mediaId = plan.id,
                    size = plan.size,
                    dateModified = plan.dateModified,
                    hiddenAt = now,
                    obfuscated = plan.obfuscated,
                )
                rows += row
                var needFlush = false
                synchronized(pendingRows) {
                    pendingRows.add(row)
                    pendingIds.add(plan.id)
                    needFlush = pendingRows.size >= 40
                }
                if (needFlush) flushPending(false)
            }

            // 重复内容的源文件：直接移除（隐藏相册里已经有一份相同内容的文件）
            suspend fun deleteDuplicateRoot(plan: HidePlan): Boolean {
                val srcPath = srcPathOf(plan)
                val res = try {
                    RootHelper.run("rm -f ${shQuote(srcPath)} && echo __DELETED__")
                } catch (e: Exception) {
                    android.util.Log.w("CangTu", "hide root 删除重复源文件失败 id=${plan.id}: $e", e)
                    null
                }
                if (res != null && res.second.contains("__DELETED__")) {
                    movedSrcPaths += srcPath
                    mergedIds += plan.id
                    return true
                }
                return false
            }

            fun deleteDuplicateMediaStore(plan: HidePlan): Boolean = try {
                context.contentResolver.delete(plan.uri, null, null) > 0
            } catch (e: Exception) {
                android.util.Log.w("CangTu", "hide 删除重复源文件失败 id=${plan.id}: $e", e)
                false
            }

            // 第二步之二：按方式搬运文件并分批登记（同哈希分组内先尝试移入一份，其余作为重复合并）
            when (moveMode) {
                HideMoveMode.ROOT -> {
                    val dotRoot = "$ROOT_PREFIX$HIDDEN_ROOT_REL"
                    runCatching {
                        RootHelper.run(
                            "mkdir -p ${shQuote(dotRoot)}",
                            "touch ${shQuote("$dotRoot/.nomedia")}",
                        )
                    }
                    coroutineScope {
                        for ((hashName, group) in groups) {
                            launch {
                                semaphore.withPermit {
                                    var ownerDone = existingNames.contains(hashName)
                                    var existing = ownerDone
                                    for (plan in group) {
                                        try {
                                            if (ownerDone || existing) {
                                                if (deleteDuplicateRoot(plan)) mergedCount.incrementAndGet() else failedCount.incrementAndGet()
                                            } else {
                                                val srcPath = srcPathOf(plan)
                                                val dstDir = "$ROOT_PREFIX${plan.targetRelNoSlash}"
                                                val dstPath = "$dstDir/$hashName"
                                                val res = try {
                                                    RootHelper.run(
                                                        "mkdir -p ${shQuote(dstDir)}",
                                                        "if [ -e ${shQuote(dstPath)} ]; then echo __EXISTS__; elif mv ${shQuote(srcPath)} ${shQuote(dstPath)}; then echo __MOVED__; fi",
                                                    )
                                                } catch (e: Exception) {
                                                    android.util.Log.w("CangTu", "hide root mv 失败 id=${plan.id}: $e", e)
                                                    null
                                                }
                                                if (res != null && res.second.contains("__MOVED__")) {
                                                    movedSrcPaths += srcPath
                                                    recordMoved(plan, plan.targetRelNoSlash, hashName)
                                                    ownerDone = true
                                                    existingNames.add(hashName)
                                                } else if (res != null && res.second.contains("__EXISTS__")) {
                                                    // 目标已有同哈希文件（内容相同）：当前源文件按重复合并
                                                    existing = true
                                                    existingNames.add(hashName)
                                                    if (deleteDuplicateRoot(plan)) mergedCount.incrementAndGet() else failedCount.incrementAndGet()
                                                } else {
                                                    android.util.Log.w("CangTu", "hide root mv 未成功 id=${plan.id} src=$srcPath dst=$dstPath out=${res?.second}")
                                                    failedCount.incrementAndGet()
                                                }
                                            }
                                        } finally {
                                            onProgress(finished.incrementAndGet(), total)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    flushPending(true)
                }

                HideMoveMode.SHIZUKU -> {
                    // 只绑定一次 UserService，顺序搬运（单次调用只是 Binder rename，很快）
                    val movedList = ArrayList<Triple<HidePlan, String, String>>()
                    val processedCount = AtomicInteger(0)
                    val bound = ShizukuHelper.runWithMover(timeoutMs = 20_000) { mover ->
                        for ((hashName, group) in groups) {
                            var ownerDone = existingNames.contains(hashName)
                            var existing = ownerDone
                            for (plan in group) {
                                val srcPath = srcPathOf(plan)
                                try {
                                    if (ownerDone || existing) {
                                        if (mover.delete(srcPath)) {
                                            movedSrcPaths += srcPath
                                            mergedIds += plan.id
                                            mergedCount.incrementAndGet()
                                        } else {
                                            failedCount.incrementAndGet()
                                        }
                                    } else {
                                        val dstPath = "$ROOT_PREFIX${plan.targetRelNoSlash}/$hashName"
                                        val movedTo = try {
                                            mover.moveBack(srcPath, dstPath)
                                        } catch (_: Exception) {
                                            null
                                        }
                                        if (!movedTo.isNullOrEmpty()) {
                                            val rel = movedTo.removePrefix(ROOT_PREFIX).substringBeforeLast('/')
                                            val name = movedTo.substringAfterLast('/')
                                            movedSrcPaths += srcPath
                                            movedList += Triple(plan, rel, name)
                                            ownerDone = true
                                            existingNames.add(hashName)
                                        } else {
                                            failedCount.incrementAndGet()
                                        }
                                    }
                                } finally {
                                    processedCount.incrementAndGet()
                                    onProgress(finished.incrementAndGet(), total)
                                }
                            }
                        }
                        true
                    }
                    if (bound == true) {
                        for ((plan, rel, name) in movedList) {
                            recordMoved(plan, rel, name)
                        }
                    } else {
                        val remaining = groups.values.sumOf { it.size } - processedCount.get()
                        if (remaining > 0) {
                            failedCount.addAndGet(remaining)
                            finished.addAndGet(remaining)
                            onProgress(finished.get().coerceAtMost(total), total)
                        }
                    }
                    flushPending(true)
                }

                HideMoveMode.MEDIASTORE -> {
                    // 仅非 vivo 且没有 root/Shizuku 时使用：走 MediaStore update(RELATIVE_PATH + DISPLAY_NAME)
                    coroutineScope {
                        for ((hashName, group) in groups) {
                            launch {
                                semaphore.withPermit {
                                    var ownerDone = existingNames.contains(hashName)
                                    var existing = ownerDone
                                    for (plan in group) {
                                        try {
                                            if (ownerDone || existing) {
                                                if (deleteDuplicateMediaStore(plan)) {
                                                    mergedIds += plan.id
                                                    mergedCount.incrementAndGet()
                                                } else {
                                                    failedCount.incrementAndGet()
                                                }
                                            } else {
                                                var updateOk = false
                                                // 目标路径可能已有同名哈希文件（例如数据库中已无记录的历史隐藏文件，
                                                // 或系统把 .PrivateAlbum 改写成 _.PrivateAlbum 后的旧副本）。
                                                // MediaProvider 会报 files._data UNIQUE 冲突，此时换一个带序号的文件名重试。
                                                var targetName = hashName
                                                var suffix = 1
                                                while (true) {
                                                    try {
                                                        val cv = ContentValues().apply {
                                                            put(MediaStore.MediaColumns.RELATIVE_PATH, "${plan.targetRelNoSlash}/")
                                                            put(MediaStore.MediaColumns.DISPLAY_NAME, targetName)
                                                        }
                                                        updateOk = context.contentResolver.update(plan.uri, cv, null, null) > 0
                                                        break
                                                    } catch (e: SQLiteConstraintException) {
                                                        if (suffix > 50) {
                                                            android.util.Log.w("CangTu", "hide 目标重名过多 id=${plan.id} name=$targetName", e)
                                                            break
                                                        }
                                                        targetName = suffixedName(hashName, suffix)
                                                        suffix++
                                                        android.util.Log.i("CangTu", "hide 目标已存在，改用 $targetName")
                                                    } catch (e: Exception) {
                                                        android.util.Log.w("CangTu", "hide update 失败 id=${plan.id} -> ${plan.targetRelNoSlash}/$targetName", e)
                                                        val rowStillExists = try {
                                                            context.contentResolver.query(
                                                                plan.uri, arrayOf(MediaStore.MediaColumns._ID), null, null, null,
                                                            )?.use { it.moveToFirst() } ?: false
                                                        } catch (_: Exception) {
                                                            true
                                                        }
                                                        if (!rowStillExists) updateOk = true
                                                        break
                                                    }
                                                }
                                                if (updateOk) {
                                                    var actualRel = plan.targetRelNoSlash
                                                    var actualName = hashName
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
                                                    recordMoved(plan, actualRel, actualName)
                                                    ownerDone = true
                                                    existingNames.add(hashName)
                                                } else {
                                                    failedCount.incrementAndGet()
                                                }
                                            }
                                        } finally {
                                            onProgress(finished.incrementAndGet(), total)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    flushPending(true)
                }
                // SAF 只用于新流程 prepareHideCopy，旧 hide() 不会走到这里
                HideMoveMode.SAF -> {}
            }

            if (rows.isNotEmpty() || mergedIds.isNotEmpty()) {
                val rowList = rows.toList()
                val idList = rowList.map { it.mediaId } + mergedIds.toList()
                if (moveMode == HideMoveMode.MEDIASTORE) {
                    var finalRows = rowList
                    if (findStillIndexed(idList).isNotEmpty()) Thread.sleep(300)
                    val survivors = findStillIndexed(idList)
                    if (survivors.isNotEmpty()) {
                        finalRows = rowList.map { r ->
                            survivors[r.mediaId]?.let { (rel, name) ->
                                r.copy(hiddenPath = "$ROOT_PREFIX$rel$name")
                            } ?: r
                        }
                        val actualRootDirs = survivors.values
                            .map { (rel, _) -> ROOT_PREFIX + rel.split('/').filter { it.isNotEmpty() }.take(2).joinToString("/") }
                            .toSet()
                        // 仅当还能写 .nomedia 时顺手补上；没有 root/Shizuku/SAF 时文件已在 .PrivateAlbum 隐藏目录下，
                        // 不再在移动完成后再弹窗要求用户授权（这只会让用户以为隐藏没成功）
                        if (ensureNomediaInAny(actualRootDirs)) {
                            survivors.values.map { (rel, name) -> "$ROOT_PREFIX$rel$name" }
                                .chunked(400).forEach { scanFilesAndWait(it, 15_000) }
                        }
                        finalRows.filter { r -> survivors[r.mediaId] != null }
                            .chunked(500).forEach { dao.upsertHidden(it) }
                    }
                } else {
                    // 文件已通过 root/Shizuku 直接移走：扫描原路径让媒体库删掉旧记录
                    movedSrcPaths.toList().chunked(400).forEach { scanFilesAndWait(it, 15_000) }
                    val stale = findStillIndexed(idList)
                    if (stale.isNotEmpty()) {
                        android.util.Log.i("CangTu", "hide: 扫描后仍有 ${stale.size} 条原记录，尝试直接删除")
                        for (id in stale.keys) {
                            val uri = mediaUriOf(id)
                            runCatching { context.contentResolver.delete(uri, null, null) }
                        }
                        val remain = findStillIndexed(idList)
                        if (remain.isNotEmpty()) {
                            android.util.Log.w("CangTu", "hide: 仍有 ${remain.size} 条媒体库记录未清除")
                        }
                    }
                }
            }
            failed = failedCount.get()
            // 被合并掉的重复照片源文件已移除，同步从主相册表删掉分析记录，首页列表才会立刻消失
            val mergedIdList = mergedIds.toList()
            if (mergedIdList.isNotEmpty()) mergedIdList.chunked(500).forEach { dao.deleteByIds(it) }
        }
        val fileRows = rows.size
        val merged = mergedCount.get()
        val moved = fileRows + merged
        if (fileRows > 0) markDirsReady()
        val mergedNote = if (merged > 0) "（其中 $merged 张与已有照片相同，已合并）" else ""
        val message = when {
            moved == 0 -> "隐藏失败：$failed 张照片无法移动"
            failed > 0 -> "已隐藏 $moved 张$mergedNote，$failed 张失败"
            fileRows == 0 -> "已合并 $merged 张与隐私相册中相同的照片"
            merged > 0 -> "已隐藏 $moved 张$mergedNote"
            else -> "已隐藏 $moved 张到隐私相册"
        }
        if (rows.isNotEmpty()) try { writeHiddenManifest() } catch (_: Exception) { }
        return OpResult(moved, failed, message)
    }

    // ---------------- 隐藏（先复制到隐私相册，再由系统移入回收站） ----------------

    /** 分块用 `_ID IN (...)` 批量查询图片/视频元数据，写入 [out]（key 为照片表 mediaId：图片正数、视频负数） */
    private fun queryHideMetaBatch(
        collectionUri: Uri,
        absIds: List<Long>,
        negative: Boolean,
        out: MutableMap<Long, HideMeta>,
    ) {
        if (absIds.isEmpty()) return
        val placeholders = absIds.joinToString(",") { "?" }
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.RELATIVE_PATH,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.MIME_TYPE,
            "width",
            "height",
        )
        try {
            context.contentResolver.query(
                collectionUri,
                projection,
                "${MediaStore.MediaColumns._ID} IN ($placeholders)",
                absIds.map { it.toString() }.toTypedArray(),
                null,
            )?.use { c ->
                while (c.moveToNext()) {
                    val rawId = c.getLong(0)
                    val id = if (negative) -rawId else rawId
                    val name = c.getString(2) ?: ""
                    if (name.isEmpty()) continue
                    out[id] = HideMeta(
                        relPath = c.getString(1) ?: "",
                        name = name,
                        size = c.getLong(3),
                        dateModified = c.getLong(4) * 1000L,
                        mime = c.getString(5) ?: "",
                        width = c.getInt(6),
                        height = c.getInt(7),
                    )
                }
            }
        } catch (e: Exception) {
            android.util.Log.w("CangTu", "prepareHideCopy 批量查询原信息失败 size=${absIds.size}: $e")
        }
    }

    /** 是否具备「先复制再走系统回收站」的隐藏能力：有 root / Shizuku / 已授权 Pictures 目录 */
    fun canCopyThenTrash(): Boolean =
        RootHelper.peek() == true || ShizukuHelper.canUse() || hasSafTree()

    /**
     * 隐藏第一步：只把选中的照片**复制**进隐私相册（不删除原图），完成后由调用方请求系统
     * 「移入回收站」确认。直接移动会被小米等系统的云相册误判为"本地没同步下来"而重新拉回，
     * 走系统回收站则是一次正常删除，云同步会跟着删。
     */
    suspend fun prepareHideCopy(
        ids: List<Long>,
        skippedInvalid: Int = 0,
        knownHashes: Map<Long, CloudBackupManager.LocalFileHash> = emptyMap(),
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): HidePrepareResult {
        if (ids.isEmpty()) return HidePrepareResult(null, "没有选中照片")
        val hasRoot = RootHelper.peek() == true
        val hasShizuku = !hasRoot && ShizukuHelper.canUse()
        val mode = when {
            hasRoot -> HideMoveMode.ROOT
            hasShizuku -> HideMoveMode.SHIZUKU
            hasSafTree() -> HideMoveMode.SAF
            else -> return HidePrepareResult(null, "隐藏需要 root、Shizuku 或先授权 Pictures 目录")
        }
        android.util.Log.i("CangTu", "prepareHideCopy 开始：${ids.size} 张，方式=$mode")
        return withContext(Dispatchers.IO) {
            val tStart = android.os.SystemClock.elapsedRealtime()
            val photoMap = dao.getAll().associateBy { it.mediaId }
            val tDb = android.os.SystemClock.elapsedRealtime()
            // 隐私相册里已占用的文件名：以隐藏目录里**实际存在**的文件为准（root/SAF 扫描）。
            // 不能直接用数据库记录兜底：恢复中断等情况会留下“记录在、隐藏文件不在”的幽灵记录，
            // 那样会把本来没副本的照片误判为“已存在”而直接合并，导致原图交给回收站后没有隐藏副本。
            val takenNames = HashMap<String, MutableSet<String>>()
            val tHiddenRows = android.os.SystemClock.elapsedRealtime()
            collectExistingHiddenNames(takenNames)
            val tScanHidden = android.os.SystemClock.elapsedRealtime()
            android.util.Log.i(
                "CangTu",
                "hideT prepareHideCopy 数据库=${tDb - tStart}ms（${photoMap.size} 张），读隐藏记录=${tHiddenRows - tDb}ms，扫描隐藏目录=${tScanHidden - tHiddenRows}ms",
            )
            val existingNames: MutableSet<String> = Collections.synchronizedSet(HashSet())
            takenNames.values.forEach { existingNames.addAll(it) }

            val now = System.currentTimeMillis()
            var failed = skippedInvalid
            val plans = ArrayList<HidePlan>(ids.size)
            // 第一步：分块批量查原信息（MediaStore IN 查询，一次几百张，避免逐张跨进程查询）
            val metaById = HashMap<Long, HideMeta>(ids.size)
            for (chunk in ids.chunked(400)) {
                val imageIds = chunk.filter { it >= 0 }
                val videoIds = chunk.filter { it < 0 }.map { -it }
                if (imageIds.isNotEmpty()) {
                    queryHideMetaBatch(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, imageIds, negative = false, out = metaById)
                }
                if (videoIds.isNotEmpty()) {
                    queryHideMetaBatch(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, videoIds, negative = true, out = metaById)
                }
            }
            for (id in ids) {
                val meta = metaById[id]
                if (meta == null || meta.name.isEmpty()) {
                    android.util.Log.w("CangTu", "prepareHideCopy 原信息为空 id=$id")
                    failed++
                    continue
                }
                val uri = mediaUriOf(id)
                val photo = photoMap[id]
                val category = if (id < 0) {
                    PhotoCategory.VIDEO
                } else {
                    photo?.effectiveCategory ?: PhotoCategory.OTHER
                }
                val targetRelNoSlash = "$HIDDEN_ROOT_REL/${category.label}"
                val obfuscated = id >= 0 && photo?.obfuscated == true
                val plan = HidePlan(
                    id, uri, meta.relPath, meta.name, meta.size, meta.dateModified,
                    category, targetRelNoSlash, meta.mime, obfuscated,
                )
                // 已扫描入库且文件签名一致时，直接复用库里缓存的内容 SHA-256；
                // 未入库（还没被藏图扫描分析）的照片用「相册瘦身」扫描时刚算出的哈希（大小一致才信任）
                val dbSha = if (id >= 0 && photo != null) {
                    photo.sha256?.takeIf {
                        photo.signature == "${meta.dateModified}:${meta.size}:${meta.width}x${meta.height}" &&
                            it.length == 64 && it.all { c -> c in '0'..'9' || c in 'a'..'f' }
                    }
                } else {
                    null
                }
                val knownSha = if (id >= 0) {
                    knownHashes[id]?.takeIf {
                        it.size == meta.size && it.sha256.length == 64 && it.sha256.all { c -> c in '0'..'9' || c in 'a'..'f' }
                    }?.sha256
                } else {
                    null
                }
                val cachedSha = dbSha ?: knownSha
                if (cachedSha != null) {
                    plan.sha256 = cachedSha
                    plan.hashName = HashName.fileName(cachedSha, HashName.extFromName(meta.name) ?: HashName.extFromMime(meta.mime))
                }
                plans += plan
            }

            val total = plans.size
            val failedCount = AtomicInteger(failed)
            val finished = AtomicInteger(0)
            val semaphore = Semaphore(6)
            val tMeta = android.os.SystemClock.elapsedRealtime()
            android.util.Log.i("CangTu", "hideT prepareHideCopy 元数据查询：${plans.size} 张（失败 $failed）用时 ${tMeta - tStart}ms（本阶段 ${tMeta - tScanHidden}ms）")

            fun srcPathOf(plan: HidePlan): String = "$ROOT_PREFIX${plan.originalRelPath}${plan.originalName}"

            // 先给还没有缓存哈希的照片并发计算内容 SHA-256（隐藏副本按 <sha256>.<扩展名> 命名）；
            // 已扫描入库且签名一致的照片直接复用 photos.sha256，相册瘦身命中但未入库的照片复用扫描时算出的哈希。
            // 预览图生成延后到下面「复制到隐私相册」阶段，每成功复制一张再生成一张，进度也逐张推进。
            val reusedHashCount = plans.count { it.sha256 != null }
            android.util.Log.i("CangTu", "prepareHideCopy 元数据就绪：${plans.size} 张，复用已有哈希 $reusedHashCount 张，需当场计算 ${plans.size - reusedHashCount} 张")
            if (total > 0) {
                coroutineScope {
                    for (plan in plans) {
                        if (plan.sha256 != null) continue
                        launch {
                            semaphore.withPermit {
                                val h = runCatching {
                                    HashName.hashMedia(context, plan.uri, srcPathOf(plan), plan.originalName, plan.mime)
                                }.getOrNull()
                                if (h != null) {
                                    plan.sha256 = h.sha256
                                    plan.hashName = HashName.fileName(h.sha256, h.ext)
                                }
                            }
                        }
                    }
                }
            }
            val tHash = android.os.SystemClock.elapsedRealtime()
            android.util.Log.i(
                "CangTu",
                "hideT prepareHideCopy 哈希补算：需算 ${plans.size - reusedHashCount} 张，用时 ${tHash - tMeta}ms（累计 ${tHash - tStart}ms）",
            )
            val previewIds = Collections.synchronizedList(ArrayList<Long>())

            // 按哈希文件名分组：同一内容只保留一份隐藏文件（已存在的或本批第一张复制成功的），其余原图按重复合并
            val groups = LinkedHashMap<String, MutableList<HidePlan>>()
            for (plan in plans) {
                val hashName = plan.hashName
                if (plan.sha256 == null || hashName == null) {
                    failedCount.incrementAndGet()
                    finished.incrementAndGet()
                    android.util.Log.w("CangTu", "prepareHideCopy 计算哈希失败 id=${plan.id} name=${plan.originalName}")
                } else {
                    groups.getOrPut(hashName) { ArrayList() }.add(plan)
                }
            }
            // 预览图/哈希准备完成、即将开始复制，这时才切到确定进度，避免准备阶段长时间卡在 0%
            android.util.Log.i("CangTu", "hideT prepareHideCopy 进入复制阶段（${groups.size} 组 / $total 张），准备阶段累计 ${android.os.SystemClock.elapsedRealtime() - tStart}ms")
            onProgress(finished.get(), total)

            val rows = Collections.synchronizedList(ArrayList<HiddenPhotoEntity>())
            val trashIds = Collections.synchronizedList(ArrayList<Long>())
            val copiedPaths = Collections.synchronizedList(ArrayList<String>())
            val copiedSafUris = Collections.synchronizedList(ArrayList<Uri>())
            val mergedCount = AtomicInteger(0)

            fun hiddenRowOf(plan: HidePlan, actualRel: String, actualName: String) = HiddenPhotoEntity(
                hiddenPath = "$ROOT_PREFIX$actualRel/$actualName",
                originalPath = "$ROOT_PREFIX${plan.originalRelPath}${plan.originalName}",
                // 隐藏文件本身叫 <sha256>.<扩展名>，展示与恢复仍沿用原文件名
                displayName = plan.originalName,
                category = plan.category.key,
                mediaId = plan.id,
                size = plan.size,
                dateModified = plan.dateModified,
                hiddenAt = now,
                obfuscated = plan.obfuscated,
            )

            when (mode) {
                HideMoveMode.ROOT -> {
                    val dotRoot = "$ROOT_PREFIX$HIDDEN_ROOT_REL"
                    runCatching {
                        RootHelper.run(
                            "mkdir -p ${shQuote(dotRoot)}",
                            "touch ${shQuote("$dotRoot/.nomedia")}",
                        )
                    }
                    val groupList = groups.entries.toList()
                    val nextGroup = AtomicInteger(0)
                    val rootWorkers = minOf(HIDE_ROOT_CONCURRENCY, groupList.size).coerceAtLeast(1)
                    val fallbackCount = AtomicInteger(0)
                    android.util.Log.i("CangTu", "hideT prepareHideCopy root 并行复制：${groupList.size} 组，worker=$rootWorkers")
                    coroutineScope {
                        repeat(rootWorkers) {
                            launch(Dispatchers.IO) {
                                // 每个 worker 用独立 root shell 才真正并行；拿不到独立 shell 时退回主 shell
                                val shell = RootHelper.newRootShell()
                                try {
                                    while (true) {
                                        val groupIdx = nextGroup.getAndIncrement()
                                        if (groupIdx >= groupList.size) break
                                        val (hashName, group) = groupList[groupIdx]
                                        var ownerDone = existingNames.contains(hashName)
                                        var existing = ownerDone
                                        for (plan in group) {
                                            try {
                                                if (ownerDone || existing) {
                                                    // 同内容隐藏文件已存在：不复制，原图直接交给回收站（合并）
                                                    mergedCount.incrementAndGet()
                                                    trashIds.add(plan.id)
                                                } else {
                                                    val srcPath = srcPathOf(plan)
                                                    val dstDir = "$ROOT_PREFIX${plan.targetRelNoSlash}"
                                                    val dstPath = "$dstDir/$hashName"
                                                    val res = try {
                                                        val cmd = "if [ -e ${shQuote(dstPath)} ]; then echo __EXISTS__; " +
                                                            "elif mkdir -p ${shQuote(dstDir)} && cp ${shQuote(srcPath)} ${shQuote(dstPath)} && chmod 644 ${shQuote(dstPath)}; then echo __COPIED__; fi"
                                                        if (shell != null) {
                                                            RootHelper.runOn(shell, cmd)
                                                        } else {
                                                            fallbackCount.incrementAndGet()
                                                            RootHelper.run(cmd)
                                                        }
                                                    } catch (e: Exception) {
                                                        android.util.Log.w("CangTu", "prepareHideCopy root cp 失败 id=${plan.id}: $e", e)
                                                        null
                                                    }
                                                    val out = res?.second.orEmpty()
                                                    when {
                                                        out.contains("__COPIED__") -> {
                                                            // 仅复制文件；预览图等进入隐私相册时后台补生成
                                                            rows += hiddenRowOf(plan, plan.targetRelNoSlash, hashName)
                                                            copiedPaths += dstPath
                                                            trashIds += plan.id
                                                            ownerDone = true
                                                            existingNames.add(hashName)
                                                        }
                                                        out.contains("__EXISTS__") -> {
                                                            // 目标已有同哈希文件（内容相同）：原图按重复合并
                                                            existing = true
                                                            existingNames.add(hashName)
                                                            mergedCount.incrementAndGet()
                                                            trashIds += plan.id
                                                        }
                                                        else -> {
                                                            android.util.Log.w("CangTu", "prepareHideCopy root cp 未成功 id=${plan.id} src=$srcPath dst=$dstPath out=$out")
                                                            failedCount.incrementAndGet()
                                                        }
                                                    }
                                                }
                                            } finally {
                                                onProgress(finished.incrementAndGet(), total)
                                            }
                                        }
                                    }
                                } finally {
                                    shell?.let { runCatching { it.close() } }
                                }
                            }
                        }
                    }
                    if (fallbackCount.get() > 0) {
                        android.util.Log.w("CangTu", "hideT 独立 root shell 不可用，退回主 shell 的次数：${fallbackCount.get()}")
                    }
                }

                HideMoveMode.SHIZUKU -> {
                    // 只绑定一次 UserService，顺序复制（特权进程里读原文件、写隐藏目录）
                    val processedCount = AtomicInteger(0)
                    val bound = ShizukuHelper.runWithMover(timeoutMs = 20_000) { mover ->
                        for ((hashName, group) in groups) {
                            var ownerDone = existingNames.contains(hashName)
                            var existing = ownerDone
                            for (plan in group) {
                                val dstDir = "$ROOT_PREFIX${plan.targetRelNoSlash}"
                                val dstPath = "$dstDir/$hashName"
                                try {
                                    // Shizuku 模式无法预先扫描隐藏目录，用 mover.exists 确认目标文件真实存在后才合并
                                    if ((ownerDone || existing) && mover.exists(dstPath)) {
                                        mergedCount.incrementAndGet()
                                        trashIds += plan.id
                                    } else {
                                        val copied = try {
                                            mover.copy(srcPathOf(plan), dstPath)
                                        } catch (_: Exception) {
                                            false
                                        }
                                        if (copied) {
                                            rows += hiddenRowOf(plan, plan.targetRelNoSlash, hashName)
                                            copiedPaths += dstPath
                                            trashIds += plan.id
                                            ownerDone = true
                                            existing = false
                                            existingNames.add(hashName)
                                        } else {
                                            failedCount.incrementAndGet()
                                        }
                                    }
                                } finally {
                                    processedCount.incrementAndGet()
                                    onProgress(finished.incrementAndGet(), total)
                                }
                            }
                        }
                        true
                    }
                    if (bound != true) {
                        val remaining = groups.values.sumOf { it.size } - processedCount.get()
                        if (remaining > 0) {
                            failedCount.addAndGet(remaining)
                            finished.addAndGet(remaining)
                            onProgress(finished.get().coerceAtMost(total), total)
                        }
                    }
                }

                HideMoveMode.SAF -> {
                    // 没有 root/Shizuku 但已授权 Pictures 目录：通过 SAF 在隐藏目录创建文件并写入原图内容
                    for ((hashName, group) in groups) {
                        var ownerDone = existingNames.contains(hashName)
                        var existing = ownerDone
                        for (plan in group) {
                            try {
                                if (ownerDone || existing) {
                                    mergedCount.incrementAndGet()
                                    trashIds += plan.id
                                } else {
                                    val written = copyViaSaf(plan.uri, plan.targetRelNoSlash, hashName)
                                    if (written != null) {
                                        val (actualRel, actualName, docUri) = written
                                        rows += hiddenRowOf(plan, actualRel, actualName)
                                        copiedPaths += "$ROOT_PREFIX$actualRel/$actualName"
                                        copiedSafUris += docUri
                                        trashIds += plan.id
                                        ownerDone = true
                                        existingNames.add(hashName)
                                    } else {
                                        failedCount.incrementAndGet()
                                    }
                                }
                            } finally {
                                onProgress(finished.incrementAndGet(), total)
                            }
                        }
                    }
                }

                else -> {}
            }

            val tCopy = android.os.SystemClock.elapsedRealtime()
            android.util.Log.i(
                "CangTu",
                "hideT prepareHideCopy 复制阶段完成：方式=$mode，用时 ${tCopy - tHash}ms（累计 ${tCopy - tStart}ms），" +
                    "rows=${rows.size} merged=${mergedCount.get()} failed=${failedCount.get()}",
            )
            // 补 .nomedia（root/Shizuku/SAF 任一可用即可），失败不阻塞隐藏
            if (rows.isNotEmpty()) {
                val roots = rows.map { it.hiddenPath.substringBeforeLast('/').substringBeforeLast('/') }.toSet()
                runCatching { ensureNomediaInAny(roots) }
            }
            android.util.Log.i(
                "CangTu",
                "hideT prepareHideCopy 全部完成：总用时 ${android.os.SystemClock.elapsedRealtime() - tStart}ms（补 .nomedia ${android.os.SystemClock.elapsedRealtime() - tCopy}ms）",
            )

            val failedTotal = failedCount.get()
            val pending = PendingHideCopy(
                mode = mode,
                rows = rows.toList(),
                copiedPaths = copiedPaths.toList(),
                copiedSafUris = copiedSafUris.toList(),
                previewIds = previewIds,
                trashIds = trashIds.toList(),
                merged = mergedCount.get(),
                failed = failedTotal,
                skippedInvalid = skippedInvalid,
            )
            HidePrepareResult(
                pending = pending,
                error = if (pending.trashIds.isEmpty()) "隐藏失败：$failedTotal 张照片无法复制到隐私相册" else null,
            )
        }
    }

    /** 隐藏第二步（系统确认把原图移入回收站后）：写入隐私相册记录并从首页照片表删除这些记录 */
    suspend fun approveHideCopy(pending: PendingHideCopy): OpResult = withContext(Dispatchers.IO) {
        try {
            dao.commitHidden(pending.rows, pending.trashIds)
        } catch (e: Exception) {
            android.util.Log.w("CangTu", "approveHideCopy 落库失败: $e", e)
            return@withContext OpResult(0, pending.trashIds.size, "隐藏失败：写入隐私相册记录失败（原图已移入系统回收站）")
        }
        if (pending.rows.isNotEmpty()) {
            markDirsReady()
            try { writeHiddenManifest() } catch (_: Exception) { }
        }
        val moved = pending.rows.size + pending.merged
        val failed = pending.failed
        val mergedNote = if (pending.merged > 0) "（其中 ${pending.merged} 张与已有照片相同，已合并）" else ""
        val message = when {
            moved == 0 -> "隐藏失败：$failed 张照片无法复制到隐私相册"
            failed > 0 -> "已隐藏 $moved 张$mergedNote，$failed 张失败"
            pending.rows.isEmpty() -> "已合并 $moved 张与隐私相册中相同的照片"
            pending.merged > 0 -> "已隐藏 $moved 张$mergedNote"
            else -> "已隐藏 $moved 张到隐私相册（原图已移入系统回收站）"
        }
        OpResult(moved, failed, message)
    }

    /** 隐藏取消/失败回滚：删除本次复制进隐私相册的文件和预览图（原图未动） */
    suspend fun discardHideCopy(pending: PendingHideCopy) = withContext(Dispatchers.IO) {
        when (pending.mode) {
            HideMoveMode.ROOT -> {
                pending.copiedPaths.chunked(100).forEach { chunk ->
                    runCatching { RootHelper.run("rm -f " + chunk.joinToString(" ") { shQuote(it) }) }
                }
            }
            HideMoveMode.SHIZUKU -> {
                if (pending.copiedPaths.isNotEmpty()) {
                    runCatching {
                        ShizukuHelper.runWithMover(timeoutMs = 20_000) { mover ->
                            pending.copiedPaths.forEach { mover.delete(it) }
                            true
                        }
                    }
                }
            }
            HideMoveMode.SAF -> {
                pending.copiedSafUris.forEach { uri ->
                    runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }
                }
            }
            else -> {}
        }
        pending.previewIds.forEach { id -> runCatching { previewFile(id).delete() } }
    }

    /** 通过已授权的 Pictures 目录（SAF）复制原图为隐藏文件；返回 (相对目录, 实际文件名, 文档 URI) */
    private fun copyViaSaf(uri: Uri, dirRel: String, hashName: String): Triple<String, String, Uri>? {
        val tree = savedTreeUri() ?: return null
        val resolver = context.contentResolver
        val ext = HashName.extFromName(hashName) ?: "jpg"
        val mime = MIME_BY_EXT[ext] ?: "image/*"
        val created: Uri = try {
            synchronized(safWriteLock) {
                val dirUri = safEnsureDir(tree, dirRel) ?: return null
                if (hashName in safChildNames(tree, dirRel)) return null
                DocumentsContract.createDocument(resolver, dirUri, mime, hashName)
            }
        } catch (e: Exception) {
            android.util.Log.w("CangTu", "copyViaSaf 创建隐藏文件失败：$dirRel/$hashName", e)
            null
        } ?: return null
        val copied = try {
            val ins = resolver.openInputStream(uri) ?: throw IllegalStateException("无法读取原图")
            ins.use { input ->
                resolver.openOutputStream(created, "w")?.use { out -> input.copyTo(out) }
                    ?: throw IllegalStateException("无法写入隐藏文件")
            }
            true
        } catch (e: Exception) {
            android.util.Log.w("CangTu", "copyViaSaf 写入隐藏文件失败：$dirRel/$hashName", e)
            false
        }
        if (!copied) {
            runCatching { DocumentsContract.deleteDocument(resolver, created) }
            return null
        }
        val docId = runCatching { DocumentsContract.getDocumentId(created) }.getOrNull()
        val actualPath = docId?.removePrefix("primary:")?.takeIf { it.isNotEmpty() && !it.startsWith("raw:") }
            ?: "$dirRel/$hashName"
        val actualRel = actualPath.substringBeforeLast('/', dirRel)
        val actualName = actualPath.substringAfterLast('/')
        return Triple(actualRel, actualName, created)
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

    /** 把隐藏目录里实际存在的文件名并入占用表（root / SAF 可列目录时），避免移动目标重名冲突 */
    private suspend fun collectExistingHiddenNames(taken: HashMap<String, MutableSet<String>>) {
        val cats = PhotoCategory.entries
        if (RootHelper.peek() == true) {
            for (c in cats) {
                val key = "$HIDDEN_ROOT_REL/${c.label}"
                val set = taken.getOrPut(key) { HashSet() }
                val dirs = listOf("$ROOT_PREFIX$key", "$ROOT_PREFIX/Pictures/_.PrivateAlbum/${c.label}")
                val cmds = dirs.map { d -> "if [ -d ${shQuote(d)} ]; then ls -1A ${shQuote(d)} 2>/dev/null; fi" }
                val r = RootHelper.run(*cmds.toTypedArray()) ?: continue
                r.second.lineSequence()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() && it != ".nomedia" }
                    .forEach { set += it }
            }
        }
        val tree = savedTreeUri()
        if (tree != null) {
            for (c in cats) {
                val key = "$HIDDEN_ROOT_REL/${c.label}"
                val set = taken.getOrPut(key) { HashSet() }
                for (rel in listOf(key, "Pictures/_.PrivateAlbum/${c.label}")) {
                    try {
                        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, "primary:$rel")
                        context.contentResolver.query(
                            childrenUri,
                            arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                            null, null, null,
                        )?.use { cur ->
                            val col = cur.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                            while (cur.moveToNext()) {
                                if (col >= 0) cur.getString(col)?.takeIf { it.isNotEmpty() }?.let { set += it }
                            }
                        }
                    } catch (_: Exception) {
                    }
                }
            }
        }
    }

    // ---------------- 首次使用：隐藏目录初始化 ----------------

    private fun hiddenCategoryDirs(): List<String> =
        PhotoCategory.entries.map { "$ROOT_PREFIX$HIDDEN_ROOT_REL/${it.label}" }

    private fun markDirsReady() {
        prefs().edit().putBoolean(KEY_DIRS_READY, true).apply()
    }

    fun hiddenDirsReady(): Boolean = prefs().getBoolean(KEY_DIRS_READY, false)

    /**
     * 用 root 或 Shizuku 预创建隐藏目录：同时建 "." 和 "_." 两种根目录并写入 .nomedia。
     * 没有 root/Shizuku 时返回 false（need root 或 Shizuku）。
     */
    suspend fun prepareHiddenDirs(): Boolean = withContext(Dispatchers.IO) {
        val dotRoot = "$ROOT_PREFIX$HIDDEN_ROOT_REL"
        val underRoot = "$ROOT_PREFIX/Pictures/_.PrivateAlbum"
        val dirs = hiddenCategoryDirs()
        if (RootHelper.peek() == true) {
            val cmds = ArrayList<String>()
            dirs.forEach { cmds += "mkdir -p ${shQuote(it)}" }
            cmds += "mkdir -p ${shQuote(dotRoot)} ${shQuote(underRoot)}"
            cmds += "touch ${shQuote("$dotRoot/.nomedia")} ${shQuote("$underRoot/.nomedia")}"
            val r = RootHelper.run(*cmds.toTypedArray())
            if (r != null && r.first) return@withContext true
        }
        if (ShizukuHelper.canUse()) {
            val ok = ShizukuHelper.runWithMover { mover ->
                dirs.all { mover.mkdirs(it) } &&
                    mover.mkdirs(underRoot) &&
                    mover.touch("$dotRoot/.nomedia") &&
                    mover.touch("$underRoot/.nomedia")
            }
            if (ok == true) return@withContext true
        }
        false
    }

    /** 隐藏目录是否已就绪：已就绪直接用；未就绪先尝试 root/Shizuku 自动创建（recheck=true 时重新探测 root） */
    suspend fun ensureHiddenDirsReady(recheck: Boolean = false): Boolean {
        if (hiddenDirsReady()) return true
        if (recheck) RootHelper.probeFresh()
        if (prepareHiddenDirs()) {
            markDirsReady()
            return true
        }
        return false
    }

    // ---------------- 卸载重装后的隐藏照片恢复 + 元数据清单 ----------------

    /**
     * 扫描隐藏目录（Pictures/.PrivateAlbum 与历史 Pictures/_.PrivateAlbum），把数据库里没有记录的
     * 隐藏文件重新登记回隐私相册。用于 App 被卸载重装（数据库/预览图丢失，但隐藏原文件还在）的场景。
     * 若目录里有 .cangtu_manifest.json，则按清单还原原文件名、原路径、分类、隐藏时间等信息；
     * 没有清单时按哈希文件名和所在分类目录恢复，恢复位置回退到 Pictures/。
     *
     * @return 本次找回并写入数据库的隐藏照片数量
     */
    suspend fun recoverMissingHiddenPhotos(): Int = withContext(Dispatchers.IO) {
        manifestLock.withLock {
            val tree = savedTreeUri() ?: return@withLock 0
            val existing = dao.getHidden() + dao.getHiddenTrash()
            val existingKeys = existing.mapTo(HashSet()) { canonicalHiddenKey(it.hiddenPath) }
            val manifest = readHiddenManifests(tree)
            val scanned = scanHiddenFilesViaSaf(tree)
            val recovered = ArrayList<HiddenPhotoEntity>()
            var minId = existing.minOfOrNull { it.mediaId } ?: 0L
            var nextId = if (minId < 0) minId - 1 else -1L
            val now = System.currentTimeMillis()
            for (f in scanned) {
                val key = canonicalHiddenKey(f.hiddenPath)
                if (key in existingKeys) continue
                val meta = manifest[key]
                val displayName = meta?.optString("displayName")?.takeIf { it.isNotBlank() } ?: f.name
                val originalPath = meta?.optString("originalPath")?.takeIf { it.startsWith(ROOT_PREFIX) }
                    ?: "$ROOT_PREFIX" + "Pictures/$displayName"
                val metaCategory = meta?.optString("category").orEmpty()
                val category = PhotoCategory.entries.firstOrNull { it.key == metaCategory || it.label == metaCategory }?.key
                    ?: f.categoryKey
                val size = meta?.optLong("size", 0L)?.takeIf { it > 0L } ?: f.size
                val dateModified = meta?.optLong("dateModified", 0L)?.takeIf { it > 0L }
                    ?: f.lastModified.takeIf { it > 0L } ?: now
                val hiddenAt = meta?.optLong("hiddenAt", 0L)?.takeIf { it > 0L }
                    ?: f.lastModified.takeIf { it > 0L } ?: now
                val source = meta?.optInt("source", HiddenPhotoEntity.SOURCE_LOCAL)
                    ?.takeIf { it == HiddenPhotoEntity.SOURCE_CLOUD } ?: HiddenPhotoEntity.SOURCE_LOCAL
                val trashedAt = meta?.optLong("trashedAt", 0L)?.coerceAtLeast(0L) ?: 0L
                recovered += HiddenPhotoEntity(
                    hiddenPath = f.hiddenPath,
                    originalPath = originalPath,
                    displayName = displayName,
                    category = category,
                    mediaId = nextId--,
                    size = size,
                    dateModified = dateModified,
                    hiddenAt = hiddenAt,
                    source = source,
                    trashedAt = trashedAt,
                    obfuscated = meta?.optBoolean("obfuscated", false) == true,
                )
            }
            if (recovered.isNotEmpty()) {
                recovered.chunked(500).forEach { dao.upsertHidden(it) }
                android.util.Log.i("CangTu", "从隐藏目录找回 ${recovered.size} 张数据库缺失的隐藏照片")
            }
            writeHiddenManifestLocked(tree)
            recovered.size
        }
    }

    /** 把当前隐私相册数据库记录（含 App 内回收站）写入隐藏目录下的元数据清单，供卸载重装后还原信息 */
    suspend fun writeHiddenManifest() = withContext(Dispatchers.IO) {
        manifestLock.withLock {
            val tree = savedTreeUri() ?: return@withLock
            writeHiddenManifestLocked(tree)
        }
    }

    private suspend fun writeHiddenManifestLocked(tree: Uri) {
        val all = dao.getHidden() + dao.getHiddenTrash()
        val arr = JSONArray()
        for (e in all) {
            arr.put(
                JSONObject().apply {
                    put("hiddenPath", e.hiddenPath)
                    put("originalPath", e.originalPath)
                    put("displayName", e.displayName)
                    put("category", e.category)
                    put("size", e.size)
                    put("dateModified", e.dateModified)
                    put("hiddenAt", e.hiddenAt)
                    put("source", e.source)
                    put("trashedAt", e.trashedAt)
                    put("obfuscated", e.obfuscated)
                },
            )
        }
        val text = JSONObject().apply {
            put("version", 1)
            put("entries", arr)
        }.toString()
        val current = readManifestText(tree, HIDDEN_ROOT_REL)
        if (current == text) return
        var ok = writeManifestText(tree, HIDDEN_ROOT_REL, text)
        if (!ok) {
            // 某些历史设备只有 _.PrivateAlbum 目录，兜底写进旧目录
            ok = writeManifestText(tree, LEGACY_HIDDEN_ROOT_REL, text)
        }
        if (!ok) android.util.Log.w("CangTu", "写入隐藏照片元数据清单失败")
    }

    private fun readHiddenManifests(tree: Uri): Map<String, JSONObject> {
        val map = HashMap<String, JSONObject>()
        for (rootRel in listOf(HIDDEN_ROOT_REL, LEGACY_HIDDEN_ROOT_REL)) {
            val text = readManifestText(tree, rootRel) ?: continue
            try {
                val entries = JSONObject(text).optJSONArray("entries") ?: continue
                for (i in 0 until entries.length()) {
                    val o = entries.optJSONObject(i) ?: continue
                    val hp = o.optString("hiddenPath")
                    if (hp.isNotEmpty()) map.putIfAbsent(canonicalHiddenKey(hp), o)
                }
            } catch (e: Exception) {
                android.util.Log.w("CangTu", "解析隐藏照片元数据清单失败: $rootRel", e)
            }
        }
        return map
    }

    private fun readManifestText(tree: Uri, rootRel: String): String? {
        val uri = try {
            DocumentsContract.buildDocumentUriUsingTree(tree, "primary:$rootRel/$MANIFEST_NAME")
        } catch (_: Exception) {
            return null
        }
        return try {
            context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
        } catch (_: Exception) {
            null
        }
    }

    private fun writeManifestText(tree: Uri, rootRel: String, text: String): Boolean {
        val resolver = context.contentResolver
        return try {
            val dirUri = safEnsureDir(tree, rootRel) ?: return false
            val uri = try {
                DocumentsContract.buildDocumentUriUsingTree(tree, "primary:$rootRel/$MANIFEST_NAME")
            } catch (_: Exception) {
                null
            }
            val target = if (uri != null && safDocExists(uri)) {
                uri
            } else {
                DocumentsContract.createDocument(resolver, dirUri, "application/json", MANIFEST_NAME)
            } ?: return false
            resolver.openOutputStream(target, "wt")?.use { out ->
                out.write(text.toByteArray(Charsets.UTF_8))
            } ?: return false
            true
        } catch (e: Exception) {
            android.util.Log.w("CangTu", "写入元数据清单到 $rootRel 失败", e)
            false
        }
    }

    private data class ScannedHiddenFile(
        val hiddenPath: String,
        val name: String,
        val size: Long,
        val lastModified: Long,
        val categoryKey: String,
    )

    /** 通过已授权的 Pictures 目录 SAF 列出两个隐藏根目录各分类下的图片文件 */
    private fun scanHiddenFilesViaSaf(tree: Uri): List<ScannedHiddenFile> {
        val resolver = context.contentResolver
        val out = ArrayList<ScannedHiddenFile>()
        val seen = HashSet<String>()
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        for (rootRel in listOf(HIDDEN_ROOT_REL, LEGACY_HIDDEN_ROOT_REL)) {
            for (cat in PhotoCategory.entries) {
                val dirRel = "$rootRel/${cat.label}"
                val childrenUri = try {
                    DocumentsContract.buildChildDocumentsUriUsingTree(tree, "primary:$dirRel")
                } catch (_: Exception) {
                    continue
                }
                try {
                    resolver.query(childrenUri, projection, null, null, null)?.use { c ->
                        val nameIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                        val sizeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                        val modIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                        val mimeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                        while (c.moveToNext()) {
                            val name = if (nameIdx >= 0) c.getString(nameIdx) else null
                            if (name.isNullOrEmpty() || name.startsWith(".")) continue
                            val mime = if (mimeIdx >= 0) c.getString(mimeIdx).orEmpty() else ""
                            if (mime == DocumentsContract.Document.MIME_TYPE_DIR) continue
                            if (!mime.startsWith("image/") && HashName.extFromName(name) == null) continue
                            val hiddenPath = "$ROOT_PREFIX$dirRel/$name"
                            if (!seen.add(canonicalHiddenKey(hiddenPath))) continue
                            out += ScannedHiddenFile(
                                hiddenPath = hiddenPath,
                                name = name,
                                size = if (sizeIdx >= 0) c.getLong(sizeIdx) else 0L,
                                lastModified = if (modIdx >= 0) c.getLong(modIdx) else 0L,
                                categoryKey = cat.key,
                            )
                        }
                    }
                } catch (e: Exception) {
                    android.util.Log.w("CangTu", "扫描隐藏目录失败: $dirRel", e)
                }
            }
        }
        return out
    }

    /** 把 .PrivateAlbum 与历史 _.PrivateAlbum 视为同一份目录，避免重复恢复同一文件 */
    private fun canonicalHiddenKey(path: String): String =
        path.removePrefix(ROOT_PREFIX).replace(LEGACY_HIDDEN_ROOT_REL, HIDDEN_ROOT_REL)

    /** 兼容性探测结果缓存（带系统指纹，系统更新后自动失效） */
    private fun cachedMediaStoreHiddenCompat(): Boolean? {
        val raw = prefs().getString(KEY_MEDIASTORE_HIDDEN_COMPAT, null) ?: return null
        val sep = raw.indexOf('|')
        if (sep < 0 || raw.substring(0, sep) != Build.FINGERPRINT) return null
        return when (raw.substring(sep + 1)) {
            "1" -> true
            "0" -> false
            else -> null
        }
    }

    private fun saveMediaStoreHiddenCompat(ok: Boolean) {
        prefs().edit()
            .putString(KEY_MEDIASTORE_HIDDEN_COMPAT, "${Build.FINGERPRINT}|${if (ok) "1" else "0"}")
            .apply()
    }

    /**
     * 探测本机 MediaProvider 通过 MediaStore 移动到 "." 开头隐藏目录时的实际行为：
     * 插入一张临时小图 → 移动到 Pictures/.PrivateAlbum/其它/ → 再查它是否仍在 Images 媒体库里。
     * - 查不到（系统按隐藏目录处理，自动移出媒体库）→ true：无 root/Shizuku/SAF 时可走 MediaStore 兜底隐藏；
     * - 仍查得到（路径原样保留或被改写成 _.PrivateAlbum）→ false：必须用 root / Shizuku / SAF 走复制流程。
     * 结果按系统指纹缓存，避免每次隐藏都探测。
     */
    suspend fun isMediaStoreHiddenCompatible(): Boolean = withContext(Dispatchers.IO) {
        cachedMediaStoreHiddenCompat()?.let { return@withContext it }
        val result = probeMediaStoreHiddenDir()
        if (result != null) saveMediaStoreHiddenCompat(result)
        // 探测本身失败（例如临时无法插入）时不贸然拦截，交给实际隐藏流程报错
        result ?: true
    }

    private fun probeMediaStoreHiddenDir(): Boolean? {
        val resolver = context.contentResolver
        val probeName = "cangtu_compat_${System.currentTimeMillis()}.png"
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, probeName)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = try {
            resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        } catch (e: Exception) {
            android.util.Log.w("CangTu", "兼容性探测：插入测试图片失败", e)
            null
        } ?: return null
        try {
            try {
                val bytes = Base64.decode(PROBE_PNG_BASE64, Base64.DEFAULT)
                resolver.openOutputStream(uri)?.use { it.write(bytes) }
            } catch (e: Exception) {
                android.util.Log.w("CangTu", "兼容性探测：写入测试图片失败", e)
            }
            runCatching {
                resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            }
            val targetRel = "$HIDDEN_ROOT_REL/${PhotoCategory.OTHER.label}/"
            val move = ContentValues().apply {
                put(MediaStore.MediaColumns.RELATIVE_PATH, targetRel)
                put(MediaStore.MediaColumns.DISPLAY_NAME, probeName)
            }
            val moved = try {
                resolver.update(uri, move, null, null) > 0
            } catch (e: Exception) {
                android.util.Log.w("CangTu", "兼容性探测：移动到隐藏目录失败", e)
                false
            }
            if (!moved) {
                android.util.Log.i("CangTu", "兼容性探测：MediaStore 无法移动到隐藏目录，兜底隐藏不可用")
                return false
            }
            val actualRel: String? = try {
                val id = ContentUris.parseId(uri)
                var rel: String? = null
                resolver.query(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    arrayOf(MediaStore.MediaColumns.RELATIVE_PATH),
                    "${MediaStore.MediaColumns._ID} = ?",
                    arrayOf(id.toString()),
                    null,
                )?.use { c ->
                    if (c.moveToFirst()) rel = c.getString(0) ?: ""
                }
                rel
            } catch (e: Exception) {
                android.util.Log.w("CangTu", "兼容性探测：查询测试图片失败", e)
                return null
            }
            // 移动后仍能从 Images 媒体库查到（无论路径原样还是被改写），说明其他应用也还能看到
            val compatible = actualRel == null
            android.util.Log.i(
                "CangTu",
                "兼容性探测：移动后媒体库路径=$actualRel，MediaStore 兜底=${if (compatible) "可用" else "不可用"}",
            )
            return compatible
        } finally {
            val deleted = runCatching { resolver.delete(uri, null, null) }.getOrDefault(0)
            if (deleted == 0) {
                runCatching {
                    val id = ContentUris.parseId(uri)
                    resolver.delete(
                        MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL),
                        "${MediaStore.MediaColumns._ID} = ?",
                        arrayOf(id.toString()),
                    )
                }
            }
        }
    }

    /**
     * 用户按提示授权 root/Shizuku（或执行 adb 初始化）后调用：
     * 补 .nomedia 并重扫已隐藏照片，确认媒体库索引已清干净。
     */
    suspend fun verifyHiddenSetup(): Boolean = withContext(Dispatchers.IO) {
        val hidden = dao.getHidden()
        if (hidden.isEmpty()) {
            markDirsReady()
            return@withContext true
        }
        // 用户可能在弹窗期间刚给了 root 权限，重新探测一次
        RootHelper.probeFresh()
        val roots = hidden.map { it.hiddenPath.substringBeforeLast('/').substringBeforeLast('/') }.toSet()
        ensureNomediaInAny(roots)
        hidden.map { it.hiddenPath }.distinct().chunked(400).forEach { scanFilesAndWait(it, 15_000) }
        if (findStillIndexed(hidden.map { it.mediaId }).isNotEmpty()) {
            hidden.mapNotNull { alternateHiddenPath(it.hiddenPath) }.distinct()
                .chunked(400).forEach { scanFilesAndWait(it, 15_000) }
        }
        val ok = findStillIndexed(hidden.map { it.mediaId }).isEmpty()
        android.util.Log.i("CangTu", "verifyHiddenSetup ok=$ok hidden=${hidden.size}")
        if (ok) markDirsReady()
        ok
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
     * 让媒体库把残留的索引记录删掉。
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

    // ---------------- 云备份读取隐藏原图 ----------------

    /** 是否有权限读写隐藏原图（云备份上传/下载共用）：有 root 或已授权 Pictures 目录（SAF） */
    fun canAccessHiddenFiles(): Boolean = hasSafTree() || RootHelper.peek() == true

    /**
     * 把从云端下载的临时文件导入隐私相册：
     * Pictures/.PrivateAlbum/<分类>/<文件名>，重名自动加序号，生成预览图，返回新记录。
     * 有 root 时直接 cp；没有 root 但已授权 Pictures 目录时通过 SAF 创建文档并写入，不需要 root。
     * 新记录使用负数合成 mediaId（云端照片没有本地 MediaStore id），元数据用负数避开已有 id。
     */
    suspend fun importHiddenFromTemp(
        temp: File,
        categoryLabel: String,
        fileName: String,
        categoryKey: String,
        mediaId: Long,
        source: Int = HiddenPhotoEntity.SOURCE_CLOUD,
        displayName: String = fileName,
    ): HiddenPhotoEntity? = withContext(Dispatchers.IO) {
        if (RootHelper.peek() != true && !RootHelper.isRootAvailable() && !hasSafTree()) return@withContext null
        if (!temp.exists() || temp.length() <= 0) return@withContext null
        val safeLabel = categoryLabel.substringAfterLast('/').substringAfterLast('\\')
        if (safeLabel.isEmpty() || safeLabel == "." || safeLabel == "..") return@withContext null
        var name = fileName.substringAfterLast('/').substringAfterLast('\\')
        if (name.isEmpty() || name == "." || name == "..") return@withContext null
        val size = temp.length()
        val dirRel = "$HIDDEN_ROOT_REL/$safeLabel"
        val written = (if (RootHelper.peek() == true || RootHelper.isRootAvailable()) {
            importHiddenViaRoot(temp, dirRel, name)
        } else {
            importHiddenViaSaf(temp, dirRel, name)
        }) ?: return@withContext null
        val (actualRel, actualName) = written
        val isVideo = categoryKey == PhotoCategory.VIDEO.key ||
            HashName.extFromName(fileName) in VIDEO_EXTS
        val obfuscated = if (isVideo) false else runCatching {
            ImageObfuscator.detectObfuscated(temp, restore = false).obfuscated
        }.getOrDefault(false)
        // 预览图（供隐私相册网格显示；视频取首帧）
        try {
            if (!previewFile(mediaId).exists()) {
                when {
                    isVideo -> saveVideoPreviewFromFile(temp, previewFile(mediaId))
                    obfuscated -> saveDeobfuscatedPreview({ temp.inputStream() }, previewFile(mediaId))
                    else -> savePreviewFromStream(temp.inputStream(), previewFile(mediaId))
                }
            }
        } catch (_: Exception) {
        }
        val now = System.currentTimeMillis()
        HiddenPhotoEntity(
            hiddenPath = "$ROOT_PREFIX$actualRel/$actualName",
            originalPath = "${ROOT_PREFIX}Pictures/$displayName",
            displayName = displayName,
            category = categoryKey,
            mediaId = mediaId,
            size = size,
            dateModified = now,
            hiddenAt = now,
            source = source,
            obfuscated = obfuscated,
        )
    }

    /** root 写入：cp 到隐藏目录并放开读权限；返回 (相对目录, 实际文件名) */
    private fun importHiddenViaRoot(temp: File, dirRel: String, fileName: String): Pair<String, String>? {
        var name = fileName
        val dirAbs = "$ROOT_PREFIX$dirRel"
        RootHelper.run("mkdir -p ${shQuote(dirAbs)}")
        var dstAbs = "$dirAbs/$name"
        if (rootExists(dstAbs)) {
            val (base, ext) = splitNameExt(name)
            var i = 1
            while (true) {
                val candName = "$base ($i)$ext"
                val candAbs = "$dirAbs/$candName"
                if (!rootExists(candAbs)) {
                    dstAbs = candAbs
                    name = candName
                    break
                }
                i++
            }
        }
        val res = RootHelper.run(
            "cp ${shQuote(temp.absolutePath)} ${shQuote(dstAbs)} && chmod 644 ${shQuote(dstAbs)} && echo __COPIED__",
        )
        if (res == null || !res.first || !res.second.contains("__COPIED__") || !rootExists(dstAbs)) return null
        return dirRel to name
    }

    /** 无 root 时通过已授权的 Pictures 目录（SAF）创建隐藏文件并写入内容 */
    private fun importHiddenViaSaf(temp: File, dirRel: String, fileName: String): Pair<String, String>? {
        val tree = savedTreeUri() ?: return null
        val resolver = context.contentResolver
        val name = fileName
        val created: Uri = try {
            synchronized(safWriteLock) {
                val dirUri = safEnsureDir(tree, dirRel)
                if (dirUri == null) {
                    null
                } else {
                    // 不再每次枚举整个目录（隐藏文件多了以后会越来越慢）；同名时 DocumentsProvider
                    // 会自动生成不冲突的文件名，下面再从返回的文档 id 取实际文件名。
                    DocumentsContract.createDocument(resolver, dirUri, mimeForImport(name, temp), name)
                }
            }
        } catch (e: Exception) {
            android.util.Log.w("CangTu", "SAF 创建隐藏文件失败：$dirRel/$name", e)
            null
        } ?: return null
        val copied = try {
            resolver.openOutputStream(created, "w")?.use { out ->
                temp.inputStream().use { input -> input.copyTo(out) }
            }
            true
        } catch (e: Exception) {
            android.util.Log.w("CangTu", "SAF 写入隐藏文件失败：$dirRel/$name", e)
            false
        }
        if (!copied) {
            runCatching { DocumentsContract.deleteDocument(resolver, created) }
            return null
        }
        // 从返回的文档 id 取 SAF 实际使用的目录和文件名（重名时可能被自动改名）
        val docId = runCatching { DocumentsContract.getDocumentId(created) }.getOrNull()
        val actualPath = docId?.removePrefix("primary:")?.takeIf { it.isNotEmpty() && !it.startsWith("raw:") }
            ?: "$dirRel/$name"
        val actualRel = actualPath.substringBeforeLast('/', dirRel)
        val actualName = actualPath.substringAfterLast('/')
        return actualRel to actualName
    }

    /** SAF 下确保目录存在（从 Pictures 根逐级创建），返回目录文档 URI */
    private fun safEnsureDir(tree: Uri, relDir: String): Uri? {
        val resolver = context.contentResolver
        val segments = relDir.split('/').filter { it.isNotEmpty() }
        if (segments.isEmpty()) return null
        val rootId = DocumentsContract.getTreeDocumentId(tree)
        if (!rootId.equals("primary:${segments.first()}", ignoreCase = true)) return null
        var curRel = segments.first()
        var curUri = DocumentsContract.buildDocumentUriUsingTree(tree, "primary:$curRel")
        if (!safDocExists(curUri)) return null
        for (seg in segments.drop(1)) {
            val nextRel = "$curRel/$seg"
            val existing = DocumentsContract.buildDocumentUriUsingTree(tree, "primary:$nextRel")
            if (safDocExists(existing)) {
                curRel = nextRel
                curUri = existing
                continue
            }
            val made = DocumentsContract.createDocument(
                resolver,
                curUri,
                DocumentsContract.Document.MIME_TYPE_DIR,
                seg,
            ) ?: return null
            curRel = DocumentsContract.getDocumentId(made).removePrefix("primary:")
            curUri = made
        }
        return curUri
    }

    private fun safDocExists(uri: Uri): Boolean = try {
        context.contentResolver.query(
            uri,
            arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID),
            null, null, null,
        )?.use { it.moveToFirst() } ?: false
    } catch (_: Exception) {
        false
    }

    private fun safChildNames(tree: Uri, relDir: String): Set<String> {
        val out = HashSet<String>()
        try {
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, "primary:$relDir")
            context.contentResolver.query(
                childrenUri,
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null, null, null,
            )?.use { c ->
                val idx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                while (c.moveToNext()) {
                    if (idx >= 0) c.getString(idx)?.let { out += it }
                }
            }
        } catch (_: Exception) {
        }
        return out
    }

    private fun mimeForImport(name: String, temp: File): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        MIME_BY_EXT[ext]?.let { return it }
        return try {
            val header = ByteArray(16)
            val n = temp.inputStream().use { it.read(header) }
            val hExt = if (n > 0) HashName.extFromHeader(header.copyOf(n)) else null
            MIME_BY_EXT[hExt] ?: "image/*"
        } catch (_: Exception) {
            "image/*"
        }
    }

    data class HiddenOriginal(val file: File?, val resolution: Pair<Int, Int>?)

    /**
     * 详情弹窗显示原图用：把隐藏照片原图取到本地缓存文件（cacheDir/hidden_detail/<mediaId>.img），
     * 同时解析原图宽高。复用已有缓存，不限制缓存数量；读取方式走 exportHiddenToTemp（直接/SAF/root）。
     */
    suspend fun loadHiddenOriginal(item: HiddenPhotoEntity): HiddenOriginal = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "hidden_detail").apply { mkdirs() }
        // 视频用原扩展名缓存，交给播放器时能直接被系统识别解析
        val ext = if (item.photoCategory == PhotoCategory.VIDEO) {
            item.displayName.substringAfterLast('.', "mp4").lowercase().ifBlank { "mp4" }
        } else {
            "img"
        }
        val dst = File(dir, "${item.mediaId}.$ext")
        val file: File? = if (dst.exists() && dst.length() > 0 && (item.size <= 0 || dst.length() == item.size)) {
            dst.setLastModified(System.currentTimeMillis())
            dst
        } else {
            val ok = runCatching { exportHiddenToTemp(item, dst) }.getOrDefault(false)
            if (ok && dst.exists() && dst.length() > 0) {
                dst.setLastModified(System.currentTimeMillis())
                dst
            } else {
                dst.delete()
                null
            }
        }
        var resolution: Pair<Int, Int>? = null
        if (file != null) {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            runCatching { BitmapFactory.decodeFile(file.absolutePath, opts) }
            if (opts.outWidth > 0 && opts.outHeight > 0) resolution = opts.outWidth to opts.outHeight
        }
        HiddenOriginal(file, resolution)
    }

    /**
     * 把隐藏照片的原文件复制到临时文件（云备份上传用）。
     * 依次尝试：直接路径 → SAF → root 复制到缓存并放开读权限（root 写出的文件属主是 root，App 读不了）。
     */
    suspend fun exportHiddenToTemp(item: HiddenPhotoEntity, dst: File): Boolean = withContext(Dispatchers.IO) {
        dst.parentFile?.mkdirs()
        dst.delete()
        val candidates = hiddenPathCandidates(item)
        // 1. 直接路径可读（个别 ROM 下 App 可直接读）
        for (p in candidates) {
            val src = File(p)
            if (src.exists() && src.canRead()) {
                try {
                    src.inputStream().use { input -> dst.outputStream().use { input.copyTo(it) } }
                    if (dst.length() > 0) return@withContext true
                } catch (_: Exception) {
                    dst.delete()
                }
            }
        }
        // 2. SAF（用户授权过 Pictures 目录）
        val docUri = hiddenDocUri(item)
        if (docUri != null) {
            try {
                context.contentResolver.openInputStream(docUri)?.use { input ->
                    dst.outputStream().use { input.copyTo(it) }
                }
                if (dst.length() > 0) return@withContext true
            } catch (_: Exception) {
            }
            dst.delete()
        }
        // 3. root：复制到 App 缓存目录并 chmod 644
        if (RootHelper.peek() == true || RootHelper.isRootAvailable()) {
            val src = candidates.firstOrNull { rootExists(it) }
            if (src != null) {
                val res = RootHelper.run(
                    "cp ${shQuote(src)} ${shQuote(dst.absolutePath)} && chmod 644 ${shQuote(dst.absolutePath)}",
                )
                if (res != null && res.first && dst.exists() && dst.length() > 0) return@withContext true
                dst.delete()
            }
        }
        false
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
        val result = if (useRoot) {
            restoreWithRoot(items, onProgress)
        } else {
            val shizukuResult = if (ShizukuHelper.canUse()) restoreWithShizuku(items, onProgress) else null
            if (shizukuResult != null && (shizukuResult.moved > 0 || savedTreeUri() == null)) {
                shizukuResult
            } else if (savedTreeUri() == null) {
                OpResult(0, items.size, "恢复需要 root、Shizuku 或先授权 Pictures 目录")
            } else {
                restoreWithSaf(items, onProgress)
            }
        }
        if (result.moved > 0) try { writeHiddenManifest() } catch (_: Exception) { }
        return result
    }

    /**
     * 清理幽灵隐藏记录：隐藏目录里实际文件已经不存在的记录，直接从 hidden_photos 删除并删掉预览图，
     * 避免隐私相册继续展示只剩缩略图/灰格子的假记录。
     * root 模式一次列举各分类隐藏目录并与数据库比对（不逐张探测）；SAF 模式逐条确认文档确实不存在才删；
     * 拿不到 root/SAF 或扫描命令失败时不做任何删除，避免误删。
     */
    suspend fun reconcileGhostHiddenRecords(): Int = withContext(Dispatchers.IO) {
        val items = dao.getHidden()
        if (items.isEmpty()) return@withContext 0
        val ghosts: List<HiddenPhotoEntity>
        if (RootHelper.peek() == true) {
            val existing = HashMap<String, Set<String>>()
            for (cat in PhotoCategory.entries) {
                val key = "$HIDDEN_ROOT_REL/${cat.label}"
                val dirs = listOf("$ROOT_PREFIX$key", "$ROOT_PREFIX/Pictures/_.PrivateAlbum/${cat.label}")
                val cmds = dirs.map { d -> "if [ -d ${shQuote(d)} ]; then ls -1A ${shQuote(d)} 2>/dev/null; fi" }
                val r = RootHelper.run(*cmds.toTypedArray()) ?: return@withContext 0
                existing[key] = r.second.lineSequence()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() && it != ".nomedia" && it != ".cangtu_manifest.json" }
                    .toSet()
            }
            ghosts = items.filter { item ->
                val rel = item.hiddenPath.removePrefix(ROOT_PREFIX)
                val dir = rel.substringBeforeLast('/').replace("Pictures/_.PrivateAlbum/", "Pictures/.PrivateAlbum/")
                val name = rel.substringAfterLast('/')
                val actual = existing[dir]
                actual == null || name !in actual
            }
        } else if (savedTreeUri() != null) {
            ghosts = items.filter { item ->
                hiddenPathCandidates(item).none { p ->
                    val doc = hiddenDocUriForPath(p) ?: return@none false
                    safDocumentExists(doc) != false
                }
            }
        } else {
            return@withContext 0
        }
        if (ghosts.isEmpty()) return@withContext 0
        ghosts.map { it.hiddenPath }.chunked(500).forEach { dao.deleteHidden(it) }
        ghosts.forEach { previewFile(it.mediaId).delete() }
        runCatching { writeHiddenManifest() }
        android.util.Log.i("CangTu", "清理幽灵隐藏记录（原文件不存在）：${ghosts.size} 张")
        ghosts.size
    }

    /**
     * 移动分组：把隐私相册里的照片移动到另一个分类目录（Pictures/.PrivateAlbum/<新分类>/），
     * 同步更新数据库记录与隐藏目录清单；已在目标分组的照片直接跳过，不重复移动。
     * 优先级：root（mv）→ Shizuku（copy + delete）→ 已授权 Pictures 目录（SAF）。
     */
    suspend fun moveHiddenToCategory(
        items: List<HiddenPhotoEntity>,
        target: PhotoCategory,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): OpResult = withContext(Dispatchers.IO) {
        if (items.isEmpty()) return@withContext OpResult(0, 0, "没有选中照片")
        // 视频是独立分组：既不把图片移进「视频」，也禁止移动视频本身
        if (target == PhotoCategory.VIDEO || items.any { it.photoCategory == PhotoCategory.VIDEO }) {
            return@withContext OpResult(0, items.size, "视频暂不支持移动分组")
        }
        val pending = items.filter { it.photoCategory != target }
        val skipped = items.size - pending.size
        if (pending.isEmpty()) {
            return@withContext OpResult(0, 0, "选中的 $skipped 张照片已在「${target.label}」分组")
        }
        val useRoot = RootHelper.isRootAvailable()
        val useShizuku = !useRoot && ShizukuHelper.canUse()
        val tree = savedTreeUri()
        if (!useRoot && !useShizuku && tree == null) {
            return@withContext OpResult(0, pending.size, "移动分组需要 root、Shizuku 或先授权 Pictures 目录")
        }
        val changed = ArrayList<Pair<String, HiddenPhotoEntity>>()
        var failed = 0
        var done = skipped
        onProgress(done, items.size)

        if (useRoot) {
            for (item in pending) {
                val src = hiddenPathCandidates(item).firstOrNull { rootExists(it) }
                if (src == null) {
                    failed++
                } else {
                    // 沿用源文件所在的隐藏根目录（.PrivateAlbum 或系统改写后的 _.PrivateAlbum）
                    val targetDir = src.substringBeforeLast('/').substringBeforeLast('/') + "/${target.label}"
                    val baseName = src.substringAfterLast('/')
                    var dstName = baseName
                    var dst = "$targetDir/$dstName"
                    if (rootExists(dst)) {
                        val (base, ext) = splitNameExt(baseName)
                        var i = 1
                        while (true) {
                            val candidate = "$base ($i)$ext"
                            if (!rootExists("$targetDir/$candidate")) {
                                dstName = candidate
                                dst = "$targetDir/$dstName"
                                break
                            }
                            i++
                        }
                    }
                    val res = RootHelper.run(
                        "mkdir -p ${shQuote(targetDir)}",
                        "mv ${shQuote(src)} ${shQuote(dst)} && echo __MOVED__",
                    )
                    if (res != null && res.first && res.second.contains("__MOVED__")) {
                        changed += item.hiddenPath to item.copy(hiddenPath = dst, category = target.key)
                    } else {
                        failed++
                    }
                }
                done++
                onProgress(done, items.size)
            }
        } else if (useShizuku) {
            val bound = ShizukuHelper.runWithMover { mover ->
                for (item in pending) {
                    val src = hiddenPathCandidates(item).firstOrNull { mover.exists(it) }
                    if (src == null) {
                        failed++
                    } else {
                        val targetDir = src.substringBeforeLast('/').substringBeforeLast('/') + "/${target.label}"
                        val baseName = src.substringAfterLast('/')
                        var dstName = baseName
                        var dst = "$targetDir/$dstName"
                        if (mover.exists(dst)) {
                            val (base, ext) = splitNameExt(baseName)
                            var i = 1
                            while (true) {
                                val candidate = "$base ($i)$ext"
                                if (!mover.exists("$targetDir/$candidate")) {
                                    dstName = candidate
                                    dst = "$targetDir/$dstName"
                                    break
                                }
                                i++
                            }
                        }
                        val copied = mover.mkdirs(targetDir) && mover.copy(src, dst)
                        val moved = copied && runCatching { mover.delete(src) }.getOrDefault(false)
                        if (moved) {
                            changed += item.hiddenPath to item.copy(hiddenPath = dst, category = target.key)
                        } else {
                            // 复制成功但删除源文件失败时清理目标，避免留下重复文件
                            if (copied) runCatching { mover.delete(dst) }
                            failed++
                        }
                    }
                    done++
                    onProgress(done, items.size)
                }
                true
            }
            if (bound != true) {
                return@withContext OpResult(0, pending.size, "移动分组失败：无法连接 Shizuku")
            }
        } else if (tree != null) {
            val resolver = context.contentResolver
            for (item in pending) {
                try {
                    var srcPath: String? = null
                    var srcDoc: Uri? = null
                    for (candidate in hiddenPathCandidates(item)) {
                        val doc = hiddenDocUriForPath(candidate) ?: continue
                        if (safDocumentExists(doc) == true) {
                            srcPath = candidate
                            srcDoc = doc
                            break
                        }
                    }
                    if (srcPath == null || srcDoc == null) {
                        failed++
                    } else {
                        val srcRel = srcPath.removePrefix(ROOT_PREFIX)
                        val targetDirRel = srcRel.substringBeforeLast('/').substringBeforeLast('/') + "/${target.label}"
                        val baseName = srcPath.substringAfterLast('/')
                        val existingNames = safChildNames(tree, targetDirRel)
                        var dstName = baseName
                        if (baseName in existingNames) {
                            val (base, ext) = splitNameExt(baseName)
                            var i = 1
                            while (true) {
                                val candidate = "$base ($i)$ext"
                                if (candidate !in existingNames) {
                                    dstName = candidate
                                    break
                                }
                                i++
                            }
                        }
                        val dirUri = safEnsureDir(tree, targetDirRel) ?: throw IllegalStateException("创建目标分组目录失败")
                        val mime = MIME_BY_EXT[dstName.substringAfterLast('.', "").lowercase()] ?: "image/*"
                        val created = synchronized(safWriteLock) {
                            DocumentsContract.createDocument(resolver, dirUri, mime, dstName)
                        } ?: throw IllegalStateException("创建目标文件失败")
                        val copied = try {
                            resolver.openInputStream(srcDoc)?.use { input ->
                                resolver.openOutputStream(created, "w")?.use { out -> input.copyTo(out) }
                                    ?: throw IllegalStateException("写入目标文件失败")
                            } ?: throw IllegalStateException("读取隐藏文件失败")
                            true
                        } catch (e: Exception) {
                            runCatching { DocumentsContract.deleteDocument(resolver, created) }
                            throw e
                        }
                        if (!copied) throw IllegalStateException("复制隐藏文件失败")
                        val deleted = runCatching { DocumentsContract.deleteDocument(resolver, srcDoc) }.getOrDefault(false)
                        if (!deleted) {
                            runCatching { DocumentsContract.deleteDocument(resolver, created) }
                            throw IllegalStateException("删除原分组文件失败")
                        }
                        val docId = runCatching { DocumentsContract.getDocumentId(created) }.getOrNull()
                        val actualRel = docId?.removePrefix("primary:")?.takeIf { it.isNotEmpty() && !it.startsWith("raw:") }
                            ?: "$targetDirRel/$dstName"
                        val dst = "$ROOT_PREFIX$actualRel"
                        changed += item.hiddenPath to item.copy(hiddenPath = dst, category = target.key)
                    }
                } catch (e: Exception) {
                    android.util.Log.w("CangTu", "移动分组失败：${item.displayName} -> ${target.label}", e)
                    failed++
                }
                done++
                onProgress(done, items.size)
            }
        }

        if (changed.isNotEmpty()) {
            changed.chunked(500).forEach { chunk ->
                dao.replaceHiddenPhotos(chunk.map { it.first }, chunk.map { it.second })
            }
            try { writeHiddenManifest() } catch (_: Exception) { }
        }
        val moved = changed.size
        val message = when {
            moved == 0 && failed == 0 -> "选中的 $skipped 张照片已在「${target.label}」分组"
            moved == 0 -> "移动失败：$failed 张照片无法移动"
            failed == 0 && skipped > 0 -> "已移动 $moved 张到「${target.label}」，$skipped 张无需移动"
            failed == 0 -> "已移动 $moved 张到「${target.label}」"
            skipped > 0 -> "已移动 $moved 张到「${target.label}」，$failed 张失败，$skipped 张无需移动"
            else -> "已移动 $moved 张到「${target.label}」，$failed 张失败"
        }
        OpResult(moved, failed, message, succeededItems = changed.map { it.second })
    }

    /**
     * 永久删除隐私相册里的照片（root → Shizuku → SAF），删除成功后移除隐藏记录与本地预览图。
     * 云端备份是否一起删除由调用方决定。
     */
    suspend fun deleteHidden(
        items: List<HiddenPhotoEntity>,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): OpResult = withContext(Dispatchers.IO) {
        if (items.isEmpty()) return@withContext OpResult(0, 0, "没有选中照片")
        val useRoot = RootHelper.isRootAvailable()
        val succeeded = ArrayList<HiddenPhotoEntity>()
        // 文件已不在（如旧记录、被外部清理掉）时也直接清理掉记录，避免一直留在隐私相册里删不掉
        var done = 0
        onProgress(0, items.size)
        var handled = false
        if (useRoot) {
            handled = true
            for (item in items) {
                val src = hiddenPathCandidates(item)
                    .firstOrNull { rootExists(it) }
                if (src != null) {
                    val res = RootHelper.run("rm -f ${shQuote(src)} && echo __DELETED__")
                    if (res != null && res.first && res.second.contains("__DELETED__") && !rootExists(src)) {
                        succeeded += item
                        previewFile(item.mediaId).delete()
                    }
                } else {
                    android.util.Log.i("CangTu", "deleteHidden 文件已不存在，清理记录：${item.hiddenPath}")
                    succeeded += item
                    previewFile(item.mediaId).delete()
                }
                done++
                onProgress(done, items.size)
            }
        } else if (ShizukuHelper.canUse()) {
            val bound = ShizukuHelper.runWithMover { mover ->
                for (item in items) {
                    val candidates = hiddenPathCandidates(item)
                    var ok = false
                    for (src in candidates) {
                        if (mover.delete(src)) {
                            ok = true
                            break
                        }
                    }
                    if (ok) {
                        succeeded += item
                        previewFile(item.mediaId).delete()
                    } else if (candidates.none { mover.exists(it) }) {
                        android.util.Log.i("CangTu", "deleteHidden 文件已不存在，清理记录：${item.hiddenPath}")
                        succeeded += item
                        previewFile(item.mediaId).delete()
                    }
                    done++
                    onProgress(done, items.size)
                }
                true
            }
            if (bound == true) handled = true
        }
        if (!handled) {
            if (savedTreeUri() == null) {
                return@withContext OpResult(0, items.size, "删除需要 root、Shizuku 或先授权 Pictures 目录")
            }
            done = 0
            onProgress(0, items.size)
            for (item in items) {
                val candidates = hiddenPathCandidates(item)
                var ok = false
                var anyExists = false
                for (p in candidates) {
                    val doc = hiddenDocUriForPath(p) ?: continue
                    val exists = safDocumentExists(doc)
                    if (exists == false) continue
                    anyExists = true
                    ok = try {
                        DocumentsContract.deleteDocument(context.contentResolver, doc)
                    } catch (_: Exception) {
                        false
                    }
                    if (ok) break
                }
                if (ok) {
                    succeeded += item
                    previewFile(item.mediaId).delete()
                } else if (!anyExists) {
                    android.util.Log.i("CangTu", "deleteHidden 文件已不存在，清理记录：${item.hiddenPath}")
                    succeeded += item
                    previewFile(item.mediaId).delete()
                }
                done++
                onProgress(done, items.size)
            }
        }
        if (succeeded.isNotEmpty()) {
            deleteHiddenChunked(succeeded.map { it.hiddenPath })
            try { writeHiddenManifest() } catch (_: Exception) { }
        }
        val deleted = succeeded.size
        val failed = items.size - deleted
        val message = when {
            deleted == 0 -> "删除失败：没有删除权限或文件无法访问（$failed 张）"
            failed > 0 -> "已删除 $deleted 张，$failed 张失败"
            else -> "已删除 $deleted 张"
        }
        OpResult(deleted, failed, message, succeededItems = succeeded)
    }

    /** SAF 文档是否存在：true 存在，false 不存在，null 查询失败（按存在处理，避免误删记录） */
    private fun safDocumentExists(doc: Uri): Boolean? {
        return try {
            context.contentResolver.query(
                doc, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null,
            )?.use { c -> c.moveToFirst() } ?: false
        } catch (e: java.io.FileNotFoundException) {
            false
        } catch (_: Exception) {
            null
        }
    }

    /** 分批删除隐藏记录，避免 SQLite 单条语句变量数上限（一次恢复上千张时） */
    private suspend fun deleteHiddenChunked(paths: List<String>) {
        paths.chunked(500).forEach { dao.deleteHidden(it) }
    }

    /**
     * 隐藏文件已经不在，但相册里已经有它（原位置或 Pictures 回退位置，且大小一致）：
     * 通常是之前恢复完成后 App 被中断、残留了隐藏记录。返回相册里现有文件的路径；没找到返回 null。
     */
    private fun findAlreadyRestoredPath(item: HiddenPhotoEntity): String? {
        val candidates = LinkedHashSet<String>()
        candidates += item.originalPath
        candidates += "$ROOT_PREFIX" + "Pictures/${item.displayName}"
        for (p in candidates) {
            val size = fileSizeIfExists(p) ?: continue
            if (size > 0 && (item.size <= 0 || size == item.size)) return p
        }
        return null
    }

    private fun fileSizeIfExists(path: String): Long? {
        try {
            val f = File(path)
            if (f.exists() && f.isFile) {
                val len = f.length()
                if (len > 0) return len
            }
        } catch (_: Exception) {
        }
        if (RootHelper.peek() == true && rootExists(path)) {
            val r = runCatching { RootHelper.run("stat -c %s ${shQuote(path)} 2>/dev/null") }.getOrNull()
            val len = r?.second?.trim()?.toLongOrNull()
            if (len != null && len > 0) return len
        }
        val tree = savedTreeUri()
        if (tree != null && path.startsWith(ROOT_PREFIX)) {
            try {
                val rel = path.removePrefix(ROOT_PREFIX)
                val doc = DocumentsContract.buildDocumentUriUsingTree(tree, "primary:$rel")
                context.contentResolver.query(
                    doc, arrayOf(DocumentsContract.Document.COLUMN_SIZE), null, null, null,
                )?.use { c ->
                    if (c.moveToFirst()) {
                        val len = c.getLong(0)
                        if (len > 0) return len
                    }
                }
            } catch (_: Exception) {
            }
        }
        return null
    }

    /** Shizuku：UserService 特权进程里用纯 File API 把隐藏文件挪回原路径，成功后通知媒体库扫描 */
    private suspend fun restoreWithShizuku(
        items: List<HiddenPhotoEntity>,
        onProgress: (done: Int, total: Int) -> Unit,
    ): OpResult? = withContext(Dispatchers.IO) {
        if (!ShizukuHelper.canUse()) return@withContext null
        val removedKeys = ArrayList<String>()
        val succeeded = ArrayList<HiddenPhotoEntity>()
        val restoredPaths = ArrayList<String>()
        var relocated = 0
        var recovered = 0
        var done = 0
        onProgress(0, items.size)
        val bound = ShizukuHelper.runWithMover { mover ->
            for (item in items) {
                var dst: String? = null
                for (srcPath in hiddenPathCandidates(item)) {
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
                    succeeded += item
                    if (dst != item.originalPath) relocated++
                } else {
                    // 隐藏文件已经不在，但相册里已有同大小文件：说明之前已恢复过，清理残留记录
                    val restoredCopy = findAlreadyRestoredPath(item)
                    if (restoredCopy != null) {
                        restoredPaths += restoredCopy
                        removedKeys += item.hiddenPath
                        succeeded += item
                        recovered++
                    }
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
            // 先删隐藏记录，再删预览图：中途被杀最多留下"有记录有预览"的已恢复项，不会出现缺预览的灰格子
            deleteHiddenChunked(removedKeys)
            succeeded.forEach { previewFile(it.mediaId).delete() }
        }
        val message = when {
            moved == 0 -> "恢复失败：隐藏文件不存在（$failed 张）"
            failed > 0 -> "已恢复 $moved 张，$failed 张失败"
            recovered == moved -> "已恢复 $moved 张"
            relocated > 0 -> "已恢复 $moved 张（其中 $relocated 张原位置已有同名文件，已加序号）"
            else -> "已恢复 $moved 张到原位置"
        }
        OpResult(moved, failed, message, succeededItems = succeeded, restoredPaths = restoredPaths.toList())
    }

    /**
     * 生成单张恢复的 root shell 命令：一次 exec 内完成「找隐藏文件 → 目标重名时加 (i) 序号 → mkdir -p → mv」，
     * 成功输出 `__MOVED__|<实际目标路径>`，源文件不存在输出 `__NOFILE__`，失败输出 `__FAIL__`。
     */
    private fun buildRootRestoreCommand(item: HiddenPhotoEntity): String {
        val candidates = hiddenPathCandidates(item)
        val pick = when {
            candidates.isEmpty() -> "src=''"
            candidates.size == 1 -> "if [ -e ${shQuote(candidates[0])} ]; then src=${shQuote(candidates[0])}; else src=''; fi"
            else -> buildString {
                append("if [ -e ").append(shQuote(candidates[0])).append(" ]; then src=").append(shQuote(candidates[0]))
                for (i in 1 until candidates.size) {
                    append("; elif [ -e ").append(shQuote(candidates[i])).append(" ]; then src=").append(shQuote(candidates[i]))
                }
                append("; else src=''; fi")
            }
        }
        val origQ = shQuote(item.originalPath)
        return buildString {
            append(pick)
            append("; if [ -z \"\$src\" ]; then echo __NOFILE__; else ")
            append("orig=").append(origQ).append("; dst=\"\$orig\"; ")
            // 目标重名时按 "name (1).ext" 顺延，与原有逻辑一致
            append("if [ -e \"\$dst\" ]; then dir=\$(dirname \"\$orig\"); file=\$(basename \"\$orig\"); ")
            append("name=\${file%.*}; ext=\".\${file##*.}\"; [ \"\$name\" = \"\$file\" ] && ext=''; ")
            append("i=1; while [ -e \"\$dir/\$name (\$i)\$ext\" ]; do i=\$((i+1)); done; ")
            append("dst=\"\$dir/\$name (\$i)\$ext\"; fi; ")
            append("mkdir -p \"\$(dirname \"\$orig\")\" && mv \"\$src\" \"\$dst\" && echo \"__MOVED__|\$dst\" || echo __FAIL__; fi")
        }
    }

    /** 有 root：多线程（每线程独立 root shell）直接 mv 回原路径，再通知媒体库重新索引 */
    private suspend fun restoreWithRoot(
        items: List<HiddenPhotoEntity>,
        onProgress: (done: Int, total: Int) -> Unit,
    ): OpResult = withContext(Dispatchers.IO) {
        val startedAt = android.os.SystemClock.elapsedRealtime()
        val movedCount = AtomicInteger(0)
        val failedCount = AtomicInteger(0)
        val relocatedCount = AtomicInteger(0)
        val recoveredCount = AtomicInteger(0)
        val done = AtomicInteger(0)
        val removedKeys = Collections.synchronizedList(ArrayList<String>())
        val succeeded = Collections.synchronizedList(ArrayList<HiddenPhotoEntity>())
        val restoredPaths = Collections.synchronizedList(ArrayList<String>())
        val next = AtomicInteger(0)
        val workers = minOf(RESTORE_ROOT_CONCURRENCY, items.size).coerceAtLeast(1)
        android.util.Log.i("CangTu", "restoreWithRoot 开始：${items.size} 张，并发 worker=$workers")
        onProgress(0, items.size)
        coroutineScope {
            repeat(workers) {
                launch(Dispatchers.IO) {
                    // 每个 worker 用独立 root shell，避免所有命令都挤在 libsu 主 shell 队列里串行
                    val shell = RootHelper.newRootShell()
                    try {
                        while (true) {
                            val idx = next.getAndIncrement()
                            if (idx >= items.size) break
                            val item = items[idx]
                            val cmd = buildRootRestoreCommand(item)
                            val res = if (shell != null) RootHelper.runOn(shell, cmd) else RootHelper.run(cmd)
                            val out = res?.second.orEmpty()
                            val movedLine = out.lineSequence().firstOrNull { it.startsWith("__MOVED__|") }
                            if (movedLine != null) {
                                val dst = movedLine.removePrefix("__MOVED__|").trim()
                                if (dst.isNotEmpty()) {
                                    restoredPaths += dst
                                    removedKeys += item.hiddenPath
                                    succeeded += item
                                    movedCount.incrementAndGet()
                                    if (dst != item.originalPath) relocatedCount.incrementAndGet()
                                } else {
                                    failedCount.incrementAndGet()
                                }
                            } else if (out.contains("__NOFILE__")) {
                                // 隐藏文件已经不在，但相册里已有同大小文件：说明之前已恢复过，清理残留记录
                                val restoredCopy = findAlreadyRestoredPath(item)
                                if (restoredCopy != null) {
                                    restoredPaths += restoredCopy
                                    removedKeys += item.hiddenPath
                                    succeeded += item
                                    movedCount.incrementAndGet()
                                    recoveredCount.incrementAndGet()
                                } else {
                                    failedCount.incrementAndGet()
                                }
                            } else {
                                failedCount.incrementAndGet()
                            }
                            onProgress(done.incrementAndGet(), items.size)
                        }
                    } finally {
                        shell?.let { runCatching { it.close() } }
                    }
                }
            }
        }
        val moved = movedCount.get()
        val failed = failedCount.get()
        val relocated = relocatedCount.get()
        val recovered = recoveredCount.get()
        if (removedKeys.isNotEmpty()) {
            // 先删隐藏记录，再删预览图：恢复中途进程被杀也不会留下"记录还在、预览已删"的灰格子
            deleteHiddenChunked(removedKeys)
            succeeded.forEach { previewFile(it.mediaId).delete() }
            // 媒体库扫描由调用方转入后台执行，不再阻塞恢复进度到 100% 后继续等待
        }
        android.util.Log.i(
            "CangTu",
            "restoreWithRoot 完成：成功 $moved 失败 $failed，用时 ${android.os.SystemClock.elapsedRealtime() - startedAt}ms",
        )
        val message = when {
            moved == 0 -> "恢复失败：隐藏文件不存在（$failed 张）"
            failed > 0 -> "已恢复 $moved 张，$failed 张失败"
            recovered == moved -> "已恢复 $moved 张"
            relocated > 0 -> "已恢复 $moved 张（其中 $relocated 张原位置已有同名文件，已加序号）"
            else -> "已恢复 $moved 张到原位置"
        }
        OpResult(moved, failed, message, succeededItems = succeeded, restoredPaths = restoredPaths.toList())
    }

    /**
     * 触发媒体库扫描并等待完成：直接调用 MediaProvider 的 scan_file（等价 MediaScannerConnection 底层调用，
     * 但同步返回、能拿到失败原因），8 路并发处理大批量恢复；默认最多等 60 秒，超时后剩余文件后台继续。
     */
    private suspend fun scanFilesAndWait(
        paths: List<String>,
        timeoutMs: Long = 60_000,
        onProgress: ((done: Int, total: Int) -> Unit)? = null,
    ) {
        if (paths.isEmpty()) return
        val distinct = paths.distinct()
        val failed = AtomicInteger(0)
        val scanned = AtomicInteger(0)
        val timedOut = AtomicBoolean(false)
        val elapsedStart = android.os.SystemClock.elapsedRealtime()
        withTimeoutOrNull(timeoutMs) {
            coroutineScope {
                val semaphore = Semaphore(8)
                for (path in distinct) {
                    launch(Dispatchers.IO) {
                        semaphore.withPermit {
                            try {
                                context.contentResolver.call(MediaStore.AUTHORITY, "scan_file", path, null)
                            } catch (e: Exception) {
                                failed.incrementAndGet()
                                android.util.Log.w("CangTu", "媒体库扫描失败 $path: ${e.message}")
                            } finally {
                                val d = scanned.incrementAndGet()
                                if (onProgress != null && (d == distinct.size || d % 10 == 0)) {
                                    onProgress(d, distinct.size)
                                }
                            }
                        }
                    }
                }
            }
        } ?: run { timedOut.set(true) }
        android.util.Log.i(
            "CangTu",
            "媒体库扫描完成：${distinct.size} 张，用时 ${android.os.SystemClock.elapsedRealtime() - elapsedStart}ms" +
                "，失败 ${failed.get()}${if (timedOut.get()) "，超时仍有文件在扫" else ""}",
        )
    }

    /** 供外部（如恢复/回收站恢复后）主动触发媒体库扫描，让新恢复的文件出现在相册/首页 */
    suspend fun rescanMediaFiles(
        paths: List<String>,
        onProgress: ((done: Int, total: Int) -> Unit)? = null,
    ) {
        scanFilesAndWait(paths, onProgress = onProgress)
    }

    private fun rootExists(path: String): Boolean {
        val res = RootHelper.run("[ -e ${shQuote(path)} ] && echo __YES__ || true") ?: return false
        return res.second.contains("__YES__")
    }

    private fun shQuote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    /** 给文件名加序号：foo.jpg → foo_1.jpg、foo_2.jpg…（用于目标文件已存在时避让） */
    private fun suffixedName(name: String, index: Int): String {
        val dot = name.lastIndexOf('.')
        return if (dot > 0) "${name.substring(0, dot)}_$index${name.substring(dot)}" else "${name}_$index"
    }

    /** 没有 root：经 SAF 读取隐藏文件 → MediaStore 插入到原目录（重名自动加序号）→ 删除隐藏文件 */
    private suspend fun restoreWithSaf(
        items: List<HiddenPhotoEntity>,
        onProgress: (done: Int, total: Int) -> Unit,
    ): OpResult {
        var moved = 0
        var failed = 0
        var relocated = 0
        var recovered = 0
        var done = 0
        val removedKeys = ArrayList<String>()
        val succeeded = ArrayList<HiddenPhotoEntity>()
        val recoveredPaths = ArrayList<String>()

        withContext(Dispatchers.IO) {
            onProgress(0, items.size)
            for (item in items) {
                val docUri = hiddenDocUri(item)
                if (docUri == null) {
                    // 隐藏文件已经不在，但相册里已有同大小文件：说明之前已恢复过，清理残留记录
                    val restoredCopy = findAlreadyRestoredPath(item)
                    if (restoredCopy != null) {
                        removedKeys += item.hiddenPath
                        succeeded += item
                        recoveredPaths += restoredCopy
                        moved++
                        recovered++
                    } else {
                        failed++
                    }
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
                val itemVideo = item.photoCategory == PhotoCategory.VIDEO || ext in VIDEO_EXTS
                val mime = MIME_BY_EXT[ext] ?: if (itemVideo) "video/mp4" else "image/*"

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
                    val collection = if (itemVideo) {
                        MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                    } else {
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                    }
                    inserted = context.contentResolver.insert(collection, values)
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

                    // 删除隐藏文件（预览图等隐藏记录落库删除后再删，避免中途被杀留下灰格子）
                    runCatching { DocumentsContract.deleteDocument(context.contentResolver, docUri) }

                    removedKeys += item.hiddenPath
                    succeeded += item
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
            if (removedKeys.isNotEmpty()) {
                deleteHiddenChunked(removedKeys)
                succeeded.forEach { previewFile(it.mediaId).delete() }
            }
        }
        val message = when {
            moved == 0 -> "恢复失败：隐藏文件不存在或没有 Pictures 目录授权（$failed 张）"
            failed > 0 -> "已恢复 $moved 张，$failed 张失败"
            recovered == moved -> "已恢复 $moved 张"
            relocated > 0 -> "已恢复 $moved 张；其中 $relocated 张原目录不是标准相册目录，已放到 Pictures/"
            else -> "已恢复 $moved 张到原位置"
        }
        return OpResult(moved, failed, message, succeededItems = succeeded, restoredPaths = recoveredPaths.toList())
    }

    // ---------------- 工具 ----------------

    private fun splitNameExt(name: String): Pair<String, String> {
        val i = name.lastIndexOf('.')
        return if (i > 0) name.substring(0, i) to name.substring(i) else name to ""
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
        /** 隐私相册正方形预览图的边长上限（像素）；原图最短边更小时按原最短边 */
        const val PREVIEW_SIZE = 400
        /** 补生成预览时每多少张回调一次进度，让界面边生成边显示缩略图 */
        private const val PREVIEW_PROGRESS_STEP = 16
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
            "mp4" to "video/mp4", "mkv" to "video/x-matroska", "mov" to "video/quicktime",
            "webm" to "video/webm", "3gp" to "video/3gpp", "m4v" to "video/mp4",
        )
        private val VIDEO_EXTS = setOf("mp4", "mkv", "mov", "webm", "3gp", "m4v", "avi")
        private const val PREFS = "private_album"
        private const val KEY_TREE_URI = "saf_tree_uri"
        private const val KEY_DIRS_READY = "hidden_dirs_ready"
        private const val KEY_MEDIASTORE_HIDDEN_COMPAT = "media_store_hidden_compat"
        private const val MANIFEST_NAME = ".cangtu_manifest.json"
        private const val LEGACY_HIDDEN_ROOT_REL = "Pictures/_.PrivateAlbum"
        /** 1x1 透明 PNG，用于兼容性探测 */
        private const val PROBE_PNG_BASE64 =
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII="
    }
}
