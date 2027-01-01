package com.cangtu.app.analysis

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import com.cangtu.app.AppFeatures
import com.cangtu.app.data.HashName
import com.cangtu.app.engine.PluginManager
import com.cangtu.app.data.MediaItem
import com.cangtu.app.data.MediaStoreScanner
import com.cangtu.app.data.PhotoCategory
import com.cangtu.app.data.PhotoDao
import androidx.exifinterface.media.ExifInterface
import com.cangtu.app.data.PhotoEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

data class AnalysisProgress(
    val phase: Phase = Phase.IDLE,
    val total: Int = 0,
    val done: Int = 0,
    val failed: Int = 0,
    val currentName: String = "",
    val message: String = "",
) {
    enum class Phase { IDLE, SCANNING, ANALYZING, DONE, ERROR }

    val isBusy: Boolean get() = phase == Phase.SCANNING || phase == Phase.ANALYZING
}

/** 相似图片特征索引的后台补建进度（历史照片一次性补算，可断点续传） */
data class EmbeddingIndexProgress(
    val indexing: Boolean = false,
    val done: Int = 0,
    val total: Int = 0,
) {
    val pending: Int get() = (total - done).coerceAtLeast(0)
}

/**
 * 负责"扫描相册 -> 增量分析 -> 写入数据库"的调度。
 * 分析结果逐张落库，中途退出再进入会从没分析完的照片继续。
 * 多线程：按 CPU 核数开 2~4 个 worker 并行处理照片，每个 worker 有独立的人脸/标签检测器，共用 CLIP 会话。
 */
