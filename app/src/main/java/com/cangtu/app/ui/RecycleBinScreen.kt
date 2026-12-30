package com.cangtu.app.ui

import android.app.Activity
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.pager.HorizontalPager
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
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
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.cangtu.app.data.HiddenPhotoEntity
import com.cangtu.app.data.TrashedPhoto
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val TrashSelectedSaver = listSaver<Set<String>, String>(
    // 选中上万项时不能塞进 saved instance state（会触发 TransactionTooLargeException 崩溃），超量时不恢复选中
    save = { if (it.size <= 200) it.toList() else emptyList() },
    restore = { it.toSet() },
)

/** 系统一次确认弹窗最多处理的 URI 数（Android 限制，超过会请求失败） */
private const val SYSTEM_TRASH_BATCH = 2000

/** 等待系统确认弹窗返回的操作；remaining 为后续批次，doneBefore 为之前批次已处理数量 */
private data class TrashAction(
    val ids: List<Long>,
    val restore: Boolean,
    val remaining: List<Long> = emptyList(),
    val doneBefore: Int = 0,
)

/** 回收站条目：系统回收站里的相册照片，或隐私相册回收站里下载来源的照片 */
private sealed interface TrashEntry {
    val key: String
    data class System(val photo: TrashedPhoto) : TrashEntry {
        override val key: String get() = "s:${photo.mediaId}"
    }
    data class Hidden(val item: HiddenPhotoEntity) : TrashEntry {
        override val key: String get() = "h:${item.hiddenPath}"
    }
}

private fun hiddenTrashPreviewFile(context: android.content.Context, mediaId: Long): File =
    File(File(context.filesDir, "hidden_previews"), "$mediaId.jpg")

