package com.cangtu.app.ui

import android.app.Activity
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridItemInfo
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.request.ImageRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.cangtu.app.AppFeatures
import com.cangtu.app.engine.PluginKind
import com.cangtu.app.engine.PluginState
import com.cangtu.app.analysis.AnalysisProgress
import com.cangtu.app.data.ChatImageSource
import com.cangtu.app.data.PhotoCategory
import com.cangtu.app.data.PhotoEntity
import com.cangtu.app.data.PhotoGroup
import com.cangtu.app.data.RootHelper
import java.util.Locale
import kotlin.math.roundToInt

/** 首页照片排序方式；默认按修改时间倒序，与数据库查询顺序一致。
 *  声明顺序即菜单里的排列顺序：一长一短交替（修改时间/文件名、拍摄时间/大小），每行宽度更均衡 */
private enum class AlbumSort(val label: String, val defaultDescending: Boolean) {
    MODIFIED("修改时间", true),
    FILE_NAME("文件名", false),
    TAKEN("拍摄时间", true),
    FILE_SIZE("文件大小", true),
}

/** 「相册瘦身」的回收方式：移入系统回收站 / 移入隐私相册 */
private enum class CleanupMode { TRASH, PRIVATE_ALBUM }

/** 首页网格里的一项：普通照片或手动成套后的文件夹 */
private sealed interface AlbumGridEntry {
    val key: Any
    val mediaIds: List<Long>

    data class Single(val photo: PhotoEntity) : AlbumGridEntry {
        override val key: Any = photo.mediaId
        override val mediaIds: List<Long> = listOf(photo.mediaId)
    }

    data class Folder(val group: PhotoGroup, val cover: PhotoEntity) : AlbumGridEntry {
        override val key: Any = "group:${group.id}"
        override val mediaIds: List<Long> = group.memberIds
    }
}

/** 相册瘦身弹窗的连续阶段：检索/比对 -> 选择方式 -> 确认 -> 执行 -> 结果提示 */
private enum class CleanupStage { HIDDEN, SELECT, SCANNING, CONFIRM, EXECUTING, MESSAGE }

// 首页标签页下标：0 = 全部，1.. = 图片分类，最后 = 视频（追加在分类末尾）
private val IMAGE_CATEGORIES = PhotoCategory.entries.filter { it != PhotoCategory.VIDEO }
private const val TAB_ALL = 0
private val TAB_VIDEO = IMAGE_CATEGORIES.size + 1

// 首页排序方式上次选择（排序字段 + 方向分开存，与隐私相册互不影响）
private const val KEY_ALBUM_SORT = "album_sort"
private const val KEY_ALBUM_SORT_DESC = "album_sort_desc"
/** 是否已经单独弹过一次「读取拍摄地点」权限申请（老用户升级后补申请，不重复打扰） */
private const val KEY_ASKED_MEDIA_LOCATION = "asked_media_location"
/** 上次停留页面是否为隐私相册（进程被杀后重新打开仍回到隐私相册，不暴露首页） */
private const val KEY_PRIVATE_ALBUM_OPEN = "private_album_open"

private fun sortAlbumPhotos(items: List<PhotoEntity>, sort: AlbumSort, descending: Boolean): List<PhotoEntity> {
    if (sort == AlbumSort.MODIFIED && descending) return items // 与数据库默认查询顺序一致，无需重排
    val primary = when (sort) {
        AlbumSort.MODIFIED -> compareBy<PhotoEntity> { it.dateModified }
        AlbumSort.TAKEN -> compareBy<PhotoEntity> { it.dateTaken }
        AlbumSort.FILE_NAME -> compareBy<PhotoEntity> { it.displayName.lowercase(Locale.getDefault()) }
        AlbumSort.FILE_SIZE -> compareBy<PhotoEntity> { it.size }
    }
    val directed = if (descending) primary.reversed() else primary
    return items.sortedWith(directed.thenBy { it.mediaId })
}

/** 「相册瘦身」时展示待清理照片的总大小 */
private fun formatCleanupSize(bytes: Long): String = when {
    bytes >= 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2f GB", bytes / 1024f / 1024f / 1024f)
    bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / 1024f / 1024f)
    bytes >= 1024L -> String.format(Locale.US, "%.0f KB", bytes / 1024f)
    else -> "$bytes B"
}

/** 按标签页下标筛选并排序首页内容：0=全部，1..=对应 PhotoCategory.entries，末尾=视频 */
private fun filterAlbumPhotos(
    photos: List<PhotoEntity>,
    tab: Int,
    categoryOf: Map<Long, PhotoCategory>,
    sort: AlbumSort,
    descending: Boolean,
): List<PhotoEntity> {
    val base = when (tab) {
        TAB_ALL -> photos
        TAB_VIDEO -> photos.filter { it.isVideo }
        else -> {
            // 视频不参与图片分类，只在「全部」和「视频」页展示
            val target = IMAGE_CATEGORIES.getOrNull(tab - 1) ?: return emptyList()
            photos.filter { !it.isVideo && categoryOf[it.mediaId] == target }
        }
    }
    return sortAlbumPhotos(base, sort, descending)
}

/** 按标签页下标裁剪图集：全部保留整套，视频页没有图集，分类页只保留属于该分组的成员并重算数量与封面 */
private fun scopeGroupsForTab(
    photoGroups: List<PhotoGroup>,
    tab: Int,
    categoryOf: Map<Long, PhotoCategory>,
    filtered: List<PhotoEntity>,
): List<PhotoGroup> {
    if (tab == TAB_ALL) return photoGroups
    if (tab == TAB_VIDEO) return emptyList()
    val target = IMAGE_CATEGORIES.getOrNull(tab - 1) ?: return emptyList()
    return photoGroups.mapNotNull { group ->
        val scopedIds = group.memberIds.filterTo(HashSet()) { categoryOf[it] == target }
        if (scopedIds.isEmpty()) {
            null
        } else {
            val scopedMembers = group.memberIds.filter { it in scopedIds }
            val cover = if (group.coverMediaId in scopedIds) {
                group.coverMediaId
            } else {
                filtered.firstOrNull { it.mediaId in scopedIds }?.mediaId ?: scopedMembers.first()
            }
            PhotoGroup(group.id, group.name, scopedMembers, cover, group.createdAt)
        }
    }
}

/** 把当前分组的照片与图集整理成首页网格条目：图集文件夹排前，散图按当前排序排后 */
private fun buildAlbumGridEntries(
    filtered: List<PhotoEntity>,
    visibleGroups: List<PhotoGroup>,
    photoById: Map<Long, PhotoEntity>,
    groupDisplayEnabled: Boolean,
): List<AlbumGridEntry> {
    if (!groupDisplayEnabled) return filtered.map { AlbumGridEntry.Single(it) }
    val groupOfPhoto = HashMap<Long, PhotoGroup>()
    for (group in visibleGroups) for (id in group.memberIds) groupOfPhoto[id] = group
    val emitted = HashSet<Long>()
    val folders = ArrayList<AlbumGridEntry.Folder>(visibleGroups.size)
    val singles = ArrayList<AlbumGridEntry.Single>(filtered.size)
    // 第一遍按当前排序收集：图集文件夹统一排在最前面（相对顺序也跟随当前排序），其余散图保持原顺序在后面
    for (photo in filtered) {
        val group = groupOfPhoto[photo.mediaId]
        if (group == null) {
            singles.add(AlbumGridEntry.Single(photo))
        } else if (emitted.add(group.id)) {
            val cover = photoById[group.coverMediaId] ?: photo
            folders.add(AlbumGridEntry.Folder(group, cover))
        }
    }
    return buildList<AlbumGridEntry>(folders.size + singles.size) {
        addAll(folders)
        addAll(singles)
    }
}