class AnalysisManager(
    private val context: Context,
    private val dao: PhotoDao,
    private val engines: PluginManager,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _progress = MutableStateFlow(AnalysisProgress())
    val progress: StateFlow<AnalysisProgress> = _progress.asStateFlow()
    private var job: Job? = null

    private val _embeddingProgress = MutableStateFlow(EmbeddingIndexProgress())
    /** 相似索引补建进度（找相似图片界面展示，不弹窗打扰） */
    val embeddingProgress: StateFlow<EmbeddingIndexProgress> = _embeddingProgress.asStateFlow()
    private var embedJob: Job? = null

    /** 是否暂停了扫描分析（相册瘦身等批量操作进行中）：暂停期间 start 一律忽略，避免抢 CPU 和扫完又被移走 */
    @Volatile
    private var paused = false

    /** 正在扫描/分析时又收到强制重新分析请求（如刚安装识别引擎），等当前任务结束后再补跑一次 */
    @Volatile
    private var pendingForce = false

    /** 正在扫描/分析时又收到增量扫描请求（如保存/恢复新图后），等当前任务结束后再补扫一次，避免新图漏掉 */
    @Volatile
    private var pendingRescan = false

    /** 暂停扫描/识别与相似索引补建（会取消正在跑的任务，已完成的结果已逐批落库） */
    @Synchronized
    fun pause() {
        if (paused) return
        paused = true
        Log.i(TAG, "扫描分析已暂停（相册瘦身等批量操作进行中）")
        job?.cancel()
        embedJob?.cancel()
    }

    /** 恢复扫描分析：立即做一次增量扫描，继续之前没分析完的照片 */
    @Synchronized
    fun resume() {
        if (!paused) return
        paused = false
        Log.i(TAG, "扫描分析已恢复")
        start()
    }

    /** 开始（或继续）分析。force = true 时忽略已有结果重新分析全部照片（人工校正会保留）。 */
    fun start(force: Boolean = false) {
        if (paused) {
            Log.i(TAG, "扫描分析处于暂停中，跳过本次启动")
            return
        }
        if (job?.isActive == true) {
            // 正在扫描/分析期间又要求强制重新分析（如刚安装识别引擎）：记下来，等当前任务结束后再跑一次
            if (force) {
                pendingForce = true
                pendingRescan = false
            } else {
                // 普通增量扫描请求：当前任务可能已经扫过相册快照、看不到刚保存/恢复的新图，结束后再补扫一次
                pendingRescan = true
            }
            return
        }
        // 强制重新分析会重算全部特征向量，正在跑的补建任务没必要继续
        if (force) embedJob?.cancel()
        pendingRescan = false
        job = scope.launch {
            var runForce = force
            while (true) {
                try {
                    run(runForce)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    // 分析在后台协程里跑，任何未捕获异常都不能让它把整个 App 带走
                    Log.w(TAG, "分析异常终止", e)
                    _progress.value = AnalysisProgress(AnalysisProgress.Phase.ERROR, message = "分析出错：${e.message ?: e.javaClass.simpleName}")
                }
                if (paused) break
                if (pendingForce) {
                    pendingForce = false
                    pendingRescan = false
                    runForce = true
                    embedJob?.cancel()
                    continue
                }
                if (pendingRescan) {
                    pendingRescan = false
                    runForce = false
                    continue
                }
                break
            }
            // 扫描/分析结束后，后台给缺特征向量的历史照片补建相似索引（未安装识别引擎插件时没有模型，不执行）
            if (!paused && AppFeatures.hasRecognitionEngine) startEmbeddingIndex()
        }
    }

    /**
     * 后台给还没有特征向量的历史照片补建相似索引（单 worker 顺序处理，不弹进度窗）。
     * 每张算完立刻落库，中途退出下次启动会从剩余的照片继续；解码失败的写空数组占位，不再重复尝试。
     */
    private fun startEmbeddingIndex() {
        if (paused) return
        if (embedJob?.isActive == true) return
        embedJob = scope.launch {
            try {
                // 未安装识别引擎插件时没有视觉模型，不建立相似索引
                val engine = engines.awaitActive()
                if (engine is NoopRecognitionEngine) {
                    _embeddingProgress.value = EmbeddingIndexProgress()
                    return@launch
                }
                val missing = dao.getPhotosMissingEmbedding()
                if (missing.isEmpty()) {
                    _embeddingProgress.value = EmbeddingIndexProgress()
                    return@launch
                }
                Log.i(TAG, "开始补建相似索引：${missing.size} 张")
                val startedAt = SystemClock.elapsedRealtime()
                _embeddingProgress.value = EmbeddingIndexProgress(indexing = true, done = 0, total = missing.size)
                val next = AtomicInteger(0)
                val done = AtomicInteger(0)
                // 留出 CPU 给前台：最多同时 3 个 worker（每个持有一份轻量 ML Kit 实例，共用 CLIP 会话）
                val workers = minOf(3, workerCount())
                coroutineScope {
                    repeat(workers) {
                        launch(Dispatchers.Default) {
                            val worker = engine.newWorker()
                            try {
                                while (true) {
                                    val idx = next.getAndIncrement()
                                    if (idx >= missing.size) break
                                    val photo = missing[idx]
                                    val embedding = try {
                                        worker.embedPhoto(context.contentResolver, photo.uri, photo.width, photo.height, photo.obfuscated)
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Throwable) {
                                        Log.w(TAG, "相似索引计算失败：${photo.displayName}", e)
                                        null
                                    }
                                    try {
                                        // 失败时写空数组占位，避免每次启动都反复重试同一张坏图
                                        dao.setEmbeddingIfUnchanged(photo.mediaId, photo.signature, embedding ?: ByteArray(0))
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Throwable) {
                                        Log.w(TAG, "相似索引写入失败：${photo.displayName}", e)
                                    }
                                    val d = done.incrementAndGet()
                                    if (d % EMBED_PROGRESS_STEP == 0 || d == missing.size) {
                                        _embeddingProgress.value = EmbeddingIndexProgress(indexing = true, done = d, total = missing.size)
                                    }
                                }
                            } finally {
                                worker.close()
                            }
                        }
                    }
                }
                Log.i(TAG, "相似索引补建完成：${missing.size} 张，用时 ${SystemClock.elapsedRealtime() - startedAt}ms")
                _embeddingProgress.value = EmbeddingIndexProgress(indexing = false, done = missing.size, total = missing.size)
            } catch (e: CancellationException) {
                // 强制重新分析时被取消：清掉进度提示，等重新分析结束后再按新结果补建
                _embeddingProgress.value = EmbeddingIndexProgress()
                throw e
            } catch (e: Throwable) {
                Log.w(TAG, "相似索引补建异常终止", e)
                _embeddingProgress.value = _embeddingProgress.value.copy(indexing = false)
            }
        }
    }

    private suspend fun run(force: Boolean) {
        // 若已安装引擎插件，等它加载完成再用对应引擎分析（未安装时返回轻量实现）
        val engine = engines.awaitActive()
        val hasEngine = engine !is NoopRecognitionEngine
        _progress.value = AnalysisProgress(AnalysisProgress.Phase.SCANNING, message = "正在扫描相册…")
        val media = try {
            withContext(Dispatchers.IO) {
                // 图片 + 视频混排；视频不参与图片分类，仅在扫描阶段登记基本信息
                MediaStoreScanner.queryImages(context) + MediaStoreScanner.queryVideos(context)
            }
        } catch (e: SecurityException) {
            _progress.value = AnalysisProgress(AnalysisProgress.Phase.ERROR, message = "没有相册读取权限")
            return
        } catch (e: Throwable) {
            Log.w(TAG, "扫描相册失败", e)
            _progress.value = AnalysisProgress(AnalysisProgress.Phase.ERROR, message = "扫描相册失败：${e.message ?: e.javaClass.simpleName}")
            return
        }

        val existing = dao.getAll().associateBy { it.mediaId }
        val aliveIds = media.map { it.id }.toSet()
        val staleIds = existing.keys.filter { it !in aliveIds }
        staleIds.chunked(500).forEach { chunk -> dao.deleteByIds(chunk) }

        // 解析拍摄地点：媒体库经纬度优先，缺失时读 EXIF GPS；新照片/签名变化的照片以及还没检查过地点的历史照片才需要。
        // Android 10+ 没有 ACCESS_MEDIA_LOCATION 时经纬度会被隐去（读 EXIF 也拿不到），先跳过，授予后再补
        val canReadLocation = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_MEDIA_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        val resolvedLocations: Map<Long, Pair<Double, Double>> = withContext(Dispatchers.IO) {
            val out = ConcurrentHashMap<Long, Pair<Double, Double>>()
            if (canReadLocation) {
                val pending = media.filter { item ->
                    val old = existing[item.id]
                    old == null || old.signature != item.signature ||
                        old.latitude == null || old.longitude == null
                }
                if (pending.isNotEmpty()) {
                    // 历史照片首次补地点时要读 EXIF，数量多时串行很慢，这里并发解析避免卡在「正在扫描相册…」
                    val concurrency = (Runtime.getRuntime().availableProcessors() - 1).coerceIn(2, 6)
                    val semaphore = Semaphore(concurrency)
                    coroutineScope {
                        for (item in pending) {
                            launch {
                                semaphore.withPermit {
                                    out[item.id] = resolveLocation(context, item)
                                }
                            }
                        }
                    }
                }
            }
            out
        }
        // 已有照片（签名未变）补写解析出的拍摄地点；0,0 表示已检查过但没有地点，避免每次扫描重复读 EXIF
        val locationUpdates = media.mapNotNull { item ->
            val old = existing[item.id] ?: return@mapNotNull null
            if (old.signature != item.signature) return@mapNotNull null
            val loc = resolvedLocations[item.id] ?: return@mapNotNull null
            if (old.latitude == loc.first && old.longitude == loc.second) null else item.id to loc
        }
        if (locationUpdates.isNotEmpty()) {
            Log.i(TAG, "补写拍摄地点：${locationUpdates.size} 张")
            withContext(Dispatchers.IO) {
                for ((id, loc) in locationUpdates) {
                    runCatching { dao.setLocation(id, loc.first, loc.second) }
                }
            }
        }

        val todo = media.filter { item ->
            val old = existing[item.id]
            // 视频统一归入「视频」分组；旧版本视频曾记为「其它」，这里顺带补正
            force || old?.signature != item.signature ||
                (item.isVideo && old?.category != PhotoCategory.VIDEO.key)
        }
        if (todo.isEmpty()) {
            Log.i(TAG, "没有新增或变化的照片，相册共 ${media.size} 张")
            _progress.value = AnalysisProgress(
                AnalysisProgress.Phase.DONE,
                message = if (media.isEmpty()) "相册里没有照片" else "已是最新，共 ${media.size} 张",
            )
            return
        }

        val total = todo.size
        val workers = workerCount()
        // 轻量模式（未安装引擎）单张处理很快，攒更大批次落库减少 Room 整表刷新与界面重组
        val batchSize = if (hasEngine) FULL_BATCH_SIZE else LITE_BATCH_SIZE
        val done = AtomicInteger(0)
        val failed = AtomicInteger(0)
        val startedAt = SystemClock.elapsedRealtime()
        Log.i(TAG, "开始分析 $total 张（相册共 ${media.size} 张，force=$force，并行 worker=$workers）")

        val channel = Channel<MediaItem>(capacity = 64)
        try {
            coroutineScope {
                repeat(workers) {
                    launch(Dispatchers.Default) {
                        val worker = engine.newWorker()
                        // 攒批写入：减少对照片表的频繁失效通知（每次失效都会让界面整表重查一次）
                        val pending = ArrayList<PhotoEntity>(batchSize)
                        suspend fun flush() {
                            if (pending.isEmpty()) return
                            try {
                                dao.upsertAll(ArrayList(pending))
                            } catch (e: Throwable) {
                                Log.w(TAG, "批量写入分析结果失败", e)
                            }
                            pending.clear()
                        }
                        try {
                            for (item in channel) {
                                val result = if (item.isVideo) {
                                    // 视频不送去视觉模型/OCR 分类，统一归入「其它」（仅展示与播放）
                                    AnalysisResult(
                                        category = PhotoCategory.VIDEO,
                                        confidence = 0f,
                                        reasons = listOf("视频（不参与图片分类）"),
                                        faceCount = 0,
                                        animeScore = 0f,
                                        realScore = 0f,
                                        clipProbs = emptyList(),
                                        aspectRatio = if (item.height > 0) item.width.toFloat() / item.height else 0f,
                                    )
                                } else try {
                                    worker.analyze(context.contentResolver, item)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Throwable) {
                                    Log.w(TAG, "分析失败：${item.displayName}", e)
                                    AnalysisResult.error(e.message ?: e.javaClass.simpleName)
                                }

                                // 文件没变化时保留之前的人工校正
                                val old = existing[item.id]?.takeIf { it.signature == item.signature }
                                val entity = item.toEntity(result, old?.userLabel, old?.userLabelAt)
                                // 图片顺手算内容 SHA-256 入库，之后「相册瘦身」直接复用，不必再读文件计算
                                val sha256 = if (item.isVideo) null else withContext(Dispatchers.IO) {
                                    runCatching {
                                        HashName.hashMedia(context, item.uri, item.dataPath, item.displayName, null)?.sha256
                                    }.getOrNull()
                                } ?: old?.sha256
                                val loc = resolvedLocations[item.id]
                                var updated = entity
                                if (loc != null) updated = updated.copy(latitude = loc.first, longitude = loc.second)
                                if (sha256 != null) updated = updated.copy(sha256 = sha256)
                                pending += updated
                                if (pending.size >= batchSize) flush()

                                val d = done.incrementAndGet()
                                if (result.error != null) failed.incrementAndGet()
                                // 进度每 50 张刷新一次（最后一张必刷），避免高速扫描时每张都触发界面重组
                                if (d % PROGRESS_STEP == 0 || d == total) {
                                    _progress.value = _progress.value.copy(done = d, failed = failed.get(), currentName = item.displayName)
                                }
                                if (d % 25 == 0 || d == total) {
                                    Log.i(TAG, "进度 $d/$total 失败=${failed.get()} 最新=${item.displayName} -> ${result.category.label} (${fmt2(result.confidence)})")
                                }
                            }
                        } finally {
                            flush()
                            worker.close()
                        }
                    }
                }
                _progress.value = AnalysisProgress(AnalysisProgress.Phase.ANALYZING, total = total)
                for (item in todo) channel.send(item)
                channel.close()
            }
        } catch (e: CancellationException) {
            _progress.value = AnalysisProgress(AnalysisProgress.Phase.IDLE, message = "已取消")
            throw e
        }

        val elapsed = SystemClock.elapsedRealtime() - startedAt
        val all = dao.getAll()
        val counts = PhotoCategory.entries.joinToString(" ") { c -> "${c.label}=${all.count { it.machineCategory == c }}" }
        Log.i(
            TAG,
            "分析完成：本次 $total 张，失败 ${failed.get()}，用时 ${elapsed / 1000}s（${"%.2f".format(total * 1000f / elapsed.coerceAtLeast(1))} 张/秒，worker=$workers）；全部 ${all.size} 张：$counts",
        )
        _progress.value = AnalysisProgress(
            phase = AnalysisProgress.Phase.DONE,
            total = total,
            done = done.get(),
            failed = failed.get(),
            message = if (failed.get() > 0) "分析完成，${failed.get()} 张无法读取" else "分析完成",
        )
    }

    /** 并行 worker 数：留 2 个核给系统/渲染，其余每核 1 个 worker，限制在 2~6 之间 */
    private fun workerCount(): Int =
        (Runtime.getRuntime().availableProcessors() - 2).coerceIn(2, 6)

    /**
     * 解析照片的拍摄地点：
     * 1) 媒体库已给出有效经纬度（非 null、非 0,0）直接用；
     * 2) 否则读取照片 EXIF 的 GPS 信息（Android 10+ 媒体库 LATITUDE/LONGITUDE 经常为空）；
     * 3) 都没有时返回 (0.0, 0.0) 作为「已检查过、没有地点」的占位。
     */
    private fun resolveLocation(context: Context, item: MediaItem): Pair<Double, Double> {
        val lat = item.latitude
        val lon = item.longitude
        if (lat != null && lon != null && isValidLocation(lat, lon)) return lat to lon
        if (!item.isVideo) {
            readExifLocation(context, item)?.let { return it }
        }
        return 0.0 to 0.0
    }

    private fun isValidLocation(lat: Double, lon: Double): Boolean {
        if (lat == 0.0 && lon == 0.0) return false
        return lat in -90.0..90.0 && lon in -180.0..180.0
    }

    private fun readExifLocation(context: Context, item: MediaItem): Pair<Double, Double>? {
        fun fromExif(exif: ExifInterface?): Pair<Double, Double>? {
            if (exif == null) return null
            val ll = runCatching { exif.latLong }.getOrNull() ?: return null
            if (ll.size < 2) return null
            return if (isValidLocation(ll[0], ll[1])) ll[0] to ll[1] else null
        }
        // 优先直接按文件路径读（快）；路径不可读时退回 ContentResolver 流
        item.dataPath?.let { path ->
            fromExif(runCatching { ExifInterface(path) }.getOrNull())?.let { return it }
        }
        return runCatching {
            context.contentResolver.openInputStream(item.uri)?.use { stream ->
                fromExif(ExifInterface(stream))
            }
        }.getOrNull()
    }

    companion object {
        private const val TAG = "CangTu"
        private const val FULL_BATCH_SIZE = 10
        private const val LITE_BATCH_SIZE = 50
        /** 进度界面刷新间隔（张）：高速扫描时降低界面重组频率 */
        private const val PROGRESS_STEP = 50
        /** 相似索引补建进度刷新间隔（张） */
        private const val EMBED_PROGRESS_STEP = 20
    }
}

private fun MediaItem.toEntity(result: AnalysisResult, keepUserLabel: String?, keepUserLabelAt: Long?): PhotoEntity =
    PhotoEntity(
        mediaId = id,
        uri = uri.toString(),
        displayName = displayName,
        bucketName = bucketName,
        dateModified = dateModified,
        dateTaken = dateTaken,
        size = size,
        width = width,
        height = height,
        signature = signature,
        analyzedAt = System.currentTimeMillis(),
        category = result.category.key,
        confidence = result.confidence,
        reasons = result.reasons.joinToString("\n"),
        faceCount = result.faceCount,
        animeScore = result.animeScore,
        realScore = result.realScore,
        aspectRatio = result.aspectRatio,
        clipProbs = result.clipProbsText,
        userLabel = keepUserLabel,
        userLabelAt = keepUserLabelAt,
        error = result.error,
        obfuscated = result.obfuscated,
        isVideo = isVideo,
        durationMs = durationMs,
        embedding = result.embedding,
        latitude = latitude,
        longitude = longitude,
    )