/**
 * 应用内回收站：
 * - 系统回收站：由本 App 移入系统回收站的照片（Android 11+），恢复/彻底删除都会弹系统确认框；
 * - 隐私相册回收站：从云端下载的照片在云端被删除后静默移到这里，保留 30 天，可直接恢复回隐私相册或彻底删除。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecycleBinScreen(vm: AlbumViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val sysItems by vm.trashed.collectAsStateWithLifecycle()
    val hiddenTrash by vm.hiddenTrash.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.refreshTrash() }

    val entries = remember(sysItems, hiddenTrash) {
        sysItems.map { TrashEntry.System(it) } + hiddenTrash.map { TrashEntry.Hidden(it) }
    }

    var selectedKeys by rememberSaveable(stateSaver = TrashSelectedSaver) { mutableStateOf(emptySet<String>()) }
    val gridState = rememberLazyGridState()
    // 详情弹窗当前展示的条目 key；null 表示未打开
    var detailKey by rememberSaveable { mutableStateOf<String?>(null) }
    // 列表刷新后去掉已经不存在的选中项 / 关闭已失效的详情
    LaunchedEffect(entries) {
        if (selectedKeys.isNotEmpty()) {
            val alive = entries.map { it.key }.toSet()
            val filtered = selectedKeys.filter { it in alive }.toSet()
            if (filtered != selectedKeys) selectedKeys = filtered
        }
        if (detailKey != null && entries.none { it.key == detailKey }) detailKey = null
    }
    var pendingAction by remember { mutableStateOf<TrashAction?>(null) }
    var nextSystemAction by remember { mutableStateOf<TrashAction?>(null) }
    // 待确认彻底删除的条目（选中删除 / 详情删除 / 一键清空共用）
    var purgeRequest by remember { mutableStateOf<List<TrashEntry>?>(null) }

    val confirmLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        val action = pendingAction
        pendingAction = null
        if (result.resultCode == Activity.RESULT_OK && action != null) {
            if (action.restore) {
                // 部分机型从系统回收站恢复后不会自动刷新媒体库：主动扫描恢复后的原路径
                val pathById = sysItems.associate { it.mediaId to it.originalPath }
                val restoredPaths = action.ids.mapNotNull { pathById[it] }
                if (restoredPaths.isNotEmpty()) vm.scanRestoredMediaPaths(restoredPaths)
            }
            val doneNow = action.doneBefore + action.ids.size
            if (action.remaining.isNotEmpty()) {
                // 一次确认弹窗最多 2000 张，继续处理下一批（已处理的先移出选中）
                selectedKeys = selectedKeys - action.ids.map { "s:$it" }.toSet()
                val nextBatch = action.remaining.take(SYSTEM_TRASH_BATCH)
                val rest = action.remaining.drop(SYSTEM_TRASH_BATCH)
                nextSystemAction = TrashAction(nextBatch, action.restore, rest, doneNow)
            } else {
                selectedKeys = emptySet()
                vm.refreshTrash()
                val msg = if (action.restore) {
                    "已恢复 $doneNow 张，可在相册中查看"
                } else {
                    "已彻底删除 $doneNow 张"
                }
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            }
        } else {
            if (action != null && action.doneBefore > 0) {
                vm.refreshTrash()
                Toast.makeText(
                    context,
                    (if (action.restore) "已恢复 ${action.doneBefore} 张" else "已删除 ${action.doneBefore} 张") + "，其余已取消",
                    Toast.LENGTH_SHORT,
                ).show()
            } else {
                Toast.makeText(context, "已取消", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun requestSystemAction(action: TrashAction) {
        val onConfirm: (android.content.IntentSender) -> Unit = { sender ->
            pendingAction = action
            try {
                confirmLauncher.launch(IntentSenderRequest.Builder(sender).build())
            } catch (e: Exception) {
                pendingAction = null
                Toast.makeText(context, "无法打开系统确认弹窗", Toast.LENGTH_SHORT).show()
            }
        }
        val onError: (String) -> Unit = { msg ->
            val lead = if (action.restore) "恢复失败" else "删除失败"
            val prefix = if (action.doneBefore > 0) {
                (if (action.restore) "已恢复 ${action.doneBefore} 张；" else "已删除 ${action.doneBefore} 张；")
            } else ""
            Toast.makeText(context, "$prefix$lead：$msg", Toast.LENGTH_SHORT).show()
        }
        if (action.restore) {
            vm.requestRestore(action.ids, onSystemConfirm = onConfirm, onError = onError)
        } else {
            vm.requestPurge(action.ids, onSystemConfirm = onConfirm, onError = onError)
        }
    }

    LaunchedEffect(nextSystemAction) {
        val action = nextSystemAction ?: return@LaunchedEffect
        nextSystemAction = null
        requestSystemAction(action)
    }

    fun startSystemAction(sysIds: List<Long>, restore: Boolean) {
        if (sysIds.isEmpty()) return
        val firstBatch = sysIds.take(SYSTEM_TRASH_BATCH)
        val rest = sysIds.drop(SYSTEM_TRASH_BATCH)
        requestSystemAction(TrashAction(firstBatch, restore, rest, doneBefore = 0))
    }

    fun startRestoreEntries(targets: List<TrashEntry>) {
        if (targets.isEmpty()) return
        val hidden = targets.mapNotNull { (it as? TrashEntry.Hidden)?.item }
        val sysIds = targets.mapNotNull { (it as? TrashEntry.System)?.photo?.mediaId }
        if (hidden.isNotEmpty()) {
            val hiddenKeys = targets.filterIsInstance<TrashEntry.Hidden>().map { it.key }.toSet()
            selectedKeys = selectedKeys - hiddenKeys
            vm.restoreHiddenTrash(hidden.map { it.hiddenPath }) { n ->
                if (n > 0) Toast.makeText(context, "已恢复 $n 张到隐私相册", Toast.LENGTH_SHORT).show()
            }
        }
        startSystemAction(sysIds, restore = true)
    }

    fun startPurgeEntries(targets: List<TrashEntry>) {
        if (targets.isEmpty()) return
        val hidden = targets.mapNotNull { (it as? TrashEntry.Hidden)?.item }
        val sysIds = targets.mapNotNull { (it as? TrashEntry.System)?.photo?.mediaId }
        if (hidden.isNotEmpty()) {
            val hiddenKeys = targets.filterIsInstance<TrashEntry.Hidden>().map { it.key }.toSet()
            selectedKeys = selectedKeys - hiddenKeys
            vm.purgeHiddenTrash(hidden.map { it.hiddenPath }) { _, msg ->
                if (msg.isNotBlank()) Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            }
        }
        startSystemAction(sysIds, restore = false)
    }

    fun startRestore() {
        startRestoreEntries(entries.filter { it.key in selectedKeys })
    }

    // 选择状态下按返回 = 取消选择；否则退出回收站
    BackHandler {
        when {
            selectedKeys.isNotEmpty() -> selectedKeys = emptySet()
            detailKey != null -> detailKey = null
            else -> onBack()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("回收站", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Text(
                            text = if (hiddenTrash.isEmpty()) "30 天内可恢复，超期系统自动清理" else "30 天内可恢复，超期自动清理",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = {
                        if (selectedKeys.isNotEmpty()) selectedKeys = emptySet() else onBack()
                    }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    if (selectedKeys.isNotEmpty()) {
                        IconButton(onClick = { selectedKeys = emptySet() }) {
                            Icon(Icons.Filled.Close, contentDescription = "取消选择")
                        }
                    } else if (entries.isNotEmpty()) {
                        // 浏览态右上角一键清空整个回收站（包括系统回收站与隐私相册回收站）；
                        // 按钮样式与首页右上角设置按钮一致：带背景的圆形图标按钮
                        FilledTonalIconButton(
                            onClick = { purgeRequest = entries },
                            modifier = Modifier.padding(end = 4.dp).size(40.dp),
                            colors = IconButtonDefaults.filledTonalIconButtonColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            ),
                        ) {
                            Icon(
                                Icons.Filled.Delete,
                                contentDescription = "一键清空",
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
            )
        },
        bottomBar = {
            if (selectedKeys.isNotEmpty()) {
                SelectionBarShell(
                    count = selectedKeys.size,
                    totalInView = entries.size,
                    onSelectAll = {
                        val all = entries.map { it.key }.toSet()
                        selectedKeys = if (selectedKeys.size >= all.size && all.isNotEmpty()) emptySet() else all
                    },
                    onInvert = { selectedKeys = entries.map { it.key }.toSet() - selectedKeys },
                ) {
                    val compact = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                    TextButton(onClick = { startRestore() }, contentPadding = compact) {
                        Text("恢复", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                    }
                    TextButton(onClick = {
                        purgeRequest = entries.filter { it.key in selectedKeys }
                    }, contentPadding = compact) {
                        Text("彻底删除", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (entries.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(horizontal = 32.dp),
                    ) {
                        Icon(
                            Icons.Filled.Delete,
                            contentDescription = null,
                            modifier = Modifier.size(56.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                        )
                        Spacer(Modifier.height(12.dp))
                        Text("回收站是空的", style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "30 天内可以恢复；超过 30 天由系统自动清理。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            } else {
                Box(Modifier.fillMaxSize()) {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 112.dp),
                        state = gridState,
                        modifier = Modifier
                            .fillMaxSize()
                            .gridDragSelect(
                                gridState = gridState,
                                currentKeys = entries.map { it.key },
                                selected = selectedKeys,
                                onSelectedChange = { selectedKeys = it },
                            ),
                        contentPadding = PaddingValues(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        items(entries, key = { it.key }) { entry ->
                            val selected = entry.key in selectedKeys
                            val selectionMode = selectedKeys.isNotEmpty()
                            val onClick = {
                                if (selectionMode) {
                                    selectedKeys = if (selected) selectedKeys - entry.key else selectedKeys + entry.key
                                } else {
                                    detailKey = entry.key
                                }
                            }
                            val onLongClick = { selectedKeys = selectedKeys + entry.key }
                            when (entry) {
                                is TrashEntry.System -> TrashCell(
                                    model = entry.photo.uri,
                                    label = entry.photo.displayName,
                                    selectionMode = selectionMode,
                                    selected = selected,
                                    onClick = onClick,
                                    onLongClick = onLongClick,
                                )
                                is TrashEntry.Hidden -> TrashCell(
                                    model = hiddenTrashPreviewFile(context, entry.item.mediaId),
                                    label = entry.item.displayName,
                                    selectionMode = selectionMode,
                                    selected = selected,
                                    onClick = onClick,
                                    onLongClick = onLongClick,
                                )
                            }
                        }
                    }
                    FloatingScrollbar(gridState)
                }
            }
        }
    }

    val detail = detailKey
    if (detail != null && entries.isNotEmpty()) {
        TrashDetailSheet(
            entries = entries,
            initialKey = detail,
            onDismiss = { detailKey = null },
            onRestore = { entry ->
                detailKey = null
                startRestoreEntries(listOf(entry))
            },
            onPurge = { entry ->
                detailKey = null
                purgeRequest = listOf(entry)
            },
        )
    }

    purgeRequest?.let { targets ->
        if (targets.isNotEmpty()) {
            val clearAll = selectedKeys.isEmpty() && targets.size == entries.size
            AlertDialog(
                onDismissRequest = { purgeRequest = null },
                title = {
                    Text(
                        if (clearAll) "彻底清空回收站？"
                        else "彻底删除 ${targets.size} 张照片？",
                    )
                },
                text = {
                    Text(
                        if (clearAll) "回收站内 ${targets.size} 张照片将被永久删除，无法恢复。"
                        else "这些照片将被永久删除，无法恢复。",
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        purgeRequest = null
                        startPurgeEntries(targets)
                    }) { Text("彻底删除", color = MaterialTheme.colorScheme.error) }
                },
                dismissButton = { TextButton(onClick = { purgeRequest = null }) { Text("取消") } },
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TrashCell(
    model: Any?,
    label: String,
    selectionMode: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val context = LocalContext.current
    val scale by animateFloatAsState(
        targetValue = if (selectionMode && selected) 0.90f else 1f,
        label = "trashCellScale",
    )
    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
    ) {
        AsyncImage(
            model = ImageRequest.Builder(context).data(model).crossfade(true).build(),
            contentDescription = label,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize().scale(scale),
        )
        if (selectionMode && selected) {
            Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = 0.22f)))
            Box(
                Modifier
                    .matchParentSize()
                    .border(3.dp, MaterialTheme.colorScheme.primary),
            )
        }
        if (selectionMode) {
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

/** 回收站详情弹窗：左右滑动浏览各条目，展示图片与来源/大小/时间等信息，可直接恢复或彻底删除 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
private fun TrashDetailSheet(
    entries: List<TrashEntry>,
    initialKey: String,
    onDismiss: () -> Unit,
    onRestore: (TrashEntry) -> Unit,
    onPurge: (TrashEntry) -> Unit,
) {
    if (entries.isEmpty()) return
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.screenWidthDp > configuration.screenHeightDp
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val startIndex = remember { entries.indexOfFirst { it.key == initialKey }.coerceAtLeast(0) }
    val pagerState = rememberPagerState(initialPage = startIndex) { entries.size }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        sheetMaxWidth = configuration.screenWidthDp.dp,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.90f),
        ) {
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize(),
                pageSpacing = 16.dp,
            ) { page ->
                val entry = entries.getOrNull(page) ?: return@HorizontalPager
                TrashDetailPage(
                    entry = entry,
                    isLandscape = isLandscape,
                    onRestore = { onRestore(entry) },
                    onPurge = { onPurge(entry) },
                )
            }
            if (entries.size > 1) {
                Text(
                    "${pagerState.currentPage + 1} / ${entries.size}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(end = 20.dp, top = 2.dp),
                )
            }
        }
    }
}

@Composable
private fun TrashDetailPage(
    entry: TrashEntry,
    isLandscape: Boolean,
    onRestore: () -> Unit,
    onPurge: () -> Unit,
) {
    val context = LocalContext.current
    val model: Any? = when (entry) {
        is TrashEntry.System -> entry.photo.uri
        is TrashEntry.Hidden -> hiddenTrashPreviewFile(context, entry.item.mediaId)
    }
    val name = when (entry) {
        is TrashEntry.System -> entry.photo.displayName
        is TrashEntry.Hidden -> entry.item.displayName
    }
    val imageContent: @Composable (Modifier) -> Unit = { modifier ->
        Box(
            modifier = modifier
                .clip(RoundedCornerShape(14.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            AsyncImage(
                model = ImageRequest.Builder(context).data(model).crossfade(true).build(),
                contentDescription = name,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
    val infoContent: @Composable () -> Unit = {
        Column {
            Text(
                name,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(6.dp))
            when (entry) {
                is TrashEntry.System -> {
                    val p = entry.photo
                    TrashInfoLine("来源", "系统回收站")
                    if (p.width > 0 && p.height > 0) TrashInfoLine("尺寸", "${p.width} × ${p.height}")
                    TrashInfoLine("大小", formatTrashSize(p.size))
                    TrashInfoLine("修改时间", formatTrashDate(p.dateModified))
                    p.originalPath?.let { TrashInfoLine("原路径", it) }
                }
                is TrashEntry.Hidden -> {
                    val h = entry.item
                    TrashInfoLine("来源", "隐私相册回收站")
                    TrashInfoLine("分组", h.photoCategory.label)
                    TrashInfoLine("大小", formatTrashSize(h.size))
                    TrashInfoLine(
                        "移入回收站",
                        formatTrashDate(if (h.trashedAt > 0) h.trashedAt else h.hiddenAt),
                    )
                    TrashInfoLine("位置", h.hiddenPath)
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                FilledTonalButton(
                    onClick = onRestore,
                    modifier = Modifier.weight(1f).height(40.dp),
                ) {
                    Text("恢复", style = MaterialTheme.typography.labelLarge)
                }
                OutlinedButton(
                    onClick = onPurge,
                    modifier = Modifier.weight(1f).height(40.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) {
                    Text("彻底删除", style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
    if (isLandscape) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp)
                .padding(bottom = 12.dp),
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
                    .padding(bottom = 12.dp),
            )
            infoContent()
        }
    }
}

@Composable
private fun TrashInfoLine(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(
            "$label：",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            value,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

private fun formatTrashSize(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> String.format(Locale.ROOT, "%.2f MB", bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0)
    bytes > 0 -> "$bytes B"
    else -> "未知"
}

private fun formatTrashDate(millis: Long): String =
    if (millis <= 0) "未知" else SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(millis))