/** Set<Long> 的 rememberSaveable 保存器 */
private val SelectedIdsSaver = listSaver<Set<Long>, Long>(
    // 大选区别塞进 saved instance state，避免切后台保存状态时 TransactionTooLargeException
    save = { if (it.size <= 500) it.toList() else emptyList() },
    restore = { it.toSet() },
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlbumScreen(vm: AlbumViewModel) {
    // 首页当前分组：提前放在子页面分支之前，进入隐私相册/回收站/聊天图片再返回后仍保留原分组
    var selectedTab by rememberSaveable { mutableStateOf(0) }
    // 分类分页：横向滑动切换分组时内容跟手连续滑动
    val pagerState = rememberPagerState(
        initialPage = selectedTab,
        pageCount = { IMAGE_CATEGORIES.size + 2 },
    )
    // 每个分组各自记住网格滚动位置，进图集详情再返回或滑回原分组时保持原来的浏览位置
    val pageGridStates = List(IMAGE_CATEGORIES.size + 2) { rememberLazyGridState() }
    var openedGroupId by rememberSaveable { mutableStateOf<Long?>(null) }
    // 详情关闭后仍保留最近打开的图集 id，等退场动画结束后再真正卸载内容
    var displayedGroupId by rememberSaveable { mutableStateOf<Long?>(null) }
    // 相似图片页的源照片 id；非空时在首页/图集详情之上显示全屏相似图片蒙层
    var similarSourceId by rememberSaveable { mutableStateOf<Long?>(null) }
    // 被点击文件夹卡片在屏幕上的位置，用来做「从文件夹展开 / 收回文件夹」动画
    var detailOrigin by remember { mutableStateOf(Rect.Zero) }
    // 隐私相册 / 回收站页面
    val context = LocalContext.current
    val launchPrefs = remember { context.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE) }
    var showPrivateAlbum by rememberSaveable {
        mutableStateOf(launchPrefs.getBoolean(KEY_PRIVATE_ALBUM_OPEN, false))
    }
    if (showPrivateAlbum) {
        PrivateAlbumScreen(
            vm = vm,
            onBack = {
                showPrivateAlbum = false
                launchPrefs.edit().putBoolean(KEY_PRIVATE_ALBUM_OPEN, false).apply()
                // 回到主界面时增量扫描：恢复出来的照片重新入库
                vm.startAnalysis()
            },
        )
        return
    }
    var showRecycleBin by rememberSaveable { mutableStateOf(false) }
    if (showRecycleBin && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        RecycleBinScreen(
            vm = vm,
            onBack = {
                showRecycleBin = false
                // 回到主界面时做一次增量扫描：从回收站恢复的照片会重新分析入库
                vm.startAnalysis()
            },
        )
        return
    }
    // QQ 聊天图片查看页（需要 root）
    var showQqChat by rememberSaveable { mutableStateOf(false) }
    if (showQqChat) {
        QqChatImagesScreen(source = ChatImageSource.QQ, vm = vm, onBack = { showQqChat = false })
        return
    }
    // 微信聊天图片查看页（需要 root）
    var showWechatChat by rememberSaveable { mutableStateOf(false) }
    if (showWechatChat) {
        QqChatImagesScreen(source = ChatImageSource.WECHAT, vm = vm, onBack = { showWechatChat = false })
        return
    }
    // 微信公众号文章图片查看页（需要 root，解析微信 WebView 缓存）
    var showWechatMp by rememberSaveable { mutableStateOf(false) }
    if (showWechatMp) {
        QqChatImagesScreen(source = ChatImageSource.WECHAT_MP, vm = vm, onBack = { showWechatMp = false })
        return
    }
    // Telegram 聊天图片查看页（需要 root，读取 Telegram 缓存目录）
    var showTelegramChat by rememberSaveable { mutableStateOf(false) }
    if (showTelegramChat) {
        QqChatImagesScreen(source = ChatImageSource.TELEGRAM, vm = vm, onBack = { showTelegramChat = false })
        return
    }

    val uriHandler = LocalUriHandler.current
    val photos by vm.photos.collectAsStateWithLifecycle()
    val progress by vm.progress.collectAsStateWithLifecycle()
    val opProgress by vm.opProgress.collectAsStateWithLifecycle()
    val cloudAuth by vm.cloudAuth.collectAsStateWithLifecycle()
    val photoGroups by vm.photoGroups.collectAsStateWithLifecycle()
    val pluginStates by vm.pluginStates.collectAsStateWithLifecycle()

    var hasFull by remember { mutableStateOf(PermissionUtil.hasFullAccess(context)) }
    var hasPartial by remember { mutableStateOf(PermissionUtil.hasPartialAccess(context)) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        hasFull = PermissionUtil.hasFullAccess(context)
        hasPartial = PermissionUtil.hasPartialAccess(context)
        // 单独申请「读取拍摄地点」时相册读写权限没变化，回调里主动触发一次扫描以补齐经纬度
        if (hasFull || hasPartial) vm.startAnalysis()
    }
    val permissions = remember { PermissionUtil.requiredPermissions() }

    // 首次进入自动申请权限
    LaunchedEffect(Unit) {
        if (!PermissionUtil.hasFullAccess(context) && !PermissionUtil.hasPartialAccess(context)) {
            context.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_ASKED_MEDIA_LOCATION, true).apply()
            launcher.launch(permissions)
        }
    }
    // 拿到权限后自动开始（增量）分析
    LaunchedEffect(hasFull, hasPartial) {
        if (hasFull || hasPartial) {
            vm.startAnalysis()
            // 老版本升级用户已有相册权限但还没有 ACCESS_MEDIA_LOCATION：单独补申请一次（用于相似图片按拍摄地点匹配）
            if (!PermissionUtil.hasMediaLocationAccess(context)) {
                val sp = context.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE)
                if (!sp.getBoolean(KEY_ASKED_MEDIA_LOCATION, false)) {
                    sp.edit().putBoolean(KEY_ASKED_MEDIA_LOCATION, true).apply()
                    launcher.launch(arrayOf(android.Manifest.permission.ACCESS_MEDIA_LOCATION))
                }
            }
        }
    }
    // 识别引擎插件刚安装完成：重新分析全部照片，把之前的轻量扫描结果补成带模型识别的结果
    LaunchedEffect(Unit) {
        vm.pluginInstallEvents.collect { kind ->
            if (kind == PluginKind.ENGINE &&
                (PermissionUtil.hasFullAccess(context) || PermissionUtil.hasPartialAccess(context))
            ) {
                vm.startAnalysis(force = true)
            }
        }
    }
    // 插件导入/安装失败等一次性提示
    LaunchedEffect(Unit) {
        vm.pluginNotices.collect { msg ->
            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
        }
    }
    // 从系统设置/其他页面回来时刷新权限并检查新照片
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        hasFull = PermissionUtil.hasFullAccess(context)
        hasPartial = PermissionUtil.hasPartialAccess(context)
        if (hasFull || hasPartial) vm.startAnalysis()
    }

    // 设置项"精准匹配"与首页排序方式都持久化保存在同一份 SharedPreferences 里
    val prefs = remember { context.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE) }
    var albumSortName by rememberSaveable {
        mutableStateOf(prefs.getString(KEY_ALBUM_SORT, AlbumSort.MODIFIED.name) ?: AlbumSort.MODIFIED.name)
    }
    val albumSort = AlbumSort.entries.firstOrNull { it.name == albumSortName } ?: AlbumSort.MODIFIED
    var albumSortDescending by rememberSaveable {
        mutableStateOf(prefs.getBoolean(KEY_ALBUM_SORT_DESC, AlbumSort.MODIFIED.defaultDescending))
    }
    fun updateAlbumSort(name: String, descending: Boolean) {
        albumSortName = name
        albumSortDescending = descending
        prefs.edit()
            .putString(KEY_ALBUM_SORT, name)
            .putBoolean(KEY_ALBUM_SORT_DESC, descending)
            .apply()
    }
    // 顶栏「图集」开关：开启时把手动图集折叠成文件夹卡片；关闭时全部平铺（状态持久化）
    var groupDisplayEnabled by remember {
        mutableStateOf(prefs.getBoolean("group_display_enabled", true))
    }
    fun updateGroupDisplay(enabled: Boolean) {
        groupDisplayEnabled = enabled
        prefs.edit().putBoolean("group_display_enabled", enabled).apply()
    }
    val scope = rememberCoroutineScope()
    var selectedId by rememberSaveable { mutableStateOf<Long?>(null) }
    // 多选「分类 → 并入图集」：选择已有图集弹窗
    var showMoveToGroupDialog by remember { mutableStateOf(false) }
    var moveTargetGroupId by remember { mutableStateOf<Long?>(null) }
    // 打开详情时冻结的浏览序列（当前筛选结果的 id 顺序），用于详情弹窗左右横滑切换上一张/下一张
    var detailIds by remember { mutableStateOf<List<Long>>(emptyList()) }
    var showRescanDialog by remember { mutableStateOf(false) }
    var showPluginsDialog by remember { mutableStateOf(false) }
    // 当前正在超分的图片
    var upscaleTarget by remember { mutableStateOf<PhotoEntity?>(null) }
    // 当前正在去水印的图片
    var watermarkTarget by remember { mutableStateOf<PhotoEntity?>(null) }
    // 当前正在压缩裁剪的图片
    var cropCompressTarget by remember { mutableStateOf<PhotoEntity?>(null) }
    // 从本地文件导入插件包（自动识别是运行时 / 识别引擎 / 超分插件）
    val pluginImportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.installPluginFromUri(uri)
    }
    // 「相册瘦身」全流程共用一个弹窗，随阶段切换内容：检索比对 -> 选择方式 -> 确认 -> 执行 -> 结果提示
    var cleanupStage by remember { mutableStateOf(CleanupStage.HIDDEN) }
    var cleanupMode by remember { mutableStateOf(CleanupMode.TRASH) }
    // 比对结果：待清理的照片 id 与总大小
    var cleanupIds by remember { mutableStateOf<List<Long>>(emptyList()) }
    var cleanupBytes by remember { mutableStateOf(0L) }
    // 提示文案（未连接云盘 / 没有可回收照片 / 出错）
    var cleanupMessage by remember { mutableStateOf("") }
    // 执行阶段的自定义状态文案（准备移入回收站 / 准备隐私相册 / 等待系统确认）
    var cleanupExecTitle by remember { mutableStateOf("") }
    var cleanupWaitingSystem by remember { mutableStateOf(false) }
    // 系统确认后落库/收尾阶段也保持暂停扫描，避免扫描与落库并发、或扫描刚扫完照片就被移走
    var cleanupFinishing by remember { mutableStateOf(false) }
    var showMenu by remember { mutableStateOf(false) }
    // 菜单面板显示动画：从右上角设置按钮位置轻微缩放/下滑展开，关闭时淡出
    val menuTransition = remember { MutableTransitionState(false) }
    menuTransition.targetState = showMenu
    // 设置项"精准匹配"：更严格的分组——只有分组匹配度 100% 的照片留在原分组，其余归入"其它"；
    // 纯本地计算已有结果，不重新扫描。持久化保存。未安装识别引擎插件时没有模型匹配度，始终关闭
    var strictGrouping by rememberSaveable {
        mutableStateOf(
            prefs.getBoolean("strict_grouping", prefs.getBoolean("perfect_match_only", false)),
        )
    }
    // 识别引擎是运行时下载的插件：未安装/未加载时没有模型匹配度，精准分组始终关闭
    val strictActive = AppFeatures.hasRecognitionEngine && strictGrouping
    // 排序/筛选/分组展示开关变化后，等列表按新条件重组完成再滚动到顶部（避免 LazyGrid key 锚定把位置拉回去）
    val listKey = "$albumSortName|$albumSortDescending|$strictActive|$groupDisplayEnabled"
    var handledListKey by rememberSaveable { mutableStateOf(listKey) }
    LaunchedEffect(listKey) {
        if (listKey != handledListKey) {
            handledListKey = listKey
            pageGridStates.forEach { it.scrollToItem(0) }
        }
    }

    // ---- 多选状态 ----
    val selectedIdsState = rememberSaveable(stateSaver = SelectedIdsSaver) { mutableStateOf(emptySet<Long>()) }
    var selectedIds by selectedIdsState
    val inSelection = selectedIds.isNotEmpty()
    val canTrash = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
    // 仅 Android 10 及以下（不支持系统回收站）才用自家确认框
    var showDeleteConfirm by remember { mutableStateOf(false) }
    // 等待系统删除确认弹窗返回的 id
    var pendingDeleteIds by remember { mutableStateOf<List<Long>>(emptyList()) }
    // 等待系统"修改照片"授权弹窗返回的隐藏 id
    var pendingHideIds by remember { mutableStateOf<List<Long>>(emptyList()) }
    // 本次隐藏流程的 id（root 先复制再回收站时用于完成后切到下一张详情）
    var pendingHideResultIds by remember { mutableStateOf<List<Long>>(emptyList()) }
    // 隐藏成功后待处理：若详情弹窗正显示被隐藏的照片，切到下一张
    var advanceDetailAfterHide by remember { mutableStateOf<List<Long>>(emptyList()) }
    // 发起隐藏前发现已不存在/无法访问而跳过的照片数量
    var pendingHideSkipped by remember { mutableStateOf(0) }

    // 隐藏目录初始化弹窗：vivo/iQOO 会把 .PrivateAlbum 改名成 _.PrivateAlbum 且仍保留媒体库索引，
    // 首次隐藏前需要用 adb（或 root/Shizuku）创建隐藏目录并写入 .nomedia
    var showHideSetupDialog by remember { mutableStateOf(false) }
    var setupPendingIds by remember { mutableStateOf<List<Long>>(emptyList()) }
    // 该弹窗是否来自相册瘦身流程（确认后要继续保持瘦身弹窗与暂停扫描）
    var hideSetupFromCleanup by remember { mutableStateOf(false) }

    val hideLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        val ids = pendingHideIds
        val skipped = pendingHideSkipped
        pendingHideIds = emptyList()
        pendingHideSkipped = 0
        cleanupStage = CleanupStage.HIDDEN
        cleanupWaitingSystem = false
        android.util.Log.i("CangTu", "hideLauncher result=${result.resultCode} ids=$ids skipped=$skipped")
        if (result.resultCode == Activity.RESULT_OK && ids.isNotEmpty()) {
            cleanupFinishing = true
            vm.completeHide(ids, skipped) { moved, msg ->
                cleanupFinishing = false
                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                if (moved > 0) {
                    selectedIds = emptySet()
                    advanceDetailAfterHide = ids
                }
                pendingHideResultIds = emptyList()
            }
        } else {
            cleanupFinishing = false
            pendingHideResultIds = emptyList()
            Toast.makeText(context, "已取消隐藏", Toast.LENGTH_SHORT).show()
        }
    }

    // 复制阶段完成后，等待系统「移入回收站」确认弹窗返回
    val trashLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        cleanupStage = CleanupStage.HIDDEN
        cleanupWaitingSystem = false
        android.util.Log.i("CangTu", "trashLauncher result=${result.resultCode}")
        if (result.resultCode == Activity.RESULT_OK) {
            cleanupFinishing = true
            val hiddenIds = pendingHideResultIds
            vm.completeHideCopy { moved, msg ->
                cleanupFinishing = false
                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                if (moved > 0) {
                    selectedIds = emptySet()
                    advanceDetailAfterHide = hiddenIds
                }
                pendingHideResultIds = emptyList()
            }
        } else {
            cleanupFinishing = false
            pendingHideResultIds = emptyList()
            vm.cancelHideCopy()
            Toast.makeText(context, "已取消隐藏", Toast.LENGTH_SHORT).show()
        }
    }

    fun launchHide(ids: List<Long>) {
        pendingHideResultIds = ids
        // 推荐流程：先复制到隐私相册，再让原图走系统回收站（正常删除，避免系统云相册误判后把原图拉回来）
        if (vm.canCopyThenTrashHide()) {
            vm.prepareHideCopy(
                ids = ids,
                onSystemTrashConfirm = { sender, skipped ->
                    if (cleanupStage == CleanupStage.EXECUTING) cleanupWaitingSystem = true
                    if (skipped > 0) {
                        Toast.makeText(context, "$skipped 张照片已不存在或无法访问，已跳过，继续隐藏其余照片", Toast.LENGTH_LONG).show()
                    }
                    try {
                        trashLauncher.launch(IntentSenderRequest.Builder(sender).build())
                    } catch (e: Exception) {
                        vm.cancelHideCopy()
                        cleanupStage = CleanupStage.HIDDEN
                        cleanupWaitingSystem = false
                        Toast.makeText(context, "无法打开系统回收站确认弹窗", Toast.LENGTH_SHORT).show()
                    }
                },
                onError = { msg ->
                    cleanupStage = CleanupStage.HIDDEN
                    cleanupWaitingSystem = false
                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                },
            )
            return
        }
        // 兜底流程（无 root / Shizuku / SAF）：系统写授权后通过 MediaStore 直接移动
        vm.requestHide(
            ids = ids,
            onSystemConfirm = { sender, validIds, skipped ->
                pendingHideIds = validIds
                pendingHideSkipped = skipped
                if (cleanupStage == CleanupStage.EXECUTING) cleanupStage = CleanupStage.HIDDEN
                if (skipped > 0) {
                    Toast.makeText(context, "$skipped 张照片已不存在或无法访问，已跳过，继续隐藏其余照片", Toast.LENGTH_LONG).show()
                }
                try {
                    hideLauncher.launch(IntentSenderRequest.Builder(sender).build())
                } catch (e: Exception) {
                    pendingHideIds = emptyList()
                    pendingHideSkipped = 0
                    Toast.makeText(context, "无法打开系统授权弹窗", Toast.LENGTH_SHORT).show()
                }
            },
            onError = { msg ->
                cleanupStage = CleanupStage.HIDDEN
                Toast.makeText(context, "隐藏失败：$msg", Toast.LENGTH_SHORT).show()
            },
        )
    }

    fun beginHide(ids: List<Long>, recheck: Boolean = false) {
        vm.prepareHideDirs(
            recheck = recheck,
            onReady = { launchHide(ids) },
            onNeedSetup = {
                hideSetupFromCleanup = cleanupStage != CleanupStage.HIDDEN
                if (hideSetupFromCleanup) cleanupStage = CleanupStage.HIDDEN
                setupPendingIds = ids
                showHideSetupDialog = true
            },
        )
    }

    // 相册瘦身全流程（扫描/选择/确认/复制/等待系统确认/落库收尾）期间暂停图片扫描识别，避免抢 CPU 和扫完又被移走
    val cleanupPauseAnalysis = cleanupStage != CleanupStage.HIDDEN ||
        cleanupWaitingSystem ||
        cleanupFinishing ||
        pendingDeleteIds.isNotEmpty() ||
        pendingHideIds.isNotEmpty()
    var cleanupAnalysisPaused by remember { mutableStateOf(false) }
    LaunchedEffect(cleanupPauseAnalysis) {
        if (cleanupPauseAnalysis) {
            if (!cleanupAnalysisPaused) {
                cleanupAnalysisPaused = true
                vm.pauseAnalysis()
            }
        } else if (cleanupAnalysisPaused) {
            cleanupAnalysisPaused = false
            vm.resumeAnalysis()
        }
    }

    // 选择状态下按返回键 = 取消选择
    BackHandler(enabled = inSelection) { selectedIds = emptySet() }

    // 切换分组（点击标签页）：越界忽略，并清空当前选择避免误删不在视野里的照片
    fun switchCategoryTab(target: Int) {
        if (target !in 0..(IMAGE_CATEGORIES.size + 1)) return
        selectedIds = emptySet()
        selectedTab = target
        scope.launch {
            // 相邻分组平滑滑动过去，跨多个分组时直接跳转避免中间页反复重组
            if (kotlin.math.abs(target - pagerState.currentPage) <= 1) {
                pagerState.animateScrollToPage(target)
            } else {
                pagerState.scrollToPage(target)
            }
        }
    }

    // 横向滑动分页后同步当前分组（滑动过程中 currentPage 变化即更新，标签指示条跟随）
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.currentPage }.collect { page ->
            if (page != selectedTab) {
                selectedIds = emptySet()
                selectedTab = page
            }
        }
    }

    // 开启"精准匹配"时按严格分组展示现有分析结果：全部仍是全部，不匹配的归入"其它"，不触发重新扫描
    // 一次遍历同时算出每张照片的归属分组和分组计数，避免改标签/切分组时对每张照片重复计算 strictCategory
    val categoryIndex = remember(photos, strictActive) {
        val byId = HashMap<Long, PhotoCategory>(photos.size * 2)
        val counts = IMAGE_CATEGORIES.associateWith { 0 }.toMutableMap()
        for (p in photos) {
            // 视频不参与图片分类，也不计入各分组数量
            if (p.isVideo) continue
            val c = if (strictActive) p.strictCategory else p.effectiveCategory
            byId[p.mediaId] = c
            counts[c] = (counts[c] ?: 0) + 1
        }
        byId to counts.toMap()
    }
    val counts = categoryIndex.second
    val videoCount = remember(photos) { photos.count { it.isVideo } }
    val filtered = remember(photos, selectedTab, albumSort, albumSortDescending, categoryIndex) {
        filterAlbumPhotos(photos, selectedTab, categoryIndex.first, albumSort, albumSortDescending)
    }
    val photoById = remember(photos) { photos.associateBy { it.mediaId } }
    // 图集与分类互不强关联：照片可以跨分类成套。
    // 「全部」页的文件夹展示整套全部成员；分类页里的图集按当前分类裁剪，只包含属于该分类的成员，
    // 数量与封面也只基于这些成员（封面不在该分类时按当前排序取该分类下的第一张）。
    val scopedGroups = remember(photoGroups, selectedTab, categoryIndex, filtered) {
        scopeGroupsForTab(photoGroups, selectedTab, categoryIndex.first, filtered)
    }
    // 关闭「图集展示」时全部分类都平铺为单图
    val visibleGroups = if (groupDisplayEnabled) scopedGroups else emptyList()
    // 正在查看的图集被解散或照片被删空时自动关闭详情
    LaunchedEffect(openedGroupId, scopedGroups) {
        if (openedGroupId != null && scopedGroups.none { it.id == openedGroupId }) {
            openedGroupId = null
        }
    }
    val gridEntries = remember(filtered, visibleGroups, photoById, groupDisplayEnabled) {
        buildAlbumGridEntries(filtered, visibleGroups, photoById, groupDisplayEnabled)
    }
    val selectedPhoto = selectedId?.let { photoById[it] }
    val detailPhotos = remember(detailIds, photoById) { detailIds.mapNotNull { photoById[it] } }
    // 源照片被删除/隐藏后自动关闭相似图片页
    LaunchedEffect(similarSourceId, photoById) {
        if (similarSourceId != null && photoById[similarSourceId] == null) similarSourceId = null
    }
    // 关闭详情时，如果最后浏览的照片已经滑出列表可见区域，把列表滚到它所在的位置
    fun closeDetailAndSyncScroll() {
        val closingId = selectedId
        selectedId = null
        if (closingId != null) {
            val gridState = pageGridStates[selectedTab]
            val idx = gridEntries.indexOfFirst { closingId in it.mediaIds }
            if (idx >= 0) {
                val visible = gridState.layoutInfo.visibleItemsInfo.any { it.index == idx }
                if (!visible) scope.launch { gridState.scrollToItem(idx) }
            }
        }
    }
    // 详情里确认删除后：自动切到浏览序列里的下一张；后面没有可切的了才关闭详情弹窗
    fun advanceAfterDetailDelete(ids: List<Long>) {
        val cur = selectedId ?: return
        if (cur !in ids) return
        val list = detailPhotos
        val curIdx = list.indexOfFirst { it.mediaId == cur }
        val next = if (curIdx >= 0) list.drop(curIdx + 1).firstOrNull { it.mediaId !in ids } else null
        detailIds = detailIds.filter { it !in ids }
        selectedId = next?.mediaId
    }
    // 详情里确认隐藏后：同样自动切到下一张；详情没打开时为空操作
    LaunchedEffect(advanceDetailAfterHide) {
        val ids = advanceDetailAfterHide
        if (ids.isNotEmpty()) {
            advanceDetailAfterHide = emptyList()
            advanceAfterDetailDelete(ids)
        }
    }

    val deleteLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        val ids = pendingDeleteIds
        pendingDeleteIds = emptyList()
        android.util.Log.i("CangTu", "deleteLauncher result=${result.resultCode} ids=$ids")
        if (result.resultCode == Activity.RESULT_OK && ids.isNotEmpty()) {
            vm.completeDelete(ids)
            selectedIds = emptySet()
            advanceAfterDetailDelete(ids)
            val msg = if (canTrash) "已将 ${ids.size} 张移入回收站" else "已删除 ${ids.size} 张"
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(context, "已取消", Toast.LENGTH_SHORT).show()
        }
    }

    fun startDelete(ids: List<Long>, onBeforeSystemConfirm: (() -> Unit)? = null) {
        if (ids.isEmpty()) return
        android.util.Log.i("CangTu", "startDelete ids=$ids")
        pendingDeleteIds = ids
        vm.requestDelete(
            ids = ids,
            onSystemConfirm = { sender ->
                onBeforeSystemConfirm?.invoke()
                deleteLauncher.launch(IntentSenderRequest.Builder(sender).build())
            },
            onResult = { deleted ->
                pendingDeleteIds = emptyList()
                cleanupStage = CleanupStage.HIDDEN
                if (deleted > 0) {
                    selectedIds = emptySet()
                    advanceAfterDetailDelete(ids)
                    Toast.makeText(context, "已删除 $deleted 张", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(context, "删除失败", Toast.LENGTH_SHORT).show()
                }
            },
        )
    }

    /** 打开相册瘦身弹窗后一次完成：加载云端列表 → 比对本地照片得到匹配列表，完成后显示操作方式 */
    fun startCleanupLoad() {
        cleanupIds = emptyList()
        cleanupBytes = 0L
        cleanupMode = CleanupMode.TRASH
        cleanupStage = CleanupStage.SCANNING
        vm.scanCloudBackedUpPhotos { r ->
            if (cleanupStage != CleanupStage.SCANNING) return@scanCloudBackedUpPhotos
            val error = r.error
            when {
                error != null -> {
                    cleanupMessage = error
                    cleanupStage = CleanupStage.MESSAGE
                }
                r.ids.isEmpty() -> {
                    cleanupMessage = "没有找到云盘已有副本的照片"
                    cleanupStage = CleanupStage.MESSAGE
                }
                else -> {
                    cleanupIds = r.ids
                    cleanupBytes = r.totalBytes
                    cleanupStage = CleanupStage.SELECT
                }
            }
        }
    }

    /** 比对结果已经算好，选操作方式后直接进入二次确认，不再重新计算 */
    fun chooseCleanupMode(mode: CleanupMode) {
        cleanupMode = mode
        cleanupStage = CleanupStage.CONFIRM
    }

    val granted = hasFull || hasPartial

    // 根布局位置：把文件夹卡片坐标换算成详情缩放动画的起点
    var rootBounds by remember { mutableStateOf(Rect.Zero) }
    val detailTransition = remember { MutableTransitionState(false) }
    detailTransition.targetState = openedGroupId != null
    val detailStartScale = remember(detailOrigin, rootBounds) {
        if (rootBounds.width > 0f && detailOrigin.width > 0f) {
            (detailOrigin.width / rootBounds.width).coerceIn(0.15f, 0.6f)
        } else {
            0.3f
        }
    }
    val detailTransformOrigin = remember(detailOrigin, rootBounds) {
        if (rootBounds.width > 0f && rootBounds.height > 0f) {
            TransformOrigin(
                ((detailOrigin.center.x - rootBounds.left) / rootBounds.width).coerceIn(0f, 1f),
                ((detailOrigin.center.y - rootBounds.top) / rootBounds.height).coerceIn(0f, 1f),
            )
        } else {
            TransformOrigin.Center
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .onGloballyPositioned { rootBounds = it.boundsInRoot() },
    ) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        if (inSelection) {
                            Text("已选 ${selectedIds.size} 张", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                            Text(
                                text = "点按照片，或横向滑动框选 / 取消",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        } else {
                            Text("藏图", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                            val hasEngine = AppFeatures.hasRecognitionEngine
                            val subtitle = when {
                                !granted -> if (hasEngine) "需要相册权限才能分析照片" else "需要相册权限才能扫描照片"
                                progress.isBusy && photos.isEmpty() -> if (hasEngine) "正在离线分析…" else "正在扫描相册…"
                                // 扫描相册阶段还没确定待分析总数（total=0），单独显示扫描提示，避免“正在离线分析 0/0”
                                progress.phase == AnalysisProgress.Phase.SCANNING -> "正在扫描相册…"
                                progress.isBusy -> (if (hasEngine) "正在离线分析 " else "正在扫描 ") + "${progress.done}/${progress.total}"
                                photos.isNotEmpty() -> buildString {
                                    append(if (hasEngine) "离线分析" else "本地相册")
                                    append(" · ${photos.size} 张")
                                    if (strictActive) append(" · 精准分组")
                                }
                                else -> if (hasEngine) "本地离线分析，不联网" else "本地浏览，手动分组"
                            }
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                },
                actions = {
                    if (inSelection) {
                        IconButton(onClick = { selectedIds = emptySet() }) {
                            Icon(Icons.Filled.Close, contentDescription = "取消选择")
                        }
                    } else {
                        // 只要权限齐全就保留设置入口，相册为空或正在扫描时也能进入隐私相册/回收站
                        if (granted) {
                            // 有手动图集时显示图集展示开关：开启折叠为文件夹卡片，关闭平铺为单图
                            if (photoGroups.isNotEmpty()) {
                                GroupDisplayButton(
                                    active = groupDisplayEnabled,
                                    onClick = { updateGroupDisplay(!groupDisplayEnabled) },
                                    modifier = Modifier.padding(end = 4.dp),
                                )
                            }
                            Box {
                                FilledTonalIconButton(
                                    onClick = { showMenu = true },
                                    modifier = Modifier.padding(end = 4.dp).size(40.dp),
                                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    ),
                                ) {
                                    Icon(Icons.Filled.Settings, contentDescription = "设置", modifier = Modifier.size(20.dp))
                                }
                                if (menuTransition.currentState || menuTransition.targetState) {
                                    val density = LocalDensity.current
                                    // 应用数据一行改为 4 宫格后，宽度上限从 320dp 放宽到 336dp，给每个卡片多留一点空间
                                    val menuWidth = (LocalConfiguration.current.screenWidthDp.dp - 16.dp)
                                        .coerceAtMost(336.dp)
                                    Popup(
                                        alignment = Alignment.TopEnd,
                                        offset = IntOffset(0, with(density) { 46.dp.roundToPx() }),
                                        onDismissRequest = { showMenu = false },
                                        properties = PopupProperties(focusable = true),
                                    ) {
                                        androidx.compose.animation.AnimatedVisibility(
                                            visibleState = menuTransition,
                                            enter = fadeIn(tween(180)) +
                                                scaleIn(
                                                    initialScale = 0.8f,
                                                    animationSpec = tween(260),
                                                    transformOrigin = TransformOrigin(1f, 0f),
                                                ) +
                                                slideInVertically(animationSpec = tween(260)) { -it / 5 },
                                            exit = fadeOut(tween(140)) +
                                                scaleOut(
                                                    targetScale = 0.92f,
                                                    animationSpec = tween(160),
                                                    transformOrigin = TransformOrigin(1f, 0f),
                                                ),
                                        ) {
                                        Surface(
                                            modifier = Modifier.width(menuWidth),
                                            shape = RoundedCornerShape(24.dp),
                                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                            shadowElevation = 10.dp,
                                        ) {
                                            Column(
                                                modifier = Modifier.padding(12.dp),
                                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                            ) {
                                                // 第一行：隐私相册 / 回收站
                                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                                    MenuBigCard(
                                                        title = "隐私相册",
                                                        icon = { MenuLockIcon(iconSize = 24.dp) },
                                                        modifier = Modifier.weight(1f),
                                                        onClick = {
                                                            showMenu = false
                                                            launchPrefs.edit().putBoolean(KEY_PRIVATE_ALBUM_OPEN, true).apply()
                                                            showPrivateAlbum = true
                                                        },
                                                    )
                                                    MenuBigCard(
                                                        title = "回收站",
                                                        icon = { MenuTrashIcon(iconSize = 24.dp) },
                                                        modifier = Modifier.weight(1f),
                                                        onClick = {
                                                            showMenu = false
                                                            showRecycleBin = true
                                                        },
                                                    )
                                                }
                                                HorizontalDivider(
                                                    modifier = Modifier.padding(horizontal = 4.dp),
                                                    thickness = 1.dp,
                                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f),
                                                )
                                                // 第二行：QQ / 微信 / 微信公众号 / Telegram
                                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                                    Text(
                                                        text = "应用数据(需ROOT)",
                                                        style = MaterialTheme.typography.labelMedium,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        modifier = Modifier.padding(start = 4.dp),
                                                    )
                                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                                    MenuRootCard(
                                                        title = "QQ图片",
                                                        icon = { MenuQqIcon() },
                                                        modifier = Modifier.weight(1f),
                                                        onClick = {
                                                            showMenu = false
                                                            scope.launch {
                                                                val rootOk = withContext(Dispatchers.IO) { RootHelper.probeFresh() }
                                                                if (rootOk) {
                                                                    showQqChat = true
                                                                } else {
                                                                    Toast.makeText(context, "需要 root 权限才能查看 QQ 聊天图片", Toast.LENGTH_SHORT).show()
                                                                }
                                                            }
                                                        },
                                                    )
                                                    MenuRootCard(
                                                        title = "微信图片",
                                                        icon = { MenuWechatIcon() },
                                                        modifier = Modifier.weight(1f),
                                                        onClick = {
                                                            showMenu = false
                                                            scope.launch {
                                                                val rootOk = withContext(Dispatchers.IO) { RootHelper.probeFresh() }
                                                                if (rootOk) {
                                                                    showWechatChat = true
                                                                } else {
                                                                    Toast.makeText(context, "需要 root 权限才能查看微信聊天图片", Toast.LENGTH_SHORT).show()
                                                                }
                                                            }
                                                        },
                                                    )
                                                    MenuRootCard(
                                                        title = "微信公众号",
                                                        icon = { MenuOfficialIcon() },
                                                        modifier = Modifier.weight(1f),
                                                        onClick = {
                                                            showMenu = false
                                                            scope.launch {
                                                                val rootOk = withContext(Dispatchers.IO) { RootHelper.probeFresh() }
                                                                if (rootOk) {
                                                                    showWechatMp = true
                                                                } else {
                                                                    Toast.makeText(context, "需要 root 权限才能查看微信公众号图片", Toast.LENGTH_SHORT).show()
                                                                }
                                                            }
                                                        },
                                                    )
                                                    MenuRootCard(
                                                        title = "Telegram",
                                                        icon = { MenuTelegramIcon() },
                                                        modifier = Modifier.weight(1f),
                                                        onClick = {
                                                            showMenu = false
                                                            scope.launch {
                                                                val rootOk = withContext(Dispatchers.IO) { RootHelper.probeFresh() }
                                                                if (rootOk) {
                                                                    showTelegramChat = true
                                                                } else {
                                                                    Toast.makeText(context, "需要 root 权限才能查看 Telegram 聊天图片", Toast.LENGTH_SHORT).show()
                                                                }
                                                            }
                                                        },
                                                    )
                                                    }
                                                }
                                                HorizontalDivider(
                                                    modifier = Modifier.padding(horizontal = 4.dp),
                                                    thickness = 1.dp,
                                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f),
                                                )
                                                // 插件管理入口（识别引擎 / 超分 / 运行时以应用内下载的插件提供）
                                                Surface(
                                                    onClick = {
                                                        showMenu = false
                                                        showPluginsDialog = true
                                                    },
                                                    modifier = Modifier.fillMaxWidth().height(52.dp),
                                                    shape = RoundedCornerShape(18.dp),
                                                    color = MaterialTheme.colorScheme.surface,
                                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                                                ) {
                                                    Row(
                                                        modifier = Modifier.fillMaxSize().padding(horizontal = 14.dp),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                    ) {
                                                        Column(Modifier.weight(1f)) {
                                                            Text(
                                                                "插件管理",
                                                                style = MaterialTheme.typography.titleSmall,
                                                                fontWeight = FontWeight.SemiBold,
                                                            )
                                                            Text(
                                                                text = pluginMenuSummary(pluginStates),
                                                                style = MaterialTheme.typography.labelSmall,
                                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                                maxLines = 1,
                                                                overflow = TextOverflow.Ellipsis,
                                                            )
                                                        }
                                                        Text(
                                                            "管理",
                                                            style = MaterialTheme.typography.labelMedium,
                                                            color = MaterialTheme.colorScheme.primary,
                                                        )
                                                    }
                                                }
                                                HorizontalDivider(
                                                    modifier = Modifier.padding(horizontal = 4.dp),
                                                    thickness = 1.dp,
                                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f),
                                                )
                                                // 第三行：重新分析 / 相册瘦身 / 精准匹配开关
                                                val onRescan = {
                                                    showMenu = false
                                                    showRescanDialog = true
                                                }
                                                val onCleanup = {
                                                    showMenu = false
                                                    if (cloudAuth == null) {
                                                        cleanupMessage = "请先连接中移云盘，才能比对云端副本"
                                                        cleanupStage = CleanupStage.MESSAGE
                                                    } else {
                                                        startCleanupLoad()
                                                    }
                                                }
                                                // 按上方「应用数据」4 列网格对齐：重新分析 / 相册瘦身各占 1 列，精准匹配占 2 列
                                                if (AppFeatures.hasRecognitionEngine) {
                                                    Row(
                                                        modifier = Modifier.fillMaxWidth(),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                                    ) {
                                                        MenuRescanButton(
                                                            busy = progress.isBusy,
                                                            hasEngine = true,
                                                            modifier = Modifier.weight(1f),
                                                            onClick = onRescan,
                                                        )
                                                        MenuCleanupButton(
                                                            enabled = !opProgress.active,
                                                            modifier = Modifier.weight(1f),
                                                            onClick = onCleanup,
                                                        )
                                                        MenuStrictToggle(
                                                            checked = strictGrouping,
                                                            modifier = Modifier.weight(2f),
                                                            onCheckedChange = {
                                                                strictGrouping = it
                                                                prefs.edit()
                                                                    .putBoolean("strict_grouping", it)
                                                                    .remove("perfect_match_only")
                                                                    .apply()
                                                            },
                                                        )
                                                    }
                                                } else {
                                                    // 未安装引擎插件时只有两个按钮：各占 1 列，右侧留 2 列空位，与上方 4 列网格对齐
                                                    Row(
                                                        modifier = Modifier.fillMaxWidth(),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                                    ) {
                                                        MenuRescanButton(
                                                            busy = progress.isBusy,
                                                            hasEngine = false,
                                                            modifier = Modifier.weight(1f),
                                                            onClick = onRescan,
                                                        )
                                                        MenuCleanupButton(
                                                            enabled = !opProgress.active,
                                                            modifier = Modifier.weight(1f),
                                                            onClick = onCleanup,
                                                        )
                                                        Spacer(Modifier.weight(2f))
                                                    }
                                                }
                                                HorizontalDivider(
                                                    modifier = Modifier.padding(horizontal = 4.dp),
                                                    thickness = 1.dp,
                                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f),
                                                )
                                                // 菜单底部：开源信息，点击跳转 GitHub 仓库
                                                Row(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .clip(RoundedCornerShape(12.dp))
                                                        .clickable {
                                                            showMenu = false
                                                            runCatching {
                                                                uriHandler.openUri("https://github.com/helloklf/PrivateAlbum")
                                                            }
                                                        }
                                                        .padding(vertical = 4.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.Center,
                                                ) {
                                                    Text(
                                                        "GitHub 开源",
                                                        style = MaterialTheme.typography.labelMedium,
                                                        fontWeight = FontWeight.SemiBold,
                                                        color = MaterialTheme.colorScheme.primary,
                                                    )
                                                    Text(
                                                        " · helloklf/PrivateAlbum ↗",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    )
                                                }
                                            }
                                        }
                                        }
                                    }
                                }
                            }
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
            )
        },
        bottomBar = {
            if (inSelection) {
                SelectionBar(
                    count = selectedIds.size,
                    totalInView = filtered.size,
                    // 全选：未全选时全选当前分组，已全选时清空（退出选择）
                    onSelectAll = {
                        val all = filtered.map { it.mediaId }.toSet()
                        selectedIds = if (selectedIds.size >= all.size && all.isNotEmpty()) emptySet() else all
                    },
                    onCreateGroup = {
                        if (selectedIds.size < 2) {
                            Toast.makeText(context, "至少选择 2 张照片才能组成图集", Toast.LENGTH_SHORT).show()
                        } else {
                            val ids = selectedIds.toList()
                            vm.createPhotoGroup(ids) { ok, msg ->
                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                if (ok) selectedIds = emptySet()
                            }
                        }
                    },
                    onMoveToGroup = {
                        moveTargetGroupId = null
                        showMoveToGroupDialog = true
                    },
                    onSetCategory = { category ->
                        val ids = selectedIds.toList()
                        if (ids.isNotEmpty()) {
                            vm.setUserLabels(ids, category) { ok, msg ->
                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                if (ok) selectedIds = emptySet()
                            }
                        }
                    },
                    hasGroups = photoGroups.isNotEmpty(),
                    // 选区里含视频时，仅保留「删除」可用（图集/分类/隐藏暂不支持视频）
                    mediaActionsEnabled = selectedIds.none { photoById[it]?.isVideo == true },
                    onHide = {
                        beginHide(selectedIds.toList())
                    },
                    onDelete = {
                        // Android 11+：直接走系统"移入回收站"确认弹窗；旧系统才弹自家确认框
                        if (canTrash) startDelete(selectedIds.toList()) else showDeleteConfirm = true
                    },
                )
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (!granted) {
                PermissionView(
                    onRequest = { launcher.launch(permissions) },
                    onOpenSettings = { PermissionUtil.openAppSettings(context) },
                )
            } else {
                if (hasPartial) {
                    PartialAccessBanner(onManage = { launcher.launch(permissions) })
                }
                ProgressSection(progress)
                if (photos.isNotEmpty()) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) {
                            CategoryTabs(
                                total = photos.size,
                                counts = counts,
                                selected = selectedTab,
                                categories = IMAGE_CATEGORIES,
                                onSelect = { switchCategoryTab(it) },
                                extraTabs = listOf("视频" to videoCount),
                            )
                        }
                        VerticalDivider(
                            modifier = Modifier.height(22.dp),
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f),
                        )
                        SortMenuButton(
                            label = albumSort.label,
                            descending = albumSortDescending,
                            options = AlbumSort.entries.map {
                                SortOption(it.name, it.label, it == albumSort)
                            },
                            onSelectOption = { key ->
                                val picked = AlbumSort.entries.firstOrNull { it.name == key }
                                if (picked != null && picked != albumSort) {
                                    updateAlbumSort(picked.name, picked.defaultDescending)
                                }
                            },
                            onDescendingChange = { updateAlbumSort(albumSortName, it) },
                        )
                    }
                }
                if (photos.isEmpty()) {
                    EmptyView(progress, showPartialHint = hasPartial)
                } else {
                    HorizontalPager(
                        state = pagerState,
                        userScrollEnabled = !inSelection,
                        modifier = Modifier.fillMaxSize(),
                    ) { page ->
                        // 每页按自己的分组下标计算照片与裁剪后的图集，横向滑动时相邻页同时可见，画面连续跟手
                        val pageFiltered = remember(photos, page, albumSort, albumSortDescending, categoryIndex) {
                            filterAlbumPhotos(photos, page, categoryIndex.first, albumSort, albumSortDescending)
                        }
                        val pageScopedGroups = remember(photoGroups, page, categoryIndex, pageFiltered) {
                            scopeGroupsForTab(photoGroups, page, categoryIndex.first, pageFiltered)
                        }
                        val pageVisibleGroups = if (groupDisplayEnabled) pageScopedGroups else emptyList()
                        val pageGridEntries = remember(pageFiltered, pageVisibleGroups, photoById, groupDisplayEnabled) {
                            buildAlbumGridEntries(pageFiltered, pageVisibleGroups, photoById, groupDisplayEnabled)
                        }
                        val pageDetailSingleIds = remember(pageGridEntries) {
                            pageGridEntries.filterIsInstance<AlbumGridEntry.Single>().map { it.photo.mediaId }
                        }
                        if (pageFiltered.isEmpty()) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text(
                                    when {
                                        page == TAB_VIDEO -> "还没有视频"
                                        strictActive && page != TAB_ALL -> "这个分组里没有精准匹配的照片"
                                        else -> "这个分组里还没有照片"
                                    },
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        } else {
                            PhotoGrid(
                                entries = pageGridEntries,
                                gridState = pageGridStates[page],
                                strictGrouping = strictActive,
                                showBadges = page == 0,
                                selectionMode = inSelection,
                                selectedIds = selectedIds,
                                selectedIdsState = selectedIdsState,
                                onPhotoClick = { photo ->
                                    if (inSelection) {
                                        selectedIds = if (photo.mediaId in selectedIds) selectedIds - photo.mediaId else selectedIds + photo.mediaId
                                    } else {
                                        detailIds = if (groupDisplayEnabled) pageDetailSingleIds else pageFiltered.map { it.mediaId }
                                        selectedId = photo.mediaId
                                    }
                                },
                                onPhotoLongClick = { photo ->
                                    selectedIds = selectedIds + photo.mediaId
                                },
                                onFolderClick = { folder, bounds ->
                                    if (inSelection) {
                                        val ids = folder.group.memberIds.filter { photoById[it]?.isVideo != true }
                                        val allSelected = ids.isNotEmpty() && ids.all { it in selectedIds }
                                        selectedIds = if (allSelected) selectedIds - ids.toSet() else selectedIds + ids
                                    } else {
                                        detailOrigin = bounds
                                        displayedGroupId = folder.group.id
                                        openedGroupId = folder.group.id
                                    }
                                },
                                onFolderLongClick = { folder ->
                                    val ids = folder.group.memberIds.filter { photoById[it]?.isVideo != true }
                                    if (ids.isNotEmpty()) selectedIds = selectedIds + ids
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    val backupProgressHidden by vm.backupProgressHidden.collectAsStateWithLifecycle()
    val cloudProgress by vm.cloudProgress.collectAsStateWithLifecycle()
    // 相册瘦身流程期间由它自己的弹窗展示进度，避免再叠一个全局进度框
    val cleanupDialogActive = cleanupStage != CleanupStage.HIDDEN
    val dialogProgress = when {
        cleanupDialogActive -> OpProgress()
        opProgress.active -> opProgress
        cloudProgress.active && !(cloudProgress.canCancel && backupProgressHidden) -> cloudProgress
        else -> OpProgress()
    }
    OpProgressDialog(
        progress = dialogProgress,
        onCancel = { vm.cancelCloudBackup() },
        onBackground = { vm.hideBackupProgress() },
    )

    if (showHideSetupDialog) {
        HideDirSetupDialog(
            onConfirm = {
                showHideSetupDialog = false
                val ids = setupPendingIds
                setupPendingIds = emptyList()
                val fromCleanup = hideSetupFromCleanup
                hideSetupFromCleanup = false
                if (ids.isNotEmpty()) {
                    if (fromCleanup) {
                        cleanupStage = CleanupStage.EXECUTING
                        cleanupWaitingSystem = false
                        cleanupExecTitle = "正在准备隐私相册…"
                    }
                    beginHide(ids, recheck = true)
                }
            },
            onDismiss = {
                showHideSetupDialog = false
                setupPendingIds = emptyList()
                hideSetupFromCleanup = false
            },
        )
    }

    // 「分类 → 并入图集」：用文件夹卡片展示所有已有图集，选中一个后确认并入
    if (showMoveToGroupDialog) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        // 网格高度自适应：图集少时贴近内容高度，图集多时最高占屏幕约 72%
        val maxHeight = (LocalConfiguration.current.screenHeightDp * 0.72f).dp
        val thumbSizePx = with(LocalDensity.current) { 144.dp.roundToPx() }
        ModalBottomSheet(
            onDismissRequest = {
                showMoveToGroupDialog = false
                moveTargetGroupId = null
            },
            sheetState = sheetState,
            sheetMaxWidth = LocalConfiguration.current.screenWidthDp.dp,
        ) {
            Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
                Text(
                    "并入图集",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    "将选中的 ${selectedIds.size} 张照片并入所选图集",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp, bottom = 10.dp),
                )
                if (photoGroups.isEmpty()) {
                    Text(
                        "还没有图集，请先组成图集。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 16.dp),
                    )
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 96.dp),
                        modifier = Modifier.fillMaxWidth().heightIn(max = maxHeight),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(photoGroups, key = { it.id }) { group ->
                            val cover = photoById[group.coverMediaId]
                                ?: photoById[group.memberIds.firstOrNull()]
                            if (cover != null) {
                                Box(Modifier.fillMaxWidth()) {
                                    PhotoGroupFolderCell(
                                        group = group,
                                        cover = cover,
                                        thumbSizePx = thumbSizePx,
                                        selectionMode = true,
                                        selected = moveTargetGroupId == group.id,
                                        onClick = {
                                            moveTargetGroupId = if (moveTargetGroupId == group.id) null else group.id
                                        },
                                        onLongClick = { moveTargetGroupId = group.id },
                                    )
                                }
                            }
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = {
                        showMoveToGroupDialog = false
                        moveTargetGroupId = null
                    }) { Text("取消") }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = {
                            val targetId = moveTargetGroupId
                            if (targetId != null) {
                                val ids = selectedIds.toList()
                                showMoveToGroupDialog = false
                                moveTargetGroupId = null
                                vm.addPhotosToGroup(targetId, ids) { ok, msg ->
                                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                    if (ok) selectedIds = emptySet()
                                }
                            }
                        },
                        enabled = moveTargetGroupId != null,
                    ) { Text("确定") }
                }
            }
        }
    }

    if (showPluginsDialog) {
        PluginsDialog(
            states = pluginStates,
            onDismiss = { showPluginsDialog = false },
            onDownload = { vm.downloadPlugin(it) },
            onCancelDownload = { vm.cancelPluginDownload(it) },
            onImport = {
                pluginImportLauncher.launch(
                    arrayOf("application/zip", "*/*"),
                )
            },
            onUninstall = { vm.uninstallPlugin(it) },
        )
    }

    if (showRescanDialog) {
        val hasEngine = AppFeatures.hasRecognitionEngine
        AlertDialog(
            onDismissRequest = { showRescanDialog = false },
            title = { Text(if (hasEngine) "重新分析全部照片？" else "重新扫描全部照片？") },
            text = {
                Text(
                    if (hasEngine) "将对相册中 ${photos.size} 张照片重新运行识别，已有的人工校正会保留。"
                    else "将重新扫描相册中 ${photos.size} 张照片，已有分组会保留。",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showRescanDialog = false
                    vm.startAnalysis(force = true)
                }) { Text(if (hasEngine) "重新分析" else "重新扫描") }
            },
            dismissButton = { TextButton(onClick = { showRescanDialog = false }) { Text("取消") } },
        )
    }

    when (cleanupStage) {
        CleanupStage.HIDDEN -> Unit
        CleanupStage.SELECT -> {
            AlertDialog(
                onDismissRequest = {
                    vm.cancelCloudBackedUpScan()
                    cleanupStage = CleanupStage.HIDDEN
                },
                title = { Text("相册瘦身") },
                text = {
                    Column(
                        modifier = Modifier.verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            "找到 ${cleanupIds.size} 张云端已备份的本地照片，共 ${formatCleanupSize(cleanupBytes)}。",
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            "选择操作方式",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                        CleanupModeOption(
                            title = "移入回收站",
                            icon = { MenuTrashIcon(iconSize = 18.dp) },
                            onClick = { chooseCleanupMode(CleanupMode.TRASH) },
                        )
                        CleanupModeOption(
                            title = "移入隐私相册",
                            icon = { MenuLockIcon(iconSize = 18.dp) },
                            onClick = { chooseCleanupMode(CleanupMode.PRIVATE_ALBUM) },
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        vm.cancelCloudBackedUpScan()
                        cleanupStage = CleanupStage.HIDDEN
                    }) { Text("取消") }
                },
            )
        }
        CleanupStage.SCANNING, CleanupStage.EXECUTING -> {
            val scanning = cleanupStage == CleanupStage.SCANNING
            val mode = cleanupMode
            val useProgress = opProgress.active && (scanning || (mode == CleanupMode.PRIVATE_ALBUM && !cleanupWaitingSystem))
            val status = when {
                useProgress -> opProgress.title
                scanning -> "正在整理比对结果…"
                mode == CleanupMode.TRASH -> cleanupExecTitle.ifBlank { "正在准备移入回收站…" }
                cleanupWaitingSystem -> "等待系统确认移入回收站…"
                else -> cleanupExecTitle.ifBlank { "正在准备隐私相册…" }
            }
            val indeterminate = if (useProgress) opProgress.indeterminate else true
            val done = if (useProgress) opProgress.done else 0
            val total = if (useProgress) opProgress.total else 0
            val fraction = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f
            AlertDialog(
                onDismissRequest = {},
                properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
                title = { Text("相册瘦身") },
                text = {
                    Column(Modifier.fillMaxWidth()) {
                        if (scanning) {
                            Text("检索云盘「藏图备份」，找出云端已备份的本地照片，进行批量操作。")
                            Spacer(Modifier.height(10.dp))
                        }
                        Text(
                            status,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(12.dp))
                        if (indeterminate) {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        } else {
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text("$done / $total 张", style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    "${(fraction * 100).toInt()}%",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Spacer(Modifier.height(12.dp))
                            LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                        }
                    }
                },
                confirmButton = {
                    if (scanning) {
                        TextButton(onClick = {
                            vm.cancelCloudBackedUpScan()
                            cleanupStage = CleanupStage.HIDDEN
                        }) { Text("取消") }
                    }
                },
            )
        }
        CleanupStage.CONFIRM -> {
            val n = cleanupIds.size
            val mode = cleanupMode
            AlertDialog(
                onDismissRequest = { cleanupStage = CleanupStage.HIDDEN },
                title = { Text("相册瘦身？") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("找到 $n 张照片在云盘里有相同内容（哈希一致）的副本，共 ${formatCleanupSize(cleanupBytes)}。")
                        Text(
                            when (mode) {
                                CleanupMode.TRASH -> if (canTrash) {
                                    "回收方式：移入系统回收站（清空回收站后释放空间），云端副本不受影响。"
                                } else {
                                    "回收方式：当前系统不支持回收站，照片将永久删除，云端副本不受影响。"
                                }
                                CleanupMode.PRIVATE_ALBUM ->
                                    "回收方式：移入隐私相册（先复制到隐私相册，再把原图移入系统回收站）。照片仍保存在本机隐私相册、占用本地空间，云端副本不受影响。"
                            },
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        val ids = cleanupIds
                        cleanupStage = CleanupStage.EXECUTING
                        cleanupWaitingSystem = false
                        when (mode) {
                            CleanupMode.TRASH -> {
                                cleanupExecTitle = "正在准备移入回收站…"
                                // 复用现有删除流程：系统回收站确认弹窗即将出现时收起本弹窗
                                startDelete(ids) {
                                    cleanupStage = CleanupStage.HIDDEN
                                    cleanupWaitingSystem = false
                                }
                            }
                            CleanupMode.PRIVATE_ALBUM -> {
                                cleanupExecTitle = "正在准备隐私相册…"
                                // 复用现有隐藏流程：复制完成后弹出系统回收站确认；取消会自动回滚已复制的文件
                                beginHide(ids)
                            }
                        }
                    }) {
                        Text(
                            when (mode) {
                                CleanupMode.TRASH -> if (canTrash) "移入回收站" else "删除"
                                CleanupMode.PRIVATE_ALBUM -> "移入隐私相册"
                            },
                            color = if (mode == CleanupMode.TRASH) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                        )
                    }
                },
                dismissButton = { TextButton(onClick = { cleanupStage = CleanupStage.HIDDEN }) { Text("取消") } },
            )
        }
        CleanupStage.MESSAGE -> {
            AlertDialog(
                onDismissRequest = { cleanupStage = CleanupStage.HIDDEN },
                title = { Text("相册瘦身") },
                text = { Text(cleanupMessage) },
                confirmButton = {
                    TextButton(onClick = { cleanupStage = CleanupStage.HIDDEN }) { Text("知道了") }
                },
            )
        }
    }

    if (showDeleteConfirm && selectedIds.isNotEmpty() && !canTrash) {
        val n = selectedIds.size
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("删除 $n 张照片？") },
            text = { Text("当前系统不支持回收站，照片将从设备中永久删除，无法恢复。") },
            confirmButton = {
                TextButton(onClick = {
                    showDeleteConfirm = false
                    startDelete(selectedIds.toList())
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { showDeleteConfirm = false }) { Text("取消") } },
        )
    }

    if (selectedPhoto != null && !inSelection) {
        PhotoDetailSheet(
            photos = detailPhotos.ifEmpty { listOf(selectedPhoto) },
            currentMediaId = selectedPhoto.mediaId,
            onDismiss = { closeDetailAndSyncScroll() },
            onSetLabel = { mediaId, label -> vm.setUserLabel(mediaId, label) },
            onCurrentChange = { selectedId = it.mediaId },
            onDelete = { photo ->
                // 不预先关闭详情弹窗：取消删除留在原处；确认删除后自动切下一张，没得切才收起
                startDelete(listOf(photo.mediaId))
            },
            onHide = { photo -> beginHide(listOf(photo.mediaId)) },
            onUpscale = { photo ->
                // 超分界面需要铺满整个 Activity 窗口，先收起详情底部弹窗（独立窗口会盖住全屏界面）
                selectedId = null
                upscaleTarget = photo
            },
            onRemoveWatermark = { photo ->
                selectedId = null
                watermarkTarget = photo
            },
            onCropCompress = { photo ->
                selectedId = null
                cropCompressTarget = photo
            },
            onFindSimilar = { photo ->
                selectedId = null
                similarSourceId = photo.mediaId
            },
        )
    }

    // 图集详情蒙层：从被点击的文件夹位置放大展开，返回时缩小回原文件夹位置
    AnimatedVisibility(
        visibleState = detailTransition,
        enter = fadeIn(animationSpec = tween(160)) + scaleIn(
            animationSpec = tween(240),
            initialScale = detailStartScale,
            transformOrigin = detailTransformOrigin,
        ),
        exit = fadeOut(animationSpec = tween(150)) + scaleOut(
            animationSpec = tween(200),
            targetScale = detailStartScale,
            transformOrigin = detailTransformOrigin,
        ),
        modifier = Modifier.fillMaxSize(),
    ) {
        val group = scopedGroups.firstOrNull { it.id == displayedGroupId }
        if (group != null) {
            val memberIds = remember(group.memberIds) { group.memberIds.toHashSet() }
            val groupPhotos = remember(photos, memberIds) { photos.filter { it.mediaId in memberIds } }
            // 蒙层拦截触摸，避免动画期间或详情打开时误触背后的首页网格
            Box(
                Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) { awaitPointerEvent() }
                        }
                    },
            ) {
                key(group.id) {
                    PhotoGroupDetailScreen(
                        group = group,
                        photos = groupPhotos,
                        vm = vm,
                        onBack = { openedGroupId = null },
                        onRename = { name -> vm.renamePhotoGroup(group.id, name) },
                        onDissolve = { vm.dissolvePhotoGroup(group.id) },
                        onHide = { photo -> beginHide(listOf(photo.mediaId)) },
                        onUpscale = { photo -> upscaleTarget = photo },
                        onRemoveWatermark = { photo -> watermarkTarget = photo },
                        onCropCompress = { photo -> cropCompressTarget = photo },
                        onFindSimilar = { photo -> similarSourceId = photo.mediaId },
                    )
                }
            }
        }
    }

    // 相似图片临时图集蒙层：类似图集详情但不持久化，返回后回到原来的首页/图集详情
    val similarSource = similarSourceId?.let { photoById[it] }
    if (similarSource != null) {
        Box(
            Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surface)
                // 蒙层拦截触摸，避免误触背后的首页网格
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) { awaitPointerEvent() }
                    }
                },
        ) {
            key(similarSource.mediaId) {
                SimilarImagesScreen(
                    vm = vm,
                    source = similarSource,
                    photoById = photoById,
                    photoGroups = photoGroups,
                    onBack = { similarSourceId = null },
                    onFindSimilar = { photo -> similarSourceId = photo.mediaId },
                )
            }
        }
    }

    // 超分/去水印/压缩裁剪独立界面：作为根布局最后一个子项铺满全屏（在详情弹窗/图集详情/相似图片等所有内容之上）
    upscaleTarget?.let { photo ->
        UpscaleScreen(photo = photo, vm = vm, onClose = { upscaleTarget = null })
    }
    watermarkTarget?.let { photo ->
        WatermarkScreen(photo = photo, vm = vm, onClose = { watermarkTarget = null })
    }
    cropCompressTarget?.let { photo ->
        CropCompressScreen(photo = photo, vm = vm, onClose = { cropCompressTarget = null })
    }
    }
}

