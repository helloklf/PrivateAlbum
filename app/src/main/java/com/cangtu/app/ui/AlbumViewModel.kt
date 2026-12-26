package com.cangtu.app.ui

import android.content.ContentUris
import android.content.IntentSender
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
import com.cangtu.app.data.PhotoEntity
import com.cangtu.app.data.ReportExporter
import com.cangtu.app.data.TrashScanner
import com.cangtu.app.data.TrashedPhoto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AlbumViewModel(private val app: CangTuApp) : AndroidViewModel(app) {

    private val dao = app.database.photoDao()
    private val manager = app.analysisManager

    val photos: StateFlow<List<PhotoEntity>> = dao.observeAll()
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
