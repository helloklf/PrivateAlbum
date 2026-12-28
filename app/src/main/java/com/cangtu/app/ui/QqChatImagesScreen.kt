package com.cangtu.app.ui

import android.graphics.Bitmap
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cangtu.app.data.QqChatImage
import com.cangtu.app.data.QqChatImageLoader
import com.cangtu.app.data.QqChatManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** QQ 聊天图片排序方式 */
private enum class QqSort(val label: String, val defaultDescending: Boolean) {
    MODIFIED("修改时间", true),
    SIZE("文件大小", true),
}

/** 形状筛选：长图 = 高/宽 ≥ 4:3；宽图 = 宽/高 ≥ 4:3；方形 = 宽高相等；其它 = 其余 */
private enum class ShapeFilter(val label: String) {
    ALL("全部"),
    TALL("长图"),
    WIDE("宽图"),
    SQUARE("方形"),
    OTHER("其它"),
}

/** 文件大小筛选 */
private enum class SizeFilter(val label: String, val description: String) {
    ALL("全部", "不限大小"),
    TINY("非常小", "0 ~ 100K"),
    SMALL("较小", "100K ~ 500K"),
    MEDIUM("中等", "500K ~ 2M"),
    LARGE("较大", "2M ~ 5M"),
    HUGE("非常大", "5M 及以上"),
}

private const val SIZE_KB = 1024L
private const val SIZE_MB = 1024L * 1024L

private fun matchesShape(item: QqChatImage, filter: ShapeFilter): Boolean {
    if (filter == ShapeFilter.ALL) return true
    val w = item.width.toLong()
    val h = item.height.toLong()
    if (w <= 0 || h <= 0) return filter == ShapeFilter.OTHER
    return when (filter) {
        ShapeFilter.ALL -> true
        ShapeFilter.SQUARE -> w == h
        ShapeFilter.TALL -> h * 3 >= w * 4
        ShapeFilter.WIDE -> w * 3 >= h * 4
        ShapeFilter.OTHER -> w != h && h * 3 < w * 4 && w * 3 < h * 4
    }
}

private fun matchesSize(item: QqChatImage, filter: SizeFilter): Boolean = when (filter) {
    SizeFilter.ALL -> true
    SizeFilter.TINY -> item.size < 100 * SIZE_KB
    SizeFilter.SMALL -> item.size >= 100 * SIZE_KB && item.size < 500 * SIZE_KB
    SizeFilter.MEDIUM -> item.size >= 500 * SIZE_KB && item.size < 2 * SIZE_MB
    SizeFilter.LARGE -> item.size >= 2 * SIZE_MB && item.size < 5 * SIZE_MB
    SizeFilter.HUGE -> item.size >= 5 * SIZE_MB
}

