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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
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

private val TrashSelectedSaver = listSaver<Set<String>, String>(
    save = { it.toList() },
    restore = { it.toSet() },
)

/** 等待系统确认弹窗返回的操作 */
private data class TrashAction(val ids: List<Long>, val restore: Boolean)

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
    // 列表刷新后去掉已经不存在的选中项
    LaunchedEffect(entries) {
        if (selectedKeys.isNotEmpty()) {
            val alive = entries.map { it.key }.toSet()
            val filtered = selectedKeys.filter { it in alive }.toSet()
            if (filtered != selectedKeys) selectedKeys = filtered
        }
    }
    var pendingAction by remember { mutableStateOf<TrashAction?>(null) }
    var showPurgeConfirm by remember { mutableStateOf(false) }

    val confirmLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        val action = pendingAction
        pendingAction = null
        if (result.resultCode == Activity.RESULT_OK && action != null) {
            selectedKeys = emptySet()
            vm.refreshTrash()
            val msg = if (action.restore) {
                "已恢复 ${action.ids.size} 张，可在相册中查看"
            } else {
                "已彻底删除 ${action.ids.size} 张"
            }
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(context, "已取消", Toast.LENGTH_SHORT).show()
        }
    }

    fun startRestore() {
        val selected = entries.filter { it.key in selectedKeys }
        val hidden = selected.mapNotNull { (it as? TrashEntry.Hidden)?.item }
        val sysIds = selected.mapNotNull { (it as? TrashEntry.System)?.photo?.mediaId }
        if (hidden.isNotEmpty()) {
            val hiddenKeys = selected.filterIsInstance<TrashEntry.Hidden>().map { it.key }.toSet()
            selectedKeys = selectedKeys - hiddenKeys
            vm.restoreHiddenTrash(hidden.map { it.hiddenPath }) { n ->
                if (n > 0) Toast.makeText(context, "已恢复 $n 张到隐私相册", Toast.LENGTH_SHORT).show()
            }
        }
        if (sysIds.isEmpty()) return
        vm.requestRestore(
            ids = sysIds,
            onSystemConfirm = { sender ->
                pendingAction = TrashAction(sysIds, restore = true)
                try {
                    confirmLauncher.launch(IntentSenderRequest.Builder(sender).build())
                } catch (e: Exception) {
                    pendingAction = null
                    Toast.makeText(context, "无法打开系统确认弹窗", Toast.LENGTH_SHORT).show()
                }
            },
            onError = { msg -> Toast.makeText(context, "恢复失败：$msg", Toast.LENGTH_SHORT).show() },
        )
    }

    fun startPurge() {
        val selected = entries.filter { it.key in selectedKeys }
        val hidden = selected.mapNotNull { (it as? TrashEntry.Hidden)?.item }
        val sysIds = selected.mapNotNull { (it as? TrashEntry.System)?.photo?.mediaId }
        if (hidden.isNotEmpty()) {
            val hiddenKeys = selected.filterIsInstance<TrashEntry.Hidden>().map { it.key }.toSet()
            selectedKeys = selectedKeys - hiddenKeys
            vm.purgeHiddenTrash(hidden.map { it.hiddenPath }) { _, msg ->
                if (msg.isNotBlank()) Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            }
        }
        if (sysIds.isEmpty()) return
        vm.requestPurge(
            ids = sysIds,
            onSystemConfirm = { sender ->
                pendingAction = TrashAction(sysIds, restore = false)
                try {
                    confirmLauncher.launch(IntentSenderRequest.Builder(sender).build())
                } catch (e: Exception) {
                    pendingAction = null
                    Toast.makeText(context, "无法打开系统确认弹窗", Toast.LENGTH_SHORT).show()
                }
            },
            onError = { msg -> Toast.makeText(context, "删除失败：$msg", Toast.LENGTH_SHORT).show() },
        )
    }

    // 选择状态下按返回 = 取消选择；否则退出回收站
    BackHandler {
        if (selectedKeys.isNotEmpty()) selectedKeys = emptySet() else onBack()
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
                    TextButton(onClick = { showPurgeConfirm = true }, contentPadding = compact) {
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
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        if (selectedKeys.isNotEmpty()) {
                            "已选 ${selectedKeys.size} 张 · 点按照片继续选择 · 横向滑动框选 / 取消"
                        } else {
                            "共 ${entries.size} 张 · 点按或横向滑动选择"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                }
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
                                requireExistingSelection = false,
                            ),
                        contentPadding = PaddingValues(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        items(entries, key = { it.key }) { entry ->
                            val selected = entry.key in selectedKeys
                            val onClick = {
                                selectedKeys = if (selected) selectedKeys - entry.key else selectedKeys + entry.key
                            }
                            val onLongClick = { selectedKeys = selectedKeys + entry.key }
                            when (entry) {
                                is TrashEntry.System -> TrashCell(
                                    model = entry.photo.uri,
                                    label = entry.photo.displayName,
                                    selected = selected,
                                    onClick = onClick,
                                    onLongClick = onLongClick,
                                )
                                is TrashEntry.Hidden -> TrashCell(
                                    model = hiddenTrashPreviewFile(context, entry.item.mediaId),
                                    label = entry.item.displayName,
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

    if (showPurgeConfirm && selectedKeys.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { showPurgeConfirm = false },
            title = { Text("彻底删除 ${selectedKeys.size} 张照片？") },
            text = { Text("这些照片将被永久删除，无法恢复。") },
            confirmButton = {
                TextButton(onClick = {
                    showPurgeConfirm = false
                    startPurge()
                }) { Text("彻底删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { showPurgeConfirm = false }) { Text("取消") } },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TrashCell(
    model: Any?,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val context = LocalContext.current
    val scale by animateFloatAsState(targetValue = if (selected) 0.90f else 1f, label = "trashCellScale")
    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
    ) {
        AsyncImage(
            model = ImageRequest.Builder(context).data(model).crossfade(true).build(),
            contentDescription = label,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize().scale(scale),
        )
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