/** 部分系统的 MediaProvider 会改写隐藏目录/保留媒体库索引，隐藏前需要 root 或 Shizuku 权限的引导弹窗 */
@Composable
private fun HideDirSetupDialog(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("隐藏需要 root 或 Shizuku 权限") },
        text = {
            Column {
                Text(
                    "检测到当前系统的媒体服务会把隐藏目录改写（如 .PrivateAlbum → _.PrivateAlbum）并保留媒体库索引，直接移动照片仍会被其他应用看到。藏图会改用 root 或 Shizuku 复制进隐私相册，请先完成下面任一项：",
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(10.dp))
                Text("① 在 KernelSU / Magisk 里给藏图 root 权限", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(6.dp))
                Text("② 安装并启用 Shizuku 后，在 Shizuku 里授权藏图", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(10.dp))
                Text(
                    "授权后点右下角按钮，App 会自动创建隐藏目录并继续隐藏。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text("已完成，继续隐藏") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

/** 「相册瘦身」操作方式选择弹窗里的可点选项 */
@Composable
private fun CleanupModeOption(
    title: String,
    icon: @Composable () -> Unit,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onPrimaryContainer) {
                    icon()
                }
            }
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

/** 设置菜单第一行的大卡片：隐私相册 / 回收站 */
@Composable
private fun MenuBigCard(
    title: String,
    icon: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = modifier.height(72.dp),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
    ) {
        Row(
            modifier = Modifier.fillMaxSize().padding(start = 16.dp, end = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onPrimaryContainer) {
                    icon()
                }
            }
            // 标题在图标以外的剩余空间里水平居中
            Text(
                title,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** 设置菜单第二行的小卡片：QQ图片 / 微信图片 / 微信公众号 / Telegram */
@Composable
private fun MenuRootCard(
    title: String,
    icon: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = modifier.height(64.dp),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = 4.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            icon()
            Spacer(Modifier.height(4.dp))
            Text(
                title,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** 设置菜单左下角圆形按钮：重新分析 / 重新扫描 */
@Composable
private fun MenuRescanButton(
    busy: Boolean,
    hasEngine: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        enabled = !busy,
        modifier = modifier.height(64.dp),
        shape = RoundedCornerShape(18.dp),
        color = if (busy) {
            MaterialTheme.colorScheme.surfaceContainerHighest
        } else {
            MaterialTheme.colorScheme.surface
        },
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(24.dp))
            Spacer(Modifier.height(3.dp))
            Text(
                text = when {
                    busy -> if (hasEngine) "分析中…" else "扫描中…"
                    hasEngine -> "重新分析"
                    else -> "重新扫描"
                },
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center,
                maxLines = 1,
            )
        }
    }
}

/** 设置菜单底部紧凑按钮：相册瘦身 */
@Composable
private fun MenuCleanupButton(
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.height(64.dp),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        contentColor = if (enabled) {
            MaterialTheme.colorScheme.onSurfaceVariant
        } else {
            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
        },
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            MenuBroomIcon()
            Spacer(Modifier.height(2.dp))
            Text(
                "相册瘦身",
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
            )
        }
    }
}

/** 设置菜单右下角开关卡片：精准匹配 */
@Composable
private fun MenuStrictToggle(
    checked: Boolean,
    modifier: Modifier = Modifier,
    onCheckedChange: (Boolean) -> Unit,
) {
    Surface(
        onClick = { onCheckedChange(!checked) },
        modifier = modifier.height(64.dp),
        shape = RoundedCornerShape(18.dp),
        color = if (checked) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface,
        contentColor = if (checked) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(
            1.dp,
            if (checked) MaterialTheme.colorScheme.secondary.copy(alpha = 0.35f)
            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
        ),
    ) {
        Row(
            modifier = Modifier.fillMaxSize().padding(start = 12.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    "精准匹配",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
                Text(
                    if (checked) "已开启" else "更严格分组",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (checked) {
                        MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.75f)
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                )
            }
            Switch(
                checked = checked,
                onCheckedChange = null,
                modifier = Modifier.scale(0.82f),
            )
        }
    }
}

/**
 * 多选状态下的底部操作栏（紧凑样式）：
 * 左侧「☑ 全选」与「分类」菜单（组成图集 / 并入图集 / 设置分组 → 选择分组二级菜单）；
 * 右侧「隐藏」「删除」。删除在 Android 11+ 上走系统"移入回收站"弹窗。
 */
@Composable
private fun SelectionBar(
    count: Int,
    totalInView: Int,
    onSelectAll: () -> Unit,
    onCreateGroup: () -> Unit,
    onMoveToGroup: () -> Unit,
    onSetCategory: (PhotoCategory) -> Unit,
    hasGroups: Boolean,
    mediaActionsEnabled: Boolean = true,
    onHide: () -> Unit,
    onDelete: () -> Unit,
) {
    var groupMenuExpanded by remember { mutableStateOf(false) }
    var categoryMenuExpanded by remember { mutableStateOf(false) }
    SelectionBarShell(
        count = count,
        totalInView = totalInView,
        onSelectAll = onSelectAll,
        onInvert = null,
        leadingAction = {
            // 选区含视频时分类/图集操作不可用，直接隐藏「分类」按钮
            if (mediaActionsEnabled) {
            Box {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .clickable { groupMenuExpanded = true }
                        .padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "分类",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Icon(
                        Icons.Filled.ArrowDropDown,
                        contentDescription = "分类选项",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                }
                CompactPopupMenu(
                    expanded = groupMenuExpanded,
                    onDismissRequest = { groupMenuExpanded = false },
                ) {
                    CompactMenuItem(
                        text = "组成图集",
                        enabled = mediaActionsEnabled && count >= 2,
                        onClick = {
                            groupMenuExpanded = false
                            onCreateGroup()
                        },
                    )
                    CompactMenuItem(
                        text = "并入图集",
                        enabled = mediaActionsEnabled && hasGroups,
                        onClick = {
                            groupMenuExpanded = false
                            onMoveToGroup()
                        },
                    )
                    CompactMenuItem(
                        text = "设置分组",
                        enabled = mediaActionsEnabled,
                        onClick = {
                            groupMenuExpanded = false
                            categoryMenuExpanded = true
                        },
                    )
                }
                // 「设置分组」的二级菜单：选择具体分组（证件照/动漫/人物/截图/其它）
                CompactPopupMenu(
                    expanded = categoryMenuExpanded,
                    onDismissRequest = { categoryMenuExpanded = false },
                ) {
                    IMAGE_CATEGORIES.forEach { category ->
                        CompactMenuItem(
                            text = category.label,
                            dotColor = category.badgeColor,
                            onClick = {
                                categoryMenuExpanded = false
                                onSetCategory(category)
                            },
                        )
                    }
                }
            }
            }
        },
    ) {
        val compact = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
        TextButton(onClick = onHide, contentPadding = compact) {
            Text("隐藏", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
        }
        TextButton(onClick = onDelete, contentPadding = compact) {
            Text("删除", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun PermissionView(onRequest: () -> Unit, onOpenSettings: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            Icons.Filled.Lock,
            contentDescription = null,
            modifier = Modifier.size(56.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.height(16.dp))
        Text("藏图需要读取你的相册", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(8.dp))
        Text(
            if (AppFeatures.hasRecognitionEngine) {
                "照片只在手机本地分析，应用不申请网络权限，照片不会离开设备。"
            } else {
                "照片只在手机本地处理，应用不申请网络权限，照片不会离开设备。"
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(24.dp))
        Button(onClick = onRequest) { Text("授权访问相册") }
        TextButton(onClick = onOpenSettings) { Text("去系统设置开启") }
    }
}

@Composable
private fun PartialAccessBanner(onManage: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.tertiaryContainer, contentColor = MaterialTheme.colorScheme.onTertiaryContainer) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "当前只能看到你选中的照片",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onManage) { Text("管理") }
        }
    }
}

@Composable
private fun ProgressSection(progress: AnalysisProgress) {
    when (progress.phase) {
        // 增量扫描通常一瞬间就完成（从系统弹窗/分享页返回都会触发一次），
        // 不显示"正在扫描"横幅，避免每次回来界面都闪一下；真有新照片会立刻进入 ANALYZING 显示进度
        AnalysisProgress.Phase.SCANNING -> Unit
        AnalysisProgress.Phase.ANALYZING -> Column(
            // 只保留一条进度条，紧贴顶部副标题，不占额外高度也不显示具体文件名
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 0.dp, bottom = 6.dp),
        ) {
            val fraction = if (progress.total > 0) progress.done / progress.total.toFloat() else 0f
            LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
        }
        AnalysisProgress.Phase.DONE -> if (progress.failed > 0) {
            Text(
                (if (AppFeatures.hasRecognitionEngine) "分析完成" else "扫描完成") +
                    "，其中 ${progress.failed} 张无法读取",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
        AnalysisProgress.Phase.ERROR -> Row(
            Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Filled.Warning, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(16.dp))
            Spacer(Modifier.size(6.dp))
            Text(progress.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        AnalysisProgress.Phase.IDLE -> Unit
    }
}

@Composable
private fun EmptyView(progress: AnalysisProgress, showPartialHint: Boolean) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        if (progress.isBusy) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator()
                Spacer(Modifier.height(12.dp))
                Text(
                    if (AppFeatures.hasRecognitionEngine) "正在分析第一张照片…" else "正在扫描相册…",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            Column(Modifier.padding(horizontal = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("没有找到照片", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                Text(
                    if (showPartialHint) {
                        "如果刚才只授权了部分照片，可以点上方「管理」允许访问全部照片。"
                    } else {
                        "手机相册里暂时还没有照片。"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun PhotoGrid(
    entries: List<AlbumGridEntry>,
    gridState: LazyGridState,
    strictGrouping: Boolean,
    showBadges: Boolean,
    selectionMode: Boolean,
    selectedIds: Set<Long>,
    selectedIdsState: MutableState<Set<Long>>,
    onPhotoClick: (PhotoEntity) -> Unit,
    onPhotoLongClick: (PhotoEntity) -> Unit,
    onFolderClick: (AlbumGridEntry.Folder, Rect) -> Unit,
    onFolderLongClick: (AlbumGridEntry.Folder) -> Unit,
) {
    // 拖拽过程中列表可能变化，用 rememberUpdatedState 让 pointerInput 闭包始终读到最新列表
    val currentEntries by rememberUpdatedState(entries)
    val horizontalActivate = with(LocalDensity.current) { 22.dp.toPx() }
    // 网格缩略图请求的像素尺寸（读取 MediaStore 缩略图缓存用）
    val thumbSizePx = with(LocalDensity.current) { 144.dp.roundToPx() }
    Box(Modifier.fillMaxSize()) {
    LazyVerticalGrid(
        // 自适应列数：竖屏约 3 列，横屏自动多显示几列（格子更小）
        columns = GridCells.Adaptive(minSize = 112.dp),
        state = gridState,
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(gridState) {
                val touchSlop = viewConfiguration.touchSlop
                awaitPointerEventScope {
                    while (true) {
                        // 等待手指按下
                        val first = awaitPointerEvent(PointerEventPass.Initial)
                        if (first.type != PointerEventType.Press) continue
                        val down = first.changes.firstOrNull() ?: continue
                        val downPos = down.position
                        val anchor = gridItemAt(gridState, downPos) ?: continue
                        val anchorEntry = currentEntries.getOrNull(anchor.index) ?: continue
                        val anchorIndex = anchor.index
                        // 按下时该格子的选中状态决定本次框选是"加选"还是"取消"：
                        // 长按未选中的格子进入选择态后框选 = 加选；从已选中的格子框选 = 取消
                        val paintAdd = !anchorEntry.mediaIds.all { it in selectedIdsState.value }
                        var painting = false
                        var baseSet: Set<Long> = emptySet()
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val change = event.changes.firstOrNull() ?: break
                            if (!change.pressed) break
                            val pos = change.position
                            val dx = kotlin.math.abs(pos.x - downPos.x)
                            val dy = kotlin.math.abs(pos.y - downPos.y)
                            if (!painting) {
                                // 横向滑动超过一定距离才激活框选；与滚动互斥，二选一
                                if (dx >= horizontalActivate && dx > dy) {
                                    // 非选择态（没有进入多选）时，横向滑动不做事
                                    if (selectedIdsState.value.isEmpty()) break
                                    painting = true
                                    baseSet = selectedIdsState.value
                                } else if (dy > touchSlop && dy > dx) {
                                    // 正常的垂直滑动：交给列表滚动，不拦截、不消费事件
                                    break
                                } else {
                                    continue
                                }
                            }
                            // 框选已激活：消费移动事件，避免列表跟着滚动
                            change.consume()
                            val item = gridItemAt(gridState, pos) ?: continue
                            val ids = rangeIds(currentEntries, anchorIndex, item.index)
                            if (ids.isNotEmpty()) {
                                selectedIdsState.value = if (paintAdd) baseSet + ids else baseSet - ids
                            }
                        }
                    }
                }
            },
        contentPadding = PaddingValues(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        items(entries, key = { it.key }) { entry ->
            when (entry) {
                is AlbumGridEntry.Single -> {
                    val photo = entry.photo
                    PhotoCell(
                        photo = photo,
                        badgeCategory = if (strictGrouping) photo.strictCategory else photo.effectiveCategory,
                        thumbSizePx = thumbSizePx,
                        showBadge = showBadges,
                        selectionMode = selectionMode,
                        selected = photo.mediaId in selectedIds,
                        onClick = { onPhotoClick(photo) },
                        onLongClick = { onPhotoLongClick(photo) },
                    )
                }
                is AlbumGridEntry.Folder -> {
                    val cover = entry.cover
                    var folderBounds by remember(entry.key) { mutableStateOf(Rect.Zero) }
                    Box(Modifier.onGloballyPositioned { folderBounds = it.boundsInRoot() }) {
                        PhotoGroupFolderCell(
                            group = entry.group,
                            cover = cover,
                            thumbSizePx = thumbSizePx,
                            selectionMode = selectionMode,
                            selected = entry.group.memberIds.isNotEmpty() && entry.group.memberIds.all { it in selectedIds },
                            onClick = { onFolderClick(entry, folderBounds) },
                            onLongClick = { onFolderLongClick(entry) },
                        )
                    }
                }
            }
        }
    }
    FloatingScrollbar(gridState)
    }
}

/** 根据手指位置找到网格里对应的格子 */
private fun gridItemAt(state: LazyGridState, pos: Offset): LazyGridItemInfo? =
    state.layoutInfo.visibleItemsInfo.firstOrNull { item ->
        pos.x >= item.offset.x && pos.x < item.offset.x + item.size.width &&
            pos.y >= item.offset.y && pos.y < item.offset.y + item.size.height
    }

/** 网格中，从起点格子到当前格子之间（按行优先顺序，含两端）的所有照片 id；分组格子会展开成套内全部成员 */
private fun rangeIds(entries: List<AlbumGridEntry>, indexA: Int, indexB: Int): Set<Long> {
    val start = minOf(indexA, indexB).coerceAtLeast(0)
    val end = maxOf(indexA, indexB).coerceAtMost(entries.lastIndex)
    if (start > end) return emptySet()
    val ids = HashSet<Long>()
    for (i in start..end) {
        ids += entries[i].mediaIds
    }
    return ids
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PhotoCell(
    photo: PhotoEntity,
    badgeCategory: PhotoCategory,
    thumbSizePx: Int,
    showBadge: Boolean,
    selectionMode: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    /** 所属图集名称（相似图片列表用）；null 时不显示 */
    albumName: String? = null,
    /** 高亮标签（相似图片列表里标记源图「当前」）；非 null 时画主题色边框并在右下角显示标签 */
    highlightLabel: String? = null,
) {
    val context = LocalContext.current
    val interaction = remember { MutableInteractionSource() }
    // 缩略图偶发加载失败时自动重试（最多 2 次）；离开格子后重新进入会从 0 开始
    var thumbAttempt by remember(photo.uri) { mutableStateOf(0) }
    val scale by animateFloatAsState(
        targetValue = if (selected && selectionMode) 0.90f else 1f,
        label = "photoCellScale",
    )
    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            // 不出水波纹：起手滚动时不会有涟漪闪烁，也少了按压态切换的开销
            .combinedClickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
                onLongClick = onLongClick,
            ),
    ) {
        AsyncImage(
            // 直接读系统相册的缩略图缓存（MediaThumbFetcher），不解原图；混淆图用解混淆后的缩略图
            model = ImageRequest.Builder(context)
                .data(MediaThumb(Uri.parse(photo.uri), thumbSizePx, thumbAttempt, deobfuscate = photo.obfuscated))
                .crossfade(false)
                .build(),
            contentDescription = photo.displayName,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize().scale(scale),
            onError = { err ->
                android.util.Log.w("CangTu", "缩略图加载失败 uri=${photo.uri} attempt=$thumbAttempt: ${err.result}")
                if (thumbAttempt < 2) thumbAttempt++
            },
        )
        if (photo.isVideo) {
            // 视频格子：中央播放角标 + 右下角时长，不显示分类角标
            VideoPlayBadge(modifier = Modifier.align(Alignment.Center))
            VideoDurationBadge(
                durationMs = photo.durationMs,
                modifier = Modifier.align(Alignment.BottomEnd).padding(4.dp),
            )
        } else {
            if (showBadge) {
                CategoryBadge(
                    category = badgeCategory,
                    modifier = Modifier.align(Alignment.TopStart).padding(4.dp),
                )
            }
            if (photo.obfuscated) {
                ObfuscatedBadge(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        // 下方有图集名称角标时往上让开
                        .padding(start = 4.dp, end = 4.dp, top = 4.dp, bottom = if (albumName != null) 26.dp else 4.dp),
                )
            }
            if (albumName != null) {
                // 所属图集：左下角小标签（超长省略）
                Text(
                    text = albumName,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Medium,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        // 右下角有「当前」高亮标签时右侧让开，避免长图集名盖住高亮标签
                        .padding(start = 4.dp, top = 4.dp, bottom = 4.dp, end = if (highlightLabel != null) 46.dp else 4.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color.Black.copy(alpha = 0.5f))
                        .padding(horizontal = 5.dp, vertical = 1.dp),
                )
            }
            if (highlightLabel != null) {
                // 高亮（如相似图片的源图「当前」）：主题色边框 + 右下角标签
                Box(
                    Modifier
                        .matchParentSize()
                        .border(3.dp, MaterialTheme.colorScheme.primary),
                )
                Text(
                    text = highlightLabel,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onPrimary,
                    maxLines = 1,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(4.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(MaterialTheme.colorScheme.primary)
                        .padding(horizontal = 5.dp, vertical = 1.dp),
                )
            }
        }
        if (selectionMode) {
            if (selected) {
                Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = 0.22f)))
                Box(
                    Modifier
                        .matchParentSize()
                        .border(3.dp, MaterialTheme.colorScheme.primary),
                )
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


/** 菜单里插件管理入口的状态摘要 */
private fun pluginMenuSummary(states: Map<PluginKind, PluginState>): String {
    val busy = PluginKind.entries.firstOrNull {
        states[it]?.busy?.let { b -> b != PluginState.Busy.NONE } == true
    }
    if (busy != null) {
        val st = states[busy]!!
        return when (st.busy) {
            PluginState.Busy.DOWNLOADING -> "正在下载${busy.displayName} ${(st.progress * 100).roundToInt()}%"
            PluginState.Busy.INSTALLING -> "正在安装${busy.displayName}…"
            PluginState.Busy.LOADING -> "正在加载${busy.displayName}…"
            PluginState.Busy.NONE -> ""
        }
    }
    val engine = states[PluginKind.ENGINE] ?: PluginState()
    val sr = states[PluginKind.SR] ?: PluginState()
    val srNpu = states[PluginKind.SR_NPU] ?: PluginState()
    val engineText = when {
        engine.active -> "识别 v${engine.installedVersion.orEmpty()}"
        engine.installedVersion != null -> "识别加载失败"
        else -> "识别未安装"
    }
    val srText = when {
        sr.active -> "超分 v${sr.installedVersion.orEmpty()}"
        sr.installedVersion != null -> "超分加载失败"
        else -> "超分未安装"
    }
    val npuText = when {
        srNpu.active -> " · NPU v${srNpu.installedVersion.orEmpty()}"
        srNpu.installedVersion != null -> " · NPU 加载失败"
        else -> ""
    }
    return "$engineText · $srText$npuText"
}
