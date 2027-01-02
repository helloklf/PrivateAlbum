package com.cangtu.app.ui

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.widget.MediaController
import android.widget.Toast
import android.widget.VideoView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerSnapDistance
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.cangtu.app.AppFeatures
import com.cangtu.app.data.Cloud139Client
import com.cangtu.app.data.Cloud139Store
import com.cangtu.app.data.CloudBackupManager
import com.cangtu.app.data.HiddenPhotoEntity
import com.cangtu.app.data.ImageObfuscator
import com.cangtu.app.data.PhotoCategory
import com.cangtu.app.data.PhotoEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val HiddenPathsSaver = listSaver<Set<String>, String>(
    // 选中上千条路径时资源很大，切后台保存状态会触发 TransactionTooLargeException；超量时不恢复选中
    save = { if (it.size <= 200) it.toList() else emptyList() },
    restore = { it.toSet() },
)

private enum class HiddenConfirmAction { RESTORE, DELETE }

/** 隐私相册详情「工具」里可打开的图片处理界面 */
private enum class HiddenImageTool { UPSCALE, WATERMARK, CROP }

/** 从隐私相册详情打开图片工具时传给全屏工具界面的启动参数 */
private data class HiddenToolLaunch(
    val kind: HiddenImageTool,
    val photo: PhotoEntity,
    val privacyTarget: PrivacySaveTarget,
)

/**
 * 为隐私相册/云端照片构造图片工具所需的 PhotoEntity：
 * uri 通过 FileProvider 暴露已缓存的本地原图（hidden_detail / cloud139_view 目录），
 * 宽高优先沿用详情页已解析的分辨率，缺失时现场解码图片头。
 */
private suspend fun buildHiddenToolPhoto(
    context: Context,
    file: File,
    displayName: String,
    categoryKey: String,
    mediaId: Long,
    knownSize: Pair<Int, Int>?,
): PhotoEntity? = withContext(Dispatchers.IO) {
    val uri = runCatching {
        FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file).toString()
    }.getOrNull() ?: return@withContext null
    val size = knownSize ?: run {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { BitmapFactory.decodeFile(file.absolutePath, opts) }
        if (opts.outWidth > 0 && opts.outHeight > 0) opts.outWidth to opts.outHeight else null
    }
    val width = size?.first ?: 0
    val height = size?.second ?: 0
    PhotoEntity(
        mediaId = mediaId,
        uri = uri,
        displayName = displayName,
        bucketName = null,
        dateModified = file.lastModified(),
        dateTaken = 0L,
        size = file.length(),
        width = width,
        height = height,
        signature = "hidden-tool-${file.absolutePath}-${file.length()}",
        analyzedAt = 0L,
        category = categoryKey,
        confidence = 0f,
        reasons = "",
        faceCount = 0,
        animeScore = 0f,
        realScore = 0f,
        aspectRatio = if (width > 0 && height > 0) width.toFloat() / height else 1f,
    )
}

/** 隐私相册右上角过滤条件：本地 4 项 + 云端浏览 3 项 */
private enum class HiddenFilter(val label: String, val description: String, val isCloud: Boolean = false) {
    ALL("全部", "所有隐私照片"),
    BACKED_UP("已备份", "已上传云端的"),
    NOT_BACKED_UP("未备份", "从未上传云端的"),
    CLOUD_DELETED("已从云端删除", "上传过，但云端已删的"),
    CLOUD_ALL("全部", "云盘上的照片", isCloud = true),
    CLOUD_DOWNLOADED("已下载", "已下载到本地的", isCloud = true),
    CLOUD_NOT_DOWNLOADED("未下载", "未下载到本地的", isCloud = true),
}

private val LOCAL_FILTERS = listOf(
    HiddenFilter.ALL,
    HiddenFilter.BACKED_UP,
    HiddenFilter.NOT_BACKED_UP,
    HiddenFilter.CLOUD_DELETED,
)

private val CLOUD_FILTERS = listOf(
    HiddenFilter.CLOUD_ALL,
    HiddenFilter.CLOUD_DOWNLOADED,
    HiddenFilter.CLOUD_NOT_DOWNLOADED,
)

/** 本地隐私照片排序方式；切到新方式时采用它更自然的默认方向。
 *  隐私目录里的文件名都是哈希，按文件名没有意义，所以不提供文件名排序（首页才有） */
private enum class HiddenSort(val label: String, val defaultDescending: Boolean) {
    HIDDEN_TIME("隐藏时间", true),
    TAKEN_TIME("拍摄时间", true),
    FILE_SIZE("文件大小", true),
}

/** 云端照片排序方式；默认保持服务端返回顺序（各分类内按云端更新时间倒序）；
 *  云端文件名同样是哈希，不提供文件名排序 */
private enum class CloudSort(val label: String, val defaultDescending: Boolean) {
    DEFAULT("云端时间", true),
    FILE_SIZE("文件大小", true),
}

private fun sortHiddenItems(items: List<HiddenPhotoEntity>, sort: HiddenSort, descending: Boolean): List<HiddenPhotoEntity> {
    if (sort == HiddenSort.HIDDEN_TIME && descending) return items // 与数据库默认查询顺序一致，无需重排
    val primary = when (sort) {
        HiddenSort.HIDDEN_TIME -> compareBy<HiddenPhotoEntity> { it.hiddenAt }
        HiddenSort.TAKEN_TIME -> compareBy<HiddenPhotoEntity> { it.dateModified }
        HiddenSort.FILE_SIZE -> compareBy<HiddenPhotoEntity> { it.size }
    }
    val directed = if (descending) primary.reversed() else primary
    // 同一批隐藏的照片 hiddenAt 相同，用路径兜底保证顺序稳定
    return items.sortedWith(directed.thenBy { it.hiddenPath })
}

private fun sortCloudItems(
    items: List<Pair<CloudBackupManager.CloudFile, PhotoCategory>>,
    sort: CloudSort,
    descending: Boolean,
): List<Pair<CloudBackupManager.CloudFile, PhotoCategory>> {
    if (sort == CloudSort.DEFAULT) return items
    val primary = when (sort) {
        CloudSort.DEFAULT -> return items
        CloudSort.FILE_SIZE -> compareBy<Pair<CloudBackupManager.CloudFile, PhotoCategory>> { it.first.size }
    }
    val directed = if (descending) primary.reversed() else primary
    return items.sortedWith(directed.thenBy { it.first.fileId })
}

// 「同时删除云端备份」上次选择（删除、恢复各存一份）
private const val KEY_DELETE_CLOUD_ON_DELETE = "privacy_delete_cloud_on_delete"
private const val KEY_DELETE_CLOUD_ON_RESTORE = "privacy_delete_cloud_on_restore"

// 隐私相册排序方式上次选择（本地 / 云端各自保存，也与首页排序分开存）
private const val KEY_HIDDEN_SORT = "privacy_hidden_sort"
private const val KEY_HIDDEN_SORT_DESC = "privacy_hidden_sort_desc"
private const val KEY_CLOUD_SORT = "privacy_cloud_sort"
private const val KEY_CLOUD_SORT_DESC = "privacy_cloud_sort_desc"

