package com.cangtu.app.ui

import android.app.Activity
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.cangtu.app.AppFeatures
import com.cangtu.app.analysis.SimilarResults
import com.cangtu.app.data.PhotoCategory
import com.cangtu.app.data.PhotoEntity
import com.cangtu.app.data.PhotoGroup
import kotlinx.coroutines.launch
import java.util.Locale

/** 相似图片页的「设置分组」候选：视频不参与图片分类 */
private val SIMILAR_IMAGE_CATEGORIES = PhotoCategory.entries.filter { it != PhotoCategory.VIDEO }

/** 相似图片页顶部的三个匹配维度标签页 */
private enum class SimilarTab(val label: String, val hint: String) {
    TIME("拍摄时间", "前后 4 小时内拍摄"),
    PLACE("拍摄地点", "同一地点拍摄"),
    CONTENT("画面内容", "画面内容相似"),
}

/** 相似图片页的排序方式（比首页多一个默认的「相关度」，其余字段与首页一致） */
private enum class SimilarSort(val label: String, val defaultDescending: Boolean) {
    RELATED("相关度", true),
    MODIFIED("修改时间", true),
    TAKEN("拍摄时间", true),
    FILE_NAME("文件名", false),
    FILE_SIZE("文件大小", true),
}

// 相似图片页排序方式持久化（与首页排序互不影响）
private const val KEY_SIMILAR_SORT = "similar_sort"
private const val KEY_SIMILAR_SORT_DESC = "similar_sort_desc"

/** 对匹配结果排序：源图由调用方固定置顶，这里只排匹配到的其他照片；「相关度」保持、反转各维度的原始相关度顺序 */
private fun sortSimilarPhotos(
    items: List<PhotoEntity>,
    sort: SimilarSort,
    descending: Boolean,
): List<PhotoEntity> {
    if (sort == SimilarSort.RELATED) return if (descending) items else items.reversed()
    val primary = when (sort) {
        SimilarSort.MODIFIED -> compareBy<PhotoEntity> { it.dateModified }
        SimilarSort.TAKEN -> compareBy<PhotoEntity> { it.dateTaken }
        SimilarSort.FILE_NAME -> compareBy<PhotoEntity> { it.displayName.lowercase(Locale.getDefault()) }
        SimilarSort.FILE_SIZE -> compareBy<PhotoEntity> { it.size }
        SimilarSort.RELATED -> error("related handled above")
    }
    val directed = if (descending) primary.reversed() else primary
    return items.sortedWith(directed)
}

/** 某个标签页（匹配维度）的展示数据 */
private class SimilarPageData(
    val tab: SimilarTab,
    /** 源图是否具备该维度的匹配条件（拍摄时间 / GPS / 画面特征） */
    val supported: Boolean,
    /** 匹配到的其他照片（不含源图） */
    val matched: List<PhotoEntity>,
    /** 列表展示的照片：源图在最前 + 匹配结果 */
    val photos: List<PhotoEntity>,
    val ids: List<Long>,
)

