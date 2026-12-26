package com.cangtu.app.ui

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.cangtu.app.data.HiddenPhotoEntity
import com.cangtu.app.data.PhotoCategory
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val HiddenPathsSaver = listSaver<Set<String>, String>(
    save = { it.toList() },
    restore = { it.toSet() },
)

/**
 * 隐私相册：展示已隐藏到 .PrivateAlbum/<分类>/ 的照片（分类信息在隐藏时记录，保持不变），
 * 支持单张（点开大图）或长按多选后恢复到原位置。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PrivateAlbumScreen(vm: AlbumViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val items by vm.hiddenPhotos.collectAsStateWithLifecycle()
    val opProgress by vm.opProgress.collectAsStateWithLifecycle()

    var selectedPaths by rememberSaveable(stateSaver = HiddenPathsSaver) { mutableStateOf(emptySet<String>()) }
    val inSelection = selectedPaths.isNotEmpty()
    var selectedTab by rememberSaveable { mutableStateOf(0) }
    var detailPath by rememberSaveable { mutableStateOf<String?>(null) }
    var restoring by remember { mutableStateOf(false) }
    // 预览图缓存版本号：补生成预览后 +1，让格子重新加载
    var previewTick by remember { mutableStateOf(0) }
    LaunchedEffect(items) {
        if (items.isNotEmpty() && items.any { !hiddenPreviewFile(context, it.mediaId).exists() }) {
            vm.ensureHiddenPreviews { previewTick++ }
        }
    }

    // 列表变化后去掉已不存在的选中项
    LaunchedEffect(items) {
        if (selectedPaths.isNotEmpty()) {
            val alive = items.map { it.hiddenPath }.toSet()
            val filtered = selectedPaths.filter { it in alive }.toSet()
            if (filtered != selectedPaths) selectedPaths = filtered
        }
    }

    // 等待 SAF 目录授权后要继续恢复的路径
    var pendingRestorePaths by remember { mutableStateOf<List<String>?>(null) }

    fun doRestore(paths: List<String>) {
        if (paths.isEmpty() || restoring) return
        restoring = true
        vm.restoreHidden(paths) { _, msg ->
            restoring = false
            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
            selectedPaths = emptySet()
        }
    }

    val treeLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val pending = pendingRestorePaths
        pendingRestorePaths = null
        android.util.Log.i("CangTu", "treeLauncher result uri=$uri pending=${pending?.size}")
        if (uri != null) {
            vm.saveSafTree(uri)
            if (pending != null) doRestore(pending)
        } else {
            Toast.makeText(context, "未授权 Pictures 目录，无法恢复", Toast.LENGTH_SHORT).show()
        }
    }

    var showShizukuDialog by remember { mutableStateOf(false) }

    fun promptSafAuth(paths: List<String>) {
        pendingRestorePaths = paths
        Toast.makeText(context, "请选择 Pictures 目录并点「使用此文件夹」（仅用于读取隐藏文件来恢复）", Toast.LENGTH_LONG).show()
        val initial = Uri.parse("content://com.android.externalstorage.documents/document/primary%3APictures")
        try {
            treeLauncher.launch(initial)
        } catch (e: Exception) {
            pendingRestorePaths = null
            Toast.makeText(context, "无法打开目录选择器：${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    fun restore(paths: List<String>) {
        if (paths.isEmpty() || restoring) return
        if (!vm.canRestoreDirectly()) {
            // 没有 root、也没授权过 SAF：如果 Shizuku 在运行，先问要不要用 Shizuku 授权（可恢复到任意原目录）
            if (vm.hasShizukuService()) {
                pendingRestorePaths = paths
                showShizukuDialog = true
            } else {
                promptSafAuth(paths)
            }
            return
        }
        doRestore(paths)
    }

    BackHandler {
        if (inSelection) selectedPaths = emptySet() else onBack()
    }

    val counts = remember(items) { PhotoCategory.entries.associateWith { c -> items.count { it.photoCategory == c } } }
    val filtered = remember(items, selectedTab) {
        if (selectedTab == 0) items else items.filter { it.photoCategory == PhotoCategory.entries[selectedTab - 1] }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            if (inSelection) "已选 ${selectedPaths.size} 张" else "隐私相册",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            if (inSelection) "点按照片继续选择 · 恢复后回到原位置"
                            else "已隐藏 ${items.size} 张 · 恢复后回到原位置",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = { if (inSelection) selectedPaths = emptySet() else onBack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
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
                    onSelectAll = {
                        val all = filtered.map { it.hiddenPath }.toSet()
                        selectedPaths = if (selectedPaths.size >= all.size && all.isNotEmpty()) emptySet() else all
                    },
                    onInvert = { selectedPaths = filtered.map { it.hiddenPath }.toSet() - selectedPaths },
                    onRestore = { restore(selectedPaths.toList()) },
                    onCancel = { selectedPaths = emptySet() },
                )
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (items.isEmpty()) {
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
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(selected = selectedTab == 0, onClick = { selectedPaths = emptySet(); selectedTab = 0 }, label = { Text("全部 ${items.size}") })
                    PhotoCategory.entries.forEachIndexed { index, category ->
                        FilterChip(
                            selected = selectedTab == index + 1,
                            onClick = { selectedPaths = emptySet(); selectedTab = index + 1 },
                            label = { Text("${category.label} ${counts[category] ?: 0}") },
                        )
                    }
                }
                if (filtered.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("这个分组里没有隐藏的照片", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 112.dp),
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        items(filtered, key = { it.hiddenPath }) { item ->
                            PrivateCell(
                                item = item,
                                previewFile = hiddenPreviewFile(context, item.mediaId),
                                previewKey = "hidden-${item.mediaId}-$previewTick",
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
                }
            }
        }
    }

    OpProgressDialog(opProgress)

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
                    if (p != null) promptSafAuth(p)
                }) { Text("用系统目录授权") }
            },
        )
    }

    val detail = detailPath?.let { p -> items.firstOrNull { it.hiddenPath == p } }
    if (detail != null) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(onDismissRequest = { detailPath = null }, sheetState = sheetState) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 28.dp)) {
                AsyncImage(
                    model = ImageRequest.Builder(context)
                        .data(hiddenPreviewFile(context, detail.mediaId))
                        .memoryCacheKey("hidden-detail-${detail.mediaId}-$previewTick")
                        .build(),
                    contentDescription = detail.displayName,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 160.dp, max = 340.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                )
                Spacer(Modifier.height(14.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CategoryBadge(detail.photoCategory)
                    Text(
                        detail.displayName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text("隐藏位置：${detail.hiddenPath}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("原位置：${detail.originalPath}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    "隐藏时间：${SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(detail.hiddenAt))}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(16.dp))
                Button(
                    onClick = {
                        detailPath = null
                        restore(listOf(detail.hiddenPath))
                    },
                    enabled = !restoring,
                    modifier = Modifier.fillMaxWidth().height(46.dp),
                ) {
                    Text("恢复到原位置")
                }
            }
        }
    }
}

@Composable
private fun PrivateSelectionBar(
    count: Int,
    totalInView: Int,
    onSelectAll: () -> Unit,
    onInvert: () -> Unit,
    onRestore: () -> Unit,
    onCancel: () -> Unit,
) {
    Surface(tonalElevation = 3.dp, shadowElevation = 10.dp) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val compact = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
            TextButton(onClick = onSelectAll, enabled = count < totalInView, contentPadding = compact) { Text("全选") }
            TextButton(onClick = onInvert, contentPadding = compact) { Text("反选") }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onRestore, contentPadding = compact) {
                Text("恢复", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
            }
            TextButton(onClick = onCancel, contentPadding = compact) {
                Text("取消", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** 隐藏照片的预览图（App 私有目录；隐藏后原文件按路径读不到，展示用这份预览） */
private fun hiddenPreviewFile(context: Context, mediaId: Long): File =
    File(File(context.filesDir, "hidden_previews"), "$mediaId.jpg")

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PrivateCell(
    item: HiddenPhotoEntity,
    previewFile: File,
    previewKey: String,
    selected: Boolean,
    selectionMode: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val context = LocalContext.current
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(10.dp))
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
        if (selectionMode) {
            if (selected) {
                Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = 0.22f)))
                Box(Modifier.matchParentSize().border(3.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(10.dp)))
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