/** QQ 聊天图片查看页（需要 root）：网格浏览、混淆识别/解混淆、排序、多选保存/删除 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QqChatImagesScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val loader = remember { QqChatImageLoader(context.applicationContext) }

    var images by remember { mutableStateOf<List<QqChatImage>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var viewing by remember { mutableStateOf<QqChatImage?>(null) }
    var selectedPaths by remember { mutableStateOf(emptySet<String>()) }
    var sortName by rememberSaveable { mutableStateOf(QqSort.MODIFIED.name) }
    var sortDescending by rememberSaveable { mutableStateOf(true) }
    var shapeName by rememberSaveable { mutableStateOf(ShapeFilter.ALL.name) }
    var sizeName by rememberSaveable { mutableStateOf(SizeFilter.ALL.name) }
    var confirmDelete by remember { mutableStateOf(false) }
    var busyText by remember { mutableStateOf<String?>(null) }
    var sizeMenuExpanded by remember { mutableStateOf(false) }

    val sort = QqSort.entries.firstOrNull { it.name == sortName } ?: QqSort.MODIFIED
    val shapeFilter = ShapeFilter.entries.firstOrNull { it.name == shapeName } ?: ShapeFilter.ALL
    val sizeFilter = SizeFilter.entries.firstOrNull { it.name == sizeName } ?: SizeFilter.ALL
    val filteredImages = remember(images, shapeFilter, sizeFilter) {
        images.orEmpty().filter { matchesShape(it, shapeFilter) && matchesSize(it, sizeFilter) }
    }
    val sizeCounts = remember(images, shapeFilter) {
        val shaped = images.orEmpty().filter { matchesShape(it, shapeFilter) }
        SizeFilter.entries.associateWith { filter -> shaped.count { matchesSize(it, filter) } }
    }
    val sortedImages = remember(filteredImages, sort, sortDescending) {
        val sorted = when (sort) {
            QqSort.MODIFIED -> filteredImages.sortedBy { it.modifiedMs }
            QqSort.SIZE -> filteredImages.sortedBy { it.size }
        }
        if (sortDescending) sorted.asReversed() else sorted
    }
    val inSelection = selectedPaths.isNotEmpty()

    LaunchedEffect(Unit) {
        val list = withContext(Dispatchers.IO) {
            runCatching { QqChatManager.listImages() }.getOrElse { emptyList() }
        }
        images = list
        if (list.isEmpty()) {
            error = "没有找到 QQ 聊天图片\n目录：${QqChatManager.CHATPIC_DIR}\n\n" +
                "请确认手机已 root，且 QQ 目录 chatraw / chatimg 下有图片。"
        }
    }

    BackHandler(enabled = true) {
        when {
            viewing != null -> viewing = null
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
            val outDir = File(context.cacheDir, "qq_chat_work").apply { mkdirs() }
            targets.forEachIndexed { index, item ->
                busyText = "正在保存 ${index + 1}/${targets.size}…"
                val out = File(outDir, "qq_save_${System.nanoTime()}.jpg")
                val exported = loader.exportJpeg(item, out)
                if (exported) {
                    val saved = saveImageToGallery(context, out, "QQ_${item.name}.jpg")
                    if (saved) ok++
                }
                runCatching { out.delete() }
            }
            busyText = null
            if (thenClear) selectedPaths = emptySet()
            Toast.makeText(
                context,
                if (ok == targets.size) "已保存 $ok 张到相册" else "已保存 $ok 张，失败 ${targets.size - ok} 张",
                Toast.LENGTH_SHORT,
            ).show()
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
                                if (inSelection) "已选 ${selectedPaths.size} 张" else "QQ 聊天图片",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                            )
                            val imgCount = images?.size
                            val subtitle = when {
                                inSelection -> "点按照片继续选择 · 点左上角取消"
                                imgCount == null -> "正在扫描 QQ 聊天目录…"
                                imgCount == 0 -> "未找到图片"
                                shapeFilter != ShapeFilter.ALL || sizeFilter != SizeFilter.ALL ->
                                    "筛选 ${filteredImages.size} / 共 $imgCount 张"
                                else -> "共 $imgCount 张 · 原图 + 聊天图"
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
                                viewing != null -> viewing = null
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
                                    modifier = Modifier.width(256.dp),
                                ) {
                                    Text(
                                        "按文件大小筛选",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.padding(start = 18.dp, end = 18.dp, top = 8.dp, bottom = 2.dp),
                                    )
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
                        TextButton(
                            onClick = { saveSelected(thenClear = true) },
                            enabled = busyText == null,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        ) {
                            Text("保存", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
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
            val list = images
            when {
                list == null -> Box(
                    Modifier.fillMaxSize().padding(padding),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }
                list.isEmpty() -> Box(
                    Modifier.fillMaxSize().padding(padding).padding(horizontal = 32.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = error ?: "没有找到 QQ 聊天图片",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium,
                        textAlign = TextAlign.Center,
                    )
                }
                else -> Column(Modifier.fillMaxSize().padding(padding)) {
                    // 形状筛选标签 + 右侧排序按钮（与首页/隐私相册分组栏布局一致）
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ShapeFilter.entries.forEach { filter ->
                                QqFilterPill(
                                    label = filter.label,
                                    selected = shapeFilter == filter,
                                    onClick = {
                                        shapeName = filter.name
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
                            active = sort != QqSort.MODIFIED || !sortDescending,
                            options = QqSort.entries.map { SortOption(it.name, it.label, it == sort) },
                            onSelectOption = { key ->
                                val picked = QqSort.entries.firstOrNull { it.name == key }
                                if (picked != null && picked != sort) {
                                    sortName = picked.name
                                    sortDescending = picked.defaultDescending
                                }
                            },
                            onDescendingChange = { sortDescending = it },
                        )
                    }
                    if (sortedImages.isEmpty()) {
                        Box(
                            Modifier.fillMaxWidth().weight(1f),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                "当前筛选条件下没有图片",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    } else {
                        LazyVerticalGrid(
                            columns = GridCells.Adaptive(minSize = 112.dp),
                            modifier = Modifier.fillMaxWidth().weight(1f),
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
                                    onClick = {
                                        if (inSelection) {
                                            selectedPaths = if (item.path in selectedPaths) {
                                                selectedPaths - item.path
                                            } else {
                                                selectedPaths + item.path
                                            }
                                        } else {
                                            viewing = item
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

        viewing?.let { item ->
            QqChatImageViewer(item = item, loader = loader, onClose = { viewing = null })
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("删除选中的 ${selectedPaths.size} 张图片？") },
            text = {
                Text("将从 QQ 的聊天图片缓存目录永久删除这些文件，聊天记录里对应图片可能无法再查看，且无法恢复。")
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
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    var bitmap by remember(item.path) { mutableStateOf(loader.cached(item.path)) }
    var obfuscated by remember(item.path) { mutableStateOf(loader.isObfuscated(item.path) == true) }
    var failed by remember(item.path) { mutableStateOf(false) }
    LaunchedEffect(item.path) {
        if (bitmap == null) {
            val bmp = loader.loadThumb(item)
            if (bmp != null) bitmap = bmp else failed = true
        }
        obfuscated = loader.isObfuscated(item.path) == true
    }
    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(10.dp))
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
        if (obfuscated) {
            Text(
                "混淆",
                color = MaterialTheme.colorScheme.onPrimary,
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(4.dp)
                    .clip(RoundedCornerShape(50))
                    .background(MaterialTheme.colorScheme.primary)
                    .padding(horizontal = 6.dp, vertical = 1.dp),
            )
        }
        if (selectionMode) {
            if (selected) {
                Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = 0.22f)))
                Box(
                    Modifier
                        .matchParentSize()
                        .border(3.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(10.dp)),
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

@Composable
private fun QqChatImageViewer(
    item: QqChatImage,
    loader: QqChatImageLoader,
    onClose: () -> Unit,
) {
    var bitmap by remember(item.path) { mutableStateOf<Bitmap?>(null) }
    var obfuscated by remember(item.path) { mutableStateOf(loader.isObfuscated(item.path) == true) }
    var failed by remember(item.path) { mutableStateOf(false) }
    LaunchedEffect(item.path) {
        val bmp = loader.loadFull(item)
        if (bmp != null) {
            bitmap = bmp
            obfuscated = loader.isObfuscated(item.path) == true
        } else {
            failed = true
        }
    }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        val bmp = bitmap
        when {
            bmp != null -> Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = item.name,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().statusBarsPadding().padding(vertical = 52.dp),
            )
            failed -> Text(
                "无法读取该图片",
                color = Color.White,
                modifier = Modifier.align(Alignment.Center),
            )
            else -> CircularProgressIndicator(
                color = Color.White,
                modifier = Modifier.align(Alignment.Center),
            )
        }
        IconButton(
            onClick = onClose,
            modifier = Modifier.align(Alignment.TopStart).statusBarsPadding().padding(8.dp),
        ) {
            Icon(Icons.Filled.Close, contentDescription = "关闭", tint = Color.White)
        }
        val caption = if (obfuscated) "${item.name} · 已识别为混淆图，已解混淆显示" else item.name
        Text(
            caption,
            color = Color.White.copy(alpha = 0.85f),
            style = MaterialTheme.typography.bodySmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(Color.Black.copy(alpha = 0.45f))
                .padding(horizontal = 16.dp, vertical = 10.dp),
        )
    }
}