/**
 * 相似图片临时图集（全屏蒙层，不持久化）：
 * 顶部标签页按「拍摄时间 / 拍摄地点 / 画面内容」分别展示不同匹配条件得到的结果，支持左右滑动切换；
 * 源图自身始终排在最前并高亮标记「当前」；
 * 可点开大图横滑查看，长按/横滑多选后组成图集、并入图集或设置分组。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
internal fun SimilarImagesScreen(
    vm: AlbumViewModel,
    source: PhotoEntity,
    photoById: Map<Long, PhotoEntity>,
    photoGroups: List<PhotoGroup>,
    onBack: () -> Unit,
    onFindSimilar: (PhotoEntity) -> Unit,
) {
    val context = LocalContext.current
    val thumbSizePx = with(LocalDensity.current) { 144.dp.roundToPx() }
    val embedProgress by vm.embeddingProgress.collectAsStateWithLifecycle()
    // 排序方式：持久化保存在设置里，默认按相关度
    val prefs = remember { context.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE) }
    var similarSortName by remember {
        mutableStateOf(prefs.getString(KEY_SIMILAR_SORT, SimilarSort.RELATED.name) ?: SimilarSort.RELATED.name)
    }
    val similarSort = SimilarSort.entries.firstOrNull { it.name == similarSortName } ?: SimilarSort.RELATED
    var similarSortDescending by remember {
        mutableStateOf(
            prefs.getBoolean(KEY_SIMILAR_SORT_DESC, similarSort.defaultDescending),
        )
    }
    fun updateSimilarSort(name: String, descending: Boolean) {
        similarSortName = name
        similarSortDescending = descending
        prefs.edit()
            .putString(KEY_SIMILAR_SORT, name)
            .putBoolean(KEY_SIMILAR_SORT_DESC, descending)
            .apply()
    }

    // 未安装识别引擎插件时没有视觉模型，只提供「拍摄时间 / 拍摄地点」两个依赖元数据的标签页
    val hasEngine = AppFeatures.hasRecognitionEngine
    val availableTabs = remember(hasEngine) {
        if (hasEngine) {
            SimilarTab.entries.toList()
        } else {
            listOf(SimilarTab.TIME, SimilarTab.PLACE)
        }
    }
    // 默认标签：相机照片看「拍摄时间」；有引擎时普通图片看「画面内容」，无引擎有地点时看「拍摄地点」
    val defaultTab = when {
        source.dateTaken > 0L -> SimilarTab.TIME
        hasEngine -> SimilarTab.CONTENT
        source.hasLocation -> SimilarTab.PLACE
        else -> SimilarTab.TIME
    }
    val defaultTrack = availableTabs.indexOf(defaultTab).coerceAtLeast(0)
    val pagerState = rememberPagerState(initialPage = defaultTrack, pageCount = { availableTabs.size })
    val scope = rememberCoroutineScope()
    val pageGridStates = List(availableTabs.size) { rememberLazyGridState() }

    var loading by remember { mutableStateOf(true) }
    var groups by remember { mutableStateOf(SimilarResults()) }
    LaunchedEffect(source.mediaId) {
        loading = true
        groups = vm.findSimilarResults(source.mediaId)
        loading = false
    }

    // 每张照片所属图集（同一张照片只属于一个图集）
    val albumByPhoto = remember(photoGroups) {
        buildMap<Long, String> {
            for (g in photoGroups) {
                for (id in g.memberIds) put(id, g.name)
            }
        }
    }

    // 三个标签页各自的展示数据（源图始终置顶；结果按 id 从实时照片表取，删除/隐藏后自动消失）
    val pageData = availableTabs.map { tab ->
        val tabIds = when (tab) {
            SimilarTab.TIME -> groups.time
            SimilarTab.PLACE -> groups.place
            SimilarTab.CONTENT -> groups.content
        }
        val supported = when (tab) {
            SimilarTab.TIME -> source.dateTaken > 0L
            SimilarTab.PLACE -> source.hasLocation
            SimilarTab.CONTENT -> source.embedding != null
        }
        val rawMatched = remember(tabIds, photoById) { tabIds.mapNotNull { photoById[it] } }
        val matched = remember(rawMatched, similarSort, similarSortDescending) {
            sortSimilarPhotos(rawMatched, similarSort, similarSortDescending)
        }
        val photos = remember(source.mediaId, matched, photoById) {
            val src = photoById[source.mediaId] ?: source
            listOf(src) + matched.filter { it.mediaId != src.mediaId }
        }
        SimilarPageData(
            tab = tab,
            supported = supported,
            matched = matched,
            photos = photos,
            ids = remember(photos) { photos.map { it.mediaId } },
        )
    }
    val tabCounts = pageData.map { if (it.supported) it.photos.size else 0 }
    val current = pageData[pagerState.currentPage.coerceIn(0, pageData.lastIndex)]

    var selectedIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    val inSelection = selectedIds.isNotEmpty()
    var selectedDetailId by remember { mutableStateOf<Long?>(null) }
    // 当前正在压缩裁剪的图片
    var cropCompressTarget by remember { mutableStateOf<PhotoEntity?>(null) }
    var detailOrder by remember { mutableStateOf<List<Long>>(emptyList()) }
    var pendingDeleteIds by remember { mutableStateOf<List<Long>>(emptyList()) }

    // 横向滑动切换标签页时清空选择并关闭详情
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.currentPage }.collect {
            selectedIds = emptySet()
            selectedDetailId = null
        }
    }
    // 切换排序方式后各标签页回到顶部
    LaunchedEffect(similarSortName, similarSortDescending) {
        pageGridStates.forEach { it.scrollToItem(0) }
    }

    // 当前照片已不在结果里时顺着打开时的顺序切到下一张，避免大图弹窗闪一下关闭
    LaunchedEffect(current.ids) {
        val cur = selectedDetailId
        if (cur != null && cur !in current.ids) {
            val idx = detailOrder.indexOf(cur)
            selectedDetailId = if (idx >= 0) detailOrder.drop(idx + 1).firstOrNull { it in current.ids } else null
        }
        detailOrder = current.ids
    }

    fun selectTab(index: Int) {
        if (index !in availableTabs.indices) return
        selectedIds = emptySet()
        selectedDetailId = null
        scope.launch {
            // 相邻标签页平滑滑动过去，跨页时直接跳转
            if (kotlin.math.abs(index - pagerState.currentPage) <= 1) {
                pagerState.animateScrollToPage(index)
            } else {
                pagerState.scrollToPage(index)
            }
        }
    }

    var groupMenuExpanded by remember { mutableStateOf(false) }
    var categoryMenuExpanded by remember { mutableStateOf(false) }
    var showMoveDialog by remember { mutableStateOf(false) }

    val deleteLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        val ids = pendingDeleteIds
        pendingDeleteIds = emptyList()
        if (result.resultCode == Activity.RESULT_OK && ids.isNotEmpty()) {
            vm.completeDelete(ids)
            val cur = selectedDetailId
            if (cur != null && cur in ids) selectedDetailId = null
            selectedIds = selectedIds - ids.toSet()
            Toast.makeText(context, "已将 ${ids.size} 张移入回收站", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(context, "已取消", Toast.LENGTH_SHORT).show()
        }
    }

    fun deletePhotos(ids: List<Long>) {
        if (ids.isEmpty()) return
        pendingDeleteIds = ids
        vm.requestDelete(
            ids = ids,
            onSystemConfirm = { sender ->
                try {
                    deleteLauncher.launch(IntentSenderRequest.Builder(sender).build())
                } catch (e: Exception) {
                    pendingDeleteIds = emptyList()
                    Toast.makeText(context, "无法打开系统回收站确认弹窗", Toast.LENGTH_SHORT).show()
                }
            },
            onResult = { deleted ->
                pendingDeleteIds = emptyList()
                if (deleted > 0) {
                    val cur = selectedDetailId
                    if (cur != null && cur in ids) selectedDetailId = null
                    selectedIds = selectedIds - ids.toSet()
                    Toast.makeText(context, "已删除 $deleted 张", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(context, "删除失败", Toast.LENGTH_SHORT).show()
                }
            },
        )
    }

    BackHandler(enabled = selectedDetailId == null) {
        if (inSelection) selectedIds = emptySet() else onBack()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        if (inSelection) {
                            Text(
                                text = "已选 ${selectedIds.size} 张",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = "点按照片继续选择 · 横向滑动框选 / 取消",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        } else {
                            Text(
                                text = "相似图片",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = when {
                                    loading -> "正在查找…"
                                    !current.supported -> when (current.tab) {
                                        SimilarTab.TIME -> "这张照片没有拍摄时间"
                                        SimilarTab.PLACE -> "这张照片没有拍摄地点信息"
                                        SimilarTab.CONTENT -> "这张照片还没有画面特征"
                                    }
                                    current.matched.isEmpty() -> "没有找到其他相似照片"
                                    else -> "${current.photos.size} 张 · ${current.tab.hint}"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = {
                        if (inSelection) selectedIds = emptySet() else onBack()
                    }) {
                        Icon(
                            if (inSelection) Icons.Filled.Close else Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = if (inSelection) "取消选择" else "返回",
                        )
                    }
                },
                actions = {
                    if (inSelection) {
                        IconButton(onClick = { selectedIds = emptySet() }) {
                            Icon(Icons.Filled.Close, contentDescription = "取消选择")
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
            )
        },
        bottomBar = {
            if (inSelection) {
                SelectionBarShell(
                    count = selectedIds.size,
                    totalInView = current.photos.size,
                    onSelectAll = {
                        val all = current.ids.toSet()
                        selectedIds = if (selectedIds.size >= all.size && all.isNotEmpty()) emptySet() else all
                    },
                    onInvert = null,
                    leadingAction = {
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
                                    enabled = selectedIds.size >= 2,
                                    onClick = {
                                        groupMenuExpanded = false
                                        val ids = selectedIds.toList()
                                        vm.createPhotoGroup(ids) { ok, msg ->
                                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                            if (ok) selectedIds = emptySet()
                                        }
                                    },
                                )
                                CompactMenuItem(
                                    text = "并入图集",
                                    enabled = photoGroups.isNotEmpty(),
                                    onClick = {
                                        groupMenuExpanded = false
                                        showMoveDialog = true
                                    },
                                )
                                CompactMenuItem(
                                    text = "设置分组",
                                    onClick = {
                                        groupMenuExpanded = false
                                        categoryMenuExpanded = true
                                    },
                                )
                            }
                            // 「设置分组」二级菜单：选择具体分组
                            CompactPopupMenu(
                                expanded = categoryMenuExpanded,
                                onDismissRequest = { categoryMenuExpanded = false },
                            ) {
                                SIMILAR_IMAGE_CATEGORIES.forEach { category ->
                                    CompactMenuItem(
                                        text = category.label,
                                        dotColor = category.badgeColor,
                                        onClick = {
                                            categoryMenuExpanded = false
                                            val ids = selectedIds.toList()
                                            vm.setUserLabels(ids, category) { ok, msg ->
                                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                                if (ok) selectedIds = emptySet()
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    },
                ) {
                    TextButton(
                        onClick = { selectedIds = emptySet() },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Text("取消", color = MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            // 顶部分组标签页：与首页分类标签页同样式（两行：名称 + 数量，可滑动）+ 右侧排序按钮
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    SimilarTabBar(
                        labels = availableTabs.map { it.label },
                        counts = tabCounts,
                        selected = pagerState.currentPage,
                        onSelect = { selectTab(it) },
                    )
                }
                VerticalDivider(
                    modifier = Modifier.height(22.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f),
                )
                SortMenuButton(
                    label = similarSort.label,
                    descending = similarSortDescending,
                    options = SimilarSort.entries.map {
                        SortOption(it.name, it.label, it == similarSort)
                    },
                    onSelectOption = { key ->
                        val picked = SimilarSort.entries.firstOrNull { it.name == key }
                        if (picked != null && picked != similarSort) {
                            updateSimilarSort(picked.name, picked.defaultDescending)
                        }
                    },
                    onDescendingChange = { updateSimilarSort(similarSortName, it) },
                )
            }
            // 画面内容维度依赖后台补建的 CLIP 特征索引，没建完时提示结果可能不完整
            if (current.tab == SimilarTab.CONTENT && embedProgress.indexing && embedProgress.total > 0) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
                    LinearProgressIndicator(
                        progress = { embedProgress.done.toFloat() / embedProgress.total.coerceAtLeast(1) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        "正在建立相似索引 ${embedProgress.done} / ${embedProgress.total}，画面相似的结果可能还不完整",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxWidth().weight(1f),
            ) { page ->
                val data = pageData[page]
                val gridState = pageGridStates[page]
                Box(Modifier.fillMaxSize()) {
                    when {
                        loading -> Column(
                            modifier = Modifier.align(Alignment.Center),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            CircularProgressIndicator()
                            Spacer(Modifier.height(12.dp))
                            Text(
                                "正在查找相似图片…",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        !data.supported -> Column(
                            modifier = Modifier.align(Alignment.Center).padding(horizontal = 32.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            val (title, sub) = when (data.tab) {
                                SimilarTab.TIME -> "这张照片没有拍摄时间" to "相机拍摄的照片才会记录拍摄时间，无法按时间匹配"
                                SimilarTab.PLACE -> "这张照片没有拍摄地点信息" to "照片没有记录 GPS 位置或未授予读取拍摄地点权限，无法按地点匹配"
                                SimilarTab.CONTENT -> "这张照片还没有画面特征" to "相似索引正在建立或图片无法读取，暂时无法按画面内容匹配"
                            }
                            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            Spacer(Modifier.height(6.dp))
                            Text(
                                sub,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                        }
                        else -> {
                            LazyVerticalGrid(
                                columns = GridCells.Adaptive(minSize = 112.dp),
                                state = gridState,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .gridDragSelect(
                                        gridState = gridState,
                                        currentKeys = data.ids,
                                        selected = selectedIds,
                                        onSelectedChange = { selectedIds = it },
                                    ),
                                contentPadding = PaddingValues(4.dp),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                items(data.photos, key = { it.mediaId }) { photo ->
                                    PhotoCell(
                                        photo = photo,
                                        badgeCategory = photo.effectiveCategory,
                                        thumbSizePx = thumbSizePx,
                                        showBadge = true,
                                        selectionMode = inSelection,
                                        selected = photo.mediaId in selectedIds,
                                        albumName = albumByPhoto[photo.mediaId],
                                        highlightLabel = if (photo.mediaId == source.mediaId) "当前" else null,
                                        onClick = {
                                            if (inSelection) {
                                                selectedIds = if (photo.mediaId in selectedIds) {
                                                    selectedIds - photo.mediaId
                                                } else {
                                                    selectedIds + photo.mediaId
                                                }
                                            } else {
                                                detailOrder = data.ids
                                                selectedDetailId = photo.mediaId
                                            }
                                        },
                                        onLongClick = {
                                            selectedIds = selectedIds + photo.mediaId
                                        },
                                    )
                                }
                            }
                            FloatingScrollbar(gridState)
                        }
                    }
                }
            }
        }
    }

    if (showMoveDialog) {
        MoveToGroupSheet(
            groups = photoGroups,
            photoById = photoById,
            selectedCount = selectedIds.size,
            onDismiss = { showMoveDialog = false },
            onConfirm = { targetId ->
                val ids = selectedIds.toList()
                showMoveDialog = false
                vm.addPhotosToGroup(targetId, ids) { ok, msg ->
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                    if (ok) selectedIds = emptySet()
                }
            },
        )
    }

    // 当前照片被删掉/移走后本帧先顺延到下一张，避免大图弹窗闪一下关闭
    val effectiveSelectedId = selectedDetailId?.let { cur ->
        if (cur in current.ids) {
            cur
        } else {
            val idx = detailOrder.indexOf(cur)
            if (idx >= 0) detailOrder.drop(idx + 1).firstOrNull { it in current.ids } else null
        }
    }
    val selectedPhoto = effectiveSelectedId?.let { photoById[it] }
    if (selectedPhoto != null && !inSelection) {
        PhotoDetailSheet(
            photos = current.photos,
            currentMediaId = selectedPhoto.mediaId,
            onDismiss = { selectedDetailId = null },
            onSetLabel = { mediaId, label -> vm.setUserLabel(mediaId, label) },
            onCurrentChange = { selectedDetailId = it.mediaId },
            onDelete = { photo -> deletePhotos(listOf(photo.mediaId)) },
            onCropCompress = { photo ->
                selectedDetailId = null
                cropCompressTarget = photo
            },
            onFindSimilar = { photo ->
                selectedDetailId = null
                onFindSimilar(photo)
            },
        )
    }
    cropCompressTarget?.let { photo ->
        CropCompressScreen(photo = photo, vm = vm, onClose = { cropCompressTarget = null })
    }
}

/** 相似图片页顶部分组标签页：样式与首页 CategoryTabs 一致（两行名称+数量、横向可滚动、底部细分隔线） */
@Composable
private fun SimilarTabBar(
    labels: List<String>,
    counts: List<Int>,
    selected: Int,
    onSelect: (Int) -> Unit,
) {
    val scrollState = rememberScrollState()
    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(scrollState),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            labels.forEachIndexed { index, label ->
                val isSelected = index == selected
                Column(
                    modifier = Modifier
                        .clickable { onSelect(index) }
                        .padding(horizontal = 13.dp, vertical = 5.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                        color = if (isSelected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                    )
                    Text(
                        text = (counts.getOrNull(index) ?: 0).toString(),
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                        color = if (isSelected) {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.85f)
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f)
                        },
                        maxLines = 1,
                    )
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
    }
}

