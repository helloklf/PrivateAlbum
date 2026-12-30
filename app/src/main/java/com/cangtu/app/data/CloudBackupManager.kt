package com.cangtu.app.data

import android.content.Context
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.Collections
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * 隐私相册 ↔ 中移云盘同步。
 * 云端目录：我的云盘/藏图备份/<分类>/<sha256>.<扩展名>（新隐藏的照片本地就是哈希命名，云端沿用同一文件名）。
 *
 * 是否「已备份 / 已下载」始终以实时拉取的云端文件列表与本地隐私相册对比为准，
 * 不依赖本地历史记录（避免用户在中移云盘 App 里删除云端文件后本地仍显示已备份）。
 * cloud_backups 表记录最近一次上传/下载的远端 fileId / remoteName，用于文件和云端条目对应。
 */
class CloudBackupManager(
    private val context: Context,
    private val dao: PhotoDao,
    private val privateAlbum: PrivateAlbumManager,
    private val store: Cloud139Store,
) {

    data class Result(
        val uploaded: Int,
        val skipped: Int,
        val failed: Int,
        val cancelled: Boolean,
        val authExpired: Boolean,
        val message: String,
    )

    data class CloudDeleteResult(val deleted: Int, val failed: Int, val message: String, val deletedFileIds: List<String> = emptyList())

    data class CloudMoveResult(
        val moved: Int,
        val failed: Int,
        val message: String,
        val movedFileIds: List<String> = emptyList(),
        val authExpired: Boolean = false,
    )

    /** 相册瘦身阶段已算出的本地照片哈希（id → 哈希+大小），供后续隐藏/删除流程直接复用 */
    data class LocalFileHash(val sha256: String, val size: Long)

    /** 首页「相册瘦身」扫描结果：ids 为云端存在同哈希副本的本地照片，totalBytes 为这些照片总大小 */
    data class LocalCloudCopyResult(
        val ids: List<Long>,
        val totalBytes: Long,
        val error: String? = null,
        val authExpired: Boolean = false,
        /** 命中照片的内容哈希（瘦身扫描时已算出，进入隐私相册时直接复用，不再重读整张文件） */
        val hashes: Map<Long, LocalFileHash> = emptyMap(),
    )

    /** 从云端「藏图备份」整理出的哈希索引，供「相册瘦身」先拉列表、选完操作方式后再比对本地照片 */
    data class CloudCopyIndex(
        val cloudHashes: Set<String>,
        val cloudSizes: Set<Long>,
        val hasUnknownSize: Boolean,
    )

    data class CloudCopyIndexResult(
        val index: CloudCopyIndex? = null,
        val error: String? = null,
        val authExpired: Boolean = false,
    )

    /** 本地媒体库照片的哈希索引（相册瘦身用：先并发于云端列表拉取，拿到云端索引后直接匹配） */
    data class LocalMediaHashEntry(val mediaId: Long, val size: Long, val sha256: String)

    data class LocalMediaHashIndex(val entries: List<LocalMediaHashEntry>)

    /** 云端「藏图备份/<分类>」下的一个文件 */
    data class CloudFile(
        val categoryLabel: String,
        val fileId: String,
        val name: String,
        val size: Long,
        val thumbnailUrl: String = "",
    ) {
        /** 是否为视频文件（「视频」分类目录，或扩展名是常见视频格式） */
        val isVideo: Boolean
            get() = categoryLabel == PhotoCategory.VIDEO.label ||
                name.substringAfterLast('.', "").lowercase() in VIDEO_EXTS
    }

    /**
     * 读取云端「藏图备份/<分类>/」下的全部文件（目录不存在返回空）。
     * 只列一次根目录找到「藏图备份」，再列一次它找到各分类目录，最后并行列各分类里的文件，
     * 避免每个分类都重新翻一遍根目录；分页大小尽量用 500 减少请求次数。
     */
    suspend fun listCloudFiles(client: Cloud139Client): List<CloudFile> = withContext(Dispatchers.IO) {
        val rootFolder = client.listAllFiles("/").firstOrNull { it.isFolder && it.name == ROOT_FOLDER }
            ?: return@withContext emptyList()
        val folderByLabel = client.listAllFiles(rootFolder.fileId)
            .filter { it.isFolder }
            .associate { it.name to it.fileId }
        val categories = PhotoCategory.entries.mapNotNull { cat ->
            folderByLabel[cat.label]?.let { cat to it }
        }
        if (categories.isEmpty()) return@withContext emptyList()
        coroutineScope {
            categories.map { (cat, folderId) ->
                async(Dispatchers.IO) {
                    client.listAllFiles(folderId)
                        .filter { !it.isFolder }
                        .map { CloudFile(cat.label, it.fileId, it.name, it.size, it.thumbnailUrl) }
                }
            }.awaitAll().flatten()
        }
    }

    // ---------------- 首页「相册瘦身」（本地 → 按云端哈希比对） ----------------

    /**
     * 只加载云端「藏图备份」的文件列表并整理成哈希索引（不比对本地照片）。
     * 「相册瘦身」弹窗打开时先调这个，让用户在等待云端列表时看到加载进度，列表就绪后再选择操作方式。
     */
    suspend fun loadCloudCopyIndex(): CloudCopyIndexResult = withContext(Dispatchers.IO) {
        val auth = store.load()
            ?: return@withContext CloudCopyIndexResult(error = "请先连接中移云盘")
        val client = Cloud139Client(auth.token, onTokenRefreshed = { t, exp -> store.updateToken(t, exp) })
        try {
            client.prepare()
        } catch (e: Cloud139Client.AuthExpiredException) {
            return@withContext CloudCopyIndexResult(error = "中移云盘授权已过期，请重新连接", authExpired = true)
        } catch (e: Exception) {
            return@withContext CloudCopyIndexResult(error = "连接中移云盘失败：${e.message ?: "网络错误"}")
        }
        val cloudFiles = try {
            listCloudFiles(client)
        } catch (e: Cloud139Client.AuthExpiredException) {
            return@withContext CloudCopyIndexResult(error = "中移云盘授权已过期，请重新连接", authExpired = true)
        } catch (e: Exception) {
            return@withContext CloudCopyIndexResult(error = "读取云端文件列表失败：${e.message ?: "网络错误"}")
        }
        // 云端只有哈希命名的文件才能按内容对应；体积用于预筛，避免对明显不在云端的照片逐张算哈希
        val cloudHashes = HashSet<String>()
        val cloudSizes = HashSet<Long>()
        var hasUnknownSize = false
        for (cf in cloudFiles) {
            val sha = HashName.shaFromName(cf.name) ?: continue
            cloudHashes.add(sha)
            if (cf.size > 0) cloudSizes.add(cf.size) else hasUnknownSize = true
        }
        if (cloudHashes.isEmpty()) {
            return@withContext CloudCopyIndexResult(error = "云端「藏图备份」里没有按哈希命名的照片")
        }
        CloudCopyIndexResult(index = CloudCopyIndex(cloudHashes, cloudSizes, hasUnknownSize))
    }

    /**
     * 「相册瘦身」的本地半边：扫描整个媒体库图片（不只是已分析入库的照片）并算出每张的 SHA-256。
     * - 已扫描入库且文件签名一致的照片：直接取库里的 photos.sha256；
     * - 库里没有哈希（历史记录）的已入库照片：当场读取文件计算，结束后批量回写缓存；
     * - 还没被藏图分析过的照片：当场读取文件计算。
     * 供界面与云端列表拉取并行执行；只读取文件，不修改任何媒体。
     */
    suspend fun buildLocalMediaHashIndex(
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): LocalMediaHashIndex = withContext(Dispatchers.IO) {
        val media = MediaStoreScanner.queryImages(context)
        if (media.isEmpty()) return@withContext LocalMediaHashIndex(emptyList())
        val cachedByMediaId = runCatching { dao.getPhotoHashInfos().associateBy { it.mediaId } }
            .getOrDefault(emptyMap())

        val entries = Collections.synchronizedList(ArrayList<LocalMediaHashEntry>(media.size))
        val pendingUpdates = Collections.synchronizedList(ArrayList<PhotoHashUpdate>())
        val done = AtomicInteger(0)
        val semaphore = Semaphore(HASH_CONCURRENCY)
        onProgress(0, media.size)
        coroutineScope {
            for (item in media) {
                launch(Dispatchers.IO) {
                    semaphore.withPermit {
                        try {
                            val cached = cachedByMediaId[item.id]
                            val sameSignature = cached != null && cached.signature == item.signature
                            val cachedSha = cached?.sha256?.takeIf {
                                sameSignature && it.length == 64 && it.all { c -> c in '0'..'9' || c in 'a'..'f' }
                            }
                            val sha = if (cachedSha != null) {
                                cachedSha
                            } else {
                                val computed = runCatching {
                                    HashName.hashMedia(context, item.uri, item.dataPath, item.displayName, null)
                                }.getOrNull()
                                if (computed != null && sameSignature) {
                                    // 已入库但之前没算过哈希：回写缓存，下次瘦身直接从库里取
                                    pendingUpdates.add(PhotoHashUpdate(item.id, item.signature, computed.sha256))
                                }
                                computed?.sha256
                            }
                            if (sha != null) entries.add(LocalMediaHashEntry(item.id, item.size, sha))
                        } finally {
                            onProgress(done.incrementAndGet(), media.size)
                        }
                    }
                }
            }
        }
        if (pendingUpdates.isNotEmpty()) {
            try {
                dao.setSha256Batch(pendingUpdates.toList())
            } catch (e: Exception) {
                Log.w(TAG, "回写照片内容哈希失败", e)
            }
        }
        LocalMediaHashIndex(entries.toList())
    }

    /** 把本地哈希索引与云端「藏图备份」索引做匹配（纯内存计算，瞬间完成） */
    fun matchCloudCopy(index: CloudCopyIndex, local: LocalMediaHashIndex): LocalCloudCopyResult {
        val matched = local.entries.filter {
            it.size > 0 && (index.hasUnknownSize || it.size in index.cloudSizes) && it.sha256 in index.cloudHashes
        }
        return LocalCloudCopyResult(
            ids = matched.map { it.mediaId },
            totalBytes = matched.sumOf { it.size },
            hashes = matched.associate { it.mediaId to LocalFileHash(it.sha256, it.size) },
        )
    }

    // ---------------- 上传到云端（本地 → 云端） ----------------

    suspend fun backup(
        onProgress: (done: Int, total: Int) -> Unit,
        isCancelled: () -> Boolean,
        preloadedCloudFiles: List<CloudFile>? = null,
        skipCloudDeleted: Boolean = false,
        onUploaded: (CloudFile) -> Unit = {},
    ): Result = withContext(Dispatchers.IO) {
        val auth = store.load()
            ?: return@withContext Result(0, 0, 0, false, false, "请先连接中移云盘")
        val items = dao.getHidden()
        if (items.isEmpty()) {
            return@withContext Result(0, 0, 0, false, false, "隐私相册里没有可备份的照片")
        }
        if (!privateAlbum.canAccessHiddenFiles()) {
            return@withContext Result(0, 0, 0, false, false, "云备份需要 root 或授权 Pictures 目录（用于读写隐藏原图）")
        }

        val client = Cloud139Client(auth.token, onTokenRefreshed = { t, exp -> store.updateToken(t, exp) })
        try {
            client.prepare()
        } catch (e: Cloud139Client.AuthExpiredException) {
            Log.w(TAG, "中移云盘上传：prepare 授权失效", e)
            return@withContext Result(0, 0, 0, false, true, "中移云盘授权已过期，请重新连接后再上传")
        } catch (e: Exception) {
            return@withContext Result(0, 0, 0, false, false, "连接中移云盘失败：${e.message ?: "网络错误"}")
        }

        // 以实时云端列表判断哪些本地照片还没备份；从云备份面板发起时直接沿用面板刚拉到的列表，不再重复请求
        val cloudFiles = preloadedCloudFiles ?: try {
            listCloudFiles(client)
        } catch (e: Cloud139Client.AuthExpiredException) {
            return@withContext Result(0, 0, 0, false, true, "中移云盘授权已过期，请重新连接后再上传")
        } catch (e: Exception) {
            return@withContext Result(0, 0, 0, false, false, "读取云端文件列表失败：${e.message ?: "网络错误"}")
        }
        // 备份记录按 mediaId 关联；restore 后旧记录可能残留，负数 id 复用时会撞上别的照片，
        // 这里只保留与当前隐藏文件（内容哈希/大小）对得上的记录，防止新保存的照片被误判为「已上传过」而跳过自动上传
        val allRecords = dao.getCloudBackups().associateBy { it.mediaId }
        val records = HashMap<Long, CloudBackupEntity>()
        for (item in items) {
            val rec = allRecords[item.mediaId] ?: continue
            if (backupRecordMatchesItem(rec, item)) records[item.mediaId] = rec
        }
        // 从没上传过，但云端已经有相同哈希的文件（其他设备传过）：来源直接标为「云端下载」，之后跟随云端删除
        val matchedFromCloud = localItemsMatchedCloudByHash(items, records, cloudFiles)
        if (matchedFromCloud.isNotEmpty()) {
            matchedFromCloud.map { it.hiddenPath }.chunked(500).forEach { paths ->
                dao.setHiddenSource(paths, HiddenPhotoEntity.SOURCE_CLOUD)
            }
            Log.i(TAG, "中移云盘上传：${matchedFromCloud.size} 张本地照片云端已有相同哈希，来源标为云端下载")
        }
        val pending = pendingUploadItems(items, records, cloudFiles, skipCloudDeleted)
        val skipped = items.size - pending.size
        if (pending.isEmpty()) {
            val msg = if (skipCloudDeleted) "没有需要自动上传的新照片" else "本地照片已全部在云端"
            return@withContext Result(0, skipped, 0, false, false, msg)
        }

        // 顺序解析根目录与各分类目录（云端目录可能已被删光，需要重建）
        val folderIds = HashMap<String, String>()
        try {
            val rootId = client.ensureFolder("/", ROOT_FOLDER)
            Log.i(TAG, "中移云盘上传：根目录 $ROOT_FOLDER -> $rootId")
            for (cat in pending.map { it.photoCategory }.distinct()) {
                folderIds[cat.key] = client.ensureFolder(rootId, cat.label)
                Log.i(TAG, "中移云盘上传：分类目录 ${cat.label} -> ${folderIds[cat.key]}")
            }
        } catch (e: Cloud139Client.AuthExpiredException) {
            Log.w(TAG, "中移云盘上传：准备目录授权失效", e)
            return@withContext Result(0, skipped, 0, false, true, "中移云盘授权已过期，请重新连接后再上传")
        } catch (e: Exception) {
            return@withContext Result(0, skipped, 0, false, false, "准备云盘目录失败：${e.message ?: "网络错误"}")
        }

        Log.i(TAG, "中移云盘上传开始：待传 ${pending.size} 张，跳过 $skipped 张")
        val done = AtomicInteger(0)
        val uploaded = AtomicInteger(0)
        val failed = AtomicInteger(0)
        val cancelled = AtomicBoolean(false)
        val authExpired = AtomicBoolean(false)
        val firstError = AtomicReference<String?>(null)
        val tmpDir = File(context.cacheDir, "cloud139_tmp").apply { mkdirs() }
        val semaphore = Semaphore(UPLOAD_CONCURRENCY)
        onProgress(0, pending.size)

        coroutineScope {
            for (item in pending) {
                launch(Dispatchers.IO) {
                    semaphore.withPermit {
                        if (authExpired.get()) return@withPermit
                        if (isCancelled()) {
                            cancelled.set(true)
                            return@withPermit
                        }
                        val tmp = File(tmpDir, "${item.mediaId}.tmp")
                        try {
                            if (!privateAlbum.exportHiddenToTemp(item, tmp)) {
                                failed.incrementAndGet()
                                firstError.compareAndSet(null, "读取「${item.displayName}」失败")
                                return@withPermit
                            }
                            val size = tmp.length()
                            // 以实际文件内容计算哈希：文件名里的哈希可能过期（如文件被替换过），
                            // 若直接拿文件名哈希上报，中移云盘会返回 04010327「文件内容摘要值不匹配」
                            val hiddenName = hiddenFileName(item)
                            val knownSha = HashName.shaFromName(hiddenName)
                            val sha = HashName.sha256File(tmp)
                            val uploadName = if (knownSha != null && knownSha == sha) {
                                hiddenName
                            } else {
                                HashName.fileName(
                                    sha,
                                    HashName.extFromName(hiddenName) ?: HashName.extFromName(item.displayName) ?: "jpg",
                                )
                            }
                            val folderId = folderIds[item.photoCategory.key]
                                ?: throw Cloud139Client.CloudException("缺少分类目录：${item.photoCategory.label}")
                            var lastError: Exception? = null
                            var result: Cloud139Client.UploadResult? = null
                            for (attempt in 0 until 2) {
                                if (authExpired.get() || isCancelled()) break
                                try {
                                    result = client.uploadFile(folderId, uploadName, tmp, sha)
                                    lastError = null
                                    break
                                } catch (e: Cloud139Client.AuthExpiredException) {
                                    throw e
                                } catch (e: Exception) {
                                    lastError = e
                                    if (attempt == 0) delay(800)
                                }
                            }
                            if (result == null) throw lastError ?: Cloud139Client.CloudException("上传失败")
                            dao.upsertCloudBackup(
                                CloudBackupEntity(
                                    mediaId = item.mediaId,
                                    name = item.displayName,
                                    size = size,
                                    sha256 = sha,
                                    category = item.category,
                                    remoteFileId = result.fileId,
                                    remoteName = result.remoteName,
                                    backedUpAt = System.currentTimeMillis(),
                                ),
                            )
                            uploaded.incrementAndGet()
                            // 通知界面把这张即时并入云端列表，顶部「已上传 x/xx」和进度条立刻刷新，不用等结束后的整表刷新
                            runCatching {
                                onUploaded(
                                    CloudFile(
                                        categoryLabel = item.photoCategory.label,
                                        fileId = result.fileId,
                                        name = result.remoteName.ifBlank { uploadName },
                                        size = size,
                                    ),
                                )
                            }
                        } catch (e: Cloud139Client.AuthExpiredException) {
                            authExpired.set(true)
                            firstError.compareAndSet(null, e.message ?: "中移云盘授权已失效")
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            failed.incrementAndGet()
                            firstError.compareAndSet(null, e.message ?: "上传失败")
                            Log.w(TAG, "中移云盘上传失败：${item.displayName}", e)
                        } finally {
                            tmp.delete()
                            val d = done.incrementAndGet()
                            onProgress(d, pending.size)
                        }
                    }
                }
            }
        }

        val wasCancelled = (cancelled.get() || isCancelled()) && !authExpired.get()
        val message = when {
            authExpired.get() ->
                "中移云盘授权已过期，请重新连接后继续（本次已传 ${uploaded.get()} 张）"
            wasCancelled ->
                "已停止上传：本次上传 ${uploaded.get()} 张，失败 ${failed.get()} 张"
            failed.get() > 0 ->
                "上传完成：成功 ${uploaded.get()} 张，失败 ${failed.get()} 张（${firstError.get() ?: "未知错误"}）"
            else ->
                "上传完成：上传 ${uploaded.get()} 张"
        }
        Result(uploaded.get(), skipped, failed.get(), wasCancelled, authExpired.get(), message)
    }

    // ---------------- 从云端下载（云端 → 本地隐私相册） ----------------

    suspend fun download(
        onProgress: (done: Int, total: Int) -> Unit,
        isCancelled: () -> Boolean,
        preloadedCloudFiles: List<CloudFile>? = null,
    ): Result = withContext(Dispatchers.IO) {
        val auth = store.load()
            ?: return@withContext Result(0, 0, 0, false, false, "请先连接中移云盘")
        if (!privateAlbum.canAccessHiddenFiles()) {
            return@withContext Result(0, 0, 0, false, false, "云备份需要 root 或授权 Pictures 目录（用于读写隐藏原图）")
        }
        val items = dao.getHidden()
        val records = dao.getCloudBackups().associateBy { it.mediaId }

        val client = Cloud139Client(auth.token, onTokenRefreshed = { t, exp -> store.updateToken(t, exp) })
        try {
            client.prepare()
        } catch (e: Cloud139Client.AuthExpiredException) {
            return@withContext Result(0, 0, 0, false, true, "中移云盘授权已过期，请重新连接后再下载")
        } catch (e: Exception) {
            return@withContext Result(0, 0, 0, false, false, "连接中移云盘失败：${e.message ?: "网络错误"}")
        }

        // 从云备份面板发起时直接沿用面板刚拉到的列表，不再重复请求
        val cloudFiles = preloadedCloudFiles ?: try {
            listCloudFiles(client)
        } catch (e: Cloud139Client.AuthExpiredException) {
            return@withContext Result(0, 0, 0, false, true, "中移云盘授权已过期，请重新连接后再下载")
        } catch (e: Exception) {
            return@withContext Result(0, 0, 0, false, false, "读取云端文件列表失败：${e.message ?: "网络错误"}")
        }
        if (cloudFiles.isEmpty()) {
            return@withContext Result(0, 0, 0, false, false, "云端「藏图备份」里没有可下载的照片")
        }
        val localIds = buildLocalIdentifiers(items, records)
        val seenHashNames = HashSet<String>()
        val pending = cloudFiles.filter { cf ->
            cloudIdentifiersOf(cf).none { it in localIds }
        }.filter { cf ->
            // 同一内容（同哈希文件名）在云端不同分类里出现多次时只下载一份
            !HashName.isHashName(cf.name) || seenHashNames.add(cf.name)
        }
        val skipped = cloudFiles.size - pending.size
        if (pending.isEmpty()) {
            return@withContext Result(0, skipped, 0, false, false, "云端照片都已下载到本地")
        }

        Log.i(TAG, "中移云盘下载开始：待下载 ${pending.size} 张，跳过 $skipped 张")
        val existingMin = items.minOfOrNull { it.mediaId } ?: 0L
        val nextSyntheticId = AtomicLong(if (existingMin < 0) existingMin - 1 else -1L)
        val done = AtomicInteger(0)
        val downloaded = AtomicInteger(0)
        val failed = AtomicInteger(0)
        val cancelled = AtomicBoolean(false)
        val authExpired = AtomicBoolean(false)
        val firstError = AtomicReference<String?>(null)
        val tmpDir = File(context.cacheDir, "cloud139_tmp").apply { mkdirs() }
        val semaphore = Semaphore(DOWNLOAD_CONCURRENCY)
        // 逐张落库会每下载一张就触发一次隐私相册整表刷新，文件越多越慢；
        // 攒成小批（25 张或约 1 秒）后一次事务落库，界面刷新频率与本地照片数量解耦。
        val flushMutex = Mutex()
        val pendingDownloads = ArrayList<Pair<HiddenPhotoEntity, CloudBackupEntity>>()
        var lastFlushAt = System.currentTimeMillis()
        suspend fun flushDownloads(force: Boolean) {
            flushMutex.withLock {
                val batch = synchronized(pendingDownloads) {
                    if (pendingDownloads.isEmpty()) return
                    if (!force && pendingDownloads.size < 25 && System.currentTimeMillis() - lastFlushAt < 1000) return
                    val copy = ArrayList(pendingDownloads)
                    pendingDownloads.clear()
                    lastFlushAt = System.currentTimeMillis()
                    copy
                }
                runCatching { dao.commitCloudDownloads(batch.map { it.first }, batch.map { it.second }) }
                    .onFailure { Log.w(TAG, "云端下载批量落库失败（${batch.size} 张）", it) }
            }
        }
        onProgress(0, pending.size)

        coroutineScope {
            for (cf in pending) {
                launch(Dispatchers.IO) {
                    semaphore.withPermit {
                        if (authExpired.get()) return@withPermit
                        if (isCancelled()) {
                            cancelled.set(true)
                            return@withPermit
                        }
                        val tmp = File(tmpDir, "dl_${System.nanoTime()}.tmp")
                        try {
                            var lastError: Exception? = null
                            var ok = false
                            for (attempt in 0 until 2) {
                                if (authExpired.get() || isCancelled()) break
                                try {
                                    client.downloadFile(cf.fileId, tmp)
                                    ok = true
                                    lastError = null
                                    break
                                } catch (e: Cloud139Client.AuthExpiredException) {
                                    throw e
                                } catch (e: Exception) {
                                    lastError = e
                                    tmp.delete()
                                    if (attempt == 0) delay(800)
                                }
                            }
                            if (!ok) throw lastError ?: Cloud139Client.CloudException("下载失败")
                            val categoryKey = PhotoCategory.entries.firstOrNull { it.label == cf.categoryLabel }?.key
                                ?: PhotoCategory.OTHER.key
                            val mediaId = nextSyntheticId.getAndDecrement()
                            val row = privateAlbum.importHiddenFromTemp(tmp, cf.categoryLabel, cf.name, categoryKey, mediaId)
                                ?: throw Cloud139Client.CloudException("写入隐私相册失败")
                            val backup = CloudBackupEntity(
                                mediaId = row.mediaId,
                                name = row.displayName,
                                size = row.size,
                                sha256 = HashName.shaFromName(cf.name) ?: "",
                                category = row.category,
                                remoteFileId = cf.fileId,
                                remoteName = cf.name,
                                backedUpAt = System.currentTimeMillis(),
                            )
                            synchronized(pendingDownloads) { pendingDownloads.add(row to backup) }
                            downloaded.incrementAndGet()
                            flushDownloads(force = false)
                        } catch (e: Cloud139Client.AuthExpiredException) {
                            authExpired.set(true)
                            firstError.compareAndSet(null, e.message ?: "中移云盘授权已失效")
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            failed.incrementAndGet()
                            firstError.compareAndSet(null, e.message ?: "下载失败")
                            Log.w(TAG, "中移云盘下载失败：${cf.name}", e)
                        } finally {
                            tmp.delete()
                            val d = done.incrementAndGet()
                            onProgress(d, pending.size)
                        }
                    }
                }
            }
        }

        flushDownloads(force = true)
        if (downloaded.get() > 0) runCatching { privateAlbum.writeHiddenManifest() }
        val wasCancelled = (cancelled.get() || isCancelled()) && !authExpired.get()
        val message = when {
            authExpired.get() ->
                "中移云盘授权已过期，请重新连接后继续（本次已下载 ${downloaded.get()} 张）"
            wasCancelled ->
                "已停止下载：本次下载 ${downloaded.get()} 张，失败 ${failed.get()} 张"
            failed.get() > 0 ->
                "下载完成：成功 ${downloaded.get()} 张，失败 ${failed.get()} 张（${firstError.get() ?: "未知错误"}）"
            else ->
                "下载完成：下载 ${downloaded.get()} 张"
        }
        Result(downloaded.get(), skipped, failed.get(), wasCancelled, authExpired.get(), message)
    }

    /**
     * 删除这些本地照片对应的云端备份（移到中移云盘回收站）。
     * 优先用本地 cloud_backups 记录里的 remoteFileId 直接删除，不再先整页拉云端列表（省掉几秒）；
     * 只有没有记录的少数照片才回退到拉列表按名称+大小匹配。
     */
    suspend fun deleteCloudCopies(
        items: List<HiddenPhotoEntity>,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): CloudDeleteResult = withContext(Dispatchers.IO) {
        if (items.isEmpty()) return@withContext CloudDeleteResult(0, 0, "")
        val auth = store.load()
            ?: return@withContext CloudDeleteResult(0, items.size, "未连接中移云盘，云端备份未删除")
        val client = Cloud139Client(auth.token, onTokenRefreshed = { t, exp -> store.updateToken(t, exp) })
        try {
            client.prepare()
        } catch (e: Cloud139Client.AuthExpiredException) {
            return@withContext CloudDeleteResult(0, items.size, "中移云盘授权已过期，云端备份未删除")
        } catch (e: Exception) {
            return@withContext CloudDeleteResult(0, items.size, "连接中移云盘失败，云端备份未删除：${e.message ?: "网络错误"}")
        }
        val records = dao.getCloudBackups().associateBy { it.mediaId }
        val fileIds = LinkedHashSet<String>()
        val matchedItemIds = ArrayList<Long>()
        val unresolved = ArrayList<HiddenPhotoEntity>()
        for (item in items) {
            val fid = records[item.mediaId]?.remoteFileId?.takeIf { it.isNotBlank() }
            if (fid != null) {
                fileIds.add(fid)
                matchedItemIds.add(item.mediaId)
            } else {
                unresolved.add(item)
            }
        }
        if (unresolved.isNotEmpty()) {
            // 极少数没有本地记录的照片：只能拉一次云端列表按名称+大小匹配
            val cloudFiles = try {
                listCloudFiles(client)
            } catch (e: Cloud139Client.AuthExpiredException) {
                return@withContext CloudDeleteResult(0, items.size, "中移云盘授权已过期，云端备份未删除")
            } catch (e: Exception) {
                if (fileIds.isEmpty()) {
                    return@withContext CloudDeleteResult(0, items.size, "读取云端文件列表失败，云端备份未删除：${e.message ?: "网络错误"}")
                }
                emptyList()
            }
            for (item in unresolved) {
                val keys = localKeysOf(item, records[item.mediaId]).toSet()
                val matched = cloudFiles.filter { cf -> cloudIdentifiersOf(cf).any { it in keys } }
                if (matched.isNotEmpty()) {
                    matchedItemIds.add(item.mediaId)
                    matched.forEach { fileIds.add(it.fileId) }
                }
            }
        }
        if (fileIds.isEmpty()) {
            return@withContext CloudDeleteResult(0, 0, "云端没有对应备份")
        }
        // 还有别的本地照片共用同一个云端文件时不能删，否则那张照片的云端备份会一起消失
        val remainingFileIds = referencedRemoteFileIds(
            dao.getHidden(),
            dao.getCloudBackups().associateBy { it.mediaId },
        )
        val sharedProtected = fileIds.filter { it in remainingFileIds }
        val deletableIds = fileIds.filter { it !in remainingFileIds }
        if (deletableIds.isEmpty()) {
            return@withContext CloudDeleteResult(0, 0, "云端备份仍被其他照片共用，已保留")
        }
        var deleted = 0
        var failed = 0
        var firstError: String? = null
        var authExpired = false
        val deletedIds = ArrayList<String>()
        val totalFiles = deletableIds.size
        onProgress(0, totalFiles)
        for (chunk in deletableIds.chunked(100)) {
            try {
                client.deleteFiles(chunk)
                deleted += chunk.size
                deletedIds.addAll(chunk)
            } catch (e: Cloud139Client.AuthExpiredException) {
                authExpired = true
                failed += chunk.size
                firstError = e.message ?: "中移云盘授权已失效"
                Log.w(TAG, "中移云盘删除授权失效", e)
                break
            } catch (e: Exception) {
                failed += chunk.size
                firstError = e.message ?: "删除失败"
                Log.w(TAG, "中移云盘删除失败", e)
            }
            onProgress(deleted + failed, totalFiles)
        }
        if (deleted > 0 && failed == 0 && matchedItemIds.isNotEmpty()) {
            matchedItemIds.chunked(500).forEach { dao.deleteCloudBackups(it) }
        }
        val protectedNote = if (sharedProtected.isNotEmpty()) "（${sharedProtected.size} 张仍被其他照片共用，已保留）" else ""
        val message = when {
            authExpired -> "中移云盘授权已过期，云端备份未删除"
            failed == 0 -> "已同时删除云端备份 $deleted 张$protectedNote"
            deleted == 0 -> "云端备份删除失败：${firstError ?: "未知错误"}"
            else -> "云端备份已删除 $deleted 张，$failed 张失败（${firstError ?: "未知错误"}）"
        }
        CloudDeleteResult(deleted, failed, message, deletedIds)
    }

    /**
     * 隐私相册本地移动分组后，把已上传云端的照片在云端也移动到对应的分类目录：
     * 云端「藏图备份/<新分类>/<原哈希文件名>」，只移动云端仍然存在的文件，已在目标目录的跳过。
     * [items] 传移动前的本地记录（旧分类用于匹配云端旧目录里的文件）。
     */
    suspend fun moveCloudCopiesToCategory(
        items: List<HiddenPhotoEntity>,
        target: PhotoCategory,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): CloudMoveResult = withContext(Dispatchers.IO) {
        if (items.isEmpty()) return@withContext CloudMoveResult(0, 0, "")
        val auth = store.load()
            ?: return@withContext CloudMoveResult(0, 0, "未连接中移云盘，云端备份未移动")
        val client = Cloud139Client(auth.token, onTokenRefreshed = { t, exp -> store.updateToken(t, exp) })
        try {
            client.prepare()
        } catch (e: Cloud139Client.AuthExpiredException) {
            return@withContext CloudMoveResult(0, 0, "中移云盘授权已过期，云端备份未移动", authExpired = true)
        } catch (e: Exception) {
            return@withContext CloudMoveResult(0, 0, "连接中移云盘失败，云端备份未移动：${e.message ?: "网络错误"}")
        }
        val cloudFiles = try {
            listCloudFiles(client)
        } catch (e: Cloud139Client.AuthExpiredException) {
            return@withContext CloudMoveResult(0, 0, "中移云盘授权已过期，云端备份未移动", authExpired = true)
        } catch (e: Exception) {
            return@withContext CloudMoveResult(0, 0, "读取云端文件列表失败，云端备份未移动：${e.message ?: "网络错误"}")
        }
        if (cloudFiles.isEmpty()) return@withContext CloudMoveResult(0, 0, "")
        val records = dao.getCloudBackups().associateBy { it.mediaId }
        val toMoveIds = LinkedHashSet<String>()
        val alreadyIds = HashSet<String>()
        for (item in items) {
            val keys = localKeysOf(item, records[item.mediaId]).toSet()
            val matched = cloudFiles.filter { cf -> cloudIdentifiersOf(cf).any { it in keys } }
            for (cf in matched) {
                if (cf.categoryLabel == target.label) alreadyIds.add(cf.fileId) else toMoveIds.add(cf.fileId)
            }
        }
        if (toMoveIds.isEmpty()) {
            val msg = if (alreadyIds.isNotEmpty()) "云端备份已在「${target.label}」" else ""
            return@withContext CloudMoveResult(0, 0, msg)
        }
        val rootFolderId = try {
            client.findFolder("/", ROOT_FOLDER)
        } catch (e: Cloud139Client.AuthExpiredException) {
            return@withContext CloudMoveResult(0, 0, "中移云盘授权已过期，云端备份未移动", authExpired = true)
        } catch (e: Exception) {
            return@withContext CloudMoveResult(0, 0, "读取云端目录失败，云端备份未移动：${e.message ?: "网络错误"}")
        } ?: return@withContext CloudMoveResult(0, 0, "未找到云端「$ROOT_FOLDER」目录，云端备份未移动")
        val targetFolderId = try {
            client.ensureFolder(rootFolderId, target.label)
        } catch (e: Cloud139Client.AuthExpiredException) {
            return@withContext CloudMoveResult(0, 0, "中移云盘授权已过期，云端备份未移动", authExpired = true)
        } catch (e: Exception) {
            return@withContext CloudMoveResult(0, 0, "创建云端分类目录失败，云端备份未移动：${e.message ?: "网络错误"}")
        }
        val ids = toMoveIds.toList()
        var moved = 0
        var failed = 0
        var firstError: String? = null
        var authExpired = false
        val movedIds = ArrayList<String>()
        onProgress(0, ids.size)
        for (chunk in ids.chunked(50)) {
            try {
                client.moveFiles(chunk, targetFolderId)
                moved += chunk.size
                movedIds.addAll(chunk)
            } catch (e: Cloud139Client.AuthExpiredException) {
                authExpired = true
                failed += chunk.size
                firstError = e.message ?: "中移云盘授权已失效"
                Log.w(TAG, "中移云盘移动授权失效", e)
                break
            } catch (e: Exception) {
                failed += chunk.size
                firstError = e.message ?: "移动失败"
                Log.w(TAG, "中移云盘移动失败", e)
            }
            onProgress(moved + failed, ids.size)
        }
        val message = when {
            authExpired -> "中移云盘授权已过期，云端备份未移动"
            failed == 0 -> "云端备份已同步移动 $moved 张"
            moved == 0 -> "云端备份移动失败：${firstError ?: "未知错误"}"
            else -> "云端备份已移动 $moved 张，$failed 张失败（${firstError ?: "未知错误"}）"
        }
        CloudMoveResult(moved, failed, message, movedIds, authExpired)
    }

    /**
     * 云端浏览多选移动分组：把选中的云端文件移动到「藏图备份/<目标分类>/」，
     * 已在目标分类的跳过；只移动云端仍存在的选中文件。
     */
    suspend fun moveCloudFilesToCategory(
        files: List<CloudFile>,
        target: PhotoCategory,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): CloudMoveResult = withContext(Dispatchers.IO) {
        if (files.isEmpty()) return@withContext CloudMoveResult(0, 0, "没有选中照片")
        // 视频是独立分组：既不把图片移进「视频」，也禁止移动视频本身
        if (target == PhotoCategory.VIDEO || files.any { it.isVideo }) {
            return@withContext CloudMoveResult(0, files.size, "视频暂不支持移动分组")
        }
        val pending = files.filter { it.categoryLabel != target.label }
        val skipped = files.size - pending.size
        if (pending.isEmpty()) {
            return@withContext CloudMoveResult(0, 0, "选中的 $skipped 张云端照片已在「${target.label}」分组")
        }
        val auth = store.load()
            ?: return@withContext CloudMoveResult(0, 0, "请先连接中移云盘")
        val client = Cloud139Client(auth.token, onTokenRefreshed = { t, exp -> store.updateToken(t, exp) })
        try {
            client.prepare()
        } catch (e: Cloud139Client.AuthExpiredException) {
            return@withContext CloudMoveResult(0, 0, "中移云盘授权已过期，请重新连接", authExpired = true)
        } catch (e: Exception) {
            return@withContext CloudMoveResult(0, 0, "连接中移云盘失败：${e.message ?: "网络错误"}")
        }
        val rootFolderId = try {
            client.findFolder("/", ROOT_FOLDER)
        } catch (e: Cloud139Client.AuthExpiredException) {
            return@withContext CloudMoveResult(0, 0, "中移云盘授权已过期，请重新连接", authExpired = true)
        } catch (e: Exception) {
            return@withContext CloudMoveResult(0, 0, "读取云端目录失败：${e.message ?: "网络错误"}")
        } ?: return@withContext CloudMoveResult(0, 0, "未找到云端「$ROOT_FOLDER」目录")
        val targetFolderId = try {
            client.ensureFolder(rootFolderId, target.label)
        } catch (e: Cloud139Client.AuthExpiredException) {
            return@withContext CloudMoveResult(0, 0, "中移云盘授权已过期，请重新连接", authExpired = true)
        } catch (e: Exception) {
            return@withContext CloudMoveResult(0, 0, "创建云端分类目录失败：${e.message ?: "网络错误"}")
        }
        val ids = pending.map { it.fileId }
        var moved = 0
        var failed = 0
        var firstError: String? = null
        var authExpired = false
        val movedIds = ArrayList<String>()
        onProgress(0, ids.size)
        for (chunk in ids.chunked(50)) {
            try {
                client.moveFiles(chunk, targetFolderId)
                moved += chunk.size
                movedIds.addAll(chunk)
            } catch (e: Cloud139Client.AuthExpiredException) {
                authExpired = true
                failed += chunk.size
                firstError = e.message ?: "中移云盘授权已失效"
                Log.w(TAG, "中移云盘云端移动授权失效", e)
                break
            } catch (e: Exception) {
                failed += chunk.size
                firstError = e.message ?: "移动失败"
                Log.w(TAG, "中移云盘云端移动失败", e)
            }
            onProgress(moved + failed, ids.size)
        }
        val message = when {
            authExpired -> "中移云盘授权已过期，请重新连接"
            failed == 0 && skipped > 0 -> "云端已移动 $moved 张到「${target.label}」，$skipped 张无需移动"
            failed == 0 -> "云端已移动 $moved 张到「${target.label}」"
            moved == 0 -> "云端移动失败：${firstError ?: "未知错误"}"
            else -> "云端已移动 $moved 张到「${target.label}」，$failed 张失败（${firstError ?: "未知错误"}）"
        }
        CloudMoveResult(moved, failed, message, movedIds, authExpired)
    }

    companion object {
        private const val TAG = "CangTu"
        const val ROOT_FOLDER = "藏图备份"
        private val VIDEO_EXTS = setOf("mp4", "mkv", "mov", "webm", "3gp", "m4v", "avi")
        // 上传 4 并发、下载 8 并发（之前上传降为 2 并发是误以为是中移云盘限流，实际是 04010327 错误码被误判为授权过期）
        private const val UPLOAD_CONCURRENCY = 4
        private const val DOWNLOAD_CONCURRENCY = 8
        // 首页「相册瘦身」计算本地照片哈希的并发数
        private const val HASH_CONCURRENCY = 4

        // ---- 本地照片与云端文件的对应关系（供 UI 计数与上传/下载判断共用） ----

        private fun hiddenFileName(item: HiddenPhotoEntity): String = item.hiddenPath.substringAfterLast('/')

        /** 备份记录是否确实对应这张隐藏照片：大小一致，且（能取到哈希名时）内容哈希一致 */
        private fun backupRecordMatchesItem(rec: CloudBackupEntity, item: HiddenPhotoEntity): Boolean {
            if (rec.size > 0 && item.size > 0 && rec.size != item.size) return false
            val itemSha = HashName.shaFromName(hiddenFileName(item))
            if (itemSha != null && rec.sha256.isNotBlank() && !rec.sha256.equals(itemSha, ignoreCase = true)) {
                return false
            }
            return true
        }

        private fun cloudKey(label: String, name: String, size: Long): String = "n\u0001$label\u0001$name\u0001$size"

        /** 哈希文件名全局匹配：不区分分类，同一张图在多台设备上被分到不同分组也能对应上 */
        private fun hashKey(name: String, size: Long): String = "h\u0001$name\u0001$size"

        private fun fileKey(fileId: String, size: Long): String = "id\u0001$fileId\u0001$size"

        /**
         * 本地照片对应的云文件标识：隐藏文件名+大小（新文件即哈希名）、哈希名全局标识、
         * 旧版按显示名上传的兼容标识、记录里的云端名+大小、记录里的 fileId+大小。
         */
        fun localKeysOf(item: HiddenPhotoEntity, record: CloudBackupEntity?): List<String> {
            val label = item.photoCategory.label
            val fileName = hiddenFileName(item)
            val keys = ArrayList<String>(6)
            fun add(k: String) {
                if (k !in keys) keys.add(k)
            }
            add(cloudKey(label, fileName, item.size))
            if (HashName.isHashName(fileName)) add(hashKey(fileName, item.size))
            add(cloudKey(label, item.displayName, item.size))
            record?.remoteName?.takeIf { it.isNotBlank() }?.let { rn ->
                add(cloudKey(label, rn, item.size))
                if (HashName.isHashName(rn)) add(hashKey(rn, item.size))
            }
            record?.remoteFileId?.takeIf { it.isNotBlank() }?.let { fid ->
                add(fileKey(fid, item.size))
            }
            return keys
        }

        fun cloudIdentifiersOf(cf: CloudFile): List<String> {
            val keys = ArrayList<String>(3)
            keys.add(cloudKey(cf.categoryLabel, cf.name, cf.size))
            keys.add(fileKey(cf.fileId, cf.size))
            if (HashName.isHashName(cf.name)) keys.add(hashKey(cf.name, cf.size))
            return keys
        }

        fun buildLocalIdentifiers(items: List<HiddenPhotoEntity>, records: Map<Long, CloudBackupEntity>): Set<String> {
            val set = HashSet<String>(items.size * 3)
            for (item in items) set.addAll(localKeysOf(item, records[item.mediaId]))
            return set
        }

        fun buildCloudIdentifiers(files: List<CloudFile>): Set<String> {
            val set = HashSet<String>(files.size * 3)
            for (f in files) set.addAll(cloudIdentifiersOf(f))
            return set
        }

        /** 这些本地照片的备份记录所引用的云端 fileId（用于判断云端文件是否还被其他照片共用） */
        fun referencedRemoteFileIds(
            items: List<HiddenPhotoEntity>,
            records: Map<Long, CloudBackupEntity>,
        ): Set<String> {
            val out = HashSet<String>()
            for (item in items) {
                records[item.mediaId]?.remoteFileId?.takeIf { it.isNotBlank() }?.let { out.add(it) }
            }
            return out
        }

        /**
         * 找出「来源：云端下载」但云端列表里已经没有对应文件的本地照片（用于静默移入回收站）。
         * 本机隐藏的照片（source=LOCAL）无论云端如何变化都不在此列。
         */
        fun cloudOriginalsMissingFromCloud(
            items: List<HiddenPhotoEntity>,
            records: Map<Long, CloudBackupEntity>,
            cloudFiles: List<CloudFile>,
        ): List<HiddenPhotoEntity> {
            val cloudOriginals = items.filter { it.source == HiddenPhotoEntity.SOURCE_CLOUD }
            if (cloudOriginals.isEmpty()) return emptyList()
            val cloudIds = buildCloudIdentifiers(cloudFiles)
            return cloudOriginals.filter { item ->
                localKeysOf(item, records[item.mediaId]).none { it in cloudIds }
            }
        }

        /**
         * 找出「本机来源、成功上传过（有备份记录）、但现在云端已经找不到」的照片。
         * 需要用户在云备份弹窗点「删除不在云端的照片」才会移入回收站；从没上传过的照片不在其中。
         */
        fun uploadedLocalsMissingFromCloud(
            items: List<HiddenPhotoEntity>,
            records: Map<Long, CloudBackupEntity>,
            cloudFiles: List<CloudFile>,
        ): List<HiddenPhotoEntity> {
            if (items.none { it.source == HiddenPhotoEntity.SOURCE_LOCAL && records[it.mediaId] != null }) {
                return emptyList()
            }
            val cloudIds = buildCloudIdentifiers(cloudFiles)
            return items.filter { item ->
                if (item.source != HiddenPhotoEntity.SOURCE_LOCAL) return@filter false
                val rec = records[item.mediaId] ?: return@filter false
                localKeysOf(item, rec).none { it in cloudIds }
            }
        }

        /**
         * 本次要上传的本地照片：云端还没有对应文件的。
         * skipCloudDeleted=true（隐藏后的自动上传）时只上传从没有过上传记录的照片，
         * 「上传过但云端已删除」的照片不自动重传，由用户手动点「上传到云端」处理。
         */
        fun pendingUploadItems(
            items: List<HiddenPhotoEntity>,
            records: Map<Long, CloudBackupEntity>,
            cloudFiles: List<CloudFile>,
            skipCloudDeleted: Boolean = false,
        ): List<HiddenPhotoEntity> {
            val cloudIds = buildCloudIdentifiers(cloudFiles)
            return items.filter { item ->
                val rec = records[item.mediaId]
                if (skipCloudDeleted && rec != null) return@filter false
                localKeysOf(item, rec).none { it in cloudIds }
            }
        }

        /**
         * 找出从没上传过（没有备份记录）、但云端已有相同哈希文件的本地照片。
         * 这类照片准备上传时会被哈希匹配命中，来源应标为「云端下载」。
         */
        fun localItemsMatchedCloudByHash(
            items: List<HiddenPhotoEntity>,
            records: Map<Long, CloudBackupEntity>,
            cloudFiles: List<CloudFile>,
        ): List<HiddenPhotoEntity> {
            val cloudHashIds = HashSet<String>()
            for (cf in cloudFiles) {
                if (HashName.isHashName(cf.name)) cloudHashIds.add(hashKey(cf.name, cf.size))
            }
            if (cloudHashIds.isEmpty()) return emptyList()
            return items.filter { item ->
                if (item.source != HiddenPhotoEntity.SOURCE_LOCAL) return@filter false
                if (records[item.mediaId] != null) return@filter false
                val fileName = hiddenFileName(item)
                HashName.isHashName(fileName) && hashKey(fileName, item.size) in cloudHashIds
            }
        }
    }
}
