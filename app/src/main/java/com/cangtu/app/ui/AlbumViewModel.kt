package com.cangtu.app.ui

import android.content.ContentUris
import android.content.IntentSender
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.widget.Toast
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.cangtu.app.CangTuApp
import com.cangtu.app.analysis.AnalysisProgress
import com.cangtu.app.analysis.EmbeddingIndexProgress
import com.cangtu.app.engine.PluginKind
import com.cangtu.app.image.NormalizedRect
import com.cangtu.app.engine.PluginState
import com.cangtu.app.analysis.SimilarResults
import com.cangtu.app.analysis.SimilarSearch
import com.cangtu.app.data.PhotoCategory
import com.cangtu.app.data.Cloud139Client
import com.cangtu.app.data.Cloud139Store
import com.cangtu.app.data.CloudBackupEntity
import com.cangtu.app.data.CloudBackupManager
import com.cangtu.app.data.HiddenPhotoEntity
import com.cangtu.app.data.HashName
import com.cangtu.app.data.PhotoEntity
import com.cangtu.app.data.PhotoGroup
import com.cangtu.app.data.PrivateAlbumManager
import com.cangtu.app.data.RootHelper
import com.cangtu.app.data.ShizukuHelper
import com.cangtu.app.data.ReportExporter
import com.cangtu.app.data.TrashScanner
import com.cangtu.app.data.TrashedPhoto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** 中移云盘「藏图备份」实时文件列表的加载状态（展示云端数量/已备份/已下载用） */
data class CloudInventory(
    val loading: Boolean = false,
    val loaded: Boolean = false,
    val error: String? = null,
    val files: List<CloudBackupManager.CloudFile> = emptyList(),
)

/** 从系统异常信息「Invalid Uri: content://media/external/images/media/<id>」里取出失效照片的 mediaId */
internal fun parseInvalidMediaId(message: String?): Long? {
    if (message == null) return null
    val m = Regex("""/media/(\d+)""").find(message) ?: return null
    return m.groupValues[1].toLongOrNull()
}

/** 待导入隐私相册的外部文件（聊天图片/视频「保存到隐私相册」用） */
data class PrivacyImportFile(
    val file: File,
    val fileName: String,
    val isVideo: Boolean,
    val displayName: String = fileName,
)

/** 隐藏/恢复/云备份等批量操作的进度（驱动界面上的进度对话框；云备份可停止） */
data class OpProgress(
    val active: Boolean = false,
    val title: String = "",
    val done: Int = 0,
    val total: Int = 0,
    val canCancel: Boolean = false,
    /** 总量未知（如正在拉取云端列表）：进度条走不定态动画，不显示 "0 / 0 张 0%" */
    val indeterminate: Boolean = false,
)

/** 恢复后媒体库扫描的进度弹窗状态（只允许点「后台扫描」隐藏，扫描在后台继续） */
data class MediaScanState(
    val active: Boolean = false,
    val hidden: Boolean = false,
    val done: Int = 0,
    val total: Int = 0,
)

/** 去水印临时结果（等待用户选择保存或丢弃） */
data class WatermarkResult(
    val filePath: String,
    val width: Int,
    val height: Int,
)

/** 超分临时结果（等待用户选择保存或丢弃） */
data class UpscaleResult(
    val filePath: String,
    val width: Int,
    val height: Int,
    val scale: Int,
)

/** 从隐私相册详情进入图片工具时携带的分类：处理结果可额外「保存到隐私相册」 */
data class PrivacySaveTarget(
    /** 保存进隐私相册时归入的分类 key（见 PhotoCategory） */
    val categoryKey: String,
)

class AlbumViewModel(private val app: CangTuApp) : AndroidViewModel(app) {

    private val dao = app.database.photoDao()
    private val manager = app.analysisManager

    // Room 的 Flow 查询偶尔会在系统游标异常时抛错（实测 vivo 上读大表时出现 CursorWindow 异常），
    // 这里兜底重试，避免一次查询异常直接把 App 崩掉
    val photos: StateFlow<List<PhotoEntity>> = dao.observeAll()
        .retryWhen { cause, _ ->
            Log.w(TAG, "读取照片列表失败，稍后重试", cause)
            delay(400)
            true
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val progress: StateFlow<AnalysisProgress> = manager.progress
    /** 相似图片特征索引后台补建进度（找相似页面展示） */
    val embeddingProgress: StateFlow<EmbeddingIndexProgress> = manager.embeddingProgress

    fun startAnalysis(force: Boolean = false) = manager.start(force)

    // ---------------- 插件（识别引擎 / 超分 / 运行时） ----------------

    /** 各插件状态（安装/下载进度/加载结果），由 PluginManager 维护 */
    val pluginStates: StateFlow<Map<PluginKind, PluginState>> = app.pluginManager.states
    /** 插件安装成功事件：界面收到识别引擎安装成功后触发重新分析 */
    val pluginInstallEvents = app.pluginManager.installEvents
    /** 一次性提示（导入失败等） */
    val pluginNotices = app.pluginManager.notices
    fun downloadPlugin(kind: PluginKind) = app.pluginManager.downloadAndInstall(kind)
    fun cancelPluginDownload(kind: PluginKind) = app.pluginManager.cancelDownload(kind)
    fun installPluginFromUri(uri: android.net.Uri) = app.pluginManager.installFromUri(uri)
    fun uninstallPlugin(kind: PluginKind) = app.pluginManager.uninstall(kind)
    fun clearPluginError(kind: PluginKind) = app.pluginManager.clearError(kind)

    /**
     * 对指定图片执行超分，结果写入临时文件供对比预览；保存还是丢弃由用户决定。
     * 进度通过 onProgress 回调 0..1（在工作线程上回调）。
     */
    suspend fun upscaleToTemp(
        photo: PhotoEntity,
        scale: Int,
        onProgress: (Float) -> Unit,
        isCancelled: () -> Boolean,
        denoiseMode: String = com.cangtu.app.image.ImageTool.DENOISE_STANDARD,
    ): Result<UpscaleResult> =
        withContext(Dispatchers.Default) {
            val normal = app.pluginManager.imageTool()
            val fast = app.pluginManager.fastSrTool()
            // NPU 加速插件目前只有标准降噪模型；标准降噪优先走 NPU，弱降噪继续走 CPU 插件
            val useFast = fast != null && denoiseMode == com.cangtu.app.image.ImageTool.DENOISE_STANDARD
            val primary = if (useFast) fast else normal
            if (primary == null) {
                return@withContext Result.failure(IllegalStateException("超分插件未安装或加载失败"))
            }
            val tmp = File(app.cacheDir, "sr_${photo.mediaId}_${scale}x_${System.currentTimeMillis()}.jpg")
            var result = runCatching {
                val out = primary.upscale(photo.uri, scale, tmp.absolutePath, onProgress, isCancelled, denoiseMode)
                UpscaleResult(out.outputPath, out.width, out.height, scale)
            }
            val cpuOutputFits = photo.width <= 0 || photo.height <= 0 ||
                photo.width.toLong() * scale * photo.height * scale <= 16_000_000L
            if (result.isFailure && useFast && normal != null && !isCancelled() && cpuOutputFits) {
                val err = result.exceptionOrNull()
                android.util.Log.w("CangTu", "NPU 超分失败，回退 CPU 处理：${err?.message}", err)
                runCatching { tmp.delete() }
                result = runCatching {
                    val out = normal.upscale(photo.uri, scale, tmp.absolutePath, onProgress, isCancelled, denoiseMode)
                    UpscaleResult(out.outputPath, out.width, out.height, scale)
                }
            }
            if (result.isFailure) runCatching { tmp.delete() }
            result
        }

    /** 把超分结果保存到系统相册 Pictures/CangTu/，保存成功后删除临时文件 */
    suspend fun saveUpscaleToAlbum(photo: PhotoEntity, result: UpscaleResult): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val tmp = File(result.filePath)
                if (!tmp.exists()) throw IllegalStateException("超分结果文件已丢失")
                val resolver = app.contentResolver
                val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())
                val baseName = photo.displayName.substringBeforeLast('.', photo.displayName)
                val displayName = "${baseName}_超分${result.scale}x_$stamp.jpg"
                val values = android.content.ContentValues().apply {
                    put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                    put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                    put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/CangTu/")
                    put(android.provider.MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val collection = android.provider.MediaStore.Images.Media.getContentUri(android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY)
                val uri = resolver.insert(collection, values) ?: throw java.io.IOException("保存到相册失败")
                try {
                    val out = resolver.openOutputStream(uri) ?: throw java.io.IOException("写入相册失败")
                    out.use { o ->
                        tmp.inputStream().use { i -> i.copyTo(o) }
                    }
                    values.clear()
                    values.put(android.provider.MediaStore.MediaColumns.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                } catch (e: Throwable) {
                    runCatching { resolver.delete(uri, null, null) }
                    throw e
                }
                tmp.delete()
                refreshSavedMedia(uri, displayName)
                Unit
            }
        }

    /** 保存写入 MediaStore 后解析实际路径并触发媒体库扫描（同步等待完成），返回上级界面前确保相册已刷新 */
    private suspend fun refreshSavedMedia(uri: Uri, fallbackName: String) {
        val fallbackDir = "Pictures/CangTu/"
        val path = runCatching {
            val projection = arrayOf(
                android.provider.MediaStore.MediaColumns.RELATIVE_PATH,
                android.provider.MediaStore.MediaColumns.DISPLAY_NAME,
            )
            app.contentResolver.query(uri, projection, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val rel = c.getString(0)?.takeIf { it.isNotBlank() } ?: fallbackDir
                    val relWithSlash = if (rel.endsWith("/")) rel else "$rel/"
                    val name = c.getString(1) ?: fallbackName
                    android.os.Environment.getExternalStorageDirectory().absolutePath + "/" + relWithSlash + name
                } else null
            }
        }.getOrNull() ?: (android.os.Environment.getExternalStorageDirectory().absolutePath + "/" + fallbackDir + fallbackName)
        privateAlbum.rescanMediaFiles(listOf(path))
    }

    /** 丢弃超分临时结果（删除临时文件） */
    fun discardUpscaleResult(result: UpscaleResult) {
        runCatching { File(result.filePath).delete() }
    }

    // ---------------- 压缩裁剪 ----------------

    /** 估算裁剪并按指定格式/质量编码后的文件大小（字节）；失败返回 null */
    suspend fun estimateCropSize(
        photo: PhotoEntity,
        crop: NormalizedRect,
        format: String,
        quality: Int,
        scalePercent: Int = 100,
    ): Long? = withContext(Dispatchers.IO) {
        runCatching {
            com.cangtu.app.data.CropCompressor.estimateSize(
                context = app,
                uri = Uri.parse(photo.uri),
                crop = crop,
                format = format,
                quality = quality,
                scalePercent = scalePercent,
            )
        }.getOrNull()
    }

