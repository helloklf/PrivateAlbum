package com.cangtu.app.ui

import android.app.Activity
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.cangtu.app.data.PhotoCategory
import com.cangtu.app.data.PhotoEntity
import com.cangtu.app.data.PhotoGroup

/**
 * 首页顶栏的「套图」开关：开启时把手动成套的照片折叠成文件夹卡片，关闭时全部平铺为单图。
 */
@Composable
internal fun GroupDisplayButton(
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val container by animateColorAsState(
        targetValue = if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        label = "groupDisplayButtonBg",
    )
    val contentColor = if (active) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
    Surface(
        onClick = onClick,
        modifier = modifier.height(36.dp),
        shape = RoundedCornerShape(50),
        color = container,
        contentColor = contentColor,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            MenuGroupIcon(iconSize = 17.dp, tint = contentColor)
            Text(
                text = "套图",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
            )
        }
    }
}

/**
 * 首页里的手动套图文件夹卡片：文件夹背景铺满整个宫格，左上角小标签显示套图名称，
 * 右下角显示数量。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PhotoGroupFolderCell(
    group: PhotoGroup,
    cover: PhotoEntity,
    thumbSizePx: Int,
    selectionMode: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val context = LocalContext.current
    val interaction = remember { MutableInteractionSource() }
    var thumbAttempt by remember(cover.uri) { mutableStateOf(0) }
    val scale by animateFloatAsState(
        targetValue = if (selected && selectionMode) 0.90f else 1f,
        label = "groupFolderCellScale",
    )
    val cellShape = RoundedCornerShape(10.dp)
    // 经典鹅黄色文件夹：柔和不刺眼，在深/浅色主题下都能看清文件夹轮廓
    val folderColor = Color(0xFFFFE9A8)
    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .clip(cellShape)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .combinedClickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
                onLongClick = onLongClick,
            ),
    ) {
        // 选中时只缩小文件夹视觉内容，格子本身保持和照片格子一致的大小
        Box(Modifier.matchParentSize().scale(scale)) {
            // 文件夹背景铺满整个宫格
            Box(Modifier.matchParentSize().background(folderColor))
            AsyncImage(
                model = ImageRequest.Builder(context)
                    .data(MediaThumb(Uri.parse(cover.uri), thumbSizePx, thumbAttempt, deobfuscate = cover.obfuscated))
                    .crossfade(false)
                    .build(),
                contentDescription = "套图 ${group.name}，${group.memberIds.size} 张",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .matchParentSize()
                    .padding(5.dp)
                    .clip(RoundedCornerShape(7.dp)),
                onError = { err ->
                    android.util.Log.w("CangTu", "套图封面加载失败 uri=${cover.uri} attempt=$thumbAttempt: ${err.result}")
                    if (thumbAttempt < 2) thumbAttempt++
                },
            )
            // 左上角标签：紧贴文件夹左上边缘，鹅黄色底 + 黑色小字显示套图名称，过长自动省略
            Surface(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .widthIn(min = 32.dp, max = 76.dp),
                shape = RoundedCornerShape(topStart = 0.dp, topEnd = 6.dp, bottomEnd = 6.dp, bottomStart = 0.dp),
                color = folderColor,
                contentColor = Color.Black,
            ) {
                Text(
                    text = group.name,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            // 右下角直接显示数量，底色沿用文件夹鹅黄、黑字
            Surface(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 9.dp, bottom = 9.dp),
                shape = RoundedCornerShape(50),
                color = folderColor,
                contentColor = Color.Black,
            ) {
                Text(
                    text = "${group.memberIds.size}",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                    maxLines = 1,
                )
            }
        }
        if (selectionMode) {
            if (selected) {
                Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = 0.22f)))
                Box(Modifier.matchParentSize().border(3.dp, MaterialTheme.colorScheme.primary, cellShape))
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

/** 手动套图详情：展示套内照片，可改名、换封面、解散套图，点照片看大图 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
internal fun PhotoGroupDetailScreen(
    group: PhotoGroup,
    photos: List<PhotoEntity>,
    vm: AlbumViewModel,
    onBack: () -> Unit,
    onRename: (String) -> Unit,
    onSetCover: (Long) -> Unit,
    onDissolve: () -> Unit,
) {
    val context = LocalContext.current
    val members = remember(photos) {
        photos.sortedWith(compareByDescending<PhotoEntity> { it.dateModified }.thenBy { it.mediaId })
    }
    val photoById = remember(members) { members.associateBy { it.mediaId } }
    val gridState = rememberLazyGridState()
    val thumbSizePx = with(LocalDensity.current) { 144.dp.roundToPx() }

    var selectedId by rememberSaveable { mutableStateOf<Long?>(null) }
    // 套图详情内也支持长按多选：移出套图或批量删除
    var selectedIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    val inSelection = selectedIds.isNotEmpty()
    var showMenu by remember { mutableStateOf(false) }
    var showRename by remember { mutableStateOf(false) }
    var renameText by remember { mutableStateOf("") }
    var showCoverPicker by remember { mutableStateOf(false) }
    var showDissolveConfirm by remember { mutableStateOf(false) }
    var pendingDeleteIds by remember { mutableStateOf<List<Long>>(emptyList()) }

    BackHandler(enabled = selectedId == null) {
        if (inSelection) selectedIds = emptySet() else onBack()
    }

    val deleteLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        val ids = pendingDeleteIds
        pendingDeleteIds = emptyList()
        if (result.resultCode == Activity.RESULT_OK && ids.isNotEmpty()) {
            vm.completeDelete(ids)
            val cur = selectedId
            if (cur != null && cur in ids) selectedId = null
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
                    val cur = selectedId
                    if (cur != null && cur in ids) selectedId = null
                    selectedIds = selectedIds - ids.toSet()
                    Toast.makeText(context, "已删除 $deleted 张", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(context, "删除失败", Toast.LENGTH_SHORT).show()
                }
            },
        )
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
                                text = group.name,
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "${members.size} 张 · 手动套图",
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
                    } else {
                        Box {
                            IconButton(onClick = { showMenu = true }) {
                                Icon(Icons.Filled.MoreVert, contentDescription = "更多操作")
                            }
                            DropdownMenu(
                                expanded = showMenu,
                                onDismissRequest = { showMenu = false },
                                shape = RoundedCornerShape(18.dp),
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                tonalElevation = 0.dp,
                                shadowElevation = 10.dp,
                                modifier = Modifier.width(168.dp),
                            ) {
                                DropdownMenuItem(
                                    text = { Text("重命名") },
                                    onClick = {
                                        showMenu = false
                                        renameText = group.name
                                        showRename = true
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("更换封面") },
                                    onClick = {
                                        showMenu = false
                                        showCoverPicker = true
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("解散套图", color = MaterialTheme.colorScheme.error) },
                                    onClick = {
                                        showMenu = false
                                        showDissolveConfirm = true
                                    },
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
                SelectionBarShell(
                    count = selectedIds.size,
                    totalInView = members.size,
                    onSelectAll = {
                        val all = members.map { it.mediaId }.toSet()
                        selectedIds = if (selectedIds.size >= all.size && all.isNotEmpty()) emptySet() else all
                    },
                    onInvert = { selectedIds = members.map { it.mediaId }.toSet() - selectedIds },
                ) {
                    val compact = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                    TextButton(
                        onClick = {
                            val ids = selectedIds.toList()
                            vm.removePhotosFromGroup(ids) { ok, msg ->
                                if (msg.isNotEmpty()) Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                if (ok) selectedIds = emptySet()
                            }
                        },
                        contentPadding = compact,
                    ) {
                        Text("移出套图", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                    }
                    TextButton(
                        onClick = { deletePhotos(selectedIds.toList()) },
                        contentPadding = compact,
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    ) {
                        Text("删除", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 112.dp),
                state = gridState,
                modifier = Modifier
                    .fillMaxSize()
                    .gridDragSelect(
                        gridState = gridState,
                        currentKeys = members.map { it.mediaId },
                        selected = selectedIds,
                        onSelectedChange = { selectedIds = it },
                    ),
                contentPadding = PaddingValues(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                items(members, key = { it.mediaId }) { photo ->
                    PhotoCell(
                        photo = photo,
                        badgeCategory = photo.effectiveCategory,
                        thumbSizePx = thumbSizePx,
                        showBadge = false,
                        selectionMode = inSelection,
                        selected = photo.mediaId in selectedIds,
                        onClick = {
                            if (inSelection) {
                                selectedIds = if (photo.mediaId in selectedIds) selectedIds - photo.mediaId else selectedIds + photo.mediaId
                            } else {
                                selectedId = photo.mediaId
                            }
                        },
                        onLongClick = { selectedIds = selectedIds + photo.mediaId },
                    )
                }
            }
            FloatingScrollbar(gridState)
        }
    }

    if (showRename) {
        AlertDialog(
            onDismissRequest = { showRename = false },
            title = { Text("重命名套图") },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = { Text("输入套图名称") },
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showRename = false
                        onRename(renameText)
                    },
                    enabled = renameText.isNotBlank(),
                ) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { showRename = false }) { Text("取消") }
            },
        )
    }

    if (showDissolveConfirm) {
        AlertDialog(
            onDismissRequest = { showDissolveConfirm = false },
            title = { Text("解散套图「${group.name}」？") },
            text = { Text("套图里的照片不会被删除或移动，只会恢复为单张展示。") },
            confirmButton = {
                TextButton(onClick = {
                    showDissolveConfirm = false
                    onDissolve()
                    onBack()
                }) { Text("解散套图", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { showDissolveConfirm = false }) { Text("取消") }
            },
        )
    }

    if (showCoverPicker) {
        val maxHeight = (LocalConfiguration.current.screenHeightDp * 0.58f).dp
        ModalBottomSheet(
            onDismissRequest = { showCoverPicker = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            sheetMaxWidth = LocalConfiguration.current.screenWidthDp.dp,
        ) {
            Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
                Text(
                    "选择封面",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(bottom = 10.dp),
                )
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 88.dp),
                    modifier = Modifier.fillMaxWidth().heightIn(max = maxHeight),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    items(members, key = { it.mediaId }) { photo ->
                        val isCover = photo.mediaId == group.coverMediaId
                        val cellShape = RoundedCornerShape(10.dp)
                        Box(
                            modifier = Modifier
                                .aspectRatio(1f)
                                .clip(cellShape)
                                .background(MaterialTheme.colorScheme.surfaceVariant)
                                .then(
                                    if (isCover) {
                                        Modifier.border(2.5.dp, MaterialTheme.colorScheme.primary, cellShape)
                                    } else {
                                        Modifier
                                    },
                                )
                                .combinedClickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = {
                                        onSetCover(photo.mediaId)
                                        showCoverPicker = false
                                    },
                                    onLongClick = {
                                        onSetCover(photo.mediaId)
                                        showCoverPicker = false
                                    },
                                ),
                        ) {
                            AsyncImage(
                                model = ImageRequest.Builder(context)
                                    .data(MediaThumb(Uri.parse(photo.uri), thumbSizePx, deobfuscate = photo.obfuscated))
                                    .crossfade(false)
                                    .build(),
                                contentDescription = photo.displayName,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                            if (isCover) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(5.dp)
                                        .size(20.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.primary),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        Icons.Filled.Check,
                                        contentDescription = "当前封面",
                                        tint = MaterialTheme.colorScheme.onPrimary,
                                        modifier = Modifier.size(13.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    val selectedPhoto = selectedId?.let { photoById[it] }
    if (selectedPhoto != null && !inSelection) {
        PhotoDetailSheet(
            photos = members,
            currentMediaId = selectedPhoto.mediaId,
            onDismiss = { selectedId = null },
            onSetLabel = { mediaId, label -> vm.setUserLabel(mediaId, label) },
            onCurrentChange = { selectedId = it.mediaId },
            onDelete = { photo -> deletePhotos(listOf(photo.mediaId)) },
        )
    }
}
