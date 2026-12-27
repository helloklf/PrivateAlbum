package com.cangtu.app.ui

import android.content.ContentUris
import android.content.IntentSender
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.cangtu.app.CangTuApp
import com.cangtu.app.analysis.AnalysisProgress
import com.cangtu.app.data.PhotoCategory
import com.cangtu.app.data.HiddenPhotoEntity
import com.cangtu.app.data.PhotoEntity
import com.cangtu.app.data.PrivateAlbumManager
import com.cangtu.app.data.RootHelper
import com.cangtu.app.data.ShizukuHelper
import com.cangtu.app.data.ReportExporter
import com.cangtu.app.data.TrashScanner
import com.cangtu.app.data.TrashedPhoto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 隐藏/恢复等批量操作的进度（驱动界面上的不可取消进度对话框） */
data class OpProgress(
    val active: Boolean = false,
    val title: String = "",
    val done: Int = 0,
    val total: Int = 0,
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

    fun startAnalysis(force: Boolean = false) = manager.start(force)

    /**
     * 人工校正。label 与模型判断一致时等价于"撤销校正"（存 null）。
     * 传 null 直接清除校正。
     */
    fun setUserLabel(mediaId: Long, label: PhotoCategory?) {
        viewModelScope.launch(Dispatchers.IO) {
            val current = dao.getAll().firstOrNull { it.mediaId == mediaId }
            if (label == null || label.key == current?.category) {
                dao.setUserLabel(mediaId, null, null)
            } else {
                dao.setUserLabel(mediaId, label.key, System.currentTimeMillis())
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
                val uris = ids.map { ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, it) }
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
                        val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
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

    /** 系统确认删除/移入回收站成功后，清理本地分析记录 */
    fun completeDelete(ids: List<Long>) {
        viewModelScope.launch(Dispatchers.IO) {
            ids.chunked(500).forEach { dao.deleteByIds(it) }
        }
    }

    // ---------------- 隐私相册（.nomedia 隐藏目录） ----------------

    private val privateAlbum = PrivateAlbumManager(app, dao)

    /** root 是否可用（libsu 探测结果，null 表示还没探测完） */
    private val _rootAvailable = MutableStateFlow<Boolean?>(null)
    val rootAvailable: StateFlow<Boolean?> = _rootAvailable.asStateFlow()

    init {
        // 首次探测会触发 su 授权请求，放后台线程
        viewModelScope.launch(Dispatchers.IO) { _rootAvailable.value = RootHelper.isRootAvailable() }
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

    /** 发起隐藏：通过系统"修改这些照片"授权弹窗拿到写权限，界面用 StartIntentSenderForResult 启动 */
    fun requestHide(ids: List<Long>, onSystemConfirm: (IntentSender) -> Unit, onError: (String) -> Unit) {
        if (ids.isEmpty()) return
        viewModelScope.launch {
            try {
                val uris = ids.map { ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, it) }
                val pi = MediaStore.createWriteRequest(app.contentResolver, uris)
                Log.i(TAG, "requestHide ids=$ids")
                onSystemConfirm(pi.intentSender)
            } catch (e: Exception) {
                Log.w(TAG, "requestHide 失败", e)
                onError(e.message ?: "无法发起隐藏请求")
            }
        }
    }

    private val _opProgress = MutableStateFlow(OpProgress())
    val opProgress: StateFlow<OpProgress> = _opProgress.asStateFlow()

    /**
     * 系统授权通过后执行隐藏（挪文件 + 记录原路径 + 删分析记录）。
     * 期间通过 opProgress 上报进度，界面显示"正在隐藏 i / N"进度框直到完成。
     */
    fun completeHide(ids: List<Long>, onResult: (moved: Int, message: String, needsSafForNomedia: Boolean) -> Unit) {
        viewModelScope.launch {
            _opProgress.value = OpProgress(active = true, title = "正在隐藏照片", done = 0, total = ids.size)
            val r = try {
                privateAlbum.hide(ids) { done, total ->
                    _opProgress.value = _opProgress.value.copy(done = done, total = total)
                }
            } catch (e: Exception) {
                Log.w(TAG, "completeHide 失败", e)
                PrivateAlbumManager.OpResult(0, ids.size, "隐藏失败：${e.message ?: "未知错误"}")
            } finally {
                _opProgress.value = OpProgress()
            }
            onResult(r.moved, r.message, r.needsSafForNomedia)
        }
    }

    /**
     * 隐藏前准备隐藏目录：已就绪直接继续；否则尝试用 root/Shizuku 自动创建；
     * vivo/iQOO 这类会改写隐藏目录名的系统在没有 root/Shizuku/SAF 时需要用户先手动初始化（adb 或 root）。
     */
    fun prepareHideDirs(recheck: Boolean = false, onReady: () -> Unit, onNeedSetup: () -> Unit) {
        viewModelScope.launch {
            if (privateAlbum.ensureHiddenDirsReady(recheck)) {
                onReady()
            } else if (privateAlbum.isVivoLike()) {
                // vivo 强制绕过媒体服务隐藏，必须具备 root 或 Shizuku 权限
                onNeedSetup()
            } else {
                onReady()
            }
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

    /** 给还缺预览图的隐藏照片补生成预览（root 拷贝到缓存后解码缩小），完成后回调补生成数量 */
    fun ensureHiddenPreviews(onDone: (generated: Int) -> Unit) {
        viewModelScope.launch {
            val items = dao.getHidden()
            val generated = if (items.any { !privateAlbum.previewFile(it.mediaId).exists() }) {
                privateAlbum.ensurePreviews(items)
            } else {
                0
            }
            onDone(generated)
        }
    }

    /** 把隐藏的照片恢复到原位置，期间上报进度，完成后回调移动张数与提示文案 */
    fun restoreHidden(paths: List<String>, onResult: (moved: Int, message: String) -> Unit) {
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
            } finally {
                _opProgress.value = OpProgress()
            }
            if (r.moved > 0) startAnalysis()   // 恢复的照片重新扫描入库
            onResult(r.moved, r.message)
        }
    }

    // ---------------- 回收站（Android 11+） ----------------

    private val _trashed = MutableStateFlow<List<TrashedPhoto>>(emptyList())
    val trashed: StateFlow<List<TrashedPhoto>> = _trashed.asStateFlow()

    /** 重新读取回收站列表 */
    fun refreshTrash() {
        viewModelScope.launch {
            val list = withContext(Dispatchers.IO) {
                runCatching { TrashScanner.queryTrashed(app) }.getOrDefault(emptyList())
            }
            _trashed.value = list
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
                val uris = ids.map { ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, it) }
                val pi = MediaStore.createTrashRequest(app.contentResolver, uris, false)
                Log.i(TAG, "requestRestore ids=$ids")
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
                val uris = ids.map { ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, it) }
                val pi = MediaStore.createDeleteRequest(app.contentResolver, uris)
                Log.i(TAG, "requestPurge ids=$ids")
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
