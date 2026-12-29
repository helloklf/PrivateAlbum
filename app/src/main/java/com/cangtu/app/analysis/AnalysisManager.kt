package com.cangtu.app.analysis

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.cangtu.app.AppFeatures
import com.cangtu.app.data.MediaItem
import com.cangtu.app.data.MediaStoreScanner
import com.cangtu.app.data.PhotoCategory
import com.cangtu.app.data.PhotoDao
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
import kotlinx.coroutines.withContext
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

/**
 * 负责"扫描相册 -> 增量分析 -> 写入数据库"的调度。
 * 分析结果逐张落库，中途退出再进入会从没分析完的照片继续。
 * 多线程：按 CPU 核数开 2~4 个 worker 并行处理照片，每个 worker 有独立的人脸/标签检测器，共用 CLIP 会话。
 */
class AnalysisManager(
    private val context: Context,
    private val dao: PhotoDao,
    private val analyzer: PhotoAnalyzer,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _progress = MutableStateFlow(AnalysisProgress())
    val progress: StateFlow<AnalysisProgress> = _progress.asStateFlow()
    private var job: Job? = null

    /** 开始（或继续）分析。force = true 时忽略已有结果重新分析全部照片（人工校正会保留）。 */
    fun start(force: Boolean = false) {
        if (job?.isActive == true) return
        job = scope.launch {
            try {
                run(force)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // 分析在后台协程里跑，任何未捕获异常都不能让它把整个 App 带走
                Log.w(TAG, "分析异常终止", e)
                _progress.value = AnalysisProgress(AnalysisProgress.Phase.ERROR, message = "分析出错：${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    private suspend fun run(force: Boolean) {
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
        // lite 版单张处理很快，攒更大批次落库减少 Room 整表刷新与界面重组
        val batchSize = if (AppFeatures.HAS_RECOGNITION_ENGINE) FULL_BATCH_SIZE else LITE_BATCH_SIZE
        val done = AtomicInteger(0)
        val failed = AtomicInteger(0)
        val startedAt = SystemClock.elapsedRealtime()
        Log.i(TAG, "开始分析 $total 张（相册共 ${media.size} 张，force=$force，并行 worker=$workers）")

        val channel = Channel<MediaItem>(capacity = 64)
        try {
            coroutineScope {
                repeat(workers) {
                    launch(Dispatchers.Default) {
                        val worker = analyzer.newWorker()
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
                                pending += item.toEntity(result, old?.userLabel, old?.userLabelAt)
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

    companion object {
        private const val TAG = "CangTu"
        private const val FULL_BATCH_SIZE = 10
        private const val LITE_BATCH_SIZE = 50
        /** 进度界面刷新间隔（张）：高速扫描时降低界面重组频率 */
        private const val PROGRESS_STEP = 50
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
    )
