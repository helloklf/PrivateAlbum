package com.cangtu.app.ui

import android.graphics.Bitmap
import android.widget.MediaController
import android.widget.Toast
import android.widget.VideoView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerSnapDistance
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import com.cangtu.app.data.ChatImageSource
import com.cangtu.app.data.QqChatImage
import com.cangtu.app.data.QqChatImageLoader
import com.cangtu.app.data.QqChatManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** QQ 聊天图片排序方式 */
private enum class QqSort(val label: String, val defaultDescending: Boolean) {
    MODIFIED("修改时间", true),
    SIZE("文件大小", true),
}

/**
 * 分辨率筛选（按最长边划分区间）：
 * 1K+ = 1024 ~ 2047，2K+ = 2048 ~ 3071，3K+ = 3072 ~ 3839，4K+ = 3840 及以上，其它 = 小于 1K 或分辨率未知；视频 = 仅视频
 */
private enum class ResolutionFilter(val label: String) {
    ALL("全部"),
    K1("1K+"),
    K2("2K+"),
    K3("3K+"),
    K4("4K+"),
    OTHER("其它"),
    VIDEO("视频"),
}

/** 文件大小筛选 */
private enum class SizeFilter(val label: String, val description: String) {
    ALL("全部", "不限大小"),
    SMALL("较小", "0 ~ 200K"),
    MEDIUM("中等", "200K ~ 1M"),
    LARGE("较大", "1M ~ 5M"),
    HUGE("特大", "5M 及以上"),
}

private const val SIZE_KB = 1024L
private const val SIZE_MB = 1024L * 1024L
private const val RES_1K = 1024
private const val RES_2K = 2048
private const val RES_3K = 3072
private const val RES_4K = 3840

private fun matchesResolution(item: QqChatImage, filter: ResolutionFilter): Boolean {
    // 「全部」只显示图片（视频通过单独的「视频」标签查看）
    if (filter == ResolutionFilter.ALL) return !item.isVideo
    if (filter == ResolutionFilter.VIDEO) return item.isVideo
    if (item.isVideo) return false
    val longSide = maxOf(item.width, item.height)
    if (longSide <= 0) return filter == ResolutionFilter.OTHER
    return when {
        longSide >= RES_4K -> filter == ResolutionFilter.K4
        longSide >= RES_3K -> filter == ResolutionFilter.K3
        longSide >= RES_2K -> filter == ResolutionFilter.K2
        longSide >= RES_1K -> filter == ResolutionFilter.K1
        else -> filter == ResolutionFilter.OTHER
    }
}

private fun matchesSize(item: QqChatImage, filter: SizeFilter): Boolean = when (filter) {
    SizeFilter.ALL -> true
    SizeFilter.SMALL -> item.size < 200 * SIZE_KB
    SizeFilter.MEDIUM -> item.size >= 200 * SIZE_KB && item.size < 1 * SIZE_MB
    SizeFilter.LARGE -> item.size >= 1 * SIZE_MB && item.size < 5 * SIZE_MB
    SizeFilter.HUGE -> item.size >= 5 * SIZE_MB
}