    /**
     * 按裁剪框、缩放百分比与输出格式压缩保存到系统相册 Pictures/CangTu/，保存后同步刷新媒体库再返回。
     * format：CropCompressor.FORMAT_PNG / FORMAT_JPG；quality 仅对 JPG 生效（1..100）。
     */
    suspend fun saveCropCompressToAlbum(
        photo: PhotoEntity,
        crop: NormalizedRect,
        format: String,
        quality: Int,
        scalePercent: Int = 100,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val isPng = format == com.cangtu.app.data.CropCompressor.FORMAT_PNG
            val ext = if (isPng) "png" else "jpg"
            val mime = if (isPng) "image/png" else "image/jpeg"
            val tmp = File(app.cacheDir, "crop_${photo.mediaId}_${System.currentTimeMillis()}.$ext")
            try {
                com.cangtu.app.data.CropCompressor.encodeToFile(
                    context = app,
                    uri = Uri.parse(photo.uri),
                    crop = crop,
                    format = format,
                    quality = quality,
                    outFile = tmp,
                    scalePercent = scalePercent,
                )
            } catch (e: OutOfMemoryError) {
                runCatching { tmp.delete() }
                throw IllegalStateException("内存不足，图片过大，无法裁剪")
            } catch (e: Throwable) {
                runCatching { tmp.delete() }
                throw e
            }
            if (!tmp.exists() || tmp.length() <= 0L) {
                runCatching { tmp.delete() }
                throw IllegalStateException("图片编码失败")
            }
            val resolver = app.contentResolver
            val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())
            val baseName = photo.displayName.substringBeforeLast('.', photo.displayName)
            val displayName = "${baseName}_裁剪_$stamp.$ext"
            val values = android.content.ContentValues().apply {
                put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                put(android.provider.MediaStore.MediaColumns.MIME_TYPE, mime)
                put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/CangTu/")
                put(android.provider.MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val collection = android.provider.MediaStore.Images.Media.getContentUri(android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val uri = resolver.insert(collection, values)
            if (uri == null) {
                runCatching { tmp.delete() }
                throw java.io.IOException("保存到相册失败")
            }
            try {
                val out = resolver.openOutputStream(uri) ?: throw java.io.IOException("写入相册失败")
                out.use { o ->
                    tmp.inputStream().use { i -> i.copyTo(o) }
                }
                values.clear()
                values.put(android.provider.MediaStore.MediaColumns.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            } catch (e: Throwable) {
                runCatching { resolver.delete(uri, null, null) }
                runCatching { tmp.delete() }
                throw e
            }
            runCatching { tmp.delete() }
            refreshSavedMedia(uri, displayName)
            Unit
        }
    }

    // ---------------- 去水印 ----------------

    /** 自动检测右下角水印区域，检测不到返回 null（未安装去水印插件/识别引擎时也会返回 null） */
    suspend fun detectWatermark(photo: PhotoEntity): NormalizedRect? = withContext(Dispatchers.Default) {
        val tool = app.pluginManager.watermarkTool() ?: return@withContext null
        runCatching { tool.detectWatermark(photo.uri) }.getOrNull()
    }

    /** 对指定区域执行去水印，结果写入临时文件供对比预览；保存还是丢弃由用户决定 */
    suspend fun removeWatermarkToTemp(
        photo: PhotoEntity,
        region: NormalizedRect,
        onProgress: (Float) -> Unit,
        isCancelled: () -> Boolean,
    ): Result<WatermarkResult> = withContext(Dispatchers.Default) {
        val tool = app.pluginManager.watermarkTool()
            ?: return@withContext Result.failure(IllegalStateException("去水印插件未安装或加载失败"))
        val tmp = File(app.cacheDir, "wm_${photo.mediaId}_${System.currentTimeMillis()}.jpg")
        val result = runCatching {
            val out = tool.removeWatermark(photo.uri, region, tmp.absolutePath, onProgress, isCancelled)
            WatermarkResult(out.outputPath, out.width, out.height)
        }
        if (result.isFailure) runCatching { tmp.delete() }
        result
    }

    /** 把去水印结果保存到系统相册 Pictures/CangTu/，保存成功后删除临时文件 */
    suspend fun saveWatermarkToAlbum(photo: PhotoEntity, result: WatermarkResult): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val tmp = File(result.filePath)
                if (!tmp.exists()) throw IllegalStateException("去水印结果文件已丢失")
                val resolver = app.contentResolver
                val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())
                val baseName = photo.displayName.substringBeforeLast('.', photo.displayName)
                val displayName = "${baseName}_去水印_$stamp.jpg"
                val values = android.content.ContentValues().apply {
                    put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                    put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                    put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/CangTu/")
                    put(android.provider.MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val collection = android.provider.MediaStore.Images.Media.getContentUri(android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY)
                val uri = resolver.insert(collection, values) ?: throw java.io.IOException("保存到相册失败")
                try {
                    val out = resolver.openOutputStream(uri) ?: throw java.io.IOException("写入相册失败")
                    out.use { o ->
                        tmp.inputStream().use { i -> i.copyTo(o) }
                    }
                    values.clear()
                    values.put(android.provider.MediaStore.MediaColumns.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                } catch (e: Throwable) {
                    runCatching { resolver.delete(uri, null, null) }
                    throw e
                }
                tmp.delete()
                refreshSavedMedia(uri, displayName)
                Unit
            }
        }

    /** 丢弃去水印临时结果（删除临时文件） */
    fun discardWatermarkResult(result: WatermarkResult) {
        runCatching { File(result.filePath).delete() }
    }

    // ---------------- 图片工具结果保存到隐私相册 ----------------

    /**
     * 把工具生成的临时文件导入隐私相册（Pictures/.PrivateAlbum/<分类>/，文件名为内容 SHA-256，
     * 与原隐藏照片一致），写入数据库与清单并触发后台上传。调用方负责传入的临时文件生命周期。
     */
    private suspend fun importGeneratedToPrivacyAlbum(temp: File, displayName: String, categoryKey: String) {
        if (!temp.exists() || temp.length() <= 0L) throw IllegalStateException("处理结果文件已丢失")
        if (!privateAlbum.canAccessHiddenFiles()) {
            throw IllegalStateException("需要 root 或已授权 Pictures 目录才能写入隐私相册")
        }
        val sha = HashName.sha256File(temp)
        val ext = HashName.extFromName(displayName) ?: "jpg"
        val hiddenName = HashName.fileName(sha, ext)
        val existingMin = listOfNotNull(
            dao.getHidden().minOfOrNull { it.mediaId },
            dao.minCloudBackupMediaId(),
            0L,
        ).min()
        val mediaId = existingMin - 1
        val category = PhotoCategory.fromKey(categoryKey)
        val row = privateAlbum.importHiddenFromTemp(
            temp = temp,
            categoryLabel = category.label,
            fileName = hiddenName,
            categoryKey = category.key,
            mediaId = mediaId,
            source = HiddenPhotoEntity.SOURCE_LOCAL,
            displayName = displayName,
        ) ?: throw IllegalStateException("写入隐私相册失败")
        dao.upsertHidden(listOf(row))
        runCatching { privateAlbum.writeHiddenManifest() }
        autoUploadAfterHide()
    }

    /** 把超分结果另存一份到隐私相册（临时结果文件在成功后删除） */
    suspend fun saveUpscaleResultToPrivacyAlbum(
        photo: PhotoEntity,
        result: UpscaleResult,
        target: PrivacySaveTarget,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val tmp = File(result.filePath)
            val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())
            val baseName = photo.displayName.substringBeforeLast('.', photo.displayName)
            val displayName = "${baseName}_超分${result.scale}x_$stamp.jpg"
            importGeneratedToPrivacyAlbum(tmp, displayName, target.categoryKey)
            runCatching { tmp.delete() }
            Unit
        }
    }