/** 「并入图集」选择弹窗：用文件夹卡片列出已有图集，选中后确认 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MoveToGroupSheet(
    groups: List<PhotoGroup>,
    photoById: Map<Long, PhotoEntity>,
    selectedCount: Int,
    onDismiss: () -> Unit,
    onConfirm: (groupId: Long) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val maxHeight = (LocalConfiguration.current.screenHeightDp * 0.72f).dp
    val thumbSizePx = with(LocalDensity.current) { 144.dp.roundToPx() }
    var targetId by remember { mutableStateOf<Long?>(null) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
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
                "将选中的 $selectedCount 张照片并入所选图集",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp, bottom = 10.dp),
            )
            if (groups.isEmpty()) {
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
                    items(groups, key = { it.id }) { group ->
                        val cover = photoById[group.coverMediaId]
                            ?: photoById[group.memberIds.firstOrNull()]
                        if (cover != null) {
                            Box(Modifier.fillMaxWidth()) {
                                PhotoGroupFolderCell(
                                    group = group,
                                    cover = cover,
                                    thumbSizePx = thumbSizePx,
                                    selectionMode = true,
                                    selected = targetId == group.id,
                                    onClick = { targetId = if (targetId == group.id) null else group.id },
                                    onLongClick = { targetId = group.id },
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
                TextButton(onClick = onDismiss) { Text("取消") }
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = { targetId?.let(onConfirm) },
                    enabled = targetId != null,
                ) { Text("确定") }
            }
        }
    }
}