/** 聊天图片查看页（需要 root）：支持 QQ / 微信 / 公众号 / Telegram 聊天图片与视频，网格浏览、混淆识别/解混淆、排序、多选保存/删除 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QqChatImagesScreen(
    source: ChatImageSource = ChatImageSource.QQ,
    vm: AlbumViewModel,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val loader = remember { QqChatImageLoader.get(context.applicationContext, source) }
    val gridState = rememberLazyGridState()
    val isTelegram = source == ChatImageSource.TELEGRAM

    // 标记本页面是否已经扫描过：旋转屏幕时 rememberSaveable 保留，直接复用快照；
    // 退出后重新进入会重新扫描目录，检查文件列表变化。
    var listInitialized by rememberSaveable { mutableStateOf(false) }
    var images by remember {
        mutableStateOf(if (listInitialized) QqChatManager.peekCachedImages(source) else null)
    }
    var error by remember { mutableStateOf<String?>(null) }
    var viewingPath by rememberSaveable { mutableStateOf<String?>(null) }
    // Telegram 视频播放路径（点视频格子进入视频查看器）
    var playingPath by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedPaths by remember { mutableStateOf(emptySet<String>()) }
    // 已保存哈希集合：进入页面一次性查询，列表格子直接内存判断
    var savedHashes by remember { mutableStateOf(emptySet<String>()) }
    // 各聊天来源的排序设置单独存一份 SharedPreferences，不和首页/隐私相册的 settings 共享
    val qqPrefs = remember {
        context.getSharedPreferences(source.prefsName, android.content.Context.MODE_PRIVATE)
    }
    var sortName by rememberSaveable {
        mutableStateOf(qqPrefs.getString("sort_name", QqSort.MODIFIED.name) ?: QqSort.MODIFIED.name)
    }
    var sortDescending by rememberSaveable {
        mutableStateOf(qqPrefs.getBoolean("sort_desc", QqSort.MODIFIED.defaultDescending))
    }
    var resolutionName by rememberSaveable { mutableStateOf(ResolutionFilter.ALL.name) }
    var sizeName by rememberSaveable { mutableStateOf(SizeFilter.ALL.name) }
    var confirmDelete by remember { mutableStateOf(false) }
    // 排序/筛选变化后等列表按新条件重组完成，再滚动到顶部（直接改状态前调用会被 LazyGrid 的 key 锚定拉回原位置）
    val listKey = "$sortName|$sortDescending|$resolutionName|$sizeName"
    var handledListKey by rememberSaveable { mutableStateOf(listKey) }
    LaunchedEffect(listKey) {
        if (listKey != handledListKey) {
            handledListKey = listKey
            gridState.scrollToItem(0)
        }
    }
    var busyText by remember { mutableStateOf<String?>(null) }
    var sizeMenuExpanded by remember { mutableStateOf(false) }

    val sort = QqSort.entries.firstOrNull { it.name == sortName } ?: QqSort.MODIFIED
    val resolutionFilter = ResolutionFilter.entries.firstOrNull { it.name == resolutionName } ?: ResolutionFilter.ALL
    val sizeFilter = SizeFilter.entries.firstOrNull { it.name == sizeName } ?: SizeFilter.ALL
    val filteredImages = remember(images, resolutionFilter, sizeFilter) {
        images.orEmpty().filter { matchesResolution(it, resolutionFilter) && matchesSize(it, sizeFilter) }
    }
    // 右上角大小下拉是一级筛选，数量统计忽略下方的分辨率标签筛选
    val sizeCounts = remember(images) {
        val all = images.orEmpty()
        SizeFilter.entries.associateWith { filter -> all.count { matchesSize(it, filter) } }
    }
    val sortedImages = remember(filteredImages, sort, sortDescending) {
        val sorted = when (sort) {
            QqSort.MODIFIED -> filteredImages.sortedBy { it.modifiedMs }
            QqSort.SIZE -> filteredImages.sortedBy { it.size }
        }
        if (sortDescending) sorted.asReversed() else sorted
    }
    // 图片查看器与视频查看器各自只接收同类型条目，避免在“全部”里左右滑动串到另一种媒体
    val imageViewerList = remember(sortedImages) { sortedImages.filter { !it.isVideo } }
    val videoViewerList = remember(sortedImages) { sortedImages.filter { it.isVideo } }
    val pageTitle = if (resolutionFilter == ResolutionFilter.VIDEO) "Telegram聊天视频" else source.title
    val inSelection = selectedPaths.isNotEmpty()
    var saveMenuExpanded by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        savedHashes = withContext(Dispatchers.IO) {
            runCatching { QqChatManager.loadSavedHashes(context.applicationContext) }.getOrDefault(emptySet())
        }
    }

    LaunchedEffect(Unit) {
        if (listInitialized && images != null) return@LaunchedEffect
        listInitialized = true
        val list = withContext(Dispatchers.IO) {
            runCatching { QqChatManager.listImages(context.applicationContext, source) }.getOrElse { emptyList() }
        }
        images = list
        if (list.isEmpty()) {
            error = "没有找到 ${source.title}\n目录：${source.rootDir}\n\n" +
                "请确认手机已 root，且聊天目录下有${if (isTelegram) "图片或视频" else "图片"}。"
        }
    }

    BackHandler(enabled = true) {
        when {
            playingPath != null -> playingPath = null
            viewingPath != null -> viewingPath = null
            inSelection -> selectedPaths = emptySet()
            else -> onBack()
        }
    }

    fun selectAll() {
        val all = sortedImages.map { it.path }.toSet()
        selectedPaths = if (selectedPaths.size >= all.size && all.isNotEmpty()) emptySet() else all
    }

    fun invertSelection() {
        selectedPaths = sortedImages.map { it.path }.toSet() - selectedPaths
    }

    fun saveSelected(thenClear: Boolean) {
        val targets = sortedImages.filter { it.path in selectedPaths }
        if (targets.isEmpty() || busyText != null) return
        scope.launch {
            var ok = 0
            var skipped = 0
            var failed = 0
            val outDir = File(context.cacheDir, "qq_chat_work").apply { mkdirs() }
            targets.forEachIndexed { index, item ->
                busyText = "正在保存 ${index + 1}/${targets.size}…"
                if (!item.isVideo && withContext(Dispatchers.IO) { QqChatManager.isSaved(context, item) }) {
                    skipped++
                    return@forEachIndexed
                }
                val videoExt = if (item.isVideo) item.name.substringAfterLast('.', "mp4").lowercase().ifBlank { "mp4" } else ""
                val videoName = if (item.isVideo) QqChatManager.savedFileName(item, videoExt) else ""
                if (item.isVideo && withContext(Dispatchers.IO) { QqChatManager.isVideoSaved(context, videoName) }) {
                    skipped++
                    return@forEachIndexed
                }
                val out = File(outDir, "qq_save_${System.nanoTime()}")
                val exported = loader.exportOriginal(item, out)
                if (exported) {
                    if (item.isVideo) {
                        val saved = saveVideoToGallery(
                            context,
                            out,
                            videoName,
                            videoMimeType(videoExt),
                        )
                        if (saved) ok++ else if (withContext(Dispatchers.IO) { QqChatManager.isVideoSaved(context, videoName) }) skipped++ else failed++
                    } else {
                        val fmt = withContext(Dispatchers.IO) { QqChatManager.probeImageFormat(out) }
                        val saved = saveImageToGallery(
                            context,
                            out,
                            QqChatManager.savedFileName(item, fmt.ext),
                            fmt.mime,
                        )
                        if (saved) ok++ else if (withContext(Dispatchers.IO) { QqChatManager.isSaved(context, item) }) skipped++ else failed++
                    }
                } else {
                    failed++
                }
                runCatching { out.delete() }
            }
            busyText = null
            if (thenClear) selectedPaths = emptySet()
            savedHashes = withContext(Dispatchers.IO) { QqChatManager.loadSavedHashes(context) }
            val msg = buildString {
                append("已保存 $ok 项到本地相册")
                if (skipped > 0) append("，跳过 $skipped 项已保存")
                if (failed > 0) append("，失败 $failed 项")
            }
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
        }
    }

    /** 把选中的聊天图片 / 视频导出到临时文件后写入隐私相册（图片进「其它」、视频进「视频」分组） */
    fun saveSelectedToPrivacy() {
        val targets = sortedImages.filter { it.path in selectedPaths }
        if (targets.isEmpty() || busyText != null) return
        scope.launch {
            val outDir = File(context.cacheDir, "qq_chat_work").apply { mkdirs() }
            val imports = ArrayList<PrivacyImportFile>()
            var prepareFailed = 0
            targets.forEachIndexed { index, item ->
                busyText = "正在准备 ${index + 1}/${targets.size}…"
                val out = File(outDir, "qq_priv_${System.nanoTime()}")
                val exported = withContext(Dispatchers.IO) { loader.exportOriginal(item, out) }
                if (exported) {
                    val name = if (item.isVideo) {
                        val ext = item.name.substringAfterLast('.', "mp4").lowercase().ifBlank { "mp4" }
                        QqChatManager.savedFileName(item, ext)
                    } else {
                        val fmt = withContext(Dispatchers.IO) { QqChatManager.probeImageFormat(out) }
                        QqChatManager.savedFileName(item, fmt.ext)
                    }
                    imports += PrivacyImportFile(out, name, item.isVideo, displayName = item.name)
                } else {
                    runCatching { out.delete() }
                    prepareFailed++
                }
            }
            if (imports.isEmpty()) {
                busyText = null
                Toast.makeText(context, "导出失败，无法保存到隐私相册", Toast.LENGTH_SHORT).show()
                return@launch
            }
            busyText = "正在保存到隐私相册…"
            vm.saveFilesToPrivacyAlbum(imports) { ok, _, msg ->
                imports.forEach { runCatching { it.file.delete() } }
                busyText = null
                if (ok > 0) selectedPaths = emptySet()
                val extra = if (prepareFailed > 0) "，导出失败 $prepareFailed 项" else ""
                Toast.makeText(context, msg + extra, Toast.LENGTH_LONG).show()
            }
        }
    }

    fun deleteSelected() {
        val targets = sortedImages.filter { it.path in selectedPaths }
        if (targets.isEmpty() || busyText != null) return
        confirmDelete = false
        scope.launch {
            busyText = "正在删除 ${targets.size} 张…"
            val deleted = withContext(Dispatchers.IO) {
                QqChatManager.deleteFiles(targets.map { it.path })
            }
            targets.filter { it.path in deleted }.forEach { loader.evict(it.path) }
            images = images?.filterNot { it.path in deleted }
            selectedPaths = selectedPaths - deleted
            busyText = null
            Toast.makeText(
                context,
                if (deleted.size == targets.size) "已删除 ${deleted.size} 张"
                else "已删除 ${deleted.size} 张，${targets.size - deleted.size} 张失败",
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text(
                                if (inSelection) "已选 ${selectedPaths.size} 张" else pageTitle,
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                            )
                            val imgCount = images?.size
                            // 顶部统一显示图片+视频合计，不随筛选条件或标签切换变化
                            val subtitle = when {
                                inSelection -> "点按照片继续选择 · 点左上角取消"
                                imgCount == null -> "正在扫描${pageTitle}…"
                                imgCount == 0 -> if (isTelegram) "未找到图片或视频" else "未找到图片"
                                else -> "共 $imgCount 项"
                            }
                            Text(
                                subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = {
                            when {
                                playingPath != null -> playingPath = null
                                viewingPath != null -> viewingPath = null
                                inSelection -> selectedPaths = emptySet()
                                else -> onBack()
                            }
                        }) {
                            if (inSelection) {
                                Icon(Icons.Filled.Close, contentDescription = "取消选择")
                            } else {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                            }
                        }
                    },
                    actions = {
                        if (!inSelection) {
                            Box {
                                val active = sizeFilter != SizeFilter.ALL
                                FilledTonalIconButton(
                                    onClick = { sizeMenuExpanded = true },
                                    modifier = Modifier.padding(end = 4.dp).size(40.dp),
                                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                                        containerColor = if (active) {
                                            MaterialTheme.colorScheme.primaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.surfaceContainerHigh
                                        },
                                        contentColor = if (active) {
                                            MaterialTheme.colorScheme.onPrimaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                    ),
                                ) {
                                    FilterIcon(modifier = Modifier.size(20.dp))
                                }
                                DropdownMenu(
                                    expanded = sizeMenuExpanded,
                                    onDismissRequest = { sizeMenuExpanded = false },
                                    shape = RoundedCornerShape(18.dp),
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    tonalElevation = 0.dp,
                                    shadowElevation = 10.dp,
                                    modifier = Modifier.width(184.dp),
                                ) {
                                    SizeFilter.entries.forEach { filter ->
                                        QqSizeFilterItem(
                                            label = filter.label,
                                            description = filter.description,
                                            selected = filter == sizeFilter,
                                            count = sizeCounts[filter] ?: 0,
                                            onClick = {
                                                sizeMenuExpanded = false
                                                sizeName = filter.name
                                                selectedPaths = emptySet()
                                            },
                                        )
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
                    SelectionBarShell(
                        count = selectedPaths.size,
                        totalInView = sortedImages.size,
                        onSelectAll = { selectAll() },
                        onInvert = { invertSelection() },
                    ) {
                        Box {
                            TextButton(
                                onClick = { saveMenuExpanded = true },
                                enabled = busyText == null,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            ) {
                                Text("保存到", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                            }
                            CompactPopupMenu(
                                expanded = saveMenuExpanded,
                                onDismissRequest = { saveMenuExpanded = false },
                            ) {
                                CompactMenuItem(
                                    text = "本地相册",
                                    onClick = {
                                        saveMenuExpanded = false
                                        saveSelected(thenClear = true)
                                    },
                                )
                                CompactMenuItem(
                                    text = "隐私相册",
                                    onClick = {
                                        saveMenuExpanded = false
                                        saveSelectedToPrivacy()
                                    },
                                )
                            }
                        }
                        TextButton(
                            onClick = { confirmDelete = true },
                            enabled = busyText == null,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        ) {
                            Text("删除", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            },
        ) { padding ->
            Column(Modifier.fillMaxSize().padding(padding)) {
                val list = images
                when {
                    list == null -> Box(
                        Modifier.fillMaxWidth().weight(1f),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator()
                    }
                    list.isEmpty() -> Box(
                        Modifier.fillMaxWidth().weight(1f).padding(horizontal = 32.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = error ?: "没有找到 ${source.title}",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyMedium,
                            textAlign = TextAlign.Center,
                        )
                    }
                    else -> Column(Modifier.fillMaxWidth().weight(1f)) {
                        // 形状筛选标签 + 右侧排序按钮；Telegram 的「视频」标签与图片分辨率筛选之间用竖线分隔
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Row(
                                    modifier = Modifier.weight(1f, fill = false).horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    ResolutionFilter.entries
                                        .filter { it != ResolutionFilter.VIDEO }
                                        .forEach { filter ->
                                            QqFilterPill(
                                                label = filter.label,
                                                selected = resolutionFilter == filter,
                                                onClick = {
                                                    resolutionName = filter.name
                                                    selectedPaths = emptySet()
                                                },
                                            )
                                        }
                                }
                                if (isTelegram) {
                                    VerticalDivider(
                                        modifier = Modifier.height(18.dp).padding(horizontal = 3.dp),
                                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f),
                                    )
                                    QqFilterPill(
                                        label = ResolutionFilter.VIDEO.label,
                                        selected = resolutionFilter == ResolutionFilter.VIDEO,
                                        onClick = {
                                            resolutionName = ResolutionFilter.VIDEO.name
                                            selectedPaths = emptySet()
                                        },
                                    )
                                }
                            }
                            VerticalDivider(
                                modifier = Modifier.height(18.dp),
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f),
                            )
                            SortMenuButton(
                                label = sort.label,
                                descending = sortDescending,
                                options = QqSort.entries.map { SortOption(it.name, it.label, it == sort) },
                                onSelectOption = { key ->
                                    val picked = QqSort.entries.firstOrNull { it.name == key }
                                    if (picked != null && picked != sort) {
                                        sortName = picked.name
                                        sortDescending = picked.defaultDescending
                                        qqPrefs.edit()
                                            .putString("sort_name", picked.name)
                                            .putBoolean("sort_desc", picked.defaultDescending)
                                            .apply()
                                    }
                                },
                                onDescendingChange = {
                                    sortDescending = it
                                    qqPrefs.edit().putBoolean("sort_desc", it).apply()
                                },
                            )
                        }
                        if (sortedImages.isEmpty()) {
                            Box(
                                Modifier.fillMaxWidth().weight(1f),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    "当前筛选条件下没有${
                                        when {
                                            resolutionFilter == ResolutionFilter.VIDEO -> "视频"
                                            isTelegram -> "内容"
                                            else -> "图片"
                                        }
                                    }",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                        } else {
                            LazyVerticalGrid(
                                columns = GridCells.Adaptive(minSize = 112.dp),
                                state = gridState,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f)
                                    .gridDragSelect(
                                        gridState = gridState,
                                        currentKeys = sortedImages.map { it.path },
                                        selected = selectedPaths,
                                        onSelectedChange = { selectedPaths = it },
                                    ),
                                contentPadding = PaddingValues(4.dp),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                items(sortedImages, key = { it.path }) { item ->
                                    QqChatCell(
                                        item = item,
                                        loader = loader,
                                        selectionMode = inSelection,
                                        selected = item.path in selectedPaths,
                                        saved = !item.isVideo && savedHashes.contains(QqChatManager.savedHash(item)),
                                        onClick = {
                                            if (inSelection) {
                                                selectedPaths = if (item.path in selectedPaths) {
                                                    selectedPaths - item.path
                                                } else {
                                                    selectedPaths + item.path
                                                }
                                            } else if (item.isVideo) {
                                                playingPath = item.path
                                            } else {
                                                viewingPath = item.path
                                            }
                                        },
                                        onLongClick = { selectedPaths = selectedPaths + item.path },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        if (busyText != null) {
            Box(
                Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f)),
                contentAlignment = Alignment.Center,
            ) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                        Text(busyText.orEmpty(), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }

        viewingPath?.let { path -> imageViewerList.firstOrNull { it.path == path } }?.let { item ->
            QqChatImageViewer(
                images = imageViewerList,
                initialPath = item.path,
                loader = loader,
                source = source,
                vm = vm,
                onCurrentChange = { viewingPath = it.path },
                onSaved = { savedItem -> savedHashes = savedHashes + QqChatManager.savedHash(savedItem) },
                onClose = { viewingPath = null },
                onDeleted = { deleted ->
                    images = images?.filterNot { it.path == deleted.path }
                    selectedPaths = selectedPaths - deleted.path
                    viewingPath = null
                },
            )
        }

        playingPath?.let { path -> videoViewerList.firstOrNull { it.path == path } }?.let { item ->
            QqChatVideoViewer(
                images = videoViewerList,
                initialPath = item.path,
                loader = loader,
                source = source,
                onCurrentChange = { playingPath = it.path },
                onClose = { playingPath = null },
                onDeleted = { deleted ->
                    images = images?.filterNot { it.path == deleted.path }
                    playingPath = null
                },
            )
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("删除选中的 ${selectedPaths.size} 项？") },
            text = {
                Text("将从${source.shortName}的聊天缓存目录永久删除这些文件，聊天记录里对应内容可能无法再查看，且无法恢复。")
            },
            confirmButton = {
                TextButton(onClick = { deleteSelected() }) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("取消") }
            },
        )
    }
}

/** 下拉菜单里的大小筛选项（样式与隐私相册过滤菜单一致：勾选 + 标题/说明 + 数量胶囊） */
@Composable
private fun QqSizeFilterItem(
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
        onClick = onClick,
    )
}

/** 筛选胶囊标签：选中为主色浅底 + 主色文字，未选中只有文字加淡边框 */
@Composable
private fun QqFilterPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(50)
    val bg = if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent
    val fg = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
    Surface(
        onClick = onClick,
        shape = shape,
        color = bg,
        contentColor = fg,
        border = if (selected) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.height(30.dp),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun QqChatCell(
    item: QqChatImage,
    loader: QqChatImageLoader,
    selectionMode: Boolean,
    selected: Boolean,
    saved: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    var bitmap by remember(item.path) { mutableStateOf(loader.cached(item.path)) }
    var obfuscated by remember(item.path) { mutableStateOf(loader.isObfuscated(item) == true) }
    var failed by remember(item.path) { mutableStateOf(false) }
    LaunchedEffect(item.path) {
        if (bitmap == null) {
            val bmp = loader.loadThumb(item)
            if (bmp != null) bitmap = bmp else failed = true
        }
        obfuscated = loader.isObfuscated(item) == true
    }
    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
        contentAlignment = Alignment.Center,
    ) {
        val bmp = bitmap
        when {
            bmp != null -> Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = item.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            failed -> Text(
                "无法读取",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            else -> CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                strokeWidth = 2.dp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (item.isVideo) {
            // Telegram 视频格子：显示播放角标（不显示混淆/已保存角标）
            VideoPlayBadge(modifier = Modifier.align(Alignment.Center))
        } else if (obfuscated) {
            ObfuscatedBadge(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(4.dp),
            )
        }
        if (saved && !item.isVideo) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(4.dp)
                    .size(18.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF2E7D32)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Filled.Check,
                    contentDescription = "已保存",
                    tint = Color.White,
                    modifier = Modifier.size(12.dp),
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
                    .background(
                        if (selected) MaterialTheme.colorScheme.primary else Color.Black.copy(alpha = 0.30f),
                    )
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

/** Telegram 视频查看器：顶部滑块下方是横向分页的视频播放页，支持左右滑动切换视频 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QqChatVideoViewer(
    images: List<QqChatImage>,
    initialPath: String,
    loader: QqChatImageLoader,
    source: ChatImageSource,
    onCurrentChange: (QqChatImage) -> Unit,
    onClose: () -> Unit,
    onDeleted: (QqChatImage) -> Unit,
) {
    val configuration = LocalConfiguration.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val initialPage = remember(initialPath, images) {
        images.indexOfFirst { it.path == initialPath }.coerceAtLeast(0)
    }
    val pagerState = rememberPagerState(initialPage = initialPage) { images.size }
    val pagerFling = PagerDefaults.flingBehavior(
        state = pagerState,
        pagerSnapDistance = PagerSnapDistance.atMost(1),
    )
    LaunchedEffect(pagerState, images) {
        snapshotFlow { pagerState.settledPage }.collect { page ->
            images.getOrNull(page)?.let(onCurrentChange)
        }
    }
    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = sheetState,
        sheetMaxWidth = configuration.screenWidthDp.dp,
        dragHandle = {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .blockSheetSwipe()
                    .padding(top = 6.dp, bottom = 4.dp),
            ) {
                Text(
                    "视频",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.align(Alignment.CenterStart).padding(start = 20.dp),
                )
                if (images.size > 1) {
                    Text(
                        "${pagerState.currentPage + 1} / ${images.size}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.align(Alignment.CenterEnd).padding(end = 20.dp),
                    )
                }
            }
        },
    ) {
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
                pageSpacing = 16.dp,
            ) { page ->
                val item = images.getOrNull(page) ?: return@HorizontalPager
                QqChatVideoPage(
                    item = item,
                    loader = loader,
                    source = source,
                    onDeleted = onDeleted,
                )
            }
        }
    }
}

@Composable
private fun QqChatVideoPage(
    item: QqChatImage,
    loader: QqChatImageLoader,
    source: ChatImageSource,
    onDeleted: (QqChatImage) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var videoFile by remember(item.path) { mutableStateOf<File?>(null) }
    var loading by remember(item.path) { mutableStateOf(true) }
    var failed by remember(item.path) { mutableStateOf(false) }
    var retryTick by remember(item.path) { mutableStateOf(0) }
    var confirmDelete by remember(item.path) { mutableStateOf(false) }
    var deleting by remember(item.path) { mutableStateOf(false) }

    LaunchedEffect(item.path, retryTick) {
        loading = true
        failed = false
        val file = withContext(Dispatchers.IO) { runCatching { loader.prepareVideo(item) }.getOrNull() }
        videoFile = file
        failed = file == null
        loading = false
    }
    DisposableEffect(item.path) {
        onDispose {
            runCatching { videoFile?.delete() }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp)
            .padding(bottom = 14.dp),
    ) {
        UnifiedVideoPlayer(
            input = videoFile?.let { VideoInput.Local(it) },
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            placeholder = loader.cached(item.path),
            loading = loading,
            failed = failed || (!loading && videoFile == null),
            onRetry = { retryTick++ },
        )
        Spacer(Modifier.height(8.dp))
        Text(
            item.name,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            "大小：${formatQqSize(item.size)} · 修改时间：${formatQqTime(item.modifiedMs)}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            "位置：${item.path}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Spacer(Modifier.weight(1f))
            TextButton(
                onClick = { confirmDelete = true },
                enabled = !deleting,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                colors = androidx.compose.material3.ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.colorScheme.error,
                ),
                modifier = Modifier.height(36.dp),
            ) {
                Icon(Icons.Filled.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text(if (deleting) "删除中…" else "删除", style = MaterialTheme.typography.labelLarge)
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("删除这段${source.shortName}视频？") },
            text = { Text("将从${source.shortName}的聊天视频缓存目录永久删除该文件，聊天记录里对应视频可能无法再查看，且无法恢复。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    if (deleting) return@TextButton
                    deleting = true
                    scope.launch {
                        val deleted = withContext(Dispatchers.IO) {
                            QqChatManager.deleteFiles(listOf(item.path))
                        }
                        deleting = false
                        if (item.path in deleted) {
                            loader.evict(item.path)
                            runCatching { videoFile?.delete() }
                            videoFile = null
                            Toast.makeText(context, "已删除", Toast.LENGTH_SHORT).show()
                            onDeleted(item)
                        } else {
                            Toast.makeText(context, "删除失败", Toast.LENGTH_SHORT).show()
                        }
                    }
                }) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("取消") }
            },
        )
    }
}

private data class QqDetailImageState(
    val loading: Boolean = true,
    val bitmap: Bitmap? = null,
    val failed: Boolean = false,
    val mode: ObfuscateMode? = null,
    val obfuscated: Boolean = false,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QqChatImageViewer(
    images: List<QqChatImage>,
    initialPath: String,
    loader: QqChatImageLoader,
    source: ChatImageSource,
    vm: AlbumViewModel,
    onCurrentChange: (QqChatImage) -> Unit,
    onSaved: (QqChatImage) -> Unit,
    onClose: () -> Unit,
    onDeleted: (QqChatImage) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.screenWidthDp > configuration.screenHeightDp
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val initialPage = remember(initialPath, images) {
        images.indexOfFirst { it.path == initialPath }.coerceAtLeast(0)
    }
    val pagerState = rememberPagerState(initialPage = initialPage) { images.size }
    val pagerFling = PagerDefaults.flingBehavior(
        state = pagerState,
        pagerSnapDistance = PagerSnapDistance.atMost(1),
    )
    val states = remember { mutableStateMapOf<String, QqDetailImageState>() }

    // 把当前页同步回外层，旋转屏幕后能恢复到同一张图
    LaunchedEffect(pagerState, images) {
        snapshotFlow { pagerState.settledPage }.collect { page ->
            images.getOrNull(page)?.let(onCurrentChange)
        }
    }

    fun loadPage(item: QqChatImage) {
        if (states[item.path] != null) return
        states[item.path] = QqDetailImageState(loading = true)
        scope.launch {
            val bmp = withContext(Dispatchers.IO) { loader.loadFull(item) }
            val recognized = loader.isObfuscated(item) == true
            states[item.path] = QqDetailImageState(
                loading = false,
                bitmap = bmp,
                failed = bmp == null,
                mode = if (recognized) ObfuscateMode.DEOBFUSCATE else null,
                obfuscated = recognized,
            )
        }
    }

    fun switchMode(item: QqChatImage, newMode: ObfuscateMode?) {
        val st = states[item.path] ?: return
        if (st.loading || st.mode == newMode) return
        states[item.path] = st.copy(loading = true, mode = newMode)
        scope.launch {
            val decode: Boolean? = when (newMode) {
                ObfuscateMode.OBFUSCATE -> false
                ObfuscateMode.DEOBFUSCATE -> true
                null -> null
            }
            val bmp = withContext(Dispatchers.IO) { loader.loadFullTransformed(item, decode) }
            val cur = states[item.path] ?: return@launch
            if (cur.mode != newMode) return@launch
            states[item.path] = cur.copy(
                loading = false,
                bitmap = bmp ?: cur.bitmap,
                failed = bmp == null,
            )
        }
    }

    val currentItem = images.getOrNull(
        pagerState.currentPage.coerceIn(0, maxOf(0, images.size - 1)),
    ) ?: return
    val currentState = states[currentItem.path]

    ModalBottomSheet(
        onDismissRequest = onClose,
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
                    ObfuscateMenuButton(
                        activeMode = currentState?.mode,
                        busy = currentState?.loading == true,
                        enabled = currentState != null && !currentState.loading,
                        onSelect = { mode -> switchMode(currentItem, mode) },
                        onShowOriginal = { switchMode(currentItem, null) },
                    )
                    Text(
                        text = if (currentItem.width > 0 && currentItem.height > 0) {
                            "${currentItem.width} × ${currentItem.height}"
                        } else {
                            ""
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 2.dp),
                    )
                }
                if (images.size > 1) {
                    Text(
                        "${pagerState.currentPage + 1} / ${images.size}",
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
                pageSpacing = 16.dp,
            ) { page ->
                val item = images.getOrNull(page) ?: return@HorizontalPager
                LaunchedEffect(item.path) { loadPage(item) }
                QqChatDetailPage(
                    item = item,
                    state = states[item.path],
                    isLandscape = isLandscape,
                    loader = loader,
                    source = source,
                    vm = vm,
                    onSaved = onSaved,
                    onDeleted = onDeleted,
                )
            }
        }
    }
}

@Composable
private fun QqChatDetailPage(
    item: QqChatImage,
    state: QqDetailImageState?,
    isLandscape: Boolean,
    loader: QqChatImageLoader,
    source: ChatImageSource,
    vm: AlbumViewModel,
    onSaved: (QqChatImage) -> Unit,
    onDeleted: (QqChatImage) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var exportFile by remember(item.path) { mutableStateOf<File?>(null) }
    var exportMode by remember(item.path) { mutableStateOf<ObfuscateMode?>(null) }
    var actionBusy by remember(item.path) { mutableStateOf<String?>(null) }
    // 两个保存目的地分别检测：本地相册按哈希文件名查 MediaStore，隐私相册按原始内容 SHA-256 查隐藏库
    var savedLocal by remember(item.path) { mutableStateOf<Boolean?>(null) }
    var savedPrivacy by remember(item.path) { mutableStateOf<Boolean?>(null) }
    var confirmDelete by remember(item.path) { mutableStateOf(false) }
    var saveMenuExpanded by remember(item.path) { mutableStateOf(false) }

    val mode = state?.mode
    LaunchedEffect(item.path) {
        savedLocal = withContext(Dispatchers.IO) { QqChatManager.isSaved(context, item) }
    }
    LaunchedEffect(item.path) {
        savedPrivacy = withContext(Dispatchers.IO) {
            val sha = loader.originalSha256(item)
            if (sha == null) {
                false
            } else {
                runCatching { vm.privacyAlbumHashes().contains(sha) }.getOrDefault(false)
            }
        }
    }
    // 模式切换后旧导出文件作废；处于混淆/解混淆模式时提前生成处理后的文件，供图片右下角保存图标使用
    LaunchedEffect(mode, state?.loading) {
        if (state?.loading == true) return@LaunchedEffect
        if (mode == null) {
            if (exportMode != null || exportFile != null) {
                exportFile?.let { runCatching { it.delete() } }
                exportFile = null
                exportMode = null
            }
            return@LaunchedEffect
        }
        if (exportMode == mode && exportFile?.exists() == true) return@LaunchedEffect
        exportFile?.let { runCatching { it.delete() } }
        exportFile = null
        val dir = File(context.cacheDir, "qq_chat_export").apply { mkdirs() }
        val out = File(dir, "qq_trans_${System.nanoTime()}.jpg")
        val decode = mode == ObfuscateMode.DEOBFUSCATE
        val ok = withContext(Dispatchers.IO) { loader.exportJpegTransformed(item, out, decode) }
        if (ok) {
            exportFile = out
            exportMode = mode
        } else {
            runCatching { out.delete() }
        }
    }
    DisposableEffect(item.path) {
        onDispose { runCatching { exportFile?.delete() } }
    }

    fun withExport(block: suspend (File) -> Unit) {
        if (actionBusy != null) return
        scope.launch {
            val cached = exportFile?.takeIf { it.exists() && it.length() > 0L && exportMode == mode }
            val file = cached ?: run {
                actionBusy = "正在准备图片…"
                val dir = File(context.cacheDir, "qq_chat_export").apply { mkdirs() }
                val out = File(dir, "qq_${System.nanoTime()}.jpg")
                val decode: Boolean? = when (mode) {
                    ObfuscateMode.OBFUSCATE -> false
                    ObfuscateMode.DEOBFUSCATE -> true
                    null -> null
                }
                val ok = withContext(Dispatchers.IO) { loader.exportJpegTransformed(item, out, decode) }
                actionBusy = null
                if (ok) {
                    exportFile?.let { runCatching { it.delete() } }
                    exportFile = out
                    exportMode = mode
                    out
                } else {
                    runCatching { out.delete() }
                    null
                }
            }
            if (file == null) {
                Toast.makeText(context, "导出图片失败", Toast.LENGTH_SHORT).show()
                return@launch
            }
            runCatching { block(file) }.onFailure {
                Toast.makeText(context, "操作失败：${it.message ?: "未知错误"}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun saveOriginal() {
        if (savedLocal == true || actionBusy != null) return
        scope.launch {
            actionBusy = "正在保存…"
            val dir = File(context.cacheDir, "qq_chat_work").apply { mkdirs() }
            val out = File(dir, "qq_orig_${System.nanoTime()}")
            val exported = withContext(Dispatchers.IO) { loader.exportOriginal(item, out) }
            if (!exported) {
                actionBusy = null
                runCatching { out.delete() }
                Toast.makeText(context, "保存失败", Toast.LENGTH_SHORT).show()
                return@launch
            }
            if (withContext(Dispatchers.IO) { QqChatManager.isSaved(context, item) }) {
                actionBusy = null
                savedLocal = true
                onSaved(item)
                runCatching { out.delete() }
                Toast.makeText(context, "已保存过，无需重复保存", Toast.LENGTH_SHORT).show()
                return@launch
            }
            val fmt = withContext(Dispatchers.IO) { QqChatManager.probeImageFormat(out) }
            val ok = saveImageToGallery(context, out, QqChatManager.savedFileName(item, fmt.ext), fmt.mime)
            actionBusy = null
            runCatching { out.delete() }
            if (ok) {
                savedLocal = true
                onSaved(item)
                Toast.makeText(context, "已保存到相册", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(context, "保存失败", Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** 单张图片保存到隐私相册：导出临时文件后写入隐私相册「其它」分组 */
    fun saveToPrivacy() {
        if (savedPrivacy == true || actionBusy != null) return
        scope.launch {
            actionBusy = "正在保存…"
            val dir = File(context.cacheDir, "qq_chat_work").apply { mkdirs() }
            val out = File(dir, "qq_priv_${System.nanoTime()}")
            val exported = withContext(Dispatchers.IO) { loader.exportOriginal(item, out) }
            if (!exported) {
                actionBusy = null
                runCatching { out.delete() }
                Toast.makeText(context, "导出失败，无法保存到隐私相册", Toast.LENGTH_SHORT).show()
                return@launch
            }
            val name = if (item.isVideo) {
                val ext = item.name.substringAfterLast('.', "mp4").lowercase().ifBlank { "mp4" }
                QqChatManager.savedFileName(item, ext)
            } else {
                val fmt = withContext(Dispatchers.IO) { QqChatManager.probeImageFormat(out) }
                QqChatManager.savedFileName(item, fmt.ext)
            }
            vm.saveFilesToPrivacyAlbum(listOf(PrivacyImportFile(out, name, item.isVideo, displayName = item.name))) { ok, _, msg ->
                actionBusy = null
                runCatching { out.delete() }
                // 保存成功或提示已存在时标记为已保存（保存过程本身按内容哈希去重）
                if (ok > 0 || msg.contains("已存在") || msg.contains("已在隐私相册")) {
                    savedPrivacy = true
                }
                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
            }
        }
    }

    val imageContent: @Composable (Modifier) -> Unit = { modifier ->
        Box(
            modifier = modifier
                .clip(RoundedCornerShape(14.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            val bmp = state?.bitmap
            when {
                bmp != null -> Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = item.name,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
                state?.failed == true -> Text(
                    "无法读取该图片",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                else -> CircularProgressIndicator()
            }
            if (state?.loading == true || actionBusy != null) {
                Box(
                    Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.25f)),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                }
            }
            // 左上角选中混淆/解混淆时，图片右下角显示保存处理结果的图标（与其他详情弹窗一致）
            val saveFile = exportFile
            if (mode != null && saveFile != null && exportMode == mode && state?.loading == false) {
                SaveToGalleryButton(
                    file = saveFile,
                    displayName = item.name,
                    mode = mode,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(10.dp),
                )
            }
        }
    }

    val infoContent: @Composable () -> Unit = {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    item.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "大小：${formatQqSize(item.size)} · 修改时间：${formatQqTime(item.modifiedMs)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (state?.obfuscated == true) {
                Text(
                    "已识别为混淆图，可在左上角切换解混淆 / 原图",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Text(
                "位置：${item.path}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val btnPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp)
                FilledTonalButton(
                    onClick = { withExport { file -> setFileAsWallpaper(context, file) } },
                    enabled = actionBusy == null && state != null && !state.loading,
                    contentPadding = btnPadding,
                    modifier = Modifier.height(36.dp),
                ) {
                    Text("设为壁纸", style = MaterialTheme.typography.labelLarge)
                }
                Spacer(Modifier.width(8.dp))
                OutlinedButton(
                    onClick = {
                        withExport { file ->
                            val uri = FileProvider.getUriForFile(
                                context,
                                context.packageName + ".fileprovider",
                                file,
                            )
                            sharePhoto(context, uri.toString())
                        }
                    },
                    enabled = actionBusy == null && state != null && !state.loading,
                    contentPadding = btnPadding,
                    modifier = Modifier.height(36.dp),
                ) {
                    Icon(Icons.Filled.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("分享", style = MaterialTheme.typography.labelLarge)
                }
                Spacer(Modifier.weight(1f))
                val localSaved = savedLocal == true
                val privacySaved = savedPrivacy == true
                val allSaved = localSaved && privacySaved
                // 两个目的地都保存过才整体禁用；否则仍可点开菜单保存到另一个目的地
                Box {
                    TextButton(
                        onClick = { saveMenuExpanded = true },
                        enabled = !allSaved && actionBusy == null && state != null && !state.loading,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        modifier = Modifier.height(36.dp),
                    ) {
                        Text(
                            when {
                                actionBusy == "正在保存…" -> "保存中…"
                                localSaved || privacySaved -> "已保存"
                                else -> "保存到"
                            },
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                    CompactPopupMenu(
                        expanded = saveMenuExpanded,
                        onDismissRequest = { saveMenuExpanded = false },
                    ) {
                        CompactMenuItem(
                            text = if (localSaved) "本地相册 √" else "本地相册",
                            enabled = !localSaved,
                            onClick = {
                                saveMenuExpanded = false
                                saveOriginal()
                            },
                        )
                        CompactMenuItem(
                            text = if (privacySaved) "隐私相册 √" else "隐私相册",
                            enabled = !privacySaved,
                            onClick = {
                                saveMenuExpanded = false
                                saveToPrivacy()
                            },
                        )
                    }
                }
                TextButton(
                    onClick = { confirmDelete = true },
                    enabled = actionBusy == null && state != null && !state.loading,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    colors = androidx.compose.material3.ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error,
                    ),
                    modifier = Modifier.height(36.dp),
                ) {
                    Icon(Icons.Filled.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("删除", style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }

    if (isLandscape) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp)
                .padding(bottom = 10.dp),
        ) {
            imageContent(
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
                infoContent()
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
            imageContent(
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(bottom = 8.dp),
            )
            Spacer(Modifier.height(6.dp))
            infoContent()
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("删除这张${source.shortName}图片？") },
            text = { Text("将从${source.shortName}的聊天图片缓存目录永久删除该文件，聊天记录里对应图片可能无法再查看，且无法恢复。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    if (actionBusy != null) return@TextButton
                    scope.launch {
                        actionBusy = "正在删除…"
                        val deleted = withContext(Dispatchers.IO) {
                            QqChatManager.deleteFiles(listOf(item.path))
                        }
                        actionBusy = null
                        if (item.path in deleted) {
                            loader.evict(item.path)
                            exportFile?.let { runCatching { it.delete() } }
                            exportFile = null
                            Toast.makeText(context, "已删除", Toast.LENGTH_SHORT).show()
                            onDeleted(item)
                        } else {
                            Toast.makeText(context, "删除失败", Toast.LENGTH_SHORT).show()
                        }
                    }
                }) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("取消") }
            },
        )
    }
}

private fun videoMimeType(ext: String): String = when (ext) {
    "webm" -> "video/webm"
    "mkv" -> "video/x-matroska"
    "mov" -> "video/quicktime"
    "3gp" -> "video/3gpp"
    "m4v" -> "video/mp4"
    else -> "video/mp4"
}

private fun formatQqSize(bytes: Long): String = when {
    bytes <= 0L -> "未知"
    bytes >= 1024L * 1024L -> "%.1f MB".format(bytes / 1024.0 / 1024.0)
    bytes >= 1024L -> "%.1f KB".format(bytes / 1024.0)
    else -> "$bytes B"
}

private fun formatQqTime(millis: Long): String =
    if (millis <= 0L) "未知"
    else SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(millis))