    /** 把去水印结果另存一份到隐私相册（临时结果文件在成功后删除） */
    suspend fun saveWatermarkResultToPrivacyAlbum(
        photo: PhotoEntity,
        result: WatermarkResult,
        target: PrivacySaveTarget,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val tmp = File(result.filePath)
            val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())
            val baseName = photo.displayName.substringBeforeLast('.', photo.displayName)
            val displayName = "${baseName}_去水印_$stamp.jpg"
            importGeneratedToPrivacyAlbum(tmp, displayName, target.categoryKey)
            runCatching { tmp.delete() }
            Unit
        }
    }

    /** 压缩裁剪结果另存到隐私相册：本地编码到临时文件后导入，最后删除临时文件 */
    suspend fun saveCropCompressToPrivacyAlbum(
        photo: PhotoEntity,
        crop: NormalizedRect,
        format: String,
        quality: Int,
        scalePercent: Int,
        target: PrivacySaveTarget,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val isPng = format == com.cangtu.app.data.CropCompressor.FORMAT_PNG
            val ext = if (isPng) "png" else "jpg"
            val tmp = File(app.cacheDir, "crop_${photo.mediaId}_${System.currentTimeMillis()}.$ext")
            try {
                com.cangtu.app.data.CropCompressor.encodeToFile(
                    context = app,
                    uri = Uri.parse(photo.uri),
                    crop = crop,
                    format = format,
                    quality = quality,
                    outFile = tmp,
                    scalePercent = scalePercent,
                )
            } catch (e: OutOfMemoryError) {
                runCatching { tmp.delete() }
                throw IllegalStateException("内存不足，图片过大，无法裁剪")
            } catch (e: Throwable) {
                runCatching { tmp.delete() }
                throw e
            }
            if (!tmp.exists() || tmp.length() <= 0L) {
                runCatching { tmp.delete() }
                throw IllegalStateException("图片编码失败")
            }
            try {
                val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())
                val baseName = photo.displayName.substringBeforeLast('.', photo.displayName)
                val displayName = "${baseName}_裁剪_$stamp.$ext"
                importGeneratedToPrivacyAlbum(tmp, displayName, target.categoryKey)
            } finally {
                runCatching { tmp.delete() }
            }
            Unit
        }
    }

    /** 暂停图片扫描识别与相似索引进度（相册瘦身期间调用） */
    fun pauseAnalysis() = manager.pause()
    /** 恢复图片扫描识别（相册瘦身结束/取消后调用） */
    fun resumeAnalysis() = manager.resume()

    // ---------------- 相似图片 ----------------

    /**
     * 按拍摄时间 / 拍摄地点 / 画面内容三个维度分别找出与指定照片相似的本机照片 id 列表（逻辑见 [SimilarSearch]）。
     * 只覆盖首页本地图库（隐私相册/云端暂不参与）。
     */
    suspend fun findSimilarResults(mediaId: Long): SimilarResults = withContext(Dispatchers.Default) {
        val all = withContext(Dispatchers.IO) { dao.getAll() }
        val source = all.firstOrNull { it.mediaId == mediaId } ?: return@withContext SimilarResults()
        SimilarSearch.findSimilar(source, all)
    }

    // ---------------- 手动图集 ----------------

    /** 手动成套列表（只保留仍在本机相册里的照片；成员为空的图集不展示） */
    val photoGroups: StateFlow<List<PhotoGroup>> = combine(
        dao.observePhotoGroups(),
        dao.observePhotoGroupItems(),
        photos,
    ) { groups, items, allPhotos ->
        val photoIds = allPhotos.mapTo(HashSet()) { it.mediaId }
        val itemsByGroup = items.groupBy { it.groupId }
        groups.mapNotNull { g ->
            val memberIds = itemsByGroup[g.id].orEmpty()
                .map { it.mediaId }
                .filter { it in photoIds }
                .sorted()
            if (memberIds.isEmpty()) {
                null
            } else {
                val cover = g.coverMediaId?.takeIf { it in memberIds } ?: memberIds.first()
                PhotoGroup(g.id, g.name, memberIds, cover, g.createdAt)
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** 把多选的照片直接组成图集（自动命名为「图集 N」，之后可在图集详情右上角菜单重命名）；已在其它套的照片会移到新套 */
    fun createPhotoGroup(mediaIds: List<Long>, onResult: (ok: Boolean, message: String) -> Unit) {
        if (mediaIds.size < 2) {
            onResult(false, "至少选择 2 张照片才能组成图集")
            return
        }
        viewModelScope.launch {
            try {
                val createdName = withContext(Dispatchers.IO) {
                    val existing = dao.getPhotoGroupNames().toHashSet()
                    var index = 1
                    while ("图集 $index" in existing) index++
                    val groupName = "图集 $index"
                    val set = mediaIds.toHashSet()
                    val cover = dao.getAll()
                        .filter { it.mediaId in set }
                        .maxByOrNull { it.dateModified }
                        ?.mediaId ?: mediaIds.first()
                    dao.createPhotoGroup(groupName, mediaIds, cover)
                    groupName
                }
                onResult(true, "已组成图集：$createdName")
            } catch (e: Exception) {
                Log.w(TAG, "组成图集失败", e)
                onResult(false, "组成图集失败：${e.message ?: "未知错误"}")
            }
        }
    }

    /** 把多选照片移入已有图集；已在其它图集的照片会移到目标图集，空掉的原图集自动清理 */
    fun addPhotosToGroup(groupId: Long, mediaIds: List<Long>, onResult: (ok: Boolean, message: String) -> Unit) {
        if (mediaIds.isEmpty()) {
            onResult(false, "请先选择照片")
            return
        }
        viewModelScope.launch {
            try {
                val groupName = withContext(Dispatchers.IO) {
                    val name = dao.getPhotoGroupName(groupId) ?: return@withContext null
                    dao.addPhotosToPhotoGroup(groupId, mediaIds)
                    name
                }
                if (groupName == null) {
                    onResult(false, "图集不存在或已解散")
                } else {
                    onResult(true, "已并入图集「$groupName」")
                }
            } catch (e: Exception) {
                Log.w(TAG, "并入图集失败", e)
                onResult(false, "并入失败：${e.message ?: "未知错误"}")
            }
        }
    }

    fun renamePhotoGroup(groupId: Long, name: String) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { dao.renamePhotoGroup(groupId, clean) }
                .onFailure { Log.w(TAG, "重命名图集失败", it) }
        }
    }

    /** 解散图集：只删除成套关系，照片保留并恢复为单图展示 */
    fun dissolvePhotoGroup(groupId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { dao.dissolvePhotoGroup(groupId) }
                .onFailure { Log.w(TAG, "解散图集失败", it) }
        }
    }

    /** 把多选的照片移出图集：只删除成套关系，照片保留在相册里；空图集会自动清理 */
    fun removePhotosFromGroup(mediaIds: List<Long>, onResult: (ok: Boolean, message: String) -> Unit = { _, _ -> }) {
        if (mediaIds.isEmpty()) {
            onResult(true, "")
            return
        }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { dao.removePhotosFromPhotoGroup(mediaIds) }
                onResult(true, "已移出 ${mediaIds.size} 张")
            } catch (e: Exception) {
                Log.w(TAG, "移出图集失败", e)
                onResult(false, "移出失败：${e.message ?: "未知错误"}")
            }
        }
    }

    /** 批量设置分组：把选中的照片统一设为自定义分类（即使与模型判断相同也保留自定义标记） */
    fun setUserLabels(mediaIds: List<Long>, label: PhotoCategory, onResult: (ok: Boolean, message: String) -> Unit) {
        if (mediaIds.isEmpty()) {
            onResult(false, "请先选择照片")
            return
        }
        viewModelScope.launch {
            try {
                labelMutex.withLock {
                    val at = System.currentTimeMillis()
                    withContext(Dispatchers.IO) {
                        mediaIds.chunked(500).forEach { chunk ->
                            dao.setUserLabels(chunk, label.key, at)
                        }
                    }
                }
                onResult(true, "已将 ${mediaIds.size} 张照片设为「${label.label}」")
            } catch (e: Exception) {
                Log.w(TAG, "批量设置分组失败", e)
                onResult(false, "设置分组失败：${e.message ?: "未知错误"}")
            }
        }
    }

    private val labelMutex = Mutex()

    /**
     * 人工设置分组：
     * - 点击某个分类时保存为自定义标签，即使和模型判断相同也保留自定义标记；
     * - 再次点击当前已自定义的同一分类时取消自定义，恢复跟随模型判断；
     * - 传 null 直接清除自定义标签。
     */
    fun setUserLabel(mediaId: Long, label: PhotoCategory?) {
        viewModelScope.launch(Dispatchers.IO) {
            // 连续点多个标签时按顺序写库，避免并发查询/更新乱序覆盖
            labelMutex.withLock {
                if (label == null) {
                    dao.setUserLabel(mediaId, null, null)
                } else {
                    // 只查这一张当前的自定义标签，不再把整张照片表读一遍
                    val current = dao.getUserLabelOf(mediaId)
                    if (current == label.key) {
                        dao.setUserLabel(mediaId, null, null)
                    } else {
                        dao.setUserLabel(mediaId, label.key, System.currentTimeMillis())
                    }
                }
            }
        }
    }

    /**
     * 请求删除选中的照片（Android 11+ 先移到系统回收站，可在系统相册回收站恢复）。
     * - Android 11+：通过 [onSystemConfirm] 回传系统确认弹窗的 IntentSender，由界面用
     *   StartIntentSenderForResult 启动；用户在系统弹窗点"允许"后调用 [completeDelete]。
     * - Android 10 及以下：直接删除，完成后通过 [onResult] 回调成功张数。
     */
    fun requestDelete(
        ids: List<Long>,
        onSystemConfirm: (IntentSender) -> Unit,
        onResult: (deleted: Int) -> Unit,
    ) {
        if (ids.isEmpty()) {
            onResult(0)
            return
        }
        viewModelScope.launch {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val uris = ids.map { mediaUriForId(it) }
                val resolver = app.contentResolver
                val sender = try {
                    // 移入系统回收站（可恢复）
                    MediaStore.createTrashRequest(resolver, uris, true).intentSender.also {
                        Log.i(TAG, "requestDelete ids=$ids -> 使用系统回收站弹窗")
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "createTrashRequest 失败，退回永久删除", e)
                    // 个别机型不支持回收站时退回永久删除
                    MediaStore.createDeleteRequest(resolver, uris).intentSender
                }
                onSystemConfirm(sender)
            } else {
                val deleted = withContext(Dispatchers.IO) {
                    val okIds = ArrayList<Long>()
                    ids.forEach { id ->
                        val uri = mediaUriForId(id)
                        try {
                            if (app.contentResolver.delete(uri, null, null) > 0) okIds += id
                        } catch (_: Exception) {
                        }
                    }
                    okIds.chunked(500).forEach { dao.deleteByIds(it) }
                    okIds.size
                }
                onResult(deleted)
            }
        }
    }

    /** 照片表里的 mediaId 到 MediaStore URI：负数表示视频（-videoId），正数表示图片 */
    private fun mediaUriForId(id: Long): Uri =
        if (id < 0) {
            ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, -id)
        } else {
            ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
        }

    /** 系统确认删除/移入回收站成功后，清理本地分析记录 */
    fun completeDelete(ids: List<Long>) {
        viewModelScope.launch(Dispatchers.IO) {
            ids.chunked(500).forEach { dao.deleteByIds(it) }
        }
    }

    // ---------------- 隐私相册（.nomedia 隐藏目录） ----------------

    private val privateAlbum = PrivateAlbumManager(app, dao)

    /**
     * 把聊天页面导出的临时文件保存进隐私相册：
     * 视频归入「视频」分组，图片归入「其它」分组，自动生成预览图并写入隐藏目录清单。
     * 调用方负责在完成后清理临时文件。
     */
    fun saveFilesToPrivacyAlbum(
        files: List<PrivacyImportFile>,
        onResult: (ok: Int, failed: Int, message: String) -> Unit,
    ) {
        if (files.isEmpty()) {
            onResult(0, 0, "没有需要保存的内容")
            return
        }
        viewModelScope.launch {
            var firstError: String? = null
            val (ok, failed, skipped) = withContext(Dispatchers.IO) {
                if (!privateAlbum.canAccessHiddenFiles()) {
                    firstError = "保存到隐私相册需要 root 或授权 Pictures 目录"
                    return@withContext Triple(0, files.size, 0)
                }
                // 隐私相册文件按 <sha256>.<扩展名> 命名：先算出内容哈希，已存在同哈希文件直接跳过
                val existingHashes = HashSet<String>()
                runCatching {
                    dao.getHidden().forEach { h ->
                        HashName.shaFromName(h.hiddenPath.substringAfterLast('/'))?.let { existingHashes += it }
                    }
                    dao.getHiddenTrash().forEach { h ->
                        HashName.shaFromName(h.hiddenPath.substringAfterLast('/'))?.let { existingHashes += it }
                    }
                }
                var ok = 0
                var failed = 0
                var skipped = 0
                // 负数 id 同时避开隐藏库与云备份表里的历史最小 id，防止新保存的照片撞上残留的旧备份记录
                var existingMin = runCatching {
                    listOfNotNull(
                        dao.getHidden().minOfOrNull { it.mediaId },
                        dao.minCloudBackupMediaId(),
                        0L,
                    ).min()
                }.getOrDefault(0L)
                for (item in files) {
                    val sha = try {
                        HashName.sha256File(item.file)
                    } catch (e: Exception) {
                        Log.w(TAG, "保存到隐私相册计算哈希失败：${item.fileName}", e)
                        failed++
                        if (firstError == null) firstError = e.message ?: "计算哈希失败"
                        continue
                    }
                    if (sha in existingHashes) {
                        skipped++
                        continue
                    }
                    val mediaId = existingMin - 1
                    val category = if (item.isVideo) PhotoCategory.VIDEO else PhotoCategory.OTHER
                    val ext = HashName.extFromName(item.fileName) ?: if (item.isVideo) "mp4" else "jpg"
                    val hiddenName = HashName.fileName(sha, ext)
                    try {
                        val row = privateAlbum.importHiddenFromTemp(
                            temp = item.file,
                            categoryLabel = category.label,
                            fileName = hiddenName,
                            categoryKey = category.key,
                            mediaId = mediaId,
                            source = HiddenPhotoEntity.SOURCE_LOCAL,
                            displayName = item.displayName,
                        )
                        if (row != null) {
                            dao.upsertHidden(listOf(row))
                            existingMin = mediaId
                            existingHashes += sha
                            ok++
                        } else {
                            failed++
                            if (firstError == null) firstError = "写入隐私相册失败"
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "保存到隐私相册失败：${item.fileName}", e)
                        failed++
                        if (firstError == null) firstError = e.message ?: "未知错误"
                    }
                }
                if (ok > 0) runCatching { privateAlbum.writeHiddenManifest() }
                Triple(ok, failed, skipped)
            }
            val message = when {
                ok == 0 && skipped > 0 -> "已在隐私相册中，跳过 $skipped 项"
                ok == 0 -> "保存到隐私相册失败：${firstError ?: "未知错误"}"
                skipped > 0 && failed > 0 -> "已保存 $ok 项到隐私相册，跳过 $skipped 项已存在，$failed 项失败"
                skipped > 0 -> "已保存 $ok 项到隐私相册，跳过 $skipped 项已存在"
                failed > 0 -> "已保存 $ok 项到隐私相册，$failed 项失败"
                else -> "已保存 $ok 项到隐私相册"
            }
            // 与隐藏照片一致：新保存进隐私相册的内容在云盘可用时自动后台上传
            if (ok > 0) autoUploadAfterHide()
            onResult(ok, failed, message)
        }
    }

    /** 隐私相册（含隐私相册回收站）内已保存内容的 SHA-256 集合，用于聊天详情判断某个保存目的地是否已保存 */
    suspend fun privacyAlbumHashes(): Set<String> = withContext(Dispatchers.IO) {
        runCatching {
            val out = HashSet<String>()
            dao.getHidden().forEach { h ->
                HashName.shaFromName(h.hiddenPath.substringAfterLast('/'))?.let { out += it }
            }
            dao.getHiddenTrash().forEach { h ->
                HashName.shaFromName(h.hiddenPath.substringAfterLast('/'))?.let { out += it }
            }
            out
        }.getOrDefault(emptySet())
    }

    // ---------------- 中移云盘备份 ----------------

    private val cloudStore = Cloud139Store(app)
    private val cloudBackupManager = CloudBackupManager(app, dao, privateAlbum, cloudStore)

    private val _cloudAuth = MutableStateFlow(cloudStore.load())
    val cloudAuth: StateFlow<Cloud139Store.Auth?> = _cloudAuth.asStateFlow()

    /** 中移云盘授权是否已失效/过期（启动检查或备份时发现，需要用户重新授权） */
    private val _cloudExpired = MutableStateFlow(
        cloudStore.load()?.let { auth ->
            val expire = Cloud139Store.parseToken(auth.token)?.second ?: 0L
            expire > 0 && expire < System.currentTimeMillis()
        } ?: false,
    )
    val cloudExpired: StateFlow<Boolean> = _cloudExpired.asStateFlow()

    @Volatile
    private var cloudCheckRunning = false

    val cloudBackups: StateFlow<List<CloudBackupEntity>> = dao.observeCloudBackups()
        .retryWhen { cause, _ ->
            Log.w(TAG, "读取云备份记录失败，稍后重试", cause)
            delay(400)
            true
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _cloudMessage = MutableStateFlow<String?>(null)
    val cloudMessage: StateFlow<String?> = _cloudMessage.asStateFlow()

    private val _cloudInventory = MutableStateFlow(CloudInventory())
    val cloudInventory: StateFlow<CloudInventory> = _cloudInventory.asStateFlow()

    private fun inventoryCacheFile(): File = File(app.filesDir, "cloud139_inventory.json")

    /** 启动时先用上次拉到的云端列表占位，打开隐私相册时立刻有数字，再由后台刷新校准 */
    private fun loadInventoryCache() {
        val auth = _cloudAuth.value ?: return
        val f = inventoryCacheFile()
        if (!f.exists()) return
        runCatching {
            val obj = JSONObject(f.readText())
            if (obj.optString("account") != auth.account) return
            val arr = obj.optJSONArray("files") ?: JSONArray()
            val files = ArrayList<CloudBackupManager.CloudFile>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                files.add(
                    CloudBackupManager.CloudFile(
                        categoryLabel = o.optString("categoryLabel"),
                        fileId = o.optString("fileId"),
                        name = o.optString("name"),
                        size = o.optLong("size"),
                        thumbnailUrl = o.optString("thumbnailUrl"),
                    ),
                )
            }
            _cloudInventory.value = CloudInventory(loading = false, loaded = true, error = null, files = files)
        }
    }

    /** 云端删除成功后，直接从本地缓存的云端列表里移除对应文件，省去再拉一次完整列表 */
    private fun removeInventoryFiles(fileIds: Set<String>) {
        if (fileIds.isEmpty()) return
        val cur = _cloudInventory.value
        if (!cur.loaded) return
        val remain = cur.files.filter { it.fileId !in fileIds }
        if (remain.size == cur.files.size) return
        _cloudInventory.value = cur.copy(files = remain)
        saveInventoryCache(remain)
    }

    /** 云端文件移动分类后，同步更新本地缓存的云端列表与持久化缓存 */
    private fun updateInventoryCategories(fileIds: Set<String>, categoryLabel: String) {
        if (fileIds.isEmpty()) return
        val cur = _cloudInventory.value
        if (!cur.loaded) return
        val updated = cur.files.map { cf ->
            if (cf.fileId in fileIds && cf.categoryLabel != categoryLabel) cf.copy(categoryLabel = categoryLabel) else cf
        }
        if (updated == cur.files) return
        _cloudInventory.value = cur.copy(files = updated)
        saveInventoryCache(updated)
    }

    private fun saveInventoryCache(files: List<CloudBackupManager.CloudFile>) {
        val auth = _cloudAuth.value ?: return
        runCatching {
            val arr = JSONArray()
            for (f in files) {
                arr.put(JSONObject().apply {
                    put("categoryLabel", f.categoryLabel)
                    put("fileId", f.fileId)
                    put("name", f.name)
                    put("size", f.size)
                    put("thumbnailUrl", f.thumbnailUrl)
                })
            }
            val obj = JSONObject().apply {
                put("account", auth.account)
                put("savedAt", System.currentTimeMillis())
                put("files", arr)
            }
            inventoryCacheFile().writeText(obj.toString())
        }
    }

    private var inventoryJob: Job? = null

    @Volatile
    private var cloudBackupCancel = false

    /** 用户点了「后台进行」：备份继续，但进度弹窗先隐藏；再点右上角「云备份」恢复显示 */
    private val _backupProgressHidden = MutableStateFlow(false)
    val backupProgressHidden: StateFlow<Boolean> = _backupProgressHidden.asStateFlow()

    /** 云端任务（上传/下载）单独一份进度，和隐藏/恢复/删除用的 opProgress 互不覆盖 */
    private val _cloudProgress = MutableStateFlow(OpProgress())
    val cloudProgress: StateFlow<OpProgress> = _cloudProgress.asStateFlow()

    /** 云端任务的全局单例锁：同步 CAS 占位，保证同一时间只有一个上传/下载任务在跑 */
    private val cloudTaskLock = AtomicBoolean(false)

    fun hideBackupProgress() {
        if (_cloudProgress.value.active && _cloudProgress.value.canCancel) _backupProgressHidden.value = true
    }

    fun showBackupProgress() {
        _backupProgressHidden.value = false
    }

    /**
     * 启动时检查中移云盘授权：后台解析有效期，快到期（不足 15 天）会自动续期并保存，
     * 已失效则标记为过期提示重新授权；网络不通时不误判，等下次使用再试。
     */
    fun checkCloudTokenOnStartup() {
        val auth = _cloudAuth.value ?: return
        if (cloudCheckRunning) return
        cloudCheckRunning = true
        viewModelScope.launch {
            val client = Cloud139Client(auth.token, onTokenRefreshed = { t, exp ->
                cloudStore.updateToken(t, exp)
                _cloudAuth.value = cloudStore.load()
            })
            val result = withContext(Dispatchers.IO) { runCatching { client.prepare() } }
            result.onSuccess {
                Log.i(TAG, "中移云盘启动检查：授权有效")
                _cloudExpired.value = false
            }.onFailure { e ->
                if (e is Cloud139Client.AuthExpiredException) {
                    Log.w(TAG, "中移云盘启动检查：授权已过期，需要重新授权", e)
                    _cloudExpired.value = true
                } else {
                    Log.w(TAG, "中移云盘启动检查：暂不可用（${e.message}）")
                }
            }
            cloudCheckRunning = false
        }
    }

    /** 校验网页登录抓到的 Authorization（去掉 Basic 前缀的 base64）；成功则保存并回调账号提示 */
    fun connectCloud139(rawToken: String, onResult: (ok: Boolean, message: String) -> Unit) {
        viewModelScope.launch {
            val token = rawToken.trim().removePrefix("Basic ").trim()
            if (token.isEmpty()) {
                onResult(false, "授权信息为空")
                return@launch
            }
            val client = Cloud139Client(token)
            val result = withContext(Dispatchers.IO) { runCatching { client.validate() } }
            result.onSuccess { account ->
                val expire = Cloud139Store.parseToken(token)?.second ?: 0L
                cloudStore.save(token, account, expire)
                _cloudAuth.value = cloudStore.load()
                _cloudExpired.value = false
                inventoryCacheFile().delete()
                _cloudInventory.value = CloudInventory()
                onResult(true, "已连接中移云盘：${Cloud139Store.maskAccount(account)}")
            }.onFailure { e ->
                Log.w(TAG, "中移云盘授权校验失败", e)
                onResult(false, e.message ?: "授权验证失败")
            }
        }
    }

    /** 断开中移云盘：清除保存的授权与网页登录状态 */
    fun disconnectCloud139() {
        cloudStore.clear()
        _cloudAuth.value = null
        _cloudExpired.value = false
        inventoryJob?.cancel()
        _cloudInventory.value = CloudInventory()
        inventoryCacheFile().delete()
        viewModelScope.launch(Dispatchers.Main) {
            runCatching { android.webkit.CookieManager.getInstance().removeAllCookies(null) }
            runCatching { android.webkit.WebStorage.getInstance().deleteAllData() }
        }
    }

    /** 实时读取云端「藏图备份」里的文件列表（用于展示云端数量/已备份/已下载） */
    fun refreshCloudInventory() {
        val auth = _cloudAuth.value
        if (auth == null) {
            _cloudInventory.value = CloudInventory()
            return
        }
        inventoryJob?.cancel()
        _cloudInventory.value = _cloudInventory.value.copy(loading = true, error = null)
        inventoryJob = viewModelScope.launch {
            val client = Cloud139Client(auth.token, onTokenRefreshed = { t, exp ->
                cloudStore.updateToken(t, exp)
                _cloudAuth.value = cloudStore.load()
            })
            val started = System.currentTimeMillis()
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    client.prepare()
                    cloudBackupManager.listCloudFiles(client)
                }
            }
            result.onSuccess { files ->
                _cloudExpired.value = false
                _cloudInventory.value = CloudInventory(loading = false, loaded = true, error = null, files = files)
                saveInventoryCache(files)
                Log.i(TAG, "中移云盘列表：${files.size} 个文件，耗时 ${System.currentTimeMillis() - started}ms")
                try {
                    // 云端已不存在的「从云端下载」照片：本地静默移入回收站
                    trashCloudOriginalsMissing(files)
                } catch (e: Exception) {
                    Log.w(TAG, "处理云端已删除的下载照片失败", e)
                }
            }.onFailure { e ->
                if (e is Cloud139Client.AuthExpiredException) _cloudExpired.value = true
                Log.w(TAG, "读取中移云盘列表失败", e)
                _cloudInventory.value = _cloudInventory.value.copy(
                    loading = false,
                    error = e.message ?: "网络错误",
                )
            }
        }
    }

    /**
     * 云端列表中已经没有的「来源：云端下载」照片，本地静默移入隐私相册回收站。
     * 只处理下载来源的照片，本机隐藏的原片永远不会因为云端变化被自动删除。
     */
    private suspend fun trashCloudOriginalsMissing(files: List<CloudBackupManager.CloudFile>) {
        val items = dao.getHidden()
        if (items.none { it.source == HiddenPhotoEntity.SOURCE_CLOUD }) return
        val records = dao.getCloudBackups().associateBy { it.mediaId }
        val gone = CloudBackupManager.cloudOriginalsMissingFromCloud(items, records, files)
        if (gone.isEmpty()) return
        val now = System.currentTimeMillis()
        gone.map { it.hiddenPath }.chunked(500).forEach { dao.markHiddenTrashed(it, now) }
        gone.map { it.mediaId }.chunked(500).forEach { dao.deleteCloudBackups(it) }
        runCatching { privateAlbum.writeHiddenManifest() }
        Log.i(TAG, "云端已删除 ${gone.size} 张来源云端的照片，已静默移入回收站")
    }

    /**
     * 云备份弹窗「删除不在云端的照片」：把本机来源、成功上传过、但云端已找不到的照片移入回收站。
     * 从没上传过的照片不会处理。
     */
    fun trashUploadedLocalsMissingFromCloud(onResult: (trashed: Int) -> Unit) {
        viewModelScope.launch {
            val inventory = _cloudInventory.value
            if (!inventory.loaded) {
                onResult(0)
                return@launch
            }
            val trashed = withContext(Dispatchers.IO) {
                try {
                    val items = dao.getHidden()
                    val records = dao.getCloudBackups().associateBy { it.mediaId }
                    val gone = CloudBackupManager.uploadedLocalsMissingFromCloud(items, records, inventory.files)
                    if (gone.isEmpty()) return@withContext 0
                    val now = System.currentTimeMillis()
                    gone.map { it.hiddenPath }.chunked(500).forEach { dao.markHiddenTrashed(it, now) }
                    gone.map { it.mediaId }.chunked(500).forEach { dao.deleteCloudBackups(it) }
                    runCatching { privateAlbum.writeHiddenManifest() }
                    gone.size
                } catch (e: Exception) {
                    Log.w(TAG, "删除不在云端的照片失败", e)
                    0
                }
            }
            Log.i(TAG, "已将 $trashed 张已从云端删除的本机照片移入回收站")
            onResult(trashed)
        }
    }

    fun canAccessHiddenForCloud(): Boolean = privateAlbum.canAccessHiddenFiles()

    fun isPicturesTree(uri: Uri): Boolean = privateAlbum.isPicturesTree(uri)

    /** 点云备份按钮时尝试获取 root（会触发 root 管理器的授权弹窗）；返回是否拿到 */
    suspend fun requestRootForCloudRead(): Boolean = withContext(Dispatchers.IO) {
        val ok = try {
            RootHelper.probeFresh()
        } catch (e: Exception) {
            Log.w(TAG, "请求 root 失败", e)
            false
        }
        _rootAvailable.value = ok
        Log.i(TAG, "点云备份：尝试请求 root 结果=$ok")
        ok
    }

    /** 上传/下载共用：唤醒锁 + 可停止/后台进行 + 进度弹窗；完成后刷新云端列表 */
    @Volatile
    private var autoUploadPending = false

    private fun launchCloudTask(
        title: String,
        startHidden: Boolean = false,
        silentAuto: Boolean = false,
        task: suspend ((Int, Int) -> Unit, () -> Boolean) -> CloudBackupManager.Result,
    ): Boolean {
        // 同步占锁，避免两次触发在协程真正跑起来之前同时通过 active 检查
        if (!cloudTaskLock.compareAndSet(false, true)) return false
        cloudBackupCancel = false
        _backupProgressHidden.value = startHidden
        _cloudProgress.value = OpProgress(
            active = true,
            title = title,
            done = 0,
            total = 0,
            canCancel = true,
        )
        viewModelScope.launch {
            val pm = app.getSystemService(android.content.Context.POWER_SERVICE) as? android.os.PowerManager
            val wakeLock = try {
                pm?.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "cangtu:cloud139_sync")?.also {
                    it.acquire(60 * 60 * 1000L)
                }
            } catch (e: Exception) {
                Log.w(TAG, "获取云同步唤醒锁失败", e)
                null
            }
            val lastProgressAt = AtomicLong(0L)
            val r = try {
                task(
                    { done, total ->
                        val now = SystemClock.elapsedRealtime()
                        val prev = lastProgressAt.get()
                        // 进度最多约每 1 秒刷新一次（以及最后一张必刷），避免逐张下载时高频重组界面
                        if (done >= total || now - prev >= 1000L) {
                            if (lastProgressAt.compareAndSet(prev, now)) {
                                _cloudProgress.value = _cloudProgress.value.copy(done = done, total = total)
                            }
                        }
                    },
                    { cloudBackupCancel },
                )
            } catch (e: Exception) {
                Log.w(TAG, "$title 失败", e)
                CloudBackupManager.Result(0, 0, 0, false, false, "操作失败：${e.message ?: "未知错误"}")
            } finally {
                runCatching { if (wakeLock?.isHeld == true) wakeLock.release() }
                _cloudProgress.value = OpProgress()
                _backupProgressHidden.value = false
                // 先释放单例锁，后面补传才能启动下一轮
                cloudTaskLock.set(false)
            }
            Log.i(TAG, "$title 结束: ${r.message}")
            if (r.authExpired) _cloudExpired.value = true
            // 自动后台上传时，网络不通等“没干活”的静默失败不打扰用户；成功/有失败/授权过期才提示
            if (!silentAuto || r.authExpired || r.uploaded > 0 || r.failed > 0) {
                _cloudMessage.value = r.message
            }
            if (!r.authExpired && _cloudAuth.value != null) refreshCloudInventory()
            if (autoUploadPending) {
                autoUploadPending = false
                autoUploadAfterHide()
            }
        }
        return true
    }

    private enum class UploadTrigger { MANUAL, AUTO_PERMISSION, AUTO_AFTER_HIDE }

    /**
     * 上传到云端（本地隐私相册 → 中移云盘）的唯一入口。
     * 手动上传、隐藏后自动上传、授权后自动续传共用同一套逻辑，只用参数区分：
     * - 手动：云端列表未就绪时提示；上传全部缺失项（含上传过但云端已删的）；
     * - 自动：静默检查网络/权限、跳过「上传过但云端已删」的照片，失败不打扰用户。
     */
    private fun startUpload(trigger: UploadTrigger) {
        val manual = trigger == UploadTrigger.MANUAL
        if (_cloudAuth.value == null) {
            if (manual) _cloudMessage.value = "请先连接中移云盘"
            return
        }
        if (!manual && _cloudExpired.value) return
        if (manual && cloudTaskLock.get()) {
            _cloudMessage.value = "已有云同步任务正在进行，请稍候"
            return
        }
        val inv = _cloudInventory.value
        if (manual && (!inv.loaded || inv.loading)) {
            _cloudMessage.value = "云端照片列表还在加载，请稍候"
            return
        }
        if (!manual) {
            if (!canAccessHiddenForCloud()) return
            // 已有上传/下载任务在跑：不新开任务，等当前任务结束后由主任务统一补传新增照片
            if (cloudTaskLock.get()) {
                autoUploadPending = true
                return
            }
            if (!isNetworkAvailable()) return
        }
        // 沿用已加载好的云端列表，不再重复请求中移云盘；未加载时让 backup 自己拉取
        val snapshot = inv.files.takeIf { inv.loaded && !inv.loading && inv.error == null }
        val title = if (manual) "正在上传到中移云盘" else "正在自动上传到中移云盘"
        Log.i(TAG, "$title：skipCloudDeleted=${!manual}")
        val started = launchCloudTask(
            title = title,
            // 隐藏后的自动上传在后台进行；手动上传和刚授权后的自动续传显示进度弹窗
            startHidden = trigger == UploadTrigger.AUTO_AFTER_HIDE,
            silentAuto = !manual,
        ) { onProgress, isCancelled ->
            // 一轮上传结束后检查是否有任务期间新追加的照片：有就继续下一轮，直到没有新增
            var cloudFiles: MutableList<CloudBackupManager.CloudFile>? = snapshot?.toMutableList()
            val covered = HashSet<String>()
            var uploadedTotal = 0
            var failedTotal = 0
            var skippedTotal = 0
            var cancelledTotal = false
            var authExpiredTotal = false
            var lastMessage = ""
            var rounds = 0
            var progressBaseDone = 0
            var progressBaseTotal = 0
            while (true) {
                rounds++
                val beforePaths = dao.getHidden().map { it.hiddenPath }.toSet()
                var roundTotal = 0
                val r = cloudBackupManager.backup(
                    onProgress = { done, total ->
                        roundTotal = total
                        onProgress(progressBaseDone + done, progressBaseTotal + total)
                    },
                    isCancelled = isCancelled,
                    preloadedCloudFiles = cloudFiles?.toList(),
                    skipCloudDeleted = !manual,
                    onUploaded = { cf ->
                        addUploadedToInventory(cf)
                        cloudFiles?.add(cf)
                    },
                )
                uploadedTotal += r.uploaded
                failedTotal += r.failed
                skippedTotal = maxOf(skippedTotal, r.skipped)
                cancelledTotal = cancelledTotal || r.cancelled
                authExpiredTotal = authExpiredTotal || r.authExpired
                lastMessage = r.message
                covered += beforePaths
                progressBaseDone += roundTotal
                progressBaseTotal += roundTotal
                if (r.authExpired || r.cancelled || isCancelled()) break
                // 本轮期间隐藏的自动上传会置位 autoUploadPending；这里循环已经会兜住新增照片，清掉避免任务结束后又空跑一轮
                autoUploadPending = false
                val newPaths = dao.getHidden().map { it.hiddenPath }.toSet() - covered
                if (newPaths.isEmpty()) break
                Log.i(TAG, "$title：发现任务期间新增 ${newPaths.size} 张照片，继续下一轮")
            }
            val wasCancelled = (cancelledTotal || isCancelled()) && !authExpiredTotal
            val message = when {
                authExpiredTotal ->
                    "中移云盘授权已过期，请重新连接后继续（本次已传 $uploadedTotal 张）"
                wasCancelled ->
                    "已停止上传：本次上传 $uploadedTotal 张，失败 $failedTotal 张"
                failedTotal > 0 ->
                    if (rounds == 1) lastMessage
                    else "上传完成：成功 $uploadedTotal 张，失败 $failedTotal 张"
                uploadedTotal == 0 -> lastMessage
                else -> "上传完成：上传 $uploadedTotal 张"
            }
            CloudBackupManager.Result(
                uploadedTotal,
                skippedTotal,
                failedTotal,
                wasCancelled,
                authExpiredTotal,
                message,
            )
        }
        if (!started) {
            if (manual) _cloudMessage.value = "已有云同步任务正在进行，请稍候"
            else autoUploadPending = true
        }
    }

    /** 用户刚在云备份入口完成读取权限授权（root 或 Pictures 目录 SAF）后：直接自动续传待备份照片 */
    fun startAutoUploadAfterPermission() {
        Log.i(TAG, "权限已就绪，自动续传云端")
        startUpload(UploadTrigger.AUTO_PERMISSION)
    }

    /** 隐藏完成后：如果中移云盘可用（已连接、未过期、有网络、能读隐藏原图），自动后台上传新隐藏的照片 */
    private fun autoUploadAfterHide() {
        Log.i(TAG, "隐藏完成：自动后台上传云端")
        startUpload(UploadTrigger.AUTO_AFTER_HIDE)
    }

    private fun isNetworkAvailable(): Boolean = try {
        val cm = app.getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
        val net = cm?.activeNetwork
        val caps = if (net != null) cm.getNetworkCapabilities(net) else null
        caps?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) ?: true
    } catch (_: Exception) {
        true
    }

    /** 上传到云端（本地隐私相册 → 中移云盘，只传云端缺失的）。沿用云备份面板已加载的云端列表，不再重复拉取 */
    fun startCloudBackup() = startUpload(UploadTrigger.MANUAL)

    private val inventoryPatchLock = Any()

    /** 上传成功后把新文件即时并入本地云端列表（乐观更新），任务结束仍会用完整列表校准一次 */
    private fun addUploadedToInventory(cf: CloudBackupManager.CloudFile) {
        if (cf.fileId.isBlank()) return
        synchronized(inventoryPatchLock) {
            val cur = _cloudInventory.value
            if (!cur.loaded) return
            if (cur.files.any { it.fileId == cf.fileId }) return
            _cloudInventory.value = cur.copy(files = cur.files + cf)
        }
    }

    /** 从云端下载（中移云盘 → 本地隐私相册，只下本地缺失的）。沿用云备份面板已加载的云端列表，不再重复拉取 */
    fun startCloudDownload() {
        if (_cloudAuth.value == null) {
            _cloudMessage.value = "请先连接中移云盘"
            return
        }
        val inv = _cloudInventory.value
        if (!inv.loaded || inv.loading) {
            _cloudMessage.value = "云端照片列表还在加载，请稍候"
            return
        }
        if (cloudTaskLock.get()) {
            _cloudMessage.value = "已有云同步任务正在进行，请稍候"
            return
        }
        val snapshot = inv.files.takeIf { inv.error == null }
        val started = launchCloudTask("正在从中移云盘下载") { onProgress, isCancelled ->
            cloudBackupManager.download(onProgress, isCancelled, snapshot)
        }
        if (!started) _cloudMessage.value = "已有云同步任务正在进行，请稍候"
    }

    fun cancelCloudBackup() {
        if (_cloudProgress.value.canCancel) cloudBackupCancel = true
    }

    fun consumeCloudMessage() {
        _cloudMessage.value = null
    }

    /** root 是否可用（libsu 探测结果，null 表示还没探测完） */
    private val _rootAvailable = MutableStateFlow<Boolean?>(null)
    val rootAvailable: StateFlow<Boolean?> = _rootAvailable.asStateFlow()

    init {
        // 首次探测会触发 su 授权请求，放后台线程
        viewModelScope.launch(Dispatchers.IO) {
            _rootAvailable.value = RootHelper.isRootAvailable()
            // 旧版自动命名的「套图 N」统一迁移成「图集 N」，用户自定义名称不动
            runCatching { dao.renameLegacyAutoGroupNames() }
                .onFailure { Log.w(TAG, "迁移图集自动名称失败", it) }
        }
        // 先用上次的云端列表占位，进入隐私相册时再实时刷新
        loadInventoryCache()
        // 启动时检查中移云盘授权（快到期自动续期，失效则提示重新授权）
        checkCloudTokenOnStartup()
    }

    /** 不弹 SAF 授权就能直接恢复吗（有 root / Shizuku 已授权，或之前已授权过 Pictures 目录） */
    fun canRestoreDirectly(): Boolean =
        RootHelper.peek() == true || ShizukuHelper.canUse() || privateAlbum.hasSafTree()

    /** Shizuku 服务是否在运行（可请求授权） */
    fun hasShizukuService(): Boolean = ShizukuHelper.isBinderAlive()

    /** 请求 Shizuku 授权（主线程，Shizuku 会弹授权框） */
    fun requestShizukuPermission() = ShizukuHelper.requestPermission()

    val hiddenPhotos: StateFlow<List<HiddenPhotoEntity>> = dao.observeHidden()
        .retryWhen { cause, _ ->
            Log.w(TAG, "读取隐藏照片列表失败，稍后重试", cause)
            delay(400)
            true
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** 隐私相册回收站：从云端下载的照片在云端被删除后静默移到这里（保留 30 天） */
    val hiddenTrash: StateFlow<List<HiddenPhotoEntity>> = dao.observeHiddenTrash()
        .retryWhen { cause, _ ->
            Log.w(TAG, "读取隐私相册回收站失败，稍后重试", cause)
            delay(400)
            true
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** 发起隐藏：通过系统"修改这些照片"授权弹窗拿到写权限，界面用 StartIntentSenderForResult 启动。
     *  部分照片已被删除/无法访问时跳过它们，把剩余可访问的照片交给系统授权，并回报跳过的数量。 */
    fun requestHide(
        ids: List<Long>,
        onSystemConfirm: (IntentSender, validIds: List<Long>, skipped: Int) -> Unit,
        onError: (String) -> Unit,
    ) {
        if (ids.isEmpty()) return
        viewModelScope.launch {
            val existing = withContext(Dispatchers.IO) { queryExistingMediaIds(ids) }
            var valid = ids.filter { it in existing }
            var skipped = ids.size - valid.size
            if (skipped > 0) {
                withContext(Dispatchers.IO) { removeStalePhotos(ids.filter { it !in existing }) }
            }
            if (valid.isEmpty()) {
                onError("$skipped 张照片已不存在或无法访问")
                return@launch
            }
            while (true) {
                try {
                    val uris = valid.map { mediaUriForId(it) }
                    val pi = MediaStore.createWriteRequest(app.contentResolver, uris)
                    Log.i(TAG, "requestHide ids=$valid skipped=$skipped")
                    onSystemConfirm(pi.intentSender, valid, skipped)
                    return@launch
                } catch (e: IllegalArgumentException) {
                    // 系统判定某张照片已不存在/无法访问（Invalid Uri）：只剔掉它，其余继续
                    val badRaw = parseInvalidMediaId(e.message)
                    val badId = when {
                        badRaw == null -> null
                        badRaw in valid -> badRaw
                        -badRaw in valid -> -badRaw
                        else -> null
                    }
                    if (badId == null) {
                        Log.w(TAG, "requestHide 失败", e)
                        onError(e.message ?: "无法发起隐藏请求")
                        return@launch
                    }
                    valid = valid - badId
                    skipped++
                    Log.w(TAG, "requestHide 跳过无法访问的照片 id=$badId，剩余 ${valid.size} 张")
                    if (valid.isEmpty()) {
                        onError("$skipped 张照片已不存在或无法访问")
                        return@launch
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "requestHide 失败", e)
                    onError(e.message ?: "无法发起隐藏请求")
                    return@launch
                }
            }
        }
    }

    /** 查询这些 mediaId 中哪些仍存在于媒体库且原文件可读（已删除/已进系统回收站/失效的不会出现在结果里） */
    private suspend fun queryExistingMediaIds(ids: List<Long>): Set<Long> {
        val t0 = SystemClock.elapsedRealtime()
        var queryMs = 0L
        val candidateIds = HashSet<Long>()
        for (chunk in ids.chunked(400)) {
            // 负数 id 是视频，不走图片表查询，直接检查可读性
            val videoIds = chunk.filter { it < 0 }
            val imageIds = chunk.filter { it >= 0 }
            candidateIds += videoIds
            if (imageIds.isNotEmpty()) {
                val tq = SystemClock.elapsedRealtime()
                val placeholders = imageIds.joinToString(",") { "?" }
                try {
                    app.contentResolver.query(
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                        arrayOf(MediaStore.MediaColumns._ID),
                        "${MediaStore.MediaColumns._ID} IN ($placeholders)",
                        imageIds.map { it.toString() }.toTypedArray(),
                        null,
                    )?.use { c ->
                        while (c.moveToNext()) candidateIds += c.getLong(0)
                    }
                } catch (e: Exception) {
                    // 查询失败时不预先剔除，交给后面的 createWriteRequest / 隐藏流程逐张处理
                    Log.w(TAG, "查询照片是否仍存在失败: $e")
                    candidateIds += imageIds
                }
                queryMs += SystemClock.elapsedRealtime() - tq
            }
        }
        // openFd 是跨进程调用，逐张顺序做很慢（实测 2500 张要 16s+），这里并发检查可读性
        val tCheck = SystemClock.elapsedRealtime()
        val out = java.util.Collections.synchronizedSet(HashSet<Long>())
        val semaphore = Semaphore(16)
        coroutineScope {
            for (id in candidateIds) {
                launch(Dispatchers.IO) {
                    semaphore.withPermit {
                        if (isReadableMedia(id)) out += id
                    }
                }
            }
        }
        val readableMs = SystemClock.elapsedRealtime() - tCheck
        Log.i(
            TAG,
            "hideT queryExistingMediaIds: 请求 ${ids.size} 张，存在 ${out.size} 张，" +
                "MediaStore查询 ${queryMs}ms，并发openFd(16路) ${readableMs}ms，总 ${SystemClock.elapsedRealtime() - t0}ms",
        )
        return out.toSet()
    }

    /**
     * 原文件是否还能读取。部分设备的 MediaStore 会残留指向已移入系统回收站文件（`.trashed-*`）的记录，
     * 此时查得到 id 但打开原路径会报 FileNotFoundException，需要当作已不存在跳过。
     */
    private fun isReadableMedia(id: Long): Boolean {
        val uri = mediaUriForId(id)
        return try {
            app.contentResolver.openFileDescriptor(uri, "r")?.use { true } ?: false
        } catch (e: java.io.FileNotFoundException) {
            Log.w(TAG, "原文件已不存在或不可读 id=$id")
            false
        } catch (e: Exception) {
            // 其他异常保守视为仍存在，避免误删有效照片
            Log.w(TAG, "检查原文件是否可读失败 id=$id", e)
            true
        }
    }

    /** 发起隐藏前已被判定为不存在/不可读的照片：从首页照片表清掉，界面立即刷新 */
    private suspend fun removeStalePhotos(ids: List<Long>) {
        if (ids.isEmpty()) return
        runCatching { dao.deleteByIds(ids) }
            .onFailure { Log.w(TAG, "清理已失效照片记录失败 ids=$ids", it) }
    }

    /** 本地操作（隐藏/恢复/删除）进度；云端上传/下载用单独的 cloudProgress，互不覆盖 */
    private val _opProgress = MutableStateFlow(OpProgress())
    val opProgress: StateFlow<OpProgress> = _opProgress.asStateFlow()

    /**
     * 系统授权通过后执行隐藏（挪文件 + 记录原路径 + 删分析记录）。
     * 期间通过 opProgress 上报进度，界面显示"正在隐藏 i / N"进度框直到完成。
     */
    fun completeHide(
        ids: List<Long>,
        skippedInvalid: Int = 0,
        onResult: (moved: Int, message: String) -> Unit,
    ) {
        viewModelScope.launch {
            _opProgress.value = OpProgress(active = true, title = "正在隐藏照片", done = 0, total = ids.size)
            val r = try {
                privateAlbum.hide(ids, skippedInvalid, knownHashes = cleanupMatchedHashes) { done, total ->
                    _opProgress.value = _opProgress.value.copy(done = done, total = total)
                }
            } catch (e: Exception) {
                Log.w(TAG, "completeHide 失败", e)
                PrivateAlbumManager.OpResult(0, ids.size + skippedInvalid, "隐藏失败：${e.message ?: "未知错误"}")
            } finally {
                _opProgress.value = OpProgress()
            }
            // 隐藏成功后：中移云盘可用则自动后台上传（不弹进度框，点右上角云备份图标可查看进度）
            if (r.moved > 0) autoUploadAfterHide()
            onResult(r.moved, r.message)
        }
    }

    /** 本机是否具备「先复制到隐私相册、再把原图走系统回收站」的隐藏能力（root / Shizuku / 已授权 Pictures 目录） */
    fun canCopyThenTrashHide(): Boolean = privateAlbum.canCopyThenTrash()

    /** 复制阶段完成、等待系统「移入回收站」确认的隐藏会话（确认/取消前暂存内存） */
    @Volatile
    private var pendingCopyHide: PrivateAlbumManager.PendingHideCopy? = null

    /**
     * 隐藏（推荐流程）：先把照片复制进隐私相册，再请求系统 `createTrashRequest` 把原图移入回收站。
     * 直接移动文件可能被小米等系统的云相册误判为"本地没同步下来"而把原图拉回来，走系统回收站才是正常删除。
     * 复制期间通过 opProgress 上报进度；复制完成后回传系统回收站确认的 IntentSender，
     * 用户确认后调 [completeHideCopy]，取消则调 [cancelHideCopy] 回滚已复制的文件。
     */
    fun prepareHideCopy(
        ids: List<Long>,
        onSystemTrashConfirm: (IntentSender, skipped: Int) -> Unit,
        onError: (String) -> Unit,
    ) {
        if (ids.isEmpty()) return
        viewModelScope.launch {
            val tStart = SystemClock.elapsedRealtime()
            Log.i(TAG, "hideT VM.prepareHideCopy 开始：${ids.size} 张")
            val existing = withContext(Dispatchers.IO) { queryExistingMediaIds(ids) }
            val tExist = SystemClock.elapsedRealtime()
            val valid = ids.filter { it in existing }
            val skipped = ids.size - valid.size
            if (skipped > 0) {
                withContext(Dispatchers.IO) { removeStalePhotos(ids.filter { it !in existing }) }
            }
            Log.i(TAG, "hideT 预检查完成：有效 ${valid.size} 张、跳过 $skipped 张，累计 ${SystemClock.elapsedRealtime() - tStart}ms（查询后 ${tExist - tStart}ms）")
            if (valid.isEmpty()) {
                onError("$skipped 张照片已不存在或无法访问")
                return@launch
            }
            _opProgress.value = OpProgress(active = true, title = "正在准备隐私相册", indeterminate = true)
            val prepStart = SystemClock.elapsedRealtime()
            val prep = try {
                privateAlbum.prepareHideCopy(valid, skipped, knownHashes = cleanupMatchedHashes) { done, total ->
                    val cur = _opProgress.value
                    _opProgress.value = if (cur.indeterminate) {
                        // 预览/哈希准备阶段完成，开始真正复制才切到确定进度
                        OpProgress(active = true, title = "正在复制到隐私相册", done = done, total = total)
                    } else {
                        cur.copy(done = done, total = total)
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "prepareHideCopy 失败", e)
                PrivateAlbumManager.HidePrepareResult(null, "隐藏失败：${e.message ?: "未知错误"}")
            } finally {
                _opProgress.value = OpProgress()
            }
            Log.i(
                TAG,
                "hideT privateAlbum.prepareHideCopy 返回：用时 ${SystemClock.elapsedRealtime() - prepStart}ms，" +
                    "从开始累计 ${SystemClock.elapsedRealtime() - tStart}ms，"
                    + "rows=${prep.pending?.rows?.size ?: -1} merged=${prep.pending?.merged ?: -1} trashIds=${prep.pending?.trashIds?.size ?: -1}",
            )
            val pending = prep.pending
            if (pending == null) {
                onError(prep.error ?: "隐藏失败")
                return@launch
            }
            if (pending.trashIds.isEmpty()) {
                runCatching { privateAlbum.discardHideCopy(pending) }
                onError(prep.error ?: "隐藏失败：照片无法复制到隐私相册")
                return@launch
            }
            try {
                val uris = pending.trashIds.map { mediaUriForId(it) }
                val pi = MediaStore.createTrashRequest(app.contentResolver, uris, true)
                pendingCopyHide = pending
                Log.i(TAG, "prepareHideCopy ids=${pending.trashIds} 等待系统移入回收站确认")
                onSystemTrashConfirm(pi.intentSender, skipped)
            } catch (e: Exception) {
                Log.w(TAG, "createTrashRequest 失败", e)
                pendingCopyHide = null
                runCatching { privateAlbum.discardHideCopy(pending) }
                onError("无法打开系统回收站确认弹窗：${e.message ?: "未知错误"}")
            }
        }
    }

    /** 用户在系统「移入回收站」弹窗点了确认：把已复制的照片写入隐私相册并清理首页照片记录 */
    fun completeHideCopy(onResult: (moved: Int, message: String) -> Unit) {
        val pending = pendingCopyHide
        if (pending == null) {
            onResult(0, "隐藏失败：会话已失效")
            return
        }
        pendingCopyHide = null
        viewModelScope.launch {
            val r = try {
                privateAlbum.approveHideCopy(pending)
            } catch (e: Exception) {
                Log.w(TAG, "approveHideCopy 失败", e)
                PrivateAlbumManager.OpResult(0, pending.trashIds.size, "隐藏失败：${e.message ?: "未知错误"}")
            }
            if (r.moved > 0) autoUploadAfterHide()
            onResult(r.moved, r.message)
        }
    }

    /** 用户在系统「移入回收站」弹窗点了取消：删除本次复制进隐私相册的文件与预览图 */
    fun cancelHideCopy() {
        val pending = pendingCopyHide ?: return
        pendingCopyHide = null
        viewModelScope.launch {
            runCatching { privateAlbum.discardHideCopy(pending) }
            Log.i(TAG, "cancelHideCopy 已回滚 ${pending.rows.size} 张复制文件")
        }
    }

    /**
     * 首页「相册瘦身」：弹窗打开后一次完成「加载云端文件列表 -> 比对本地照片得到匹配列表」，
     * 比对完成后弹窗再显示操作方式；用户选择方式并二次确认时直接复用结果，不再重新计算。
     * 期间通过 opProgress 上报进度，支持取消。
     */
    private var cleanupScanJob: Job? = null
    /** 最近一次「相册瘦身」扫描时算出的命中照片哈希（含未入库的媒体库照片），隐藏时直接复用不再重算 */
    private var cleanupMatchedHashes: Map<Long, CloudBackupManager.LocalFileHash> = emptyMap()

    fun scanCloudBackedUpPhotos(onResult: (CloudBackupManager.LocalCloudCopyResult) -> Unit) {
        cleanupScanJob?.cancel()
        cleanupScanJob = viewModelScope.launch {
            _opProgress.value = OpProgress(active = true, title = "正在获取云端文件列表", indeterminate = true)
            val r = try {
                coroutineScope {
                    var cloudFinished = false
                    var localFinished = false
                    // 两个任务并行：一边拉云端「藏图备份」列表，一边扫描本地媒体库并获取每张照片的哈希
                    val cloudDeferred = async { cloudBackupManager.loadCloudCopyIndex() }
                    val localDeferred = async {
                        cloudBackupManager.buildLocalMediaHashIndex { done, total ->
                            if (done >= total) localFinished = true
                            _opProgress.value = if (localFinished && !cloudFinished) {
                                // 本地哈希先算完，只剩云端列表在拉取：改用不定态 loading 动画等待云端
                                OpProgress(active = true, title = "正在获取云端文件列表…", indeterminate = true)
                            } else {
                                OpProgress(
                                    active = true,
                                    title = if (cloudFinished) "正在获取本地照片哈希" else "正在获取云端列表并计算本地哈希",
                                    done = done,
                                    total = total,
                                )
                            }
                        }
                    }
                    val indexResult = cloudDeferred.await()
                    cloudFinished = true
                    val index = indexResult.index
                    if (index == null) {
                        // 云端列表失败时本地哈希也没用了，取消掉剩余任务
                        localDeferred.cancel()
                        CloudBackupManager.LocalCloudCopyResult(emptyList(), 0, indexResult.error, indexResult.authExpired)
                    } else {
                        _opProgress.value = OpProgress(
                            active = true,
                            title = if (localFinished) "正在比对云端副本" else "正在获取本地照片哈希…",
                            indeterminate = true,
                        )
                        val local = localDeferred.await()
                        cloudBackupManager.matchCloudCopy(index, local)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "比对云端副本失败", e)
                CloudBackupManager.LocalCloudCopyResult(emptyList(), 0, "比对失败：${e.message ?: "未知错误"}")
            } finally {
                _opProgress.value = OpProgress()
                cleanupScanJob = null
            }
            cleanupMatchedHashes = r.hashes
            onResult(r)
        }
    }

    /** 取消「相册瘦身」的云端列表/本地比对扫描 */
    fun cancelCloudBackedUpScan() {
        cleanupScanJob?.cancel()
        cleanupScanJob = null
        _opProgress.value = OpProgress()
    }

    /**
     * 隐藏前预检（在任何文件被移动之前执行）：
     * - 没有 root / Shizuku / SAF 时，先用兼容性探测确认本机 MediaStore 能否可靠隐藏到 "." 目录；
     *   若系统会改写目录名（实测 vivo、Motorola Android 16 等），先提示授权，避免移走后才失败或照片仍可见；
     * - 具备复制流程能力时顺便尝试准备好隐藏目录和 .nomedia，失败也不阻塞（复制流程会自行创建目录）。
     */
    fun prepareHideDirs(recheck: Boolean = false, onReady: () -> Unit, onNeedSetup: () -> Unit) {
        viewModelScope.launch {
            val t0 = SystemClock.elapsedRealtime()
            val canCopy = withContext(Dispatchers.IO) {
                if (recheck) RootHelper.probeFresh()
                privateAlbum.canCopyThenTrash()
            }
            Log.i(TAG, "hideT prepareHideDirs 权限探测 用时 ${SystemClock.elapsedRealtime() - t0}ms canCopy=$canCopy")
            if (!canCopy && !privateAlbum.isMediaStoreHiddenCompatible()) {
                // 本机 MediaStore 会把隐藏目录改写/继续索引，必须用 root / Shizuku / SAF，预检不通过就不移动任何文件
                onNeedSetup()
                return@launch
            }
            if (canCopy) {
                val t1 = SystemClock.elapsedRealtime()
                withContext(Dispatchers.IO) { privateAlbum.ensureHiddenDirsReady() }
                Log.i(TAG, "hideT prepareHideDirs ensureHiddenDirsReady 用时 ${SystemClock.elapsedRealtime() - t1}ms")
            }
            Log.i(TAG, "hideT prepareHideDirs 完成 总用时 ${SystemClock.elapsedRealtime() - t0}ms")
            onReady()
        }
    }

    /** 用户按提示执行 adb 初始化（或补授权 root/Shizuku）后，验证隐藏目录是否已生效 */
    fun verifyHiddenSetup(onDone: (Boolean) -> Unit) {
        viewModelScope.launch {
            val ok = try {
                privateAlbum.verifyHiddenSetup()
            } catch (e: Exception) {
                Log.w(TAG, "verifyHiddenSetup 失败", e)
                false
            }
            onDone(ok)
        }
    }

    /** 授权 Pictures 目录后的收尾：给已有隐藏照片补 .nomedia 并重扫媒体库（回调是否成功） */
    fun ensureNomediaAfterSaf(onDone: (ok: Boolean) -> Unit) {
        viewModelScope.launch {
            val ok = try {
                privateAlbum.ensureNomediaForHidden()
            } catch (e: Exception) {
                Log.w(TAG, "ensureNomediaAfterSaf 失败", e)
                false
            }
            onDone(ok)
        }
    }

    /** 是否已授权 Pictures 目录（SAF，用于恢复时读取隐藏文件） */
    fun hasSafTree(): Boolean = privateAlbum.hasSafTree()

    fun saveSafTree(uri: Uri) = privateAlbum.saveSafTree(uri)

    /** 隐藏照片元数据清单同步（只有本次进程首次启动恢复时触发一次） */
    private var hiddenRecoveryStarted = false

    /**
     * App 启动完成权限向导后调用：扫描 Pictures/.PrivateAlbum（及历史 _.PrivateAlbum）里
     * 数据库缺失的隐藏文件并登记回隐私相册，用于卸载重装后找回之前隐藏的照片。
     */
    fun recoverHiddenPhotosFromStorage() {
        if (hiddenRecoveryStarted) return
        hiddenRecoveryStarted = true
        viewModelScope.launch {
            val recovered = try {
                withContext(Dispatchers.IO) { privateAlbum.recoverMissingHiddenPhotos() }
            } catch (e: Exception) {
                Log.w(TAG, "恢复隐藏照片记录失败", e)
                0
            }
            if (recovered > 0) {
                Log.i(TAG, "已从隐藏目录恢复 $recovered 张照片记录")
                withContext(Dispatchers.Main) {
                    Toast.makeText(app, "已找回 $recovered 张之前隐藏的照片", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    /** 后台把当前隐藏照片记录同步到隐藏目录下的元数据清单 */
    private fun syncHiddenManifest() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { privateAlbum.writeHiddenManifest() }
                .onFailure { Log.w(TAG, "同步隐藏照片元数据清单失败", it) }
        }
    }

    private val hiddenOriginalCache = java.util.concurrent.ConcurrentHashMap<String, PrivateAlbumManager.HiddenOriginal>()
    private val hiddenOriginalMutex = Mutex()

    /** 读取隐藏照片原图缓存文件与分辨率（带内存缓存），供隐私相册详情弹窗显示原图 */
    fun loadHiddenOriginal(item: HiddenPhotoEntity, onResult: (PrivateAlbumManager.HiddenOriginal) -> Unit) {
        hiddenOriginalCache[item.hiddenPath]?.let {
            onResult(it)
            return
        }
        viewModelScope.launch {
            val r = hiddenOriginalMutex.withLock {
                hiddenOriginalCache[item.hiddenPath] ?: run {
                    val loaded = try {
                        privateAlbum.loadHiddenOriginal(item)
                    } catch (e: Exception) {
                        Log.w(TAG, "读取隐藏原图失败：${item.displayName}", e)
                        PrivateAlbumManager.HiddenOriginal(null, null)
                    }
                    if (loaded.file != null) hiddenOriginalCache[item.hiddenPath] = loaded
                    loaded
                }
            }
            onResult(r)
        }
    }

    /** 云端浏览详情用：按需下载云端原图到本地缓存，返回缓存文件；不限制缓存数量（系统可自动清理 cacheDir） */
    private val cloudOriginalCache = HashMap<String, File>()
    private val cloudOriginalMutex = Mutex()

    fun loadCloudOriginal(cf: CloudBackupManager.CloudFile, onResult: (File?) -> Unit) {
        cloudOriginalCache[cf.fileId]?.takeIf { it.exists() }?.let {
            onResult(it)
            return
        }
        viewModelScope.launch {
            val file = cloudOriginalMutex.withLock {
                cloudOriginalCache[cf.fileId]?.takeIf { it.exists() } ?: run {
                    val loaded = withContext(Dispatchers.IO) {
                        val dir = File(app.cacheDir, "cloud139_view").apply { mkdirs() }
                        val ext = if (cf.isVideo) {
                            cf.name.substringAfterLast('.', "mp4").lowercase().ifBlank { "mp4" }
                        } else {
                            "img"
                        }
                        val dst = File(dir, "${cf.fileId}.$ext")
                        if (dst.exists() && dst.length() > 0 && (cf.size <= 0 || dst.length() == cf.size)) {
                            dst.setLastModified(System.currentTimeMillis())
                            dst
                        } else {
                            val auth = _cloudAuth.value
                            if (auth == null) {
                                null
                            } else {
                                val client = Cloud139Client(auth.token, onTokenRefreshed = { t, exp ->
                                    cloudStore.updateToken(t, exp)
                                    _cloudAuth.value = cloudStore.load()
                                })
                                val ok = try {
                                    client.prepare()
                                    client.downloadFile(cf.fileId, dst)
                                    true
                                } catch (e: Cloud139Client.AuthExpiredException) {
                                    _cloudExpired.value = true
                                    Log.w(TAG, "读取云端原图：授权已失效", e)
                                    false
                                } catch (e: Exception) {
                                    Log.w(TAG, "读取云端原图失败：${cf.name}", e)
                                    false
                                }
                                if (ok && dst.exists() && dst.length() > 0) {
                                    dst.setLastModified(System.currentTimeMillis())
                                    dst
                                } else {
                                    dst.delete()
                                    null
                                }
                            }
                        }
                    }
                    if (loaded != null) cloudOriginalCache[cf.fileId] = loaded
                    loaded
                }
            }
            onResult(file)
        }
    }

    /** 云端视频在线播放：只取 CDN 下载直链，不下载整个文件 */
    fun getCloudVideoUrl(cf: CloudBackupManager.CloudFile, onResult: (String?) -> Unit) {
        viewModelScope.launch {
            val auth = _cloudAuth.value
            if (auth == null) {
                onResult(null)
                return@launch
            }
            val url = withContext(Dispatchers.IO) {
                try {
                    val client = Cloud139Client(auth.token, onTokenRefreshed = { t, exp ->
                        cloudStore.updateToken(t, exp)
                        _cloudAuth.value = cloudStore.load()
                    })
                    client.prepare()
                    client.getDownloadUrl(cf.fileId)
                } catch (e: Cloud139Client.AuthExpiredException) {
                    _cloudExpired.value = true
                    Log.w(TAG, "获取云端视频地址：授权已失效", e)
                    null
                } catch (e: Exception) {
                    Log.w(TAG, "获取云端视频地址失败：${cf.name}", e)
                    null
                }
            }
            onResult(url)
        }
    }

    private suspend fun downloadCloudFile(cf: CloudBackupManager.CloudFile): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        if (!privateAlbum.canAccessHiddenFiles()) {
            return@withContext false to "云备份需要 root 或授权 Pictures 目录（用于读写隐藏原图）"
        }
        val auth = _cloudAuth.value ?: return@withContext false to "请先连接中移云盘"
        val tmpDir = File(app.cacheDir, "cloud139_tmp").apply { mkdirs() }
        val tmp = File(tmpDir, "single_dl_${System.nanoTime()}.tmp")
        try {
            val cached = cloudOriginalCache[cf.fileId]?.takeIf {
                it.exists() && it.length() > 0 && (cf.size <= 0 || it.length() == cf.size)
            }
            if (cached != null) {
                cached.copyTo(tmp, overwrite = true)
            } else {
                val client = Cloud139Client(auth.token, onTokenRefreshed = { t, exp ->
                    cloudStore.updateToken(t, exp)
                    _cloudAuth.value = cloudStore.load()
                })
                client.prepare()
                client.downloadFile(cf.fileId, tmp)
            }
            val items = dao.getHidden()
            val existingMin = items.minOfOrNull { it.mediaId } ?: 0L
            val mediaId = if (existingMin < 0) existingMin - 1 else -1L
            val categoryKey = PhotoCategory.entries.firstOrNull { it.label == cf.categoryLabel }?.key
                ?: PhotoCategory.OTHER.key
            val row = privateAlbum.importHiddenFromTemp(tmp, cf.categoryLabel, cf.name, categoryKey, mediaId)
                ?: return@withContext false to "写入隐私相册失败"
            dao.upsertHidden(listOf(row))
            val sha = HashName.shaFromName(cf.name)
                ?: runCatching { HashName.sha256File(tmp) }.getOrDefault("")
            dao.upsertCloudBackup(
                CloudBackupEntity(
                    mediaId = row.mediaId,
                    name = row.displayName,
                    size = row.size,
                    sha256 = sha,
                    category = row.category,
                    remoteFileId = cf.fileId,
                    remoteName = cf.name,
                    backedUpAt = System.currentTimeMillis(),
                ),
            )
            runCatching { privateAlbum.writeHiddenManifest() }
            true to "已下载到隐私相册"
        } catch (e: Cloud139Client.AuthExpiredException) {
            _cloudExpired.value = true
            Log.w(TAG, "云端下载：授权已失效", e)
            false to "中移云盘授权已过期，请重新授权"
        } catch (e: Exception) {
            Log.w(TAG, "云端下载失败：${cf.name}", e)
            false to "下载失败：${e.message ?: "未知错误"}"
        } finally {
            tmp.delete()
        }
    }

    /** 云端浏览详情「下载」：把单张云端照片下载并导入本地隐私相册（root 或已授权 Pictures 目录） */
    fun downloadCloudPhoto(cf: CloudBackupManager.CloudFile, onResult: (ok: Boolean, message: String) -> Unit) {
        viewModelScope.launch {
            val (ok, message) = downloadCloudFile(cf)
            onResult(ok, message)
        }
    }

    /** 云端浏览多选「下载」：逐张下载并导入隐私相册，期间显示进度，跳过已在本地存在的照片由界面筛选 */
    fun downloadCloudPhotos(
        files: List<CloudBackupManager.CloudFile>,
        onResult: (ok: Int, failed: Int, message: String) -> Unit,
    ) {
        if (files.isEmpty()) {
            onResult(0, 0, "没有需要下载的照片")
            return
        }
        viewModelScope.launch {
            if (!withContext(Dispatchers.IO) { privateAlbum.canAccessHiddenFiles() }) {
                onResult(0, files.size, "云备份需要 root 或授权 Pictures 目录（用于读写隐藏原图）")
                return@launch
            }
            if (_cloudAuth.value == null) {
                onResult(0, files.size, "请先连接中移云盘")
                return@launch
            }
            _opProgress.value = OpProgress(active = true, title = "正在下载到隐私相册", done = 0, total = files.size)
            var okCount = 0
            var failed = 0
            var lastError = ""
            try {
                for ((index, cf) in files.withIndex()) {
                    val (ok, msg) = downloadCloudFile(cf)
                    if (ok) okCount++ else {
                        failed++
                        lastError = msg
                    }
                    _opProgress.value = _opProgress.value.copy(done = index + 1)
                }
            } finally {
                _opProgress.value = OpProgress()
            }
            val message = when {
                failed == 0 -> "已下载 $okCount 张到隐私相册"
                okCount == 0 -> "下载失败：$lastError"
                else -> "已下载 $okCount 张，失败 $failed 张：$lastError"
            }
            onResult(okCount, failed, message)
        }
    }

    /** 云端浏览详情「删除」：把该文件从中移云盘移到回收站；来源云端的本地副本跟随移入隐私相册回收站 */
    fun deleteCloudPhoto(cf: CloudBackupManager.CloudFile, onResult: (ok: Boolean, message: String) -> Unit) {
        viewModelScope.launch {
            val (ok, message) = withContext(Dispatchers.IO) {
                val auth = _cloudAuth.value ?: return@withContext false to "请先连接中移云盘"
                val client = Cloud139Client(auth.token, onTokenRefreshed = { t, exp ->
                    cloudStore.updateToken(t, exp)
                    _cloudAuth.value = cloudStore.load()
                })
                try {
                    client.prepare()
                    client.deleteFiles(listOf(cf.fileId))
                    true to "已从云端删除（可在中移云盘回收站恢复）"
                } catch (e: Cloud139Client.AuthExpiredException) {
                    _cloudExpired.value = true
                    Log.w(TAG, "云端单张删除：授权已失效", e)
                    false to "中移云盘授权已过期，请重新授权"
                } catch (e: Exception) {
                    Log.w(TAG, "云端单张删除失败：${cf.name}", e)
                    false to "删除失败：${e.message ?: "未知错误"}"
                }
            }
            if (ok) {
                withContext(Dispatchers.IO) {
                    try {
                        cloudOriginalCache.remove(cf.fileId)?.delete()
                        removeInventoryFiles(setOf(cf.fileId))
                        // 云端文件没了：来源「云端下载」的本地照片按既有规则静默移入回收站
                        trashCloudOriginalsMissing(_cloudInventory.value.files)
                    } catch (e: Exception) {
                        Log.w(TAG, "云端删除后同步本地状态失败", e)
                    }
                }
            }
            onResult(ok, message)
        }
    }

    /**
     * 云端备份面板「瘦身」：删除隐私相册里已备份到云端的本地原图，释放本机空间，云端副本保留。
     * 与「删除」不同：不删除云端备份，只是让这些云端照片回到「未下载」状态，之后可重新下载。
     */
    fun slimPrivateAlbum(paths: List<String>, onResult: (deleted: Int, message: String) -> Unit) {
        if (paths.isEmpty()) {
            onResult(0, "")
            return
        }
        viewModelScope.launch {
            _opProgress.value = OpProgress(active = true, title = "正在瘦身隐私相册", done = 0, total = paths.size)
            val r = try {
                val set = paths.toSet()
                val items = dao.getHidden().filter { it.hiddenPath in set }
                privateAlbum.deleteHidden(items) { done, total ->
                    _opProgress.value = _opProgress.value.copy(done = done, total = total)
                }
            } catch (e: Exception) {
                Log.w(TAG, "slimPrivateAlbum 失败", e)
                PrivateAlbumManager.OpResult(0, paths.size, "瘦身失败：${e.message ?: "未知错误"}")
            }
            try {
                if (r.succeededItems.isNotEmpty()) {
                    r.succeededItems.map { it.mediaId }.chunked(500).forEach { dao.deleteCloudBackups(it) }
                }
            } finally {
                _opProgress.value = OpProgress()
            }
            val msg = when {
                r.moved <= 0 -> r.message.ifBlank { "瘦身失败" }
                r.moved < paths.size -> "已瘦身 ${r.moved} 张，${paths.size - r.moved} 张未能删除"
                else -> "已瘦身 ${r.moved} 张，云端副本保留"
            }
            onResult(r.moved, msg)
        }
    }

    /** 云端浏览多选「删除」：批量移到中移云盘回收站；来源云端的本地副本跟随移入隐私相册回收站 */
    fun deleteCloudPhotos(files: List<CloudBackupManager.CloudFile>, onResult: (ok: Boolean, deleted: Int, message: String) -> Unit) {
        if (files.isEmpty()) {
            onResult(true, 0, "")
            return
        }
        viewModelScope.launch {
            val auth = _cloudAuth.value
            if (auth == null) {
                onResult(false, 0, "请先连接中移云盘")
                return@launch
            }
            val ids = files.map { it.fileId }
            _opProgress.value = OpProgress(active = true, title = "正在删除云端照片", done = 0, total = files.size)
            val (ok, message) = withContext(Dispatchers.IO) {
                val client = Cloud139Client(auth.token, onTokenRefreshed = { t, exp ->
                    cloudStore.updateToken(t, exp)
                    _cloudAuth.value = cloudStore.load()
                })
                try {
                    client.prepare()
                    client.deleteFiles(ids)
                    true to "已删除 ${files.size} 张云端照片（可在中移云盘回收站恢复）"
                } catch (e: Cloud139Client.AuthExpiredException) {
                    _cloudExpired.value = true
                    Log.w(TAG, "云端批量删除：授权已失效", e)
                    false to "中移云盘授权已过期，请重新授权"
                } catch (e: Exception) {
                    Log.w(TAG, "云端批量删除失败", e)
                    false to "删除失败：${e.message ?: "未知错误"}"
                }
            }
            if (ok) {
                withContext(Dispatchers.IO) {
                    try {
                        ids.forEach { cloudOriginalCache.remove(it)?.delete() }
                        removeInventoryFiles(ids.toSet())
                        // 云端文件没了：来源「云端下载」的本地照片按既有规则静默移入回收站
                        trashCloudOriginalsMissing(_cloudInventory.value.files)
                    } catch (e: Exception) {
                        Log.w(TAG, "云端批量删除后同步本地状态失败", e)
                    }
                }
            }
            _opProgress.value = OpProgress()
            onResult(ok, if (ok) files.size else 0, message)
        }
    }

    /**
     * 给还缺预览图的隐藏照片补生成预览（SAF 读取隐藏文件后解码缩小）。
     * 每生成一批通过 [onProgress] 通知界面刷新缩略图，全部完成后回调 [onDone] 补生成数量。
     */
    fun ensureHiddenPreviews(
        onDone: (generated: Int) -> Unit,
        onProgress: () -> Unit = {},
    ) {
        viewModelScope.launch {
            // 按界面默认顺序（隐藏时间倒序）补生成，先让当前可见的靠前照片出缩略图
            val items = dao.getHidden().sortedByDescending { it.hiddenAt }
            val generated = if (items.any { !privateAlbum.previewFile(it.mediaId).exists() }) {
                privateAlbum.ensurePreviews(items) {
                    withContext(Dispatchers.Main.immediate) { onProgress() }
                }
            } else {
                0
            }
            onDone(generated)
        }
    }

    /**
     * 移动分组：把隐私相册里选中的照片移到另一个分类目录，已在目标分组的照片自动跳过。
     * 移动后把这些照片标记为「本机照片」，并把已上传云端的对应文件在云端也移到新分类目录，
     * 本地备份记录与云端列表缓存一并更新。
     */
    fun moveHiddenCategory(
        paths: List<String>,
        target: PhotoCategory,
        onResult: (ok: Boolean, message: String) -> Unit,
    ) {
        if (paths.isEmpty()) {
            onResult(false, "请先选择照片")
            return
        }
        viewModelScope.launch {
            _opProgress.value = OpProgress(active = true, title = "正在移动到「${target.label}」", done = 0, total = paths.size)
            var ok = false
            var message = ""
            try {
                val set = paths.toSet()
                val oldItems = withContext(Dispatchers.IO) { dao.getHidden().filter { it.hiddenPath in set } }
                val r = privateAlbum.moveHiddenToCategory(oldItems, target) { done, total ->
                    _opProgress.value = _opProgress.value.copy(done = done, total = total)
                }
                ok = r.failed == 0
                message = r.message
                if (r.moved > 0) {
                    val movedItems = r.succeededItems
                    val movedMediaIds = movedItems.map { it.mediaId }
                    val hasCloudRecord = withContext(Dispatchers.IO) {
                        val ids = movedMediaIds.toSet()
                        dao.getCloudBackups().any { it.mediaId in ids }
                    }
                    withContext(Dispatchers.IO) {
                        movedItems.map { it.hiddenPath }.chunked(500).forEach {
                            dao.setHiddenSource(it, HiddenPhotoEntity.SOURCE_LOCAL)
                        }
                        movedMediaIds.chunked(500).forEach {
                            dao.updateCloudBackupCategory(it, target.key)
                        }
                    }
                    // 云端已上传的文件跟随移至新分类目录（不重传内容）
                    when {
                        _cloudAuth.value == null -> {
                            if (hasCloudRecord) message = "$message；未连接中移云盘，云端备份未移动"
                        }
                        _cloudExpired.value -> {
                            if (hasCloudRecord) message = "$message；中移云盘授权已过期，云端备份未移动"
                        }
                        else -> {
                            _opProgress.value = OpProgress(active = true, title = "正在移动云端备份", indeterminate = true)
                            val movedIdSet = movedMediaIds.toSet()
                            val preMoveItems = oldItems.filter { it.mediaId in movedIdSet }
                            val cr = cloudBackupManager.moveCloudCopiesToCategory(preMoveItems, target) { done, total ->
                                _opProgress.value = OpProgress(active = true, title = "正在移动云端备份", done = done, total = total)
                            }
                            if (cr.authExpired) _cloudExpired.value = true
                            if (cr.movedFileIds.isNotEmpty()) updateInventoryCategories(cr.movedFileIds.toSet(), target.label)
                            if (cr.message.isNotBlank()) message = "$message；${cr.message}"
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "moveHiddenCategory 失败", e)
                ok = false
                message = "移动失败：${e.message ?: "未知错误"}"
            } finally {
                _opProgress.value = OpProgress()
            }
            onResult(ok, message)
        }
    }

    /**
     * 云端浏览多选移动分组：把选中的云端文件移到目标分类目录；
     * 如果本地隐私相册已下载对应文件，本地文件也一起移到目标分类，并把来源标记为「本机照片」。
     */
    fun moveCloudFilesToCategory(
        files: List<CloudBackupManager.CloudFile>,
        target: PhotoCategory,
        onResult: (ok: Boolean, message: String) -> Unit,
    ) {
        if (files.isEmpty()) {
            onResult(false, "请先选择照片")
            return
        }
        viewModelScope.launch {
            _opProgress.value = OpProgress(active = true, title = "正在移动云端照片", indeterminate = true)
            var ok = false
            var message = ""
            try {
                val cr = cloudBackupManager.moveCloudFilesToCategory(files, target) { done, total ->
                    _opProgress.value = OpProgress(active = true, title = "正在移动云端照片", done = done, total = total)
                }
                if (cr.authExpired) _cloudExpired.value = true
                if (cr.movedFileIds.isNotEmpty()) updateInventoryCategories(cr.movedFileIds.toSet(), target.label)
                ok = cr.failed == 0
                message = cr.message
                // 本地已下载的对应照片同步移动；即使已在目标分组也把来源标记为本机照片
                val movedFileIds = cr.movedFileIds.toSet()
                val nowInTarget = files.filter { it.fileId in movedFileIds || it.categoryLabel == target.label }
                if (nowInTarget.isNotEmpty()) {
                    val localMatched = withContext(Dispatchers.IO) {
                        val hidden = dao.getHidden()
                        val records = dao.getCloudBackups().associateBy { it.mediaId }
                        hidden.filter { item ->
                            val keys = CloudBackupManager.localKeysOf(item, records[item.mediaId]).toSet()
                            nowInTarget.any { cf -> CloudBackupManager.cloudIdentifiersOf(cf).any { it in keys } }
                        }
                    }
                    if (localMatched.isNotEmpty()) {
                        _opProgress.value = OpProgress(active = true, title = "正在移动本地照片", done = 0, total = localMatched.size)
                        val lr = privateAlbum.moveHiddenToCategory(localMatched, target) { done, total ->
                            _opProgress.value = OpProgress(active = true, title = "正在移动本地照片", done = done, total = total)
                        }
                        val movedById = lr.succeededItems.associateBy { it.mediaId }
                        val afterItems = localMatched.map { old -> movedById[old.mediaId] ?: old }
                        withContext(Dispatchers.IO) {
                            afterItems.map { it.hiddenPath }.chunked(500).forEach {
                                dao.setHiddenSource(it, HiddenPhotoEntity.SOURCE_LOCAL)
                            }
                            afterItems.map { it.mediaId }.chunked(500).forEach {
                                dao.updateCloudBackupCategory(it, target.key)
                            }
                        }
                        val localMsg = when {
                            lr.moved == 0 && lr.failed == 0 -> "本地 ${localMatched.size} 张已在「${target.label}」分组"
                            else -> "本地${lr.message}"
                        }
                        message = if (message.isBlank()) localMsg else "$message；$localMsg"
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "moveCloudFilesToCategory 失败", e)
                ok = false
                message = "移动失败：${e.message ?: "未知错误"}"
            } finally {
                _opProgress.value = OpProgress()
            }
            onResult(ok, message)
        }
    }

    /** 把隐藏的照片恢复到原位置，期间上报进度；deleteCloud=true 时同时删除对应的中移云盘备份 */
    fun restoreHidden(
        paths: List<String>,
        deleteCloud: Boolean = false,
        onResult: (moved: Int, message: String) -> Unit,
    ) {
        viewModelScope.launch {
            _opProgress.value = OpProgress(active = true, title = "正在恢复照片", done = 0, total = paths.size)
            val r = try {
                val set = paths.toSet()
                val items = dao.getHidden().filter { it.hiddenPath in set }
                privateAlbum.restore(items) { done, total ->
                    _opProgress.value = _opProgress.value.copy(done = done, total = total)
                }
            } catch (e: Exception) {
                Log.w(TAG, "restoreHidden 失败", e)
                PrivateAlbumManager.OpResult(0, paths.size, "恢复失败：${e.message ?: "未知错误"}")
            }
            var msg = r.message
            try {
                if (r.moved > 0 && deleteCloud && r.succeededItems.isNotEmpty()) {
                    val cr = deleteCloudCopiesWithProgress(r.succeededItems)
                    msg = "${r.message}；${cr.message}"
                    if (cr.deletedFileIds.isNotEmpty()) removeInventoryFiles(cr.deletedFileIds.toSet())
                    // 照片已离开隐私相册，无论云端是否保留，本机的云端备份记录都失效了
                    r.succeededItems.map { it.mediaId }.chunked(500).forEach { dao.deleteCloudBackups(it) }
                }
            } finally {
                _opProgress.value = OpProgress()
            }
            // 恢复结束（尤其有失败）后立即清理幽灵记录：隐藏原文件已不存在的记录当场删掉，不留在列表里等到下次进入
            val ghosts = withContext(Dispatchers.IO) {
                runCatching { privateAlbum.reconcileGhostHiddenRecords() }.getOrDefault(0)
            }
            if (ghosts > 0) {
                Log.i(TAG, "恢复后清理幽灵隐藏记录：$ghosts 张")
                val note = "已清理 $ghosts 条原文件已不存在的失效记录"
                msg = if (msg.isBlank()) note else "$msg；$note"
            }
            if (r.restoredPaths.isNotEmpty()) {
                // 媒体库扫描放到后台异步执行（扫完后会自动触发增量分析），恢复进度弹窗立刻结束，不再卡在 100% 等待
                scanRestoredMediaPaths(r.restoredPaths)
            } else if (r.moved > 0) {
                startAnalysis()
            }
            onResult(r.moved, msg)
        }
    }

    private var reconcileGhostJob: Job? = null

    private val _mediaScan = MutableStateFlow(MediaScanState())
    /** 恢复后媒体库扫描进度（隐私相册里用独立弹窗展示，可点「后台扫描」关掉） */
    val mediaScan: StateFlow<MediaScanState> = _mediaScan.asStateFlow()

    /** 关闭媒体库扫描弹窗，扫描继续在后台执行 */
    fun hideMediaScanDialog() {
        val cur = _mediaScan.value
        if (cur.active) _mediaScan.value = cur.copy(hidden = true)
    }

    /** 恢复后主动触发媒体库扫描，让恢复的照片立即出现在相册/首页（部分机型系统恢复不自动刷新媒体库） */
    fun scanRestoredMediaPaths(paths: List<String>) {
        if (paths.isEmpty()) return
        val total = paths.distinct().size
        _mediaScan.value = MediaScanState(active = true, hidden = false, done = 0, total = total)
        viewModelScope.launch(Dispatchers.IO) {
            try {
                privateAlbum.rescanMediaFiles(paths) { done, all ->
                    val cur = _mediaScan.value
                    if (cur.active) _mediaScan.value = cur.copy(done = done, total = all)
                }
                startAnalysis()
            } catch (e: Exception) {
                Log.w(TAG, "扫描恢复文件失败", e)
            } finally {
                _mediaScan.value = MediaScanState()
            }
        }
    }

    /** 清理幽灵隐藏记录：隐藏文件实际已不存在时，删除数据库记录与预览图，避免隐私相册继续展示假缩略图 */
    fun reconcileGhostHiddenRecords() {
        if (reconcileGhostJob?.isActive == true) return
        reconcileGhostJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                privateAlbum.reconcileGhostHiddenRecords()
            } catch (e: Exception) {
                Log.w(TAG, "清理幽灵隐藏记录失败", e)
            }
        }
    }

    /** 从隐私相册永久删除照片，期间上报进度；deleteCloud=true 时同时删除对应的中移云盘备份 */
    fun deleteHidden(
        paths: List<String>,
        deleteCloud: Boolean = false,
        onResult: (deleted: Int, message: String) -> Unit,
    ) {
        if (paths.isEmpty()) return
        viewModelScope.launch {
            _opProgress.value = OpProgress(active = true, title = "正在删除照片", done = 0, total = paths.size)
            val r = try {
                val set = paths.toSet()
                val items = dao.getHidden().filter { it.hiddenPath in set }
                privateAlbum.deleteHidden(items) { done, total ->
                    _opProgress.value = _opProgress.value.copy(done = done, total = total)
                }
            } catch (e: Exception) {
                Log.w(TAG, "deleteHidden 失败", e)
                PrivateAlbumManager.OpResult(0, paths.size, "删除失败：${e.message ?: "未知错误"}")
            }
            var msg = r.message
            try {
                if (r.moved > 0 && deleteCloud && r.succeededItems.isNotEmpty()) {
                    val cr = deleteCloudCopiesWithProgress(r.succeededItems)
                    msg = "${r.message}；${cr.message}"
                    if (cr.deletedFileIds.isNotEmpty()) removeInventoryFiles(cr.deletedFileIds.toSet())
                }
                if (r.succeededItems.isNotEmpty()) {
                    r.succeededItems.map { it.mediaId }.chunked(500).forEach { dao.deleteCloudBackups(it) }
                }
            } finally {
                _opProgress.value = OpProgress()
            }
            onResult(r.moved, msg)
        }
    }

    private suspend fun deleteCloudCopiesWithProgress(items: List<HiddenPhotoEntity>): CloudBackupManager.CloudDeleteResult {
        _opProgress.value = OpProgress(active = true, title = "正在删除云端备份", done = 0, total = items.size)
        return try {
            cloudBackupManager.deleteCloudCopies(items) { done, total ->
                _opProgress.value = _opProgress.value.copy(done = done, total = total)
            }
        } catch (e: Exception) {
            Log.w(TAG, "deleteCloudCopies 失败", e)
            CloudBackupManager.CloudDeleteResult(0, items.size, "云端备份删除失败：${e.message ?: "未知错误"}")
        }
    }

    // ---------------- 回收站（Android 11+） ----------------

    private val _trashed = MutableStateFlow<List<TrashedPhoto>>(emptyList())
    val trashed: StateFlow<List<TrashedPhoto>> = _trashed.asStateFlow()

    /** 重新读取回收站列表（同时清理隐私相册回收站里超过 30 天的照片） */
    fun refreshTrash() {
        viewModelScope.launch {
            val list = withContext(Dispatchers.IO) {
                runCatching { cleanupExpiredHiddenTrash() }
                runCatching { TrashScanner.queryTrashed(app) }.getOrDefault(emptyList())
            }
            _trashed.value = list
        }
    }

    private suspend fun cleanupExpiredHiddenTrash() {
        val cutoff = System.currentTimeMillis() - 30L * 24 * 60 * 60 * 1000
        val expired = dao.getHiddenTrash().filter { it.trashedAt in 1..cutoff }
        if (expired.isEmpty()) return
        if (RootHelper.peek() != true && !ShizukuHelper.canUse() && !privateAlbum.hasSafTree()) return
        val r = try {
            privateAlbum.deleteHidden(expired)
        } catch (e: Exception) {
            Log.w(TAG, "清理过期的隐私相册回收站失败", e)
            return
        }
        if (r.succeededItems.isNotEmpty()) {
            r.succeededItems.map { it.mediaId }.chunked(500).forEach { dao.deleteCloudBackups(it) }
            Log.i(TAG, "隐私相册回收站已自动清理 ${r.succeededItems.size} 张")
        }
    }

    /** 从隐私相册回收站恢复到隐私相册 */
    fun restoreHiddenTrash(paths: List<String>, onResult: (restored: Int) -> Unit) {
        if (paths.isEmpty()) {
            onResult(0)
            return
        }
        viewModelScope.launch {
            val restored = withContext(Dispatchers.IO) {
                try {
                    val set = paths.toSet()
                    val items = dao.getHiddenTrash().filter { it.hiddenPath in set }
                    if (items.isEmpty()) return@withContext 0
                    items.map { it.hiddenPath }.chunked(500).forEach { dao.restoreHiddenFromTrash(it) }
                    runCatching { privateAlbum.writeHiddenManifest() }
                    items.size
                } catch (e: Exception) {
                    Log.w(TAG, "恢复隐私相册回收站失败", e)
                    0
                }
            }
            onResult(restored)
        }
    }

    /** 彻底删除隐私相册回收站里的照片 */
    fun purgeHiddenTrash(paths: List<String>, onResult: (deleted: Int, message: String) -> Unit) {
        if (paths.isEmpty()) {
            onResult(0, "")
            return
        }
        viewModelScope.launch {
            val r = try {
                withContext(Dispatchers.IO) {
                    val set = paths.toSet()
                    val items = dao.getHiddenTrash().filter { it.hiddenPath in set }
                    val res = privateAlbum.deleteHidden(items)
                    if (res.succeededItems.isNotEmpty()) {
                        res.succeededItems.map { it.mediaId }.chunked(500).forEach { dao.deleteCloudBackups(it) }
                    }
                    res
                }
            } catch (e: Exception) {
                Log.w(TAG, "彻底删除隐私相册回收站失败", e)
                PrivateAlbumManager.OpResult(0, paths.size, "彻底删除失败：${e.message ?: "未知错误"}")
            }
            onResult(r.moved, r.message)
        }
    }

    /** 从回收站恢复（createTrashRequest false）：系统弹窗确认后照片回到相册 */
    fun requestRestore(
        ids: List<Long>,
        onSystemConfirm: (IntentSender) -> Unit,
        onError: (String) -> Unit,
    ) {
        if (ids.isEmpty()) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            onError("当前系统版本不支持回收站")
            return
        }
        viewModelScope.launch {
            try {
                val pi = withContext(Dispatchers.IO) {
                    val uris = ids.map { ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, it) }
                    MediaStore.createTrashRequest(app.contentResolver, uris, false)
                }
                Log.i(TAG, "requestRestore ids=${ids.size} 张")
                onSystemConfirm(pi.intentSender)
            } catch (e: Exception) {
                Log.w(TAG, "requestRestore 失败", e)
                onError(e.message ?: "无法发起恢复请求")
            }
        }
    }

    /** 从回收站彻底删除（createDeleteRequest）：系统弹窗确认后永久删除 */
    fun requestPurge(
        ids: List<Long>,
        onSystemConfirm: (IntentSender) -> Unit,
        onError: (String) -> Unit,
    ) {
        if (ids.isEmpty()) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            onError("当前系统版本不支持回收站")
            return
        }
        viewModelScope.launch {
            try {
                val pi = withContext(Dispatchers.IO) {
                    val uris = ids.map { ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, it) }
                    MediaStore.createDeleteRequest(app.contentResolver, uris)
                }
                Log.i(TAG, "requestPurge ids=${ids.size} 张")
                onSystemConfirm(pi.intentSender)
            } catch (e: Exception) {
                Log.w(TAG, "requestPurge 失败", e)
                onError(e.message ?: "无法发起彻底删除请求")
            }
        }
    }

    /** 导出 CSV 报告，完成后在主线程回调导出路径 */
    fun exportReport(onResult: (String) -> Unit) {
        viewModelScope.launch {
            val path = withContext(Dispatchers.IO) {
                ReportExporter.export(app, dao.getAll())
            }
            onResult(path)
        }
    }

    companion object {
        private const val TAG = "CangTu"

        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app = this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as CangTuApp
                AlbumViewModel(app)
            }
        }
    }
}