/**
 * 隐私相册：展示已隐藏到 .PrivateAlbum/<分类>/ 的照片（分类信息在隐藏时记录，保持不变），
 * 支持单张（点开大图）或长按多选后恢复到原位置。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PrivateAlbumScreen(vm: AlbumViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.screenWidthDp > configuration.screenHeightDp
    val items by vm.hiddenPhotos.collectAsStateWithLifecycle()
    val opProgress by vm.opProgress.collectAsStateWithLifecycle()
    val cloudProgress by vm.cloudProgress.collectAsStateWithLifecycle()
    val cloudAuth by vm.cloudAuth.collectAsStateWithLifecycle()
    val cloudExpired by vm.cloudExpired.collectAsStateWithLifecycle()
    val cloudInventory by vm.cloudInventory.collectAsStateWithLifecycle()
    val backupProgressHidden by vm.backupProgressHidden.collectAsStateWithLifecycle()
    val cloudBackups by vm.cloudBackups.collectAsStateWithLifecycle()
    val cloudMessage by vm.cloudMessage.collectAsStateWithLifecycle()
    // 已连接且授权未过期：只有这种情况下才显示「同时删除云端备份」选项并允许删除云端副本
    val cloudConnected = cloudAuth != null && !cloudExpired

    var showCloudSheet by remember { mutableStateOf(false) }
    var showCloudLogin by remember { mutableStateOf(false) }
    var showSlimConfirm by remember { mutableStateOf(false) }
    var showFilterMenu by remember { mutableStateOf(false) }
    var hiddenFilterName by rememberSaveable { mutableStateOf(HiddenFilter.ALL.name) }
    val hiddenFilter = HiddenFilter.entries.firstOrNull { it.name == hiddenFilterName } ?: HiddenFilter.ALL
    // 隐私相册的偏好设置（排序方式、「同时删除云端备份」等）与首页共用一份 SharedPreferences
    val settingsPrefs = remember { context.getSharedPreferences("settings", Context.MODE_PRIVATE) }
    // 本地 / 云端各自的排序方式和方向（只影响展示顺序，不改数据库和云端数据），并记住上次选择
    val savedHiddenSort = HiddenSort.entries.firstOrNull {
        it.name == settingsPrefs.getString(KEY_HIDDEN_SORT, HiddenSort.HIDDEN_TIME.name)
    } ?: HiddenSort.HIDDEN_TIME
    var hiddenSortName by rememberSaveable { mutableStateOf(savedHiddenSort.name) }
    val hiddenSort = HiddenSort.entries.firstOrNull { it.name == hiddenSortName } ?: HiddenSort.HIDDEN_TIME
    var hiddenSortDescending by rememberSaveable {
        mutableStateOf(settingsPrefs.getBoolean(KEY_HIDDEN_SORT_DESC, savedHiddenSort.defaultDescending))
    }
    val savedCloudSort = CloudSort.entries.firstOrNull {
        it.name == settingsPrefs.getString(KEY_CLOUD_SORT, CloudSort.DEFAULT.name)
    } ?: CloudSort.DEFAULT
    var cloudSortName by rememberSaveable { mutableStateOf(savedCloudSort.name) }
    val cloudSort = CloudSort.entries.firstOrNull { it.name == cloudSortName } ?: CloudSort.DEFAULT
    var cloudSortDescending by rememberSaveable {
        mutableStateOf(settingsPrefs.getBoolean(KEY_CLOUD_SORT_DESC, savedCloudSort.defaultDescending))
    }
    fun updateHiddenSort(name: String, descending: Boolean) {
        hiddenSortName = name
        hiddenSortDescending = descending
        settingsPrefs.edit()
            .putString(KEY_HIDDEN_SORT, name)
            .putBoolean(KEY_HIDDEN_SORT_DESC, descending)
            .apply()
    }
    fun updateCloudSort(name: String, descending: Boolean) {
        cloudSortName = name
        cloudSortDescending = descending
        settingsPrefs.edit()
            .putString(KEY_CLOUD_SORT, name)
            .putBoolean(KEY_CLOUD_SORT_DESC, descending)
            .apply()
    }
    var cloudSelectedTab by rememberSaveable { mutableStateOf(0) }
    var cloudDetailKey by rememberSaveable { mutableStateOf<String?>(null) }
    var cloudDeleteTarget by remember { mutableStateOf<CloudBackupManager.CloudFile?>(null) }
    var cloudDeleting by remember { mutableStateOf(false) }

    // 备份进度弹窗显示期间保持屏幕常亮（点「后台进行」后交给唤醒锁，不再强制亮屏）
    val keepScreenOn = cloudProgress.active && cloudProgress.canCancel && !backupProgressHidden
    // 用户点了「后台进行」：进度弹窗隐藏中，点顶部标题/进度区域可重新弹出进度弹窗
    val backgroundProgressHidden = cloudProgress.active && cloudProgress.canCancel && backupProgressHidden
    val anyOpActive = opProgress.active || cloudProgress.active
    val rootView = LocalView.current
    DisposableEffect(keepScreenOn) {
        if (keepScreenOn) rootView.keepScreenOn = true
        onDispose { if (keepScreenOn) rootView.keepScreenOn = false }
    }

    LaunchedEffect(cloudMessage) {
        val msg = cloudMessage ?: return@LaunchedEffect
        Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
        vm.consumeCloudMessage()
    }

    var selectedPaths by rememberSaveable(stateSaver = HiddenPathsSaver) { mutableStateOf(emptySet<String>()) }
    val inSelection = selectedPaths.isNotEmpty()
    // 云端浏览也支持长按多选：用云端 fileId 作为选中 key
    var selectedCloudKeys by rememberSaveable(stateSaver = HiddenPathsSaver) { mutableStateOf(emptySet<String>()) }
    val cloudInSelection = hiddenFilter.isCloud && selectedCloudKeys.isNotEmpty()
    var cloudBatchDeleteConfirm by remember { mutableStateOf(false) }
    var selectedTab by rememberSaveable { mutableStateOf(0) }
    var detailPath by rememberSaveable { mutableStateOf<String?>(null) }
    // 从详情「工具」打开的图片处理界面（超分 / 去水印 / 压缩裁剪）
    var toolLaunch by remember { mutableStateOf<HiddenToolLaunch?>(null) }
    var restoring by remember { mutableStateOf(false) }
    // 本地分类分页：横向滑动时画面跟手连续滑动，每个分组各自记住网格滚动位置
    val hiddenTabPagerState = rememberPagerState(
        initialPage = selectedTab,
        pageCount = { PhotoCategory.entries.size + 1 },
    )
    val hiddenPageGridStates = List(PhotoCategory.entries.size + 1) { rememberLazyGridState() }
    var confirmAction by remember { mutableStateOf<HiddenConfirmAction?>(null) }
    var confirmPaths by remember { mutableStateOf<List<String>>(emptyList()) }
    // 「同时删除云端备份」记住上次选择：删除和恢复各自独立保存
    var deleteCloudOnDelete by remember {
        mutableStateOf(settingsPrefs.getBoolean(KEY_DELETE_CLOUD_ON_DELETE, false))
    }
    var deleteCloudOnRestore by remember {
        mutableStateOf(settingsPrefs.getBoolean(KEY_DELETE_CLOUD_ON_RESTORE, false))
    }
    fun setDeleteCloudChoice(restore: Boolean, checked: Boolean) {
        if (restore) {
            deleteCloudOnRestore = checked
            settingsPrefs.edit().putBoolean(KEY_DELETE_CLOUD_ON_RESTORE, checked).apply()
        } else {
            deleteCloudOnDelete = checked
            settingsPrefs.edit().putBoolean(KEY_DELETE_CLOUD_ON_DELETE, checked).apply()
        }
    }
    // 点右上角「云备份」时的后台运行白名单提示
    var showBatteryDialog by remember { mutableStateOf(false) }
    var pendingOpenCloudSheet by remember { mutableStateOf(false) }
    // 预申请读取隐藏原图权限（root → Pictures 目录 SAF）与授权后的刷新用版本号
    var checkingCloudPermission by remember { mutableStateOf(false) }
    var showCloudReadPermissionDialog by remember { mutableStateOf(false) }
    var cloudReadTick by remember { mutableStateOf(0) }
    // 刚授权完读取隐藏原图（root/SAF）后，等云端列表加载好就自动开始上传待备份照片
    var autoUploadAfterPermission by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    /** 从详情「工具」打开超分/去水印/压缩裁剪：先用本地缓存原图构造 PhotoEntity，成功后收起详情并打开全屏工具界面 */
    fun openHiddenTool(
        kind: HiddenImageTool,
        file: File?,
        displayName: String,
        categoryKey: String,
        mediaId: Long,
        knownSize: Pair<Int, Int>?,
        closeDetail: () -> Unit,
    ) {
        if (file == null) {
            Toast.makeText(context, "原图加载中，请稍候", Toast.LENGTH_SHORT).show()
            return
        }
        scope.launch {
            val photo = buildHiddenToolPhoto(context, file, displayName, categoryKey, mediaId, knownSize)
            if (photo == null) {
                Toast.makeText(context, "无法打开原图", Toast.LENGTH_SHORT).show()
            } else {
                closeDetail()
                toolLaunch = HiddenToolLaunch(kind, photo, PrivacySaveTarget(categoryKey))
            }
        }
    }

    /** 打开云备份面板前检查是否已加入后台运行白名单；没有则先提示去设置（每次都提示，直到加入白名单） */
    fun openCloudSheetWithCheck() {
        if (BackgroundWhitelist.isIgnoringBattery(context)) {
            showCloudSheet = true
        } else {
            pendingOpenCloudSheet = true
            showBatteryDialog = true
        }
    }

    /** 授权完成后：已连接中移云盘就自动上传；未连接则打开云备份面板去连接 */
    fun onCloudReadPermissionGranted() {
        cloudReadTick++
        if (cloudAuth != null && !cloudExpired) {
            autoUploadAfterPermission = true
        } else {
            openCloudSheetWithCheck()
        }
    }

    /**
     * 点击右上角「云备份」：先确认能读取隐藏原图。
     * 尚无权限时先尝试请求 root；拿不到 root 再弹窗引导授权 Pictures 目录（SAF）。
     */
    fun openCloudWithReadPermission() {
        if (checkingCloudPermission) return
        if (vm.canAccessHiddenForCloud()) {
            cloudReadTick++
            openCloudSheetWithCheck()
            return
        }
        checkingCloudPermission = true
        scope.launch {
            val rootOk = vm.requestRootForCloudRead()
            checkingCloudPermission = false
            if (rootOk) {
                Toast.makeText(context, "已获取 root 权限", Toast.LENGTH_SHORT).show()
                onCloudReadPermissionGranted()
            } else {
                showCloudReadPermissionDialog = true
            }
        }
    }

    // 从系统「忽略电池优化」弹窗返回：如果已允许且还等着打开云备份面板，自动打开
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                // 回到隐私相册时再校对一次：隐藏原文件被外部删掉/恢复中断的记录及时清掉，不展示幽灵缩略图
                vm.reconcileGhostHiddenRecords()
                if (pendingOpenCloudSheet) {
                    pendingOpenCloudSheet = false
                    if (BackgroundWhitelist.isIgnoringBattery(context)) showCloudSheet = true
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // 预览图缓存版本号：补生成预览后 +1，让格子重新加载
    var previewTick by remember { mutableStateOf(0) }
    // 只检查新出现的隐藏照片，避免云端批量下载时每落库一批就在主线程遍历全部文件做 exists()
    var previewCheckedIds by remember { mutableStateOf(emptySet<Long>()) }
    LaunchedEffect(items) {
        val newIds = items.map { it.mediaId }.filter { it !in previewCheckedIds }
        if (newIds.isEmpty()) return@LaunchedEffect
        previewCheckedIds = previewCheckedIds + newIds
        val hasMissing = withContext(Dispatchers.IO) {
            newIds.any { id -> !hiddenPreviewFile(context, id).exists() }
        }
        if (hasMissing) vm.ensureHiddenPreviews(onDone = { previewTick++ }, onProgress = { previewTick++ })
    }

    // 列表变化后去掉已不存在的选中项
    LaunchedEffect(items) {
        if (selectedPaths.isNotEmpty()) {
            val alive = items.map { it.hiddenPath }.toSet()
            val filtered = selectedPaths.filter { it in alive }.toSet()
            if (filtered != selectedPaths) selectedPaths = filtered
        }
    }
    LaunchedEffect(cloudInventory.files) {
        if (selectedCloudKeys.isNotEmpty()) {
            val alive = cloudInventory.files.map { it.fileId }.toSet()
            val filtered = selectedCloudKeys.filter { it in alive }.toSet()
            if (filtered != selectedCloudKeys) selectedCloudKeys = filtered
        }
    }

    // 等待 SAF 目录授权后要继续恢复的路径
    var pendingRestorePaths by remember { mutableStateOf<List<String>?>(null) }
    var pendingRestoreDeleteCloud by remember { mutableStateOf(false) }
    // 等待 SAF 目录授权后是否继续打开云备份面板
    var pendingOpenCloudAfterSaf by remember { mutableStateOf(false) }

    val backupById = remember(cloudBackups) { cloudBackups.associateBy { it.mediaId } }
    val cloudIdentifiers = remember(cloudInventory.files) {
        CloudBackupManager.buildCloudIdentifiers(cloudInventory.files)
    }
    // 已备份：云端仍有对应文件（来源不限）；云端已删除：本机来源、上传过但云端找不到
    val backedUpPaths = remember(items, backupById, cloudIdentifiers, cloudInventory.loaded) {
        if (!cloudInventory.loaded) {
            emptySet()
        } else {
            items.filter { item ->
                CloudBackupManager.localKeysOf(item, backupById[item.mediaId]).any { it in cloudIdentifiers }
            }.map { it.hiddenPath }.toSet()
        }
    }
    // 复用上面已经建好的 cloudIdentifiers，避免每次本地列表变化都重新遍历云端文件建集合
    val cloudDeletedPaths = remember(items, backupById, cloudIdentifiers, cloudInventory.loaded) {
        if (!cloudInventory.loaded) {
            emptySet()
        } else {
            items.asSequence()
                .filter { it.source == HiddenPhotoEntity.SOURCE_LOCAL }
                .filter { item ->
                    val rec = backupById[item.mediaId] ?: return@filter false
                    CloudBackupManager.localKeysOf(item, rec).none { it in cloudIdentifiers }
                }
                .map { it.hiddenPath }
                .toSet()
        }
    }
    val filterCounts = remember(items, backedUpPaths, cloudDeletedPaths) {
        mapOf(
            HiddenFilter.ALL to items.size,
            HiddenFilter.BACKED_UP to items.count { it.hiddenPath in backedUpPaths },
            HiddenFilter.NOT_BACKED_UP to items.count {
                it.hiddenPath !in backedUpPaths && it.hiddenPath !in cloudDeletedPaths
            },
            HiddenFilter.CLOUD_DELETED to items.count { it.hiddenPath in cloudDeletedPaths },
        )
    }
    // 状态过滤后的照片列表（分组、计数、全选都基于它）
    val statusItems = remember(items, hiddenFilter, backedUpPaths, cloudDeletedPaths) {
        when (hiddenFilter) {
            HiddenFilter.ALL -> items
            HiddenFilter.BACKED_UP -> items.filter { it.hiddenPath in backedUpPaths }
            HiddenFilter.NOT_BACKED_UP -> items.filter {
                it.hiddenPath !in backedUpPaths && it.hiddenPath !in cloudDeletedPaths
            }
            HiddenFilter.CLOUD_DELETED -> items.filter { it.hiddenPath in cloudDeletedPaths }
            HiddenFilter.CLOUD_ALL, HiddenFilter.CLOUD_DOWNLOADED, HiddenFilter.CLOUD_NOT_DOWNLOADED -> emptyList()
        }
    }
    val counts = remember(statusItems) { PhotoCategory.entries.associateWith { c -> statusItems.count { it.photoCategory == c } } }
    // 分类胶囊始终展示全部分组（包括 0 张的分组）
    val visibleCategories = PhotoCategory.entries
    val filtered = remember(statusItems, selectedTab, hiddenSort, hiddenSortDescending) {
        val base = if (selectedTab == 0) statusItems else statusItems.filter { it.photoCategory == PhotoCategory.entries[selectedTab - 1] }
        sortHiddenItems(base, hiddenSort, hiddenSortDescending)
    }
    // 是否已具备读取隐藏原图的权限（root 或已授权 Pictures 目录）；云备份面板里的文案/按钮随授权结果刷新
    val canAccessHidden = remember(cloudReadTick) { vm.canAccessHiddenForCloud() }

    /** 关闭详情弹窗：如果刚看的照片已经滚出可见区域，把网格滚到它所在的位置（与首页详情一致） */
    fun closeDetailAndSyncScroll() {
        val path = detailPath
        detailPath = null
        if (path == null) return
        val idx = filtered.indexOfFirst { it.hiddenPath == path }
        if (idx < 0) return
        val gridState = hiddenPageGridStates[selectedTab]
        val visible = gridState.layoutInfo.visibleItemsInfo.any { it.key == path }
        if (!visible) {
            scope.launch { gridState.scrollToItem(idx) }
        }
    }

    fun doRestore(paths: List<String>, deleteCloud: Boolean) {
        if (paths.isEmpty() || restoring) return
        restoring = true
        vm.restoreHidden(paths, deleteCloud) { _, msg ->
            restoring = false
            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
            selectedPaths = emptySet()
        }
    }

    val treeLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val pending = pendingRestorePaths
        val forCloud = pendingOpenCloudAfterSaf
        pendingRestorePaths = null
        pendingOpenCloudAfterSaf = false
        android.util.Log.i("CangTu", "treeLauncher result uri=$uri pending=${pending?.size} forCloud=$forCloud")
        if (uri != null) {
            if (!vm.isPicturesTree(uri)) {
                Toast.makeText(context, "请选择 Pictures 目录本身，不要选择子目录或其他文件夹", Toast.LENGTH_LONG).show()
                if (forCloud) showCloudReadPermissionDialog = true
            } else {
                vm.saveSafTree(uri)
                cloudReadTick++
                if (pending != null) doRestore(pending, pendingRestoreDeleteCloud)
                if (forCloud) {
                    Toast.makeText(context, "已授权读取隐藏原图", Toast.LENGTH_SHORT).show()
                    onCloudReadPermissionGranted()
                }
            }
        } else {
            if (pending != null) {
                Toast.makeText(context, "未授权 Pictures 目录，无法恢复", Toast.LENGTH_SHORT).show()
            }
            if (forCloud) {
                Toast.makeText(context, "未授权 Pictures 目录，无法读取隐藏原图", Toast.LENGTH_LONG).show()
            }
        }
    }

    var showShizukuDialog by remember { mutableStateOf(false) }

    fun promptSafAuth(paths: List<String>, deleteCloud: Boolean) {
        pendingRestorePaths = paths
        pendingRestoreDeleteCloud = deleteCloud
        Toast.makeText(context, "请选择 Pictures 目录并点「使用此文件夹」（仅用于读取隐藏文件来恢复）", Toast.LENGTH_LONG).show()
        val initial = Uri.parse("content://com.android.externalstorage.documents/document/primary%3APictures")
        try {
            treeLauncher.launch(initial)
        } catch (e: Exception) {
            pendingRestorePaths = null
            Toast.makeText(context, "无法打开目录选择器：${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    /** 云备份/上传缺少读取隐藏原图权限时，引导授权 Pictures 目录 */
    fun promptCloudSafAuth() {
        pendingOpenCloudAfterSaf = true
        Toast.makeText(context, "请选择 Pictures 目录并点「使用此文件夹」（仅用于读取隐藏原图）", Toast.LENGTH_LONG).show()
        val initial = Uri.parse("content://com.android.externalstorage.documents/document/primary%3APictures")
        try {
            treeLauncher.launch(initial)
        } catch (e: Exception) {
            pendingOpenCloudAfterSaf = false
            Toast.makeText(context, "无法打开目录选择器：${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    fun performRestore(paths: List<String>, deleteCloud: Boolean) {
        if (paths.isEmpty() || restoring) return
        if (!vm.canRestoreDirectly()) {
            // 没有 root、也没授权过 SAF：如果 Shizuku 在运行，先问要不要用 Shizuku 授权（可恢复到任意原目录）
            if (vm.hasShizukuService()) {
                pendingRestorePaths = paths
                pendingRestoreDeleteCloud = deleteCloud
                showShizukuDialog = true
            } else {
                promptSafAuth(paths, deleteCloud)
            }
            return
        }
        doRestore(paths, deleteCloud)
    }

    fun askConfirm(action: HiddenConfirmAction, paths: List<String>) {
        if (paths.isEmpty() || restoring) return
        confirmPaths = paths
        confirmAction = action
    }

    fun confirmPendingAction() {
        val action = confirmAction ?: return
        val paths = confirmPaths
        // 未连接云盘时忽略上次勾选的「同时删除云端备份」，只做本地操作
        val deleteCloud = cloudConnected &&
            if (action == HiddenConfirmAction.RESTORE) deleteCloudOnRestore else deleteCloudOnDelete
        confirmAction = null
        if (paths.isEmpty()) return
        if (action == HiddenConfirmAction.RESTORE) {
            if (detailPath != null && detailPath in paths) detailPath = null
            performRestore(paths, deleteCloud)
        } else {
            if (restoring) return
            // 从详情里删除：不预关详情弹窗；删除完成后自动切到下一张，没得切才关闭详情
            val fromDetail = detailPath != null && detailPath in paths
            val currentDetail = detailPath
            val nextPath = if (fromDetail && currentDetail != null) {
                val idx = filtered.indexOfFirst { it.hiddenPath == currentDetail }
                if (idx >= 0) {
                    filtered.drop(idx + 1).firstOrNull { it.hiddenPath !in paths }?.hiddenPath
                } else {
                    null
                }
            } else {
                null
            }
            restoring = true
            vm.deleteHidden(paths, deleteCloud) { deleted, msg ->
                restoring = false
                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                selectedPaths = emptySet()
                if (fromDetail) {
                    detailPath = if (deleted > 0) nextPath else currentDetail
                }
            }
        }
    }

    BackHandler {
        when {
            cloudInSelection -> selectedCloudKeys = emptySet()
            inSelection -> selectedPaths = emptySet()
            else -> onBack()
        }
    }

    // 进入隐私相册时实时刷新云端列表，顶部副标题与云备份面板都用真实云端数据计数
    LaunchedEffect(Unit) {
        // 进入时校对隐藏目录：原文件已经不存在的幽灵记录及时删除记录和预览图
        vm.reconcileGhostHiddenRecords()
        if (cloudAuth != null) vm.refreshCloudInventory()
        // 从首页自动上传后进入隐私相册：直接显示正在进行的那个上传任务的进度
        if (cloudProgress.active) vm.showBackupProgress()
    }

    val localIdentifiers = remember(items, backupById) {
        CloudBackupManager.buildLocalIdentifiers(items, backupById)
    }
    // 本地标识 → 对应的本地隐私相册照片：云端照片如果本地已经有了，缩略图/大图直接用本地版本
    val localKeyOwners = remember(items, backupById) {
        val map = HashMap<String, HiddenPhotoEntity>()
        for (item in items) {
            for (key in CloudBackupManager.localKeysOf(item, backupById[item.mediaId])) {
                map.putIfAbsent(key, item)
            }
        }
        map
    }
    fun localMatchOf(cf: CloudBackupManager.CloudFile): HiddenPhotoEntity? =
        CloudBackupManager.cloudIdentifiersOf(cf).firstNotNullOfOrNull { localKeyOwners[it] }
    val cloudCount = cloudInventory.files.size
    val backedUpCount = backedUpPaths.size
    val downloadedCount = remember(cloudInventory.files, localIdentifiers, cloudInventory.loaded) {
        if (!cloudInventory.loaded) {
            0
        } else {
            cloudInventory.files.count { cf ->
                CloudBackupManager.cloudIdentifiersOf(cf).any { it in localIdentifiers }
            }
        }
    }
    val cloudDeletedUploadedCount = cloudDeletedPaths.size
    // 云端浏览：云端文件 → (文件, 分类)
    val cloudItemsWithCategory = remember(cloudInventory.files) {
        cloudInventory.files.map { cf ->
            cf to (PhotoCategory.entries.firstOrNull { it.label == cf.categoryLabel } ?: PhotoCategory.OTHER)
        }
    }
    // 云端浏览：先按「全部 / 已下载 / 未下载」过滤，再按分类胶囊过滤
    val cloudFilterItems = remember(cloudItemsWithCategory, hiddenFilter, localIdentifiers, cloudInventory.loaded) {
        when (hiddenFilter) {
            HiddenFilter.CLOUD_DOWNLOADED -> if (cloudInventory.loaded) {
                cloudItemsWithCategory.filter { (cf, _) ->
                    CloudBackupManager.cloudIdentifiersOf(cf).any { it in localIdentifiers }
                }
            } else {
                emptyList()
            }
            HiddenFilter.CLOUD_NOT_DOWNLOADED -> if (cloudInventory.loaded) {
                cloudItemsWithCategory.filter { (cf, _) ->
                    CloudBackupManager.cloudIdentifiersOf(cf).none { it in localIdentifiers }
                }
            } else {
                emptyList()
            }
            else -> cloudItemsWithCategory
        }
    }
    val cloudCounts = remember(cloudFilterItems) {
        PhotoCategory.entries.associateWith { c -> cloudFilterItems.count { it.second == c } }
    }
    val cloudFiltered = remember(cloudFilterItems, cloudSelectedTab, cloudSort, cloudSortDescending) {
        val base = if (cloudSelectedTab == 0) {
            cloudFilterItems
        } else {
            cloudFilterItems.filter { it.second == PhotoCategory.entries.getOrNull(cloudSelectedTab - 1) }
        }
        sortCloudItems(base, cloudSort, cloudSortDescending)
    }
    // 云端分类分页：与本地一致，横向滑动连续切换并各页保留滚动位置
    val cloudTabPagerState = rememberPagerState(
        initialPage = cloudSelectedTab,
        pageCount = { PhotoCategory.entries.size + 1 },
    )
    val cloudPageGridStates = List(PhotoCategory.entries.size + 1) { rememberLazyGridState() }

    // 切换分组（点击标签页）：越界忽略，并清空对应选择避免误操作；相邻分组平滑滑动，跨多个分组直接跳转
    fun switchHiddenTab(target: Int) {
        if (target !in 0..PhotoCategory.entries.size) return
        selectedPaths = emptySet()
        selectedTab = target
        scope.launch {
            if (kotlin.math.abs(target - hiddenTabPagerState.currentPage) <= 1) {
                hiddenTabPagerState.animateScrollToPage(target)
            } else {
                hiddenTabPagerState.scrollToPage(target)
            }
        }
    }

    fun switchCloudTab(target: Int) {
        if (target !in 0..PhotoCategory.entries.size) return
        selectedCloudKeys = emptySet()
        cloudSelectedTab = target
        scope.launch {
            if (kotlin.math.abs(target - cloudTabPagerState.currentPage) <= 1) {
                cloudTabPagerState.animateScrollToPage(target)
            } else {
                cloudTabPagerState.scrollToPage(target)
            }
        }
    }

    // 横向滑动分页后同步当前分组，标签指示条跟随滑动页
    LaunchedEffect(hiddenTabPagerState) {
        snapshotFlow { hiddenTabPagerState.currentPage }.collect { page ->
            if (page != selectedTab) {
                selectedPaths = emptySet()
                selectedTab = page
            }
        }
    }
    LaunchedEffect(cloudTabPagerState) {
        snapshotFlow { cloudTabPagerState.currentPage }.collect { page ->
            if (page != cloudSelectedTab) {
                selectedCloudKeys = emptySet()
                cloudSelectedTab = page
            }
        }
    }
    val cloudFileById = remember(cloudInventory.files) { cloudInventory.files.associateBy { it.fileId } }
    val selectedCloudFiles = remember(selectedCloudKeys, cloudFileById) {
        selectedCloudKeys.mapNotNull { cloudFileById[it] }
    }
    // 已下载的云端照片不再重复下载，批量下载只处理未下载的选中项
    val selectedCloudDownloadable = remember(selectedCloudFiles, localIdentifiers) {
        selectedCloudFiles.filter { cf ->
            CloudBackupManager.cloudIdentifiersOf(cf).none { it in localIdentifiers }
        }
    }
    // 切换筛选/排序后，等列表重组完成再把各分组页滚回顶部（直接改状态前调用会被 key 锚定拉回原位）
    val localListKey = "$hiddenFilterName|$hiddenSortName|$hiddenSortDescending"
    val cloudListKey = "$hiddenFilterName|$cloudSortName|$cloudSortDescending"
    var handledLocalListKey by rememberSaveable { mutableStateOf(localListKey) }
    var handledCloudListKey by rememberSaveable { mutableStateOf(cloudListKey) }
    LaunchedEffect(localListKey) {
        if (localListKey != handledLocalListKey) {
            handledLocalListKey = localListKey
            hiddenPageGridStates.forEach { it.scrollToItem(0) }
        }
    }
    LaunchedEffect(cloudListKey) {
        if (cloudListKey != handledCloudListKey) {
            handledCloudListKey = cloudListKey
            cloudPageGridStates.forEach { it.scrollToItem(0) }
        }
    }
    val pendingUpload = (items.size - backedUpCount).coerceAtLeast(0)
    val pendingDownload = (cloudCount - downloadedCount).coerceAtLeast(0)
    val lastBackupAt = remember(items, backupById) {
        items.mapNotNull { item ->
            backupById[item.mediaId]?.takeIf { it.size == item.size }?.backedUpAt
        }.maxOrNull() ?: 0L
    }

    // 授权完成后：等云端列表就绪，有待备份照片就直接开始自动上传；全部已备份/未连接则打开云备份面板
    LaunchedEffect(
        autoUploadAfterPermission,
        canAccessHidden,
        cloudAuth,
        cloudExpired,
        cloudInventory.loaded,
        cloudInventory.loading,
        cloudInventory.error,
        pendingUpload,
    ) {
        if (!autoUploadAfterPermission || !canAccessHidden) return@LaunchedEffect
        if (cloudAuth == null || cloudExpired) {
            autoUploadAfterPermission = false
            openCloudSheetWithCheck()
            return@LaunchedEffect
        }
        if (cloudInventory.loading) return@LaunchedEffect
        if (!cloudInventory.loaded) {
            if (cloudInventory.error != null) {
                autoUploadAfterPermission = false
                openCloudSheetWithCheck()
            } else {
                vm.refreshCloudInventory()
            }
            return@LaunchedEffect
        }
        autoUploadAfterPermission = false
        if (pendingUpload > 0) {
            vm.startAutoUploadAfterPermission()
        } else {
            openCloudSheetWithCheck()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column(
                        modifier = if (backgroundProgressHidden) {
                            Modifier.clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) { vm.showBackupProgress() }
                        } else {
                            Modifier
                        },
                    ) {
                        Text(
                            when {
                                cloudInSelection -> "已选 ${selectedCloudKeys.size} 张"
                                inSelection -> "已选 ${selectedPaths.size} 张"
                                else -> "隐私相册"
                            },
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                        )
                        if (inSelection || cloudInSelection) {
                            Text(
                                "点按照片继续选择 · 横向滑动框选 / 取消",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        } else {
                            if (cloudAuth == null) {
                                // 未连接云盘时没有上传进度可言，只显示总数和未上传状态
                                Text(
                                    "共${items.size}张，未上传",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            } else {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    // 进度条按 5% 一格，向下取整（如 99.999% 显示 95%）
                                    val uploadFraction = if (items.isEmpty()) {
                                        0f
                                    } else {
                                        (backedUpCount.toLong() * 20 / items.size).toInt() / 20f
                                    }
                                    // 用 Box 自己画轨道和填充，保证未上传部分的底色一定可见
                                    val clampedFraction = uploadFraction.coerceIn(0f, 1f)
                                    Box(
                                        modifier = Modifier
                                            .width(56.dp)
                                            .height(6.dp)
                                            .clip(RoundedCornerShape(50))
                                            .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)),
                                    ) {
                                        if (clampedFraction > 0f) {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth(clampedFraction)
                                                    .fillMaxHeight()
                                                    .clip(RoundedCornerShape(50))
                                                    .background(MaterialTheme.colorScheme.primary),
                                            )
                                        }
                                    }
                                    Text(
                                        "已上传${backedUpCount}/${items.size}张",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = {
                        when {
                            cloudInSelection -> selectedCloudKeys = emptySet()
                            inSelection -> selectedPaths = emptySet()
                            else -> onBack()
                        }
                    }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    if (inSelection || cloudInSelection) {
                        IconButton(onClick = {
                            if (cloudInSelection) selectedCloudKeys = emptySet() else selectedPaths = emptySet()
                        }) {
                            Icon(Icons.Filled.Close, contentDescription = "取消选择")
                        }
                    } else {
                        Box {
                            val filterActive = hiddenFilter != HiddenFilter.ALL
                            FilledTonalIconButton(
                                onClick = { showFilterMenu = true },
                                modifier = Modifier
                                    .padding(end = 4.dp)
                                    .size(40.dp)
                                    .semantics { contentDescription = "过滤" },
                                colors = IconButtonDefaults.filledTonalIconButtonColors(
                                    containerColor = if (filterActive) {
                                        MaterialTheme.colorScheme.primaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.surfaceContainerHigh
                                    },
                                    contentColor = if (filterActive) {
                                        MaterialTheme.colorScheme.onPrimaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                ),
                            ) {
                                FilterIcon(modifier = Modifier.size(20.dp))
                            }
                            DropdownMenu(
                                expanded = showFilterMenu,
                                onDismissRequest = { showFilterMenu = false },
                                shape = RoundedCornerShape(18.dp),
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                tonalElevation = 0.dp,
                                shadowElevation = 10.dp,
                                modifier = Modifier.width(256.dp),
                            ) {
                                fun selectFilter(option: HiddenFilter) {
                                    hiddenFilterName = option.name
                                    showFilterMenu = false
                                    selectedPaths = emptySet()
                                    selectedCloudKeys = emptySet()
                                    if (option.isCloud && cloudAuth != null && !cloudInventory.loading) {
                                        vm.refreshCloudInventory()
                                    }
                                }
                                FilterSectionHeader("本地")
                                LOCAL_FILTERS.forEachIndexed { index, option ->
                                    FilterOptionItem(
                                        label = option.label,
                                        description = option.description,
                                        selected = option == hiddenFilter,
                                        count = filterCounts[option] ?: 0,
                                        onClick = { selectFilter(option) },
                                    )
                                    if (index < LOCAL_FILTERS.lastIndex) {
                                        HorizontalDivider(
                                            modifier = Modifier.padding(horizontal = 16.dp),
                                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                                        )
                                    }
                                }
                                HorizontalDivider(
                                    modifier = Modifier.padding(vertical = 4.dp),
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f),
                                )
                                FilterSectionHeader("云端")
                                CLOUD_FILTERS.forEachIndexed { index, option ->
                                    val count = when (option) {
                                        HiddenFilter.CLOUD_DOWNLOADED -> if (cloudInventory.loaded) downloadedCount else 0
                                        HiddenFilter.CLOUD_NOT_DOWNLOADED -> if (cloudInventory.loaded) pendingDownload else 0
                                        else -> if (cloudInventory.loaded) cloudCount else 0
                                    }
                                    FilterOptionItem(
                                        label = option.label,
                                        description = option.description,
                                        selected = option == hiddenFilter,
                                        count = count,
                                        onClick = { selectFilter(option) },
                                    )
                                    if (index < CLOUD_FILTERS.lastIndex) {
                                        HorizontalDivider(
                                            modifier = Modifier.padding(horizontal = 16.dp),
                                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                                        )
                                    }
                                }
                            }
                        }
                        FilledTonalIconButton(
                            onClick = {
                                // 备份进行中再点「云备份」：恢复显示进度弹窗
                                if (cloudProgress.active && cloudProgress.canCancel) {
                                    vm.showBackupProgress()
                                } else {
                                    openCloudWithReadPermission()
                                }
                            },
                            enabled = !checkingCloudPermission,
                            modifier = Modifier
                                .padding(end = 4.dp)
                                .size(40.dp)
                                .semantics { contentDescription = "云备份" },
                            colors = IconButtonDefaults.filledTonalIconButtonColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            ),
                        ) {
                            if (checkingCloudPermission) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            } else {
                                CloudBackupIcon(
                                    modifier = Modifier.size(24.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    cutoutColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                )
                            }
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
            )
        },
        bottomBar = {
            if (inSelection) {
                PrivateSelectionBar(
                    count = selectedPaths.size,
                    totalInView = filtered.size,
                    moveEnabled = selectedPaths.none { path ->
                        items.firstOrNull { it.hiddenPath == path }?.photoCategory == PhotoCategory.VIDEO
                    },
                    onSelectAll = {
                        val all = filtered.map { it.hiddenPath }.toSet()
                        selectedPaths = if (selectedPaths.size >= all.size && all.isNotEmpty()) emptySet() else all
                    },
                    onMoveCategory = { target ->
                        val paths = selectedPaths.toList()
                        if (paths.isNotEmpty()) {
                            vm.moveHiddenCategory(paths, target) { ok, msg ->
                                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                                if (ok) selectedPaths = emptySet()
                            }
                        }
                    },
                    onRestore = { askConfirm(HiddenConfirmAction.RESTORE, selectedPaths.toList()) },
                    onDelete = { askConfirm(HiddenConfirmAction.DELETE, selectedPaths.toList()) },
                )
            } else if (cloudInSelection) {
                CloudSelectionBar(
                    count = selectedCloudKeys.size,
                    totalInView = cloudFiltered.size,
                    moveEnabled = !anyOpActive,
                    showMoveAction = selectedCloudFiles.none { it.isVideo },
                    downloadEnabled = selectedCloudDownloadable.isNotEmpty() && !anyOpActive,
                    deleteEnabled = !anyOpActive,
                    onSelectAll = {
                        val all = cloudFiltered.map { it.first.fileId }.toSet()
                        selectedCloudKeys = if (selectedCloudKeys.size >= all.size && all.isNotEmpty()) emptySet() else all
                    },
                    onMoveCategory = { target ->
                        val targets = selectedCloudFiles
                        if (targets.isNotEmpty()) {
                            vm.moveCloudFilesToCategory(targets, target) { ok, msg ->
                                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                                if (ok) selectedCloudKeys = emptySet()
                            }
                        }
                    },
                    onDownload = {
                        if (selectedCloudDownloadable.isEmpty()) {
                            Toast.makeText(context, "选中的照片都已下载", Toast.LENGTH_SHORT).show()
                        } else {
                            val skipped = selectedCloudFiles.size - selectedCloudDownloadable.size
                            vm.downloadCloudPhotos(selectedCloudDownloadable) { _, _, msg ->
                                Toast.makeText(
                                    context,
                                    if (skipped > 0) "$msg（跳过 $skipped 张已下载）" else msg,
                                    Toast.LENGTH_LONG,
                                ).show()
                                selectedCloudKeys = emptySet()
                            }
                        }
                    },
                    onDelete = { cloudBatchDeleteConfirm = true },
                )
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (hiddenFilter.isCloud) {
                when {
                    cloudAuth == null -> CloudMessage("请先点击右上角云备份按钮连接中移云盘")
                    cloudExpired -> CloudMessage("中移云盘授权已过期，请重新授权", actionLabel = "重新授权") {
                        showCloudSheet = true
                    }
                    !cloudInventory.loaded -> {
                        if (cloudInventory.error != null && !cloudInventory.loading) {
                            CloudMessage("云端读取失败：${cloudInventory.error}", actionLabel = "重试") {
                                vm.refreshCloudInventory()
                            }
                        } else {
                            CloudMessage("云端照片加载中…")
                        }
                    }
                    cloudInventory.files.isEmpty() -> CloudMessage("云端「藏图备份」里还没有照片")
                    else -> {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.weight(1f)) {
                                CategoryTabs(
                                    total = cloudFilterItems.size,
                                    counts = cloudCounts,
                                    selected = cloudSelectedTab,
                                    onSelect = { switchCloudTab(it) },
                                )
                            }
                            VerticalDivider(
                                modifier = Modifier.height(22.dp),
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f),
                            )
                            SortMenuButton(
                                label = cloudSort.label,
                                descending = cloudSortDescending,
                                options = CloudSort.entries.map {
                                    SortOption(it.name, it.label, it == cloudSort)
                                },
                                onSelectOption = { key ->
                                    val picked = CloudSort.entries.firstOrNull { it.name == key }
                                    if (picked != null && picked != cloudSort) {
                                        updateCloudSort(picked.name, picked.defaultDescending)
                                    }
                                },
                                onDescendingChange = { updateCloudSort(cloudSortName, it) },
                            )
                        }
                        HorizontalPager(
                            state = cloudTabPagerState,
                            userScrollEnabled = !cloudInSelection,
                            modifier = Modifier.fillMaxSize(),
                        ) { page ->
                            val pageFiltered = remember(cloudFilterItems, page, cloudSort, cloudSortDescending) {
                                val base = if (page == 0) {
                                    cloudFilterItems
                                } else {
                                    cloudFilterItems.filter { it.second == PhotoCategory.entries.getOrNull(page - 1) }
                                }
                                sortCloudItems(base, cloudSort, cloudSortDescending)
                            }
                            if (pageFiltered.isEmpty()) {
                                CloudMessage("这个分组里没有云盘照片")
                            } else {
                                val pageGridState = cloudPageGridStates[page]
                                Box(Modifier.fillMaxSize()) {
                                    LazyVerticalGrid(
                                        columns = GridCells.Adaptive(minSize = 112.dp),
                                        state = pageGridState,
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .gridDragSelect(
                                                gridState = pageGridState,
                                                currentKeys = pageFiltered.map { it.first.fileId },
                                                selected = selectedCloudKeys,
                                                onSelectedChange = { selectedCloudKeys = it },
                                            ),
                                        contentPadding = PaddingValues(4.dp),
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        items(pageFiltered, key = { it.first.fileId }) { (cf, cat) ->
                                            val localMatch = localMatchOf(cf)
                                            CloudCell(
                                                cf = cf,
                                                category = cat,
                                                localPreviewFile = localMatch?.let { hiddenPreviewFile(context, it.mediaId) },
                                                selected = cf.fileId in selectedCloudKeys,
                                                selectionMode = cloudInSelection,
                                                onClick = {
                                                    if (cloudInSelection) {
                                                        selectedCloudKeys = if (cf.fileId in selectedCloudKeys) {
                                                            selectedCloudKeys - cf.fileId
                                                        } else {
                                                            selectedCloudKeys + cf.fileId
                                                        }
                                                    } else {
                                                        cloudDetailKey = cf.fileId
                                                    }
                                                },
                                                onLongClick = { selectedCloudKeys = selectedCloudKeys + cf.fileId },
                                            )
                                        }
                                    }
                                    FloatingScrollbar(pageGridState)
                                }
                            }
                        }
                    }
                }
            } else if (items.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(horizontal = 32.dp),
                    ) {
                        Icon(
                            Icons.Filled.Lock,
                            contentDescription = null,
                            modifier = Modifier.size(56.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                        )
                        Spacer(Modifier.height(12.dp))
                        Text("还没有隐藏的照片", style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "在首页长按照片选中，再点底部的「隐藏」，照片就会按分类挪到私密目录，相册和其他 App 的选图器都看不到。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            } else {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        CategoryTabs(
                            total = statusItems.size,
                            counts = counts,
                            selected = selectedTab,
                            categories = visibleCategories,
                            onSelect = { switchHiddenTab(it) },
                        )
                    }
                    VerticalDivider(
                        modifier = Modifier.height(22.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f),
                    )
                    SortMenuButton(
                        label = hiddenSort.label,
                        descending = hiddenSortDescending,
                        options = HiddenSort.entries.map {
                            SortOption(it.name, it.label, it == hiddenSort)
                        },
                        onSelectOption = { key ->
                            val picked = HiddenSort.entries.firstOrNull { it.name == key }
                            if (picked != null && picked != hiddenSort) {
                                updateHiddenSort(picked.name, picked.defaultDescending)
                            }
                        },
                        onDescendingChange = { updateHiddenSort(hiddenSortName, it) },
                    )
                }
                if (statusItems.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("当前筛选下没有照片", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else {
                    HorizontalPager(
                        state = hiddenTabPagerState,
                        userScrollEnabled = !inSelection,
                        modifier = Modifier.fillMaxSize(),
                    ) { page ->
                        val pageFiltered = remember(statusItems, page, hiddenSort, hiddenSortDescending) {
                            val base = if (page == 0) {
                                statusItems
                            } else {
                                statusItems.filter { it.photoCategory == PhotoCategory.entries[page - 1] }
                            }
                            sortHiddenItems(base, hiddenSort, hiddenSortDescending)
                        }
                        if (pageFiltered.isEmpty()) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text("这个分组里没有隐藏的照片", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        } else {
                            val pageGridState = hiddenPageGridStates[page]
                            Box(Modifier.fillMaxSize()) {
                                LazyVerticalGrid(
                                    columns = GridCells.Adaptive(minSize = 112.dp),
                                    state = pageGridState,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .gridDragSelect(
                                            gridState = pageGridState,
                                            currentKeys = pageFiltered.map { it.hiddenPath },
                                            selected = selectedPaths,
                                            onSelectedChange = { selectedPaths = it },
                                        ),
                                    contentPadding = PaddingValues(4.dp),
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    items(pageFiltered, key = { it.hiddenPath }) { item ->
                                        PrivateCell(
                                            item = item,
                                            previewFile = hiddenPreviewFile(context, item.mediaId),
                                            previewTick = previewTick,
                                            cloudBackedUp = cloudInventory.loaded &&
                                                CloudBackupManager.localKeysOf(item, backupById[item.mediaId]).any { it in cloudIdentifiers },
                                            selected = item.hiddenPath in selectedPaths,
                                            selectionMode = inSelection,
                                            onClick = {
                                                if (inSelection) {
                                                    selectedPaths = if (item.hiddenPath in selectedPaths) selectedPaths - item.hiddenPath else selectedPaths + item.hiddenPath
                                                } else {
                                                    detailPath = item.hiddenPath
                                                }
                                            },
                                            onLongClick = { selectedPaths = selectedPaths + item.hiddenPath },
                                        )
                                    }
                                }
                                FloatingScrollbar(pageGridState)
                            }
                        }
                    }
                }
            }
        }
    }

    // 本地操作（隐藏/恢复/删除）进行中优先显示它；否则显示正在进行的云端上传/下载任务进度
    val dialogProgress = when {
        opProgress.active -> opProgress
        cloudProgress.active && !(cloudProgress.canCancel && backupProgressHidden) -> cloudProgress
        else -> OpProgress()
    }
    OpProgressDialog(
        progress = dialogProgress,
        onCancel = { vm.cancelCloudBackup() },
        onBackground = { vm.hideBackupProgress() },
    )

    // 恢复完成后的媒体库扫描单独弹窗提示：只提供「后台扫描」，点了之后扫描继续在后台进行
    val mediaScan by vm.mediaScan.collectAsStateWithLifecycle()
    if (mediaScan.active && !mediaScan.hidden) {
        OpProgressDialog(
            progress = OpProgress(
                active = true,
                title = "正在刷新媒体库",
                done = mediaScan.done,
                total = mediaScan.total,
                canCancel = true,
            ),
            onCancel = null,
            onBackground = { vm.hideMediaScanDialog() },
            showCancel = false,
            backgroundLabel = "后台执行",
        )
    }

    confirmAction?.let { action ->
        val count = confirmPaths.size
        val isRestore = action == HiddenConfirmAction.RESTORE
        val deleteCloudChecked = if (isRestore) deleteCloudOnRestore else deleteCloudOnDelete
        AlertDialog(
            onDismissRequest = { if (!restoring) confirmAction = null },
            title = {
                Text(
                    when {
                        isRestore && count == 1 -> "恢复这张照片？"
                        isRestore -> "恢复选中的 $count 张照片？"
                        count == 1 -> "删除这张照片？"
                        else -> "删除选中的 $count 张照片？"
                    },
                )
            },
            text = {
                Column {
                    Text(
                        if (isRestore) {
                            "照片会恢复到原来的位置，隐私相册里不再保留。"
                        } else {
                            "照片会从隐私相册中永久删除，无法恢复。"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    // 未连接云盘时隐藏「同时删除云端备份」选项
                    if (cloudConnected) {
                        Spacer(Modifier.height(8.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(enabled = !restoring) { setDeleteCloudChoice(isRestore, !deleteCloudChecked) }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            CheckBoxGlyph(state = if (deleteCloudChecked) CheckState.ALL else CheckState.NONE)
                            Text("同时删除云端备份", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { confirmPendingAction() },
                    enabled = !restoring,
                ) {
                    Text(
                        if (action == HiddenConfirmAction.RESTORE) "恢复" else "删除",
                        color = if (action == HiddenConfirmAction.RESTORE) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.error
                        },
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmAction = null }, enabled = !restoring) { Text("取消") }
            },
        )
    }

    cloudDeleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { if (!cloudDeleting) cloudDeleteTarget = null },
            title = { Text("删除云端照片？") },
            text = {
                Text(
                    "会把它从中移云盘移到回收站，可在中移云盘回收站里恢复。如果本地有从这张云端照片下载的副本，本地副本也会随之移入隐私相册回收站。",
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        cloudDeleting = true
                        vm.deleteCloudPhoto(target) { ok, msg ->
                            cloudDeleting = false
                            cloudDeleteTarget = null
                            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                            if (ok && cloudDetailKey == target.fileId) cloudDetailKey = null
                        }
                    },
                    enabled = !cloudDeleting,
                ) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { cloudDeleteTarget = null }, enabled = !cloudDeleting) { Text("取消") }
            },
        )
    }

    if (cloudBatchDeleteConfirm && selectedCloudFiles.isNotEmpty()) {
        val n = selectedCloudFiles.size
        AlertDialog(
            onDismissRequest = { if (!anyOpActive) cloudBatchDeleteConfirm = false },
            title = { Text("删除选中的 $n 张云端照片？") },
            text = {
                Text(
                    "会把选中的云端照片从中移云盘移到回收站，可在中移云盘回收站里恢复。如果本地有从这些云端照片下载的副本，本地副本也会随之移入隐私相册回收站。",
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val targets = selectedCloudFiles
                        val targetIds = targets.map { it.fileId }.toSet()
                        cloudBatchDeleteConfirm = false
                        vm.deleteCloudPhotos(targets) { ok, _, msg ->
                            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                            if (ok) {
                                selectedCloudKeys = selectedCloudKeys - targetIds
                                if (cloudDetailKey in targetIds) cloudDetailKey = null
                            }
                        }
                    },
                    enabled = !anyOpActive,
                ) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { cloudBatchDeleteConfirm = false }, enabled = !anyOpActive) { Text("取消") }
            },
        )
    }

    if (showSlimConfirm) {
        val paths = backedUpPaths.toList()
        val n = paths.size
        AlertDialog(
            onDismissRequest = { if (!anyOpActive) showSlimConfirm = false },
            title = { Text("瘦身隐私相册？") },
            text = {
                Text(
                    "将删除本机隐私相册中已备份到云端的 $n 张原图，释放本机空间；云端副本会保留，之后可在云端浏览中重新下载。未备份的本地照片不受影响。",
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showSlimConfirm = false
                        vm.slimPrivateAlbum(paths) { _, msg ->
                            if (msg.isNotEmpty()) Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                        }
                    },
                    enabled = n > 0 && !anyOpActive,
                ) { Text("瘦身", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { showSlimConfirm = false }, enabled = !anyOpActive) { Text("取消") }
            },
        )
    }

    if (showCloudReadPermissionDialog) {
        AlertDialog(
            onDismissRequest = { showCloudReadPermissionDialog = false },
            title = { Text("需要读取隐藏原图的权限") },
            text = {
                Text(
                    "未能获取 root 权限。\n\n云端备份需要读取隐私相册里的隐藏原图，可以改为授权 Pictures 目录（不需要 root）：\n1. 点击下方按钮打开系统目录选择器\n2. 选择 Pictures 目录\n3. 点击「使用此文件夹」\n\n该授权仅用于读取藏图自己的隐藏文件。",
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showCloudReadPermissionDialog = false
                    promptCloudSafAuth()
                }) { Text("选择 Pictures 目录") }
            },
            dismissButton = {
                TextButton(onClick = { showCloudReadPermissionDialog = false }) { Text("取消") }
            },
        )
    }

    if (showBatteryDialog) {
        AlertDialog(
            onDismissRequest = {
                showBatteryDialog = false
                pendingOpenCloudSheet = false
            },
            title = { Text("允许藏图后台运行？") },
            text = {
                Text(
                    "备份/下载期间如果锁屏或切到其他应用，系统可能会中断任务。建议把藏图加入后台运行白名单（忽略电池优化）。",
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showBatteryDialog = false
                    val opened = BackgroundWhitelist.request(context)
                    if (!opened) {
                        pendingOpenCloudSheet = false
                        Toast.makeText(context, "无法打开系统设置，已直接打开云备份", Toast.LENGTH_SHORT).show()
                        showCloudSheet = true
                    }
                    // 打开成功时保留 pendingOpenCloudSheet，从系统弹窗返回后若已允许再自动打开云备份
                }) { Text("去设置") }
            },
            dismissButton = {
                TextButton(onClick = {
                    showBatteryDialog = false
                    pendingOpenCloudSheet = false
                    showCloudSheet = true
                }) { Text("继续") }
            },
        )
    }

    if (showShizukuDialog) {
        AlertDialog(
            onDismissRequest = { showShizukuDialog = false },
            title = { Text("使用 Shizuku 恢复？") },
            text = { Text("检测到 Shizuku 正在运行。授权后藏图可以把隐藏照片恢复到任意原目录（包括 Download、QQ 等自建相册）；不授权则改用系统目录方式。") },
            confirmButton = {
                TextButton(onClick = {
                    showShizukuDialog = false
                    vm.requestShizukuPermission()
                    Toast.makeText(context, "请在 Shizuku 弹窗中允许藏图，然后重新点「恢复」", Toast.LENGTH_LONG).show()
                }) { Text("授权 Shizuku") }
            },
            dismissButton = {
                TextButton(onClick = {
                    showShizukuDialog = false
                    val p = pendingRestorePaths
                    pendingRestorePaths = null
                    if (p != null) promptSafAuth(p, pendingRestoreDeleteCloud)
                }) { Text("用系统目录授权") }
            },
        )
    }

    // ---------------- 中移云盘备份 ----------------

    // 每次打开云备份面板都实时读取云端文件列表，计数以云端真实内容为准
    LaunchedEffect(showCloudSheet) {
        if (showCloudSheet && cloudAuth != null) vm.refreshCloudInventory()
    }

    if (showCloudSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(onDismissRequest = { showCloudSheet = false }, sheetState = sheetState) {
            Box(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 28.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "中移云盘备份",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f),
                    )
                    if (cloudAuth != null) {
                        val compact = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                        TextButton(
                            onClick = {
                                showCloudSheet = false
                                showCloudLogin = true
                            },
                            enabled = !anyOpActive,
                            contentPadding = compact,
                        ) { Text("重新授权") }
                        TextButton(
                            onClick = {
                                vm.disconnectCloud139()
                                Toast.makeText(context, "已断开中移云盘", Toast.LENGTH_SHORT).show()
                            },
                            enabled = !anyOpActive,
                            contentPadding = compact,
                        ) { Text("断开连接") }
                    }
                }
                Spacer(Modifier.height(8.dp))
                val auth = cloudAuth
                if (auth == null) {
                    Text(
                        "连接中移云盘后，可以把隐私相册里的原图备份到云端「藏图备份」目录（按分类存放，原文件名不变）。换机或手机丢失时，直接在中移云盘 App 的「我的云盘 / 藏图备份」里取回。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(18.dp))
                    Button(
                        onClick = {
                            showCloudSheet = false
                            showCloudLogin = true
                        },
                        modifier = Modifier.fillMaxWidth().height(46.dp),
                    ) { Text("连接中移云盘") }
                } else {
                    Text(
                        "已连接：${Cloud139Store.maskAccount(auth.account)}" + if (cloudExpired) "（授权已过期）" else "",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = if (cloudExpired) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                    )
                    if (cloudExpired) {
                        Text(
                            "授权已过期，请点上方「重新授权」重新登录中移云盘",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    val uploadEnabled = cloudInventory.loaded && !cloudInventory.loading && pendingUpload > 0 &&
                        !anyOpActive && !cloudExpired && canAccessHidden
                    val downloadEnabled = cloudInventory.loaded && !cloudInventory.loading && pendingDownload > 0 &&
                        !anyOpActive && !cloudExpired && canAccessHidden
                    val slimEnabled = cloudInventory.loaded && !cloudInventory.loading && backedUpCount > 0 &&
                        !anyOpActive && !cloudExpired && canAccessHidden
                    val cardShape = RoundedCornerShape(18.dp)
                    val cardColor = MaterialTheme.colorScheme.surface
                    val cardBorder = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    val arrowColors = IconButtonDefaults.filledTonalIconButtonColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    // 本地照片（隐私相册内）：向上箭头=上传未备份照片；瘦身=删除已备份到云端的本地原图
                    Surface(shape = cardShape, color = cardColor, border = cardBorder, modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    "本地照片 ${items.size} 张",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    "已备份 $backedUpCount 张",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (cloudInventory.loaded) {
                                    Text(
                                        "${pendingUpload}张可上传",
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = if (pendingUpload > 0) FontWeight.Medium else FontWeight.Normal,
                                        color = if (pendingUpload > 0) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                    )
                                }
                            }
                            FilledTonalIconButton(
                                onClick = {
                                    showCloudSheet = false
                                    vm.startCloudBackup()
                                },
                                enabled = uploadEnabled,
                                modifier = Modifier
                                    .size(44.dp)
                                    .semantics { contentDescription = "上传到云端" },
                                colors = arrowColors,
                            ) {
                                CloudTransferArrowIcon(up = true, modifier = Modifier.size(24.dp))
                            }
                            Spacer(Modifier.width(8.dp))
                            OutlinedButton(
                                onClick = { showSlimConfirm = true },
                                enabled = slimEnabled,
                                modifier = Modifier.height(40.dp),
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
                            ) {
                                Text("瘦身", style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    // 云端照片：向下箭头=下载未下载照片到隐私相册
                    Surface(shape = cardShape, color = cardColor, border = cardBorder, modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    "云端照片 ${if (cloudInventory.loaded) cloudCount else "--"} 张",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    when {
                                        cloudInventory.error != null && !cloudInventory.loading -> "读取失败"
                                        !cloudInventory.loaded -> "读取中…"
                                        else -> "已下载 $downloadedCount 张"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (cloudInventory.error != null && !cloudInventory.loading) {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                )
                                if (cloudInventory.loaded) {
                                    Text(
                                        "${pendingDownload}张可下载",
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = if (pendingDownload > 0) FontWeight.Medium else FontWeight.Normal,
                                        color = if (pendingDownload > 0) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                    )
                                }
                            }
                            FilledTonalIconButton(
                                onClick = {
                                    showCloudSheet = false
                                    vm.startCloudDownload()
                                },
                                enabled = downloadEnabled,
                                modifier = Modifier
                                    .size(44.dp)
                                    .semantics { contentDescription = "从云端下载" },
                                colors = arrowColors,
                            ) {
                                CloudTransferArrowIcon(up = false, modifier = Modifier.size(24.dp))
                            }
                        }
                    }
                    if (cloudInventory.error != null && !cloudInventory.loading) {
                        Spacer(Modifier.height(6.dp))
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "云端读取失败：${cloudInventory.error}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                onClick = { vm.refreshCloudInventory() },
                                contentPadding = PaddingValues(horizontal = 8.dp),
                            ) { Text("重试") }
                        }
                    }
                    if (!canAccessHidden) {
                        Spacer(Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "上传、下载和瘦身都需要 root 或授权 Pictures 目录（用于读写隐藏原图）",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                onClick = { promptCloudSafAuth() },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                            ) { Text("授权目录") }
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    if (lastBackupAt > 0) {
                        Text(
                            "上次备份：${SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(lastBackupAt))}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        "云端位置：我的云盘 / 藏图备份 / 分类 / 原文件名",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    // 只有云端列表加载完成、确实存在「本机上传过但云端已删除」的照片时才显示入口
                    if (cloudInventory.loaded && cloudDeletedPaths.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        TextButton(
                            onClick = {
                                vm.trashUploadedLocalsMissingFromCloud { n ->
                                    val msg = if (n > 0) "已将 $n 张移入回收站" else "没有已从云端删除的照片"
                                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                }
                            },
                            enabled = !cloudInventory.loading && !anyOpActive && !cloudExpired,
                            modifier = Modifier.align(Alignment.CenterHorizontally),
                        ) { Text("从本地删除云端已删除的照片") }
                    }
                }
            }
            if (cloudAuth != null && cloudInventory.loading) {
                WaveLoadingIndicator(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 2.dp),
                )
            }
            }
        }
    }

    if (showCloudLogin) {
        Cloud139LoginDialog(
            vm = vm,
            onConnected = { msg ->
                showCloudLogin = false
                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                showCloudSheet = true
            },
            onDismiss = { showCloudLogin = false },
        )
    }

    val detail = detailPath?.let { p -> items.firstOrNull { it.hiddenPath == p } }
    if (detail != null) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val initialPage = remember(detail.hiddenPath) {
            filtered.indexOfFirst { it.hiddenPath == detail.hiddenPath }.coerceAtLeast(0)
        }
        val pagerState = rememberPagerState(initialPage = initialPage) { filtered.size }
        val pagerFling = PagerDefaults.flingBehavior(
            state = pagerState,
            pagerSnapDistance = PagerSnapDistance.atMost(1),
        )
        // 横滑切换后同步当前照片
        LaunchedEffect(pagerState, filtered.size) {
            snapshotFlow { pagerState.settledPage }.collect { page ->
                filtered.getOrNull(page)?.let { detailPath = it.hiddenPath }
            }
        }
        // 当前页原图分辨率（左上角显示）；各页加载原图后写入这个 map
        val resolutionMap = remember { mutableStateMapOf<String, Pair<Int, Int>>() }
        // 混淆/解混淆菜单：对当前显示的原图做一次指定方向的变换，处理后可下载保存到相册
        val preview = rememberObfuscatePreviewState()
        fun selectObfuscate(item: HiddenPhotoEntity, mode: ObfuscateMode) {
            val key = item.hiddenPath
            if (preview.isBusy(key) || preview.modeOf(key) == mode) return
            preview.setMode(key, mode)
            if (preview.hasCached(key, mode)) return
            preview.setBusy(key, true)
            vm.loadHiddenOriginal(item) { res ->
                val f = res.file
                if (f == null) {
                    preview.clearActiveIf(key, mode)
                    preview.setBusy(key, false)
                    Toast.makeText(context, "原图加载失败，无法${mode.label}", Toast.LENGTH_SHORT).show()
                    return@loadHiddenOriginal
                }
                scope.launch {
                    val dir = File(context.cacheDir, "obfuscated").apply { mkdirs() }
                    val out = File(dir, "view_${item.mediaId}_${mode.fileSuffix}.jpg")
                    val ok = preview.transformAndStore(key, mode, out) { ImageObfuscator.decodeBitmap(f) }
                    if (!ok) {
                        Toast.makeText(context, "${mode.label}失败，原图可能无法读取", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
        val currentPageItem = filtered.getOrNull(pagerState.currentPage)
        val currentResolution = currentPageItem?.let { resolutionMap[it.hiddenPath] }
        val currentKey = currentPageItem?.hiddenPath
        val currentMode = currentKey?.let { preview.modeOf(it) }
        val currentBusy = currentKey != null && preview.isBusy(currentKey)
        ModalBottomSheet(
            onDismissRequest = { closeDetailAndSyncScroll() },
            sheetState = sheetState,
            sheetMaxWidth = configuration.screenWidthDp.dp,
            dragHandle = {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .blockSheetSwipe()
                        .padding(top = 6.dp, bottom = 4.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .padding(start = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (currentPageItem?.photoCategory == PhotoCategory.VIDEO) {
                            Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) {
                                Text(
                                    "视频",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                )
                            }
                        } else {
                            ObfuscateMenuButton(
                                activeMode = currentMode,
                                busy = currentBusy,
                                enabled = currentPageItem != null,
                                onSelect = { mode -> currentPageItem?.let { selectObfuscate(it, mode) } },
                                onShowOriginal = { currentKey?.let { preview.showOriginal(it) } },
                            )
                        }
                        Text(
                            text = currentResolution?.let { (w, h) -> "$w × $h" } ?: "",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 2.dp),
                        )
                    }
                    if (filtered.size > 1) {
                        Text(
                            "${pagerState.currentPage + 1} / ${filtered.size}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .align(Alignment.CenterEnd)
                                .padding(end = 20.dp),
                        )
                    }
                }
            },
        ) {
            LandscapeStatusBarEffect(isLandscape)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(0.90f)
                    .blockSheetSwipe(),
            ) {
            HorizontalPager(
                state = pagerState,
                flingBehavior = pagerFling,
                // 固定为屏幕高度的 90%，与首页详情弹窗一致（不随照片切换忽高忽低）
                modifier = Modifier.fillMaxSize(),
            ) { page ->
                val item = filtered.getOrNull(page) ?: return@HorizontalPager
                // 详情显示原图（通过 root/SAF 取到缓存文件）；加载完成前先用 800px 预览占位
                var originalFile by remember(item.hiddenPath) { mutableStateOf<File?>(null) }
                var loadDone by remember(item.hiddenPath) { mutableStateOf(false) }
                var loadTick by remember(item.hiddenPath) { mutableStateOf(0) }
                LaunchedEffect(item.hiddenPath, loadTick) {
                    loadDone = false
                    vm.loadHiddenOriginal(item) { res ->
                        originalFile = res.file
                        res.resolution?.let { resolutionMap[item.hiddenPath] = it }
                        loadDone = true
                    }
                }
                val itemKey = item.hiddenPath
                val isVideoItem = item.photoCategory == PhotoCategory.VIDEO
                val activeMode = preview.modeOf(itemKey)
                val transformedFile = preview.transformedFile(itemKey)
                // 原图加载完成后异步检查：有 COM 标记或像素特征命中混淆图时，自动解混淆显示
                LaunchedEffect(originalFile) {
                    if (isVideoItem) return@LaunchedEffect
                    val f = originalFile ?: return@LaunchedEffect
                    if (preview.hasAutoChecked(itemKey)) return@LaunchedEffect
                    val marked = withContext(Dispatchers.IO) { ImageObfuscator.isObfuscatedFile(f) }
                    preview.markAutoChecked(itemKey)
                    if (marked && preview.modeOf(itemKey) == null) {
                        selectObfuscate(item, ObfuscateMode.DEOBFUSCATE)
                    }
                }
                DetailPageLayout(
                    isLandscape = isLandscape,
                    image = { imageModifier ->
                    Box(
                        modifier = imageModifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                    ) {
                        if (isVideoItem) {
                            PrivateVideoPlayer(
                                file = originalFile,
                                url = null,
                                placeholder = hiddenPreviewFile(context, item.mediaId),
                                loading = !loadDone,
                                failed = loadDone && originalFile == null,
                                onRetry = { loadTick++ },
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                        val showingOriginal = originalFile != null
                        AsyncImage(
                            model = ImageRequest.Builder(context)
                                .data(transformedFile ?: originalFile ?: hiddenPreviewFile(context, item.mediaId))
                                .memoryCacheKey(
                                    when {
                                        transformedFile != null -> "hidden-transform-${item.mediaId}-${transformedFile.absolutePath}-${transformedFile.lastModified()}"
                                        showingOriginal -> "hidden-original-${item.mediaId}-$previewTick"
                                        else -> "hidden-detail-${item.mediaId}-$previewTick"
                                    },
                                )
                                .build(),
                            contentDescription = item.displayName,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize(),
                        )
                        if (transformedFile != null && activeMode != null) {
                            SaveToGalleryButton(
                                file = transformedFile,
                                displayName = item.displayName,
                                mode = activeMode,
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .padding(10.dp),
                            )
                        }
                        }
                    }
                    },
                    info = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CategoryBadge(item.photoCategory, large = true)
                        Text(
                            item.displayName,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    // 路径固定占 2 行高度，避免不同照片文件名长短导致图片区高度跳动
                    Text(
                        "隐藏位置：${item.hiddenPath}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        minLines = 2,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "原位置：${item.originalPath}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        minLines = 2,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "来源：${if (item.source == HiddenPhotoEntity.SOURCE_CLOUD) "云端下载" else "本机相册"}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                    Text(
                        "隐藏时间：${SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(item.hiddenAt))}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val btnPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp)
                        if (!isVideoItem) {
                        var showToolsMenu by remember { mutableStateOf(false) }
                        Box {
                            FilledTonalButton(
                                onClick = { showToolsMenu = true },
                                contentPadding = btnPadding,
                                modifier = Modifier.height(36.dp),
                            ) {
                                Text("工具", style = MaterialTheme.typography.labelLarge)
                            }
                            CompactPopupMenu(
                                expanded = showToolsMenu,
                                onDismissRequest = { showToolsMenu = false },
                                width = 188.dp,
                            ) {
                                CompactMenuItem(
                                    text = "设为壁纸",
                                    onClick = {
                                        showToolsMenu = false
                                        // 左上角已选混淆/解混淆时，用处理后的图片设为壁纸
                                        if (activeMode != null && transformedFile == null) {
                                            Toast.makeText(context, "${activeMode.label}处理中，请稍候", Toast.LENGTH_SHORT).show()
                                        } else {
                                            val f = transformedFile ?: originalFile
                                            if (f == null) {
                                                Toast.makeText(context, "原图加载中，请稍候", Toast.LENGTH_SHORT).show()
                                            } else {
                                                setFileAsWallpaper(context, f)
                                            }
                                        }
                                    },
                                )
                                val srReady = AppFeatures.hasSuperResolution
                                CompactMenuItem(
                                    text = if (srReady) "图片超分" else "图片超分（需安装插件）",
                                    enabled = srReady,
                                    onClick = {
                                        showToolsMenu = false
                                        openHiddenTool(
                                            kind = HiddenImageTool.UPSCALE,
                                            file = originalFile,
                                            displayName = item.displayName,
                                            categoryKey = item.category,
                                            mediaId = item.mediaId,
                                            knownSize = resolutionMap[item.hiddenPath],
                                            closeDetail = { detailPath = null },
                                        )
                                    },
                                )
                                val wmReady = AppFeatures.hasWatermarkRemoval
                                CompactMenuItem(
                                    text = if (wmReady) "去水印" else "去水印（需安装插件）",
                                    enabled = wmReady,
                                    onClick = {
                                        showToolsMenu = false
                                        openHiddenTool(
                                            kind = HiddenImageTool.WATERMARK,
                                            file = originalFile,
                                            displayName = item.displayName,
                                            categoryKey = item.category,
                                            mediaId = item.mediaId,
                                            knownSize = resolutionMap[item.hiddenPath],
                                            closeDetail = { detailPath = null },
                                        )
                                    },
                                )
                                CompactMenuItem(
                                    text = "压缩裁剪",
                                    onClick = {
                                        showToolsMenu = false
                                        openHiddenTool(
                                            kind = HiddenImageTool.CROP,
                                            file = originalFile,
                                            displayName = item.displayName,
                                            categoryKey = item.category,
                                            mediaId = item.mediaId,
                                            knownSize = resolutionMap[item.hiddenPath],
                                            closeDetail = { detailPath = null },
                                        )
                                    },
                                )
                            }
                        }
                        Spacer(Modifier.width(8.dp))
                        ShareMenuButton(
                            onClickOriginal = {
                                val f = originalFile
                                if (f == null) {
                                    Toast.makeText(context, "原图加载中，请稍候", Toast.LENGTH_SHORT).show()
                                } else {
                                    try {
                                        val uri = FileProvider.getUriForFile(
                                            context,
                                            context.packageName + ".fileprovider",
                                            f,
                                        )
                                        sharePhoto(context, uri.toString())
                                    } catch (e: Exception) {
                                        Toast.makeText(
                                            context,
                                            "无法分享：${e.message ?: "未知错误"}",
                                            Toast.LENGTH_SHORT,
                                        ).show()
                                    }
                                }
                            },
                            onClickObfuscated = {
                                val f = originalFile
                                if (f == null) {
                                    Toast.makeText(context, "原图加载中，请稍候", Toast.LENGTH_SHORT).show()
                                } else {
                                    scope.launch {
                                        Toast.makeText(context, "正在生成混淆图片…", Toast.LENGTH_SHORT).show()
                                        val ok = shareObfuscatedPhoto(context) { ImageObfuscator.decodeBitmap(f) }
                                        if (!ok) {
                                            Toast.makeText(context, "混淆失败，原图可能无法读取", Toast.LENGTH_LONG).show()
                                        }
                                    }
                                }
                            },
                        )
                        }
                        Spacer(Modifier.weight(1f))
                        TextButton(
                            onClick = {
                                val path = item.hiddenPath
                                askConfirm(HiddenConfirmAction.RESTORE, listOf(path))
                            },
                            enabled = !restoring,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                            modifier = Modifier.height(36.dp),
                        ) {
                            Text("恢复", style = MaterialTheme.typography.labelLarge)
                        }
                        TextButton(
                            onClick = {
                                val path = item.hiddenPath
                                askConfirm(HiddenConfirmAction.DELETE, listOf(path))
                            },
                            enabled = !restoring,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                            modifier = Modifier.height(36.dp),
                        ) {
                            Text("删除", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                    },
                )
            }
        }
        }
    }

    // ---------------- 云端照片详情 ----------------
    val cloudDetail = cloudDetailKey?.let { key ->
        cloudFiltered.firstOrNull { it.first.fileId == key }?.first
            ?: cloudInventory.files.firstOrNull { it.fileId == key }
    }
    if (cloudDetail != null) {
        val cloudPagerList = if (cloudFiltered.any { it.first.fileId == cloudDetail.fileId }) {
            cloudFiltered.map { it.first }
        } else {
            listOf(cloudDetail)
        }
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val initialPage = remember(cloudDetail.fileId) {
            cloudPagerList.indexOfFirst { it.fileId == cloudDetail.fileId }.coerceAtLeast(0)
        }
        val pagerState = rememberPagerState(initialPage = initialPage) { cloudPagerList.size }
        val pagerFling = PagerDefaults.flingBehavior(
            state = pagerState,
            pagerSnapDistance = PagerSnapDistance.atMost(1),
        )
        LaunchedEffect(pagerState, cloudPagerList.size) {
            snapshotFlow { pagerState.settledPage }.collect { page ->
                cloudPagerList.getOrNull(page)?.let { cloudDetailKey = it.fileId }
            }
        }
        val currentCloud = cloudPagerList.getOrNull(pagerState.currentPage)
        // 各页原图加载后解析出的分辨率，显示在左上角（与本地详情一致）
        val resolutionMap = remember { mutableStateMapOf<String, Pair<Int, Int>>() }
        // 混淆/解混淆菜单：对当前显示的原图做一次指定方向的变换，处理后可下载保存到相册
        val preview = rememberObfuscatePreviewState()
        fun selectCloudObfuscate(cf: CloudBackupManager.CloudFile, mode: ObfuscateMode) {
            val key = cf.fileId
            if (preview.isBusy(key) || preview.modeOf(key) == mode) return
            preview.setMode(key, mode)
            if (preview.hasCached(key, mode)) return
            preview.setBusy(key, true)
            fun fail() {
                preview.clearActiveIf(key, mode)
                preview.setBusy(key, false)
                Toast.makeText(context, "原图加载失败，无法${mode.label}", Toast.LENGTH_SHORT).show()
            }
            fun startTransform(f: File) {
                scope.launch {
                    val dir = File(context.cacheDir, "obfuscated").apply { mkdirs() }
                    val out = File(dir, "view_cloud_${key}_${mode.fileSuffix}.jpg")
                    val ok = preview.transformAndStore(key, mode, out) { ImageObfuscator.decodeBitmap(f) }
                    if (!ok) {
                        Toast.makeText(context, "${mode.label}失败，原图可能无法读取", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            val localMatch = localMatchOf(cf)
            if (localMatch != null) {
                vm.loadHiddenOriginal(localMatch) { res ->
                    val f = res.file
                    if (f == null) fail() else startTransform(f)
                }
            } else {
                vm.loadCloudOriginal(cf) { f ->
                    if (f == null) fail() else startTransform(f)
                }
            }
        }
        val currentResolution = currentCloud?.let { resolutionMap[it.fileId] }
        val currentCloudKey = currentCloud?.fileId
        val currentCloudMode = currentCloudKey?.let { preview.modeOf(it) }
        val currentCloudBusy = currentCloudKey != null && preview.isBusy(currentCloudKey)
        ModalBottomSheet(
            onDismissRequest = { cloudDetailKey = null },
            sheetState = sheetState,
            sheetMaxWidth = configuration.screenWidthDp.dp,
            dragHandle = {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .blockSheetSwipe()
                        .padding(top = 6.dp, bottom = 4.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .padding(start = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (currentCloud?.isVideo == true) {
                            Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) {
                                Text(
                                    "视频",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                )
                            }
                        } else {
                            ObfuscateMenuButton(
                                activeMode = currentCloudMode,
                                busy = currentCloudBusy,
                                enabled = currentCloud != null,
                                onSelect = { mode -> currentCloud?.let { selectCloudObfuscate(it, mode) } },
                                onShowOriginal = { currentCloudKey?.let { preview.showOriginal(it) } },
                            )
                        }
                        Text(
                            text = currentResolution?.let { (w, h) -> "$w × $h" } ?: "",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 2.dp),
                        )
                    }
                    if (cloudPagerList.size > 1) {
                        Text(
                            "${pagerState.currentPage + 1} / ${cloudPagerList.size}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .align(Alignment.CenterEnd)
                                .padding(end = 20.dp),
                        )
                    }
                }
            },
        ) {
            LandscapeStatusBarEffect(isLandscape)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(0.90f)
                    .blockSheetSwipe(),
            ) {
            HorizontalPager(
                state = pagerState,
                flingBehavior = pagerFling,
                modifier = Modifier.fillMaxSize(),
            ) { page ->
                val cf = cloudPagerList.getOrNull(page) ?: return@HorizontalPager
                val localMatch = localMatchOf(cf)
                val isVideo = cf.isVideo
                var originalFile by remember(cf.fileId, localMatch?.mediaId) { mutableStateOf<File?>(null) }
                var streamUrl by remember(cf.fileId) { mutableStateOf<String?>(null) }
                var streamFailed by remember(cf.fileId) { mutableStateOf(false) }
                var loadState by remember(cf.fileId, localMatch?.mediaId) { mutableStateOf(0) } // 0 加载中 1 成功 2 失败
                var retryTick by remember(cf.fileId) { mutableStateOf(0) }
                LaunchedEffect(cf.fileId, retryTick, localMatch?.mediaId, streamFailed) {
                    loadState = 0
                    // 本地已有下载副本时一律不走在线直链；只有云端独有的视频才取 CDN 地址
                    streamUrl = null
                    if (isVideo && localMatch == null) {
                        if (streamFailed) {
                            // 在线播放失败，降级为下载到本地临时文件再播放
                            vm.loadCloudOriginal(cf) { f ->
                                originalFile = f
                                loadState = if (f != null) 1 else 2
                            }
                        } else {
                            // 云端视频优先在线流式播放：只取直链，不下载整个文件
                            vm.getCloudVideoUrl(cf) { url ->
                                if (url != null) {
                                    streamUrl = url
                                    loadState = 1
                                } else {
                                    // 直链获取失败时降级为下载到本地临时文件再播放
                                    vm.loadCloudOriginal(cf) { f ->
                                        originalFile = f
                                        loadState = if (f != null) 1 else 2
                                    }
                                }
                            }
                        }
                    } else if (localMatch != null) {
                        // 本地隐私相册里已有这张：直接读本地原图，不再下载云端版本
                        vm.loadHiddenOriginal(localMatch) { res ->
                            originalFile = res.file
                            res.resolution?.let { resolutionMap[cf.fileId] = it }
                            loadState = if (res.file != null) 1 else 2
                        }
                    } else {
                        vm.loadCloudOriginal(cf) { f ->
                            originalFile = f
                            loadState = if (f != null) 1 else 2
                        }
                    }
                }
                LaunchedEffect(originalFile) {
                    if (isVideo) return@LaunchedEffect
                    val f = originalFile ?: return@LaunchedEffect
                    if (cf.fileId in resolutionMap) return@LaunchedEffect
                    val size = withContext(Dispatchers.IO) {
                        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        runCatching { BitmapFactory.decodeFile(f.absolutePath, opts) }
                        if (opts.outWidth > 0 && opts.outHeight > 0) opts.outWidth to opts.outHeight else null
                    }
                    if (size != null) resolutionMap[cf.fileId] = size
                }
                // 原图加载完成后异步检查：有 COM 标记或像素特征命中混淆图时，自动解混淆显示
                LaunchedEffect(originalFile) {
                    if (isVideo) return@LaunchedEffect
                    val f = originalFile ?: return@LaunchedEffect
                    if (preview.hasAutoChecked(cf.fileId)) return@LaunchedEffect
                    val marked = withContext(Dispatchers.IO) { ImageObfuscator.isObfuscatedFile(f) }
                    preview.markAutoChecked(cf.fileId)
                    if (marked && preview.modeOf(cf.fileId) == null) {
                        selectCloudObfuscate(cf, ObfuscateMode.DEOBFUSCATE)
                    }
                }
                val cat = PhotoCategory.entries.firstOrNull { it.label == cf.categoryLabel } ?: PhotoCategory.OTHER
                val localPreview = localMatch?.let { hiddenPreviewFile(context, it.mediaId) }?.takeIf { it.length() > 0 }
                val activeMode = preview.modeOf(cf.fileId)
                val transformedFile = preview.transformedFile(cf.fileId)
                DetailPageLayout(
                    isLandscape = isLandscape,
                    image = { imageModifier ->
                    Box(
                        modifier = imageModifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (isVideo) {
                            PrivateVideoPlayer(
                                file = originalFile,
                                url = streamUrl,
                                placeholder = localPreview,
                                loading = loadState == 0,
                                failed = loadState == 2,
                                onRetry = { retryTick++ },
                                modifier = Modifier.fillMaxSize(),
                                onPlaybackError = {
                                    if (streamUrl != null) streamFailed = true else retryTick++
                                },
                            )
                        } else if (transformedFile != null) {
                            AsyncImage(
                                model = ImageRequest.Builder(context)
                                    .data(transformedFile)
                                    .memoryCacheKey("cloud-transform-${cf.fileId}-${transformedFile.absolutePath}-${transformedFile.lastModified()}")
                                    .build(),
                                contentDescription = cf.name,
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else if (originalFile != null) {
                            AsyncImage(
                                model = ImageRequest.Builder(context)
                                    .data(originalFile)
                                    .memoryCacheKey("cloud-original-${cf.fileId}")
                                    .build(),
                                contentDescription = cf.name,
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            if (localPreview != null) {
                                AsyncImage(
                                    model = ImageRequest.Builder(context)
                                        .data(localPreview)
                                        .memoryCacheKey("hidden-${localMatch.mediaId}-${localPreview.lastModified()}")
                                        .build(),
                                    contentDescription = cf.name,
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            } else if (cf.thumbnailUrl.isNotBlank()) {
                                AsyncImage(
                                    model = ImageRequest.Builder(context)
                                        .data(cf.thumbnailUrl)
                                        .memoryCacheKey("cloud-thumb-${cf.fileId}")
                                        .diskCacheKey("cloud-thumb-${cf.fileId}")
                                        .build(),
                                    contentDescription = cf.name,
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                            if (loadState == 2) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    modifier = Modifier
                                        .align(Alignment.BottomCenter)
                                        .padding(16.dp),
                                ) {
                                    Text(
                                        "原图加载失败",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    TextButton(onClick = { retryTick++ }) { Text("重试") }
                                }
                            } else {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier
                                        .align(Alignment.BottomCenter)
                                        .padding(12.dp),
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                    Text(
                                        "正在加载原图…",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                        if (transformedFile != null && activeMode != null) {
                            SaveToGalleryButton(
                                file = transformedFile,
                                displayName = cf.name,
                                mode = activeMode,
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .padding(10.dp),
                            )
                        }
                    }
                    },
                    info = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CategoryBadge(cat, large = true)
                        Text(
                            cf.name,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "云端位置：我的云盘 / 藏图备份 / ${cf.categoryLabel} / ${cf.name}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        minLines = 2,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "大小：${formatCloudSize(cf.size)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(10.dp))
                    val downloaded = localMatch != null
                    var downloading by remember(cf.fileId) { mutableStateOf(false) }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val btnPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp)
                        if (!isVideo) {
                        var showToolsMenu by remember { mutableStateOf(false) }
                        val cloudToolMediaId = localMatch?.mediaId
                            ?: -(kotlin.math.abs(cf.fileId.hashCode().toLong()) + 1L)
                        Box {
                            FilledTonalButton(
                                onClick = { showToolsMenu = true },
                                contentPadding = btnPadding,
                                modifier = Modifier.height(36.dp),
                            ) {
                                Text("工具", style = MaterialTheme.typography.labelLarge)
                            }
                            CompactPopupMenu(
                                expanded = showToolsMenu,
                                onDismissRequest = { showToolsMenu = false },
                                width = 188.dp,
                            ) {
                                CompactMenuItem(
                                    text = "设为壁纸",
                                    onClick = {
                                        showToolsMenu = false
                                        // 左上角已选混淆/解混淆时，用处理后的图片设为壁纸
                                        if (activeMode != null && transformedFile == null) {
                                            Toast.makeText(context, "${activeMode.label}处理中，请稍候", Toast.LENGTH_SHORT).show()
                                        } else {
                                            val f = transformedFile ?: originalFile
                                            if (f == null) {
                                                Toast.makeText(context, "原图加载中，请稍候", Toast.LENGTH_SHORT).show()
                                            } else {
                                                setFileAsWallpaper(context, f)
                                            }
                                        }
                                    },
                                )
                                val srReady = AppFeatures.hasSuperResolution
                                CompactMenuItem(
                                    text = if (srReady) "图片超分" else "图片超分（需安装插件）",
                                    enabled = srReady,
                                    onClick = {
                                        showToolsMenu = false
                                        openHiddenTool(
                                            kind = HiddenImageTool.UPSCALE,
                                            file = originalFile,
                                            displayName = cf.name,
                                            categoryKey = cat.key,
                                            mediaId = cloudToolMediaId,
                                            knownSize = resolutionMap[cf.fileId],
                                            closeDetail = { cloudDetailKey = null },
                                        )
                                    },
                                )
                                val wmReady = AppFeatures.hasWatermarkRemoval
                                CompactMenuItem(
                                    text = if (wmReady) "去水印" else "去水印（需安装插件）",
                                    enabled = wmReady,
                                    onClick = {
                                        showToolsMenu = false
                                        openHiddenTool(
                                            kind = HiddenImageTool.WATERMARK,
                                            file = originalFile,
                                            displayName = cf.name,
                                            categoryKey = cat.key,
                                            mediaId = cloudToolMediaId,
                                            knownSize = resolutionMap[cf.fileId],
                                            closeDetail = { cloudDetailKey = null },
                                        )
                                    },
                                )
                                CompactMenuItem(
                                    text = "压缩裁剪",
                                    onClick = {
                                        showToolsMenu = false
                                        openHiddenTool(
                                            kind = HiddenImageTool.CROP,
                                            file = originalFile,
                                            displayName = cf.name,
                                            categoryKey = cat.key,
                                            mediaId = cloudToolMediaId,
                                            knownSize = resolutionMap[cf.fileId],
                                            closeDetail = { cloudDetailKey = null },
                                        )
                                    },
                                )
                            }
                        }
                        Spacer(Modifier.width(8.dp))
                        ShareMenuButton(
                            onClickOriginal = {
                                val f = originalFile
                                if (f == null) {
                                    Toast.makeText(context, "原图加载中，请稍候", Toast.LENGTH_SHORT).show()
                                } else {
                                    try {
                                        val uri = FileProvider.getUriForFile(
                                            context,
                                            context.packageName + ".fileprovider",
                                            f,
                                        )
                                        sharePhoto(context, uri.toString())
                                    } catch (e: Exception) {
                                        Toast.makeText(
                                            context,
                                            "无法分享：${e.message ?: "未知错误"}",
                                            Toast.LENGTH_SHORT,
                                        ).show()
                                    }
                                }
                            },
                            onClickObfuscated = {
                                val f = originalFile
                                if (f == null) {
                                    Toast.makeText(context, "原图加载中，请稍候", Toast.LENGTH_SHORT).show()
                                } else {
                                    scope.launch {
                                        Toast.makeText(context, "正在生成混淆图片…", Toast.LENGTH_SHORT).show()
                                        val ok = shareObfuscatedPhoto(context) { ImageObfuscator.decodeBitmap(f) }
                                        if (!ok) {
                                            Toast.makeText(context, "混淆失败，原图可能无法读取", Toast.LENGTH_LONG).show()
                                        }
                                    }
                                }
                            },
                        )
                        }
                        Spacer(Modifier.weight(1f))
                        TextButton(
                            onClick = {
                                downloading = true
                                vm.downloadCloudPhoto(cf) { _, msg ->
                                    downloading = false
                                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                                }
                            },
                            enabled = !downloaded && !downloading,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                            modifier = Modifier.height(36.dp),
                        ) {
                            Text(
                                when {
                                    downloaded -> "已下载"
                                    downloading -> "下载中…"
                                    else -> "下载"
                                },
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                        TextButton(
                            onClick = { cloudDeleteTarget = cf },
                            enabled = !cloudDeleting,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                            modifier = Modifier.height(36.dp),
                        ) {
                            Text("删除", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                    },
                )
            }
            }
        }
    }

    // 图片工具全屏界面（超分 / 去水印 / 压缩裁剪）：作为最后一个子项铺满全屏，返回后回到隐私相册列表
    toolLaunch?.let { launch ->
        val closeTool: () -> Unit = { toolLaunch = null }
        when (launch.kind) {
            HiddenImageTool.UPSCALE -> UpscaleScreen(
                photo = launch.photo,
                vm = vm,
                onClose = closeTool,
                privacyTarget = launch.privacyTarget,
            )
            HiddenImageTool.WATERMARK -> WatermarkScreen(
                photo = launch.photo,
                vm = vm,
                onClose = closeTool,
                privacyTarget = launch.privacyTarget,
            )
            HiddenImageTool.CROP -> CropCompressScreen(
                photo = launch.photo,
                vm = vm,
                onClose = closeTool,
                privacyTarget = launch.privacyTarget,
            )
        }
    }
}

/** 详情弹窗横屏：左侧图片、右侧信息与操作栏（可上下滚动），与首页详情保持一致的体验 */
/** 隐私相册视频播放器：支持本地隐藏文件或云端在线直链（HTTP 流式播放，失败由调用方降级为本地文件） */
@Composable
private fun PrivateVideoPlayer(
    file: File?,
    url: String?,
    placeholder: File?,
    loading: Boolean,
    failed: Boolean,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    onPlaybackError: () -> Unit = {},
) {
    // 本地文件优先（已下载到隐私相册的视频直接播本地，不走 CDN）
    val input = when {
        file != null -> VideoInput.Local(file)
        url != null -> VideoInput.Remote(url, mapOf("User-Agent" to Cloud139Client.DESKTOP_UA))
        else -> null
    }
    UnifiedVideoPlayer(
        input = input,
        modifier = modifier,
        placeholder = placeholder,
        loading = loading,
        failed = failed || (!loading && input == null),
        onRetry = onRetry,
        onPlaybackError = onPlaybackError,
    )
}

@Composable
private fun DetailPageLayout(
    isLandscape: Boolean,
    image: @Composable (Modifier) -> Unit,
    info: @Composable () -> Unit,
) {
    if (isLandscape) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp)
                .padding(bottom = 10.dp),
        ) {
            image(
                Modifier
                    .weight(1.15f)
                    .fillMaxHeight()
                    .padding(bottom = 6.dp),
            )
            Spacer(Modifier.width(16.dp))
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState()),
            ) {
                info()
                Spacer(Modifier.height(4.dp))
            }
        }
    } else {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp)
                .padding(bottom = 20.dp),
        ) {
            image(
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(bottom = 8.dp),
            )
            Spacer(Modifier.height(6.dp))
            info()
        }
    }
}

/** 详情弹窗横屏时隐藏状态栏、竖屏恢复显示（弹窗在独立 Dialog 窗口里，主界面设置管不到） */
@Composable
private fun LandscapeStatusBarEffect(isLandscape: Boolean) {
    val dialogView = LocalView.current
    DisposableEffect(isLandscape) {
        val dialogWindow = (dialogView.parent as? DialogWindowProvider)?.window
        if (dialogWindow != null) {
            val controller = WindowCompat.getInsetsController(dialogWindow, dialogView)
            val apply = {
                if (isLandscape) {
                    @Suppress("DEPRECATION")
                    dialogWindow.addFlags(android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN)
                    controller.systemBarsBehavior =
                        WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    controller.hide(WindowInsetsCompat.Type.statusBars())
                } else {
                    @Suppress("DEPRECATION")
                    dialogWindow.clearFlags(android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN)
                    controller.show(WindowInsetsCompat.Type.statusBars())
                }
            }
            apply()
            // 窗口刚创建时可能还没获得焦点，稍后再应用一次
            dialogView.post { runCatching { apply() } }
        }
        onDispose { }
    }
}

/** 多选底栏左侧的「移动分组」菜单按钮：点击列出全部分类，选中后触发移动 */
@Composable
private fun MoveGroupMenuButton(
    enabled: Boolean = true,
    onMoveCategory: (PhotoCategory) -> Unit,
) {
    var groupMenuExpanded by remember { mutableStateOf(false) }
    Box {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .clickable(enabled = enabled) { groupMenuExpanded = true }
                .padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "移动分组",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Icon(
                Icons.Filled.ArrowDropDown,
                contentDescription = "选择分组",
                tint = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
        CompactPopupMenu(
            expanded = groupMenuExpanded,
            onDismissRequest = { groupMenuExpanded = false },
        ) {
            // 视频是独立分组，不允许把图片移进「视频」，视频本身也不参与移动分组
            PhotoCategory.entries.filter { it != PhotoCategory.VIDEO }.forEach { category ->
                CompactMenuItem(
                    text = category.label,
                    dotColor = category.badgeColor,
                    onClick = {
                        groupMenuExpanded = false
                        onMoveCategory(category)
                    },
                )
            }
        }
    }
}

@Composable
private fun PrivateSelectionBar(
    count: Int,
    totalInView: Int,
    onSelectAll: () -> Unit,
    moveEnabled: Boolean,
    onMoveCategory: (PhotoCategory) -> Unit,
    onRestore: () -> Unit,
    onDelete: () -> Unit,
) {
    // 选区包含视频时直接隐藏「移动分组」按钮
    val moveAction: (@Composable () -> Unit)? = if (moveEnabled) {
        { MoveGroupMenuButton(onMoveCategory = onMoveCategory) }
    } else {
        null
    }
    SelectionBarShell(
        count = count,
        totalInView = totalInView,
        onSelectAll = onSelectAll,
        onInvert = null,
        leadingAction = moveAction,
    ) {
        val compact = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
        TextButton(onClick = onRestore, contentPadding = compact) {
            Text("恢复", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
        }
        TextButton(onClick = onDelete, contentPadding = compact) {
            Text("删除", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.SemiBold)
        }
    }
}

/** 隐藏照片的预览图（App 私有目录；隐藏后原文件按路径读不到，展示用这份预览） */
private fun hiddenPreviewFile(context: Context, mediaId: Long): File =
    File(File(context.filesDir, "hidden_previews"), "$mediaId.jpg")

@Composable
private fun CloudSelectionBar(
    count: Int,
    totalInView: Int,
    moveEnabled: Boolean,
    showMoveAction: Boolean,
    downloadEnabled: Boolean,
    deleteEnabled: Boolean,
    onSelectAll: () -> Unit,
    onMoveCategory: (PhotoCategory) -> Unit,
    onDownload: () -> Unit,
    onDelete: () -> Unit,
) {
    // 选区包含视频时直接隐藏「移动分组」按钮
    val moveAction: (@Composable () -> Unit)? = if (showMoveAction) {
        { MoveGroupMenuButton(enabled = moveEnabled, onMoveCategory = onMoveCategory) }
    } else {
        null
    }
    SelectionBarShell(
        count = count,
        totalInView = totalInView,
        onSelectAll = onSelectAll,
        onInvert = null,
        leadingAction = moveAction,
    ) {
        val compact = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
        TextButton(
            onClick = onDownload,
            enabled = downloadEnabled,
            contentPadding = compact,
            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.primary),
        ) {
            Text("下载", fontWeight = FontWeight.SemiBold)
        }
        TextButton(
            onClick = onDelete,
            enabled = deleteEnabled,
            contentPadding = compact,
            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
        ) {
            Text("删除", fontWeight = FontWeight.SemiBold)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PrivateCell(
    item: HiddenPhotoEntity,
    previewFile: File,
    previewTick: Int,
    cloudBackedUp: Boolean,
    selected: Boolean,
    selectionMode: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val context = LocalContext.current
    val interaction = remember { MutableInteractionSource() }
    // 预览图可能在后台补生成：文件出现后改变 cache key 让 Coil 重新加载；
    // 还未生成时保持同一个 key，不反复重试。
    val previewKey = remember(previewFile, previewTick) {
        if (previewFile.exists() && previewFile.length() > 0) {
            "hidden-${item.mediaId}-${previewFile.length()}-${previewFile.lastModified()}"
        } else {
            "hidden-${item.mediaId}-missing"
        }
    }
    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .combinedClickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
                onLongClick = onLongClick,
            ),
    ) {
        AsyncImage(
            model = ImageRequest.Builder(context).data(previewFile).memoryCacheKey(previewKey).crossfade(false).build(),
            contentDescription = item.displayName,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        if (item.photoCategory == PhotoCategory.VIDEO) {
            VideoPlayBadge(modifier = Modifier.align(Alignment.Center))
        } else if (item.obfuscated) {
            ObfuscatedBadge(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(4.dp),
            )
        }
        if (cloudBackedUp) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(6.dp)
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.32f)),
                contentAlignment = Alignment.Center,
            ) {
                CloudMarkIcon(modifier = Modifier.size(14.dp))
            }
        }
        if (selectionMode) {
            if (selected) {
                Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = 0.22f)))
                Box(Modifier.matchParentSize().border(3.dp, MaterialTheme.colorScheme.primary))
            }
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(if (selected) MaterialTheme.colorScheme.primary else Color.Black.copy(alpha = 0.30f))
                    .border(1.5.dp, Color.White, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                if (selected) {
                    Icon(Icons.Filled.Check, contentDescription = "已选中", tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(16.dp))
                }
            }
        }
    }
}

@Composable
private fun FilterSectionHeader(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 18.dp, end = 18.dp, top = 8.dp, bottom = 2.dp),
    )
}

@Composable
private fun FilterOptionItem(
    label: String,
    description: String,
    selected: Boolean,
    count: Int,
    onClick: () -> Unit,
) {
    DropdownMenuItem(
        leadingIcon = {
            Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
                if (selected) {
                    Icon(
                        Icons.Filled.Check,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        },
        text = {
            Column {
                Text(
                    label,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        trailingIcon = {
            Surface(
                shape = RoundedCornerShape(50),
                color = if (selected) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHighest
                },
            ) {
                Text(
                    "$count",
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 1.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (selected) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
        },
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 4.dp),
        onClick = onClick,
    )
}

@Composable
private fun CloudMessage(
    text: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 32.dp),
            )
            if (actionLabel != null && onAction != null) {
                Spacer(Modifier.height(6.dp))
                TextButton(onClick = onAction) { Text(actionLabel) }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CloudCell(
    cf: CloudBackupManager.CloudFile,
    category: PhotoCategory,
    localPreviewFile: File?,
    selected: Boolean,
    selectionMode: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val context = LocalContext.current
    val interaction = remember { MutableInteractionSource() }
    val downloaded = localPreviewFile != null
    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .combinedClickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
                onLongClick = onLongClick,
            ),
    ) {
        // 占位图标始终垫在底层，图片加载完成后直接盖住它：
        // 不用 SubcomposeAsyncImage 的 loading 插槽，少一层子组合，磁盘缓存命中时也不会先闪一下占位再淡入
        CloudCellPlaceholder()
        if (localPreviewFile != null && localPreviewFile.length() > 0) {
            // 本地隐私相册里已有这张：直接显示本地预览图，不请求云端缩略图
            AsyncImage(
                model = ImageRequest.Builder(context)
                    .data(localPreviewFile)
                    .memoryCacheKey("hidden-${cf.fileId}-${localPreviewFile.lastModified()}")
                    .build(),
                contentDescription = cf.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else if (cf.thumbnailUrl.isNotBlank()) {
            AsyncImage(
                model = ImageRequest.Builder(context)
                    .data(cf.thumbnailUrl)
                    // 缩略图直链是临时签名、刷新后会变；按 fileId 固定缓存 key，链接刷新后仍能命中缓存
                    .memoryCacheKey("cloud-thumb-${cf.fileId}")
                    .diskCacheKey("cloud-thumb-${cf.fileId}")
                    .build(),
                contentDescription = cf.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        CategoryBadge(category, modifier = Modifier.align(Alignment.TopStart).padding(4.dp))
        if (cf.isVideo) {
            VideoPlayBadge(modifier = Modifier.align(Alignment.Center))
        }
        if (downloaded) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(6.dp)
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.32f)),
                contentAlignment = Alignment.Center,
            ) {
                CloudMarkIcon(modifier = Modifier.size(14.dp))
            }
        }
        if (selectionMode) {
            if (selected) {
                Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = 0.22f)))
                Box(Modifier.matchParentSize().border(3.dp, MaterialTheme.colorScheme.primary))
            }
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(if (selected) MaterialTheme.colorScheme.primary else Color.Black.copy(alpha = 0.30f))
                    .border(1.5.dp, Color.White, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                if (selected) {
                    Icon(
                        Icons.Filled.Check,
                        contentDescription = "已选中",
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
}

/** 云备份面板的上传/下载箭头图标（线性样式，与项目其它自定义图标一致） */
@Composable
private fun CloudTransferArrowIcon(
    up: Boolean,
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
) {
    Canvas(modifier.size(24.dp)) {
        val s = size.width / 24f
        val stroke = 2.2f * s
        val style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val path = Path()
        if (up) {
            path.moveTo(12f * s, 19.5f * s)
            path.lineTo(12f * s, 4.5f * s)
            path.moveTo(5f * s, 11.5f * s)
            path.lineTo(12f * s, 4.5f * s)
            path.lineTo(19f * s, 11.5f * s)
        } else {
            path.moveTo(12f * s, 4f * s)
            path.lineTo(12f * s, 19f * s)
            path.moveTo(5f * s, 12.5f * s)
            path.lineTo(12f * s, 19.5f * s)
            path.lineTo(19f * s, 12.5f * s)
        }
        drawPath(path, tint, style = style)
    }
}

@Composable
private fun CloudCellPlaceholder() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        CloudBackupIcon(
            modifier = Modifier.size(28.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
            cutoutColor = MaterialTheme.colorScheme.surfaceVariant,
        )
    }
}

private fun formatCloudSize(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / 1024f / 1024f)
    bytes >= 1024L -> String.format(Locale.US, "%.0f KB", bytes / 1024f)
    else -> "$bytes B"
}
