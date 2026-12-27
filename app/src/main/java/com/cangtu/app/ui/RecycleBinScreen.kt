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
import com.cangtu.app.data.TrashedPhoto

private val TrashSelectedSaver = listSaver<Set<Long>, Long>(
    save = { it.toList() },
    restore = { it.toSet() },
)

/** 等待系统确认弹窗返回的操作 */
private data class TrashAction(val ids: List<Long>, val restore: Boolean)

/**
 * 应用内回收站：列出由本 App 移入系统回收站的照片（Android 11+），
 * 支持"恢复"（createTrashRequest false）和"彻底删除"（createDeleteRequest），两者都会弹系统确认框。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecycleBinScreen(vm: AlbumViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val items by vm.trashed.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.refreshTrash() }

    var selectedIds by rememberSaveable(stateSaver = TrashSelectedSaver) { mutableStateOf(emptySet<Long>()) }
    val gridState = rememberLazyGridState()
    // 列表刷新后去掉已经不存在的选中项
    LaunchedEffect(items) {
        if (selectedIds.isNotEmpty()) {
            val alive = items.map { it.mediaId }.toSet()
            val filtered = selectedIds.filter { it in alive }.toSet()
            if (filtered != selectedIds) selectedIds = filtered
        }
    }
    var pendingAction by remember { mutableStateOf<TrashAction?>(null) }
    var showPurgeConfirm by remember { mutableStateOf(false) }

    val confirmLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        val action = pendingAction
        pendingAction = null
        if (result.resultCode == Activity.RESULT_OK && action != null) {
            selectedIds = emptySet()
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
        val ids = selectedIds.toList()
        if (ids.isEmpty()) return
        vm.requestRestore(
            ids = ids,
            onSystemConfirm = { sender ->
                pendingAction = TrashAction(ids, restore = true)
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
        val ids = selectedIds.toList()
        if (ids.isEmpty()) return
        vm.requestPurge(
            ids = ids,
            onSystemConfirm = { sender ->
                pendingAction = TrashAction(ids, restore = false)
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
        if (selectedIds.isNotEmpty()) selectedIds = emptySet() else onBack()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("回收站", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Text(
                            text = "藏图删掉的照片先放这里 · 30 天内可恢复，超期系统自动清理",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = {
                        if (selectedIds.isNotEmpty()) selectedIds = emptySet() else onBack()
                    }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    if (selectedIds.isNotEmpty()) {
                        IconButton(onClick = { selectedIds = emptySet() }) {
                            Icon(Icons.Filled.Close, contentDescription = "取消选择")
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
            )
        },
        bottomBar = {
            if (selectedIds.isNotEmpty()) {
                SelectionBarShell(
                    count = selectedIds.size,
                    totalInView = items.size,
                    onSelectAll = {
                        val all = items.map { it.mediaId }.toSet()
                        selectedIds = if (selectedIds.size >= all.size && all.isNotEmpty()) emptySet() else all
                    },
                    onInvert = { selectedIds = items.map { it.mediaId }.toSet() - selectedIds },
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
            if (items.isEmpty()) {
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
                            "在藏图里删除的照片会先移到这里，30 天内可以恢复；超过 30 天由系统自动清理。",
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
                        if (selectedIds.isNotEmpty()) {
                            "已选 ${selectedIds.size} 张 · 点按照片继续选择 · 横向滑动框选 / 取消"
                        } else {
                            "共 ${items.size} 张 · 点按或横向滑动选择"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                }
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 112.dp),
                    state = gridState,
                    modifier = Modifier
                        .fillMaxSize()
                        .gridDragSelect(
                            gridState = gridState,
                            currentKeys = items.map { it.mediaId },
                            selected = selectedIds,
                            onSelectedChange = { selectedIds = it },
                            requireExistingSelection = false,
                        ),
                    contentPadding = PaddingValues(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    items(items, key = { it.mediaId }) { photo ->
                        TrashCell(
                            photo = photo,
                            selected = photo.mediaId in selectedIds,
                            onClick = {
                                selectedIds = if (photo.mediaId in selectedIds) {
                                    selectedIds - photo.mediaId
                                } else {
                                    selectedIds + photo.mediaId
                                }
                            },
                            onLongClick = { selectedIds = selectedIds + photo.mediaId },
                        )
                    }
                }
            }
        }
    }

    if (showPurgeConfirm && selectedIds.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { showPurgeConfirm = false },
            title = { Text("彻底删除 ${selectedIds.size} 张照片？") },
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
    photo: TrashedPhoto,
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
            model = ImageRequest.Builder(context).data(photo.uri).crossfade(true).build(),
            contentDescription = photo.displayName,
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
