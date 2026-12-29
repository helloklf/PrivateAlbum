package com.cangtu.app.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.widget.Toast
import android.widget.VideoView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerSnapDistance
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.cangtu.app.AppFeatures
import com.cangtu.app.data.ImageObfuscator
import com.cangtu.app.data.PhotoCategory
import com.cangtu.app.data.PhotoEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun PhotoDetailSheet(
    photos: List<PhotoEntity>,
    currentMediaId: Long,
    onDismiss: () -> Unit,
    onSetLabel: (mediaId: Long, label: PhotoCategory?) -> Unit,
    onCurrentChange: (PhotoEntity) -> Unit,
    onDelete: (PhotoEntity) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.screenWidthDp > configuration.screenHeightDp
    val startIndex = remember {
        photos.indexOfFirst { it.mediaId == currentMediaId }.coerceAtLeast(0)
    }
    val pagerState = rememberPagerState(initialPage = startIndex) { photos.size }
    // 快速滑动最多也只切一张，避免甩一下跳过十几张
    val pagerFling = PagerDefaults.flingBehavior(
        state = pagerState,
        pagerSnapDistance = PagerSnapDistance.atMost(1),
    )

    // 横滑停稳后通知外层更新选中项（外层按 id 取最新的 PhotoEntity，保证校正/分析结果实时刷新）
    LaunchedEffect(pagerState, photos.size) {
        snapshotFlow { pagerState.settledPage }.collect { page ->
            photos.getOrNull(page)?.let(onCurrentChange)
        }
    }

    // 混淆/解混淆菜单：对当前显示的原图做一次指定方向的变换，处理后可下载保存到相册
    val scope = rememberCoroutineScope()
    val preview = rememberObfuscatePreviewState()
    fun selectObfuscate(photo: PhotoEntity, mode: ObfuscateMode) {
        val key = photo.mediaId.toString()
        if (preview.isBusy(key) || preview.modeOf(key) == mode) return
        preview.setMode(key, mode)
        if (preview.hasCached(key, mode)) return
        preview.setBusy(key, true)
        scope.launch {
            val dir = File(context.cacheDir, "obfuscated").apply { mkdirs() }
            val out = File(dir, "view_gallery_${photo.mediaId}_${mode.fileSuffix}.jpg")
            val uri = Uri.parse(photo.uri)
            val ok = preview.transformAndStore(key, mode, out) {
                ImageObfuscator.decodeBitmap(context, uri)
            }
            if (!ok) {
                Toast.makeText(context, "${mode.label}失败，图片可能无法读取", Toast.LENGTH_SHORT).show()
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        // 横屏时让弹窗铺满屏幕宽度，左右并排才够用
        sheetMaxWidth = configuration.screenWidthDp.dp,
        dragHandle = {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .blockSheetSwipe()
                    .padding(top = 6.dp, bottom = 4.dp),
            ) {
                val currentPhoto = photos.getOrNull(pagerState.currentPage)
                val currentKey = currentPhoto?.mediaId?.toString()
                val activeMode = currentKey?.let { preview.modeOf(it) }
                val busy = currentKey != null && preview.isBusy(currentKey)
                Row(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .padding(start = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // 视频没有混淆/分类概念，用与混淆按钮同尺寸（32dp）的「视频」标记占位，保持顶部高度与分辨率的起始位置和图片详情一致
                    if (currentPhoto != null && currentPhoto.isVideo) {
                        Box(
                            modifier = Modifier.size(32.dp),
                            contentAlignment = Alignment.Center,
                        ) {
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
                            activeMode = activeMode,
                            busy = busy,
                            enabled = currentPhoto != null,
                            onSelect = { mode -> currentPhoto?.let { selectObfuscate(it, mode) } },
                            onShowOriginal = { currentKey?.let { preview.showOriginal(it) } },
                        )
                    }
                    if (currentPhoto != null && currentPhoto.width > 0 && currentPhoto.height > 0) {
                        Text(
                            "${currentPhoto.width} × ${currentPhoto.height}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 2.dp),
                        )
                    }
                }
                if (photos.size > 1) {
                    Text(
                        "${pagerState.currentPage + 1} / ${photos.size}",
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
        // 弹窗在独立 Dialog 窗口里，主界面的状态栏隐藏管不到这里；在弹窗窗口里按横竖屏统一隐藏/显示状态栏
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
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.90f)
                .blockSheetSwipe(),
        ) {
        HorizontalPager(
            state = pagerState,
            flingBehavior = pagerFling,
            // 固定为屏幕高度的 90%：弹窗顶部贴近但不顶到状态栏
            modifier = Modifier.fillMaxSize(),
            pageSpacing = 16.dp,
        ) { page ->
            val photo = photos.getOrNull(page) ?: return@HorizontalPager
            val photoUri = remember(photo.uri) { Uri.parse(photo.uri) }
            var fullPath by remember(photoUri) { mutableStateOf<String?>(null) }
            LaunchedEffect(photoUri) { fullPath = mediaFullPath(context, photoUri) }
            // 扫描阶段已识别出混淆图（obfuscated 标记），打开详情时自动解混淆显示
            val autoKey = photo.mediaId.toString()
            LaunchedEffect(photoUri) {
                if (photo.isVideo) return@LaunchedEffect
                if (preview.hasAutoChecked(autoKey)) return@LaunchedEffect
                preview.markAutoChecked(autoKey)
                if (photo.obfuscated && preview.modeOf(autoKey) == null) {
                    selectObfuscate(photo, ObfuscateMode.DEOBFUSCATE)
                }
            }

            if (isLandscape) {
                // 横屏：左侧照片，右侧信息 + 操作按钮（可上下滚动）
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 20.dp)
                        .padding(bottom = 10.dp),
                ) {
                    val pageKey = photo.mediaId.toString()
                    val pageMode = preview.modeOf(pageKey)
                    PhotoMediaBox(
                        photo = photo,
                        context = context,
                        overrideFile = preview.transformedFile(pageKey),
                        overrideMode = pageMode,
                        modifier = Modifier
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
                        PhotoPageInfo(
                            photo = photo,
                            context = context,
                            fullPath = fullPath,
                            onSetLabel = onSetLabel,
                            onDelete = onDelete,
                            activeMode = pageMode,
                            transformedFile = preview.transformedFile(pageKey),
                        )
                        Spacer(Modifier.height(4.dp))
                    }
                }
            } else {
                // 竖屏：图片占满顶部到信息区之间的全部剩余高度，尽量利用空间
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 20.dp)
                        .padding(bottom = 14.dp),
                ) {
                    val pageKey = photo.mediaId.toString()
                    val pageMode = preview.modeOf(pageKey)
                    PhotoMediaBox(
                        photo = photo,
                        context = context,
                        overrideFile = preview.transformedFile(pageKey),
                        overrideMode = pageMode,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .padding(bottom = 8.dp),
                    )
                    Spacer(Modifier.height(6.dp))
                    PhotoPageInfo(
                        photo = photo,
                        context = context,
                        fullPath = fullPath,
                        onSetLabel = onSetLabel,
                        onDelete = onDelete,
                        activeMode = pageMode,
                        transformedFile = preview.transformedFile(pageKey),
                    )
                }
            }
        }
        }
    }
}

@Composable
private fun PhotoMediaBox(
    photo: PhotoEntity,
    context: Context,
    modifier: Modifier,
    overrideFile: File? = null,
    overrideMode: ObfuscateMode? = null,
) {
    if (photo.isVideo) {
        VideoPlayerBox(photo = photo, context = context, modifier = modifier)
    } else {
        PhotoImageBox(
            photo = photo,
            context = context,
            overrideFile = overrideFile,
            overrideMode = overrideMode,
            modifier = modifier,
        )
    }
}

/**
 * 视频详情播放器：先显示首帧缩略图 + 播放按钮，点击后才创建 VideoView 播放，避免翻页时多个视频同时解码。
 * 控制条：中央播放/暂停 + 底部进度条与时间；离开页面自动停止播放。
 */
@Composable
private fun VideoPlayerBox(
    photo: PhotoEntity,
    context: Context,
    modifier: Modifier,
) {
    val uri = remember(photo.uri) { Uri.parse(photo.uri) }
    var started by remember(photo.uri) { mutableStateOf(false) }
    var playing by remember(photo.uri) { mutableStateOf(false) }
    var durationMs by remember(photo.uri) { mutableStateOf(photo.durationMs) }
    var positionMs by remember(photo.uri) { mutableStateOf(0L) }
    var seeking by remember { mutableStateOf(false) }
    var error by remember(photo.uri) { mutableStateOf<String?>(null) }
    // 用普通数组持有 VideoView 引用，避免在 AndroidView factory 里写 Compose 状态
    val videoHolder = remember(photo.uri) { arrayOfNulls<VideoView>(1) }
    LaunchedEffect(started, playing, seeking) {
        while (started && playing && !seeking) {
            val vv = videoHolder[0]
            if (vv != null && vv.isPlaying) {
                positionMs = vv.currentPosition.toLong()
            }
            delay(200)
        }
    }
    DisposableEffect(photo.uri) {
        onDispose {
            runCatching { videoHolder[0]?.stopPlayback() }
            videoHolder[0] = null
        }
    }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(Color.Black),
    ) {
        if (!started) {
            // 首帧封面（MediaStore 视频缩略图）+ 中央播放按钮
            AsyncImage(
                model = ImageRequest.Builder(context)
                    .data(MediaThumb(uri, 1400))
                    .crossfade(false)
                    .build(),
                contentDescription = photo.displayName,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(64.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.45f))
                    .clickable { started = true },
                contentAlignment = Alignment.Center,
            ) {
                VideoPlayPauseGlyph(playing = false, tint = Color.White, modifier = Modifier.size(28.dp))
            }
        } else {
            AndroidView(
                factory = { ctx ->
                    VideoView(ctx).apply {
                        setVideoURI(uri)
                        setOnPreparedListener { mp ->
                            if (mp.duration > 0) durationMs = mp.duration.toLong()
                            mp.isLooping = false
                            start()
                            playing = true
                        }
                        setOnCompletionListener {
                            playing = false
                            positionMs = durationMs
                        }
                        setOnErrorListener { _, _, _ ->
                            playing = false
                            error = "视频无法播放"
                            true
                        }
                        videoHolder[0] = this
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )
            val err = error
            if (err != null) {
                Text(
                    err,
                    color = Color.White,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.align(Alignment.Center),
                )
            }
            // 中央播放 / 暂停
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.38f))
                    .clickable {
                        val vv = videoHolder[0] ?: return@clickable
                        if (vv.isPlaying) {
                            vv.pause()
                            playing = false
                        } else {
                            if (durationMs > 0 && positionMs >= durationMs) {
                                vv.seekTo(0)
                                positionMs = 0L
                            }
                            vv.start()
                            playing = true
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                VideoPlayPauseGlyph(playing = playing, tint = Color.White, modifier = Modifier.size(24.dp))
            }
            // 底部进度条 + 时间
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.42f))
                    .padding(horizontal = 10.dp, vertical = 2.dp),
            ) {
                Slider(
                    value = positionMs.coerceIn(0L, durationMs.coerceAtLeast(1L)).toFloat(),
                    onValueChange = {
                        seeking = true
                        positionMs = it.toLong()
                    },
                    onValueChangeFinished = {
                        videoHolder[0]?.seekTo(positionMs.toInt())
                        seeking = false
                    },
                    valueRange = 0f..durationMs.coerceAtLeast(1L).toFloat(),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        formatVideoDuration(positionMs),
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall,
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        formatVideoDuration(durationMs),
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
        }
    }
}

/** 播放器中央按钮的小图标：播放三角 / 暂停双竖条 */
@Composable
private fun VideoPlayPauseGlyph(
    playing: Boolean,
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier) {
        if (playing) {
            val barWidth = size.width * 0.2f
            val gap = size.width * 0.14f
            val left = (size.width - barWidth * 2 - gap) / 2f
            drawRoundRect(
                color = tint,
                topLeft = Offset(left, size.height * 0.12f),
                size = androidx.compose.ui.geometry.Size(barWidth, size.height * 0.76f),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(barWidth * 0.3f),
            )
            drawRoundRect(
                color = tint,
                topLeft = Offset(left + barWidth + gap, size.height * 0.12f),
                size = androidx.compose.ui.geometry.Size(barWidth, size.height * 0.76f),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(barWidth * 0.3f),
            )
        } else {
            val triangle = Path().apply {
                moveTo(size.width * 0.18f, 0f)
                lineTo(size.width * 0.96f, size.height / 2f)
                lineTo(size.width * 0.18f, size.height)
                close()
            }
            drawPath(triangle, tint)
        }
    }
}

@Composable
private fun PhotoImageBox(
    photo: PhotoEntity,
    context: Context,
    modifier: Modifier,
    overrideFile: File? = null,
    overrideMode: ObfuscateMode? = null,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
    ) {
        val model = if (overrideFile != null) {
            ImageRequest.Builder(context)
                .data(overrideFile)
                .memoryCacheKey("gallery-transform-${photo.mediaId}-${overrideFile.absolutePath}-${overrideFile.lastModified()}")
                .build()
        } else {
            ImageRequest.Builder(context).data(photo.uri).crossfade(true).build()
        }
        AsyncImage(
            model = model,
            contentDescription = photo.displayName,
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize(),
        )
        if (overrideFile != null && overrideMode != null) {
            SaveToGalleryButton(
                file = overrideFile,
                displayName = photo.displayName,
                mode = overrideMode,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(10.dp),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PhotoPageInfo(
    photo: PhotoEntity,
    context: Context,
    fullPath: String?,
    onSetLabel: (mediaId: Long, label: PhotoCategory?) -> Unit,
    onDelete: (PhotoEntity) -> Unit,
    activeMode: ObfuscateMode? = null,
    transformedFile: File? = null,
) {
    // 视频没有分类/判断依据，使用精简的信息与操作区
    if (photo.isVideo) {
        VideoPageInfo(photo, context, fullPath, onDelete)
        return
    }
    // 改标签先更新本地选中态，再异步写库：写库 + 整表刷新回来前界面就能立刻响应
    var pendingCategory by remember(photo.mediaId) { mutableStateOf<PhotoCategory?>(null) }
    LaunchedEffect(photo.mediaId, photo.effectiveCategory, pendingCategory) {
        if (pendingCategory != null && pendingCategory == photo.effectiveCategory) {
            pendingCategory = null
        }
    }
    val shownCategory = pendingCategory ?: photo.effectiveCategory
    val hasEngine = AppFeatures.HAS_RECOGNITION_ENGINE
    // 只要用户手动点过分类（包括点成和模型相同的类别）就算自定义分组
    val showsCorrected = hasEngine && (pendingCategory != null || photo.userLabel != null)

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        CategoryBadge(shownCategory, large = true)
        Text(
            text = when {
                !hasEngine -> "手动分组：${shownCategory.label}"
                showsCorrected -> "模型判为「${photo.machineCategory.label}」"
                else -> "模型判断：${photo.machineCategory.label}"
            },
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f),
        )
        if (hasEngine) {
            Text(
                text = "置信度 ${(photo.confidence * 100).roundToInt()}%" +
                    if (photo.error != null) " · 分析出错" else "",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }

    // 判断依据默认收起，点标签列表末尾的小箭头展开/收起
    var reasonsExpanded by rememberSaveable(photo.mediaId) { mutableStateOf(false) }
    val reasons = photo.reasonsList

    Spacer(Modifier.height(12.dp))
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        PhotoCategory.entries.filter { it != PhotoCategory.VIDEO }.forEach { category ->
            val selected = shownCategory == category
            CompactCategoryChip(
                label = category.label,
                selected = selected,
                onClick = {
                    // 点击分类始终记为自定义分组（即使与模型类别相同）；
                    // 再次点击当前已自定义的同一分类时由 ViewModel 取消自定义
                    pendingCategory = category
                    onSetLabel(photo.mediaId, category)
                },
            )
        }
        if (reasons.isNotEmpty()) {
            // 标签选项列表末尾的小箭头：无边框，点击展开/收起「判断依据」
            Box(
                modifier = Modifier
                    .height(30.dp)
                    .width(30.dp)
                    .clip(RoundedCornerShape(50))
                    .clickable { reasonsExpanded = !reasonsExpanded },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (reasonsExpanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                    contentDescription = if (reasonsExpanded) "收起判断依据" else "展开判断依据",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
    if (showsCorrected) {
        Spacer(Modifier.height(6.dp))
        Text(
            "已记为自定义分组；再次点击当前分组可恢复默认。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary,
        )
    } else if (!hasEngine) {
        Spacer(Modifier.height(6.dp))
        Text(
            "未启用自动分组，点击分组标签手动归类。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    if (reasonsExpanded && reasons.isNotEmpty()) {
        Spacer(Modifier.height(14.dp))
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Text("判断依据", style = MaterialTheme.typography.labelLarge)
                reasons.forEach { line ->
                    Text(line, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }

    Spacer(Modifier.height(10.dp))
    Text(
        "${photo.width}×${photo.height} · ${formatSize(photo.size)} · ${formatDate(photo.dateModified)}",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text(
        "位置：${fullPath ?: photo.bucketName ?: photo.displayName}",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    Spacer(Modifier.height(10.dp))
    val shareScope = rememberCoroutineScope()
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val btnPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp)
        FilledTonalButton(
            onClick = {
                // 左上角已选混淆/解混淆时，用处理后的图片设为壁纸
                when {
                    activeMode != null && transformedFile != null -> setFileAsWallpaper(context, transformedFile)
                    activeMode != null -> Toast.makeText(context, "${activeMode.label}处理中，请稍候", Toast.LENGTH_SHORT).show()
                    else -> setAsWallpaper(context, photo.uri)
                }
            },
            contentPadding = btnPadding,
            modifier = Modifier.height(36.dp),
        ) {
            Text("设为壁纸", style = MaterialTheme.typography.labelLarge)
        }
        Spacer(Modifier.width(8.dp))
        ShareMenuButton(
            onClickOriginal = { sharePhoto(context, photo.uri) },
            onClickObfuscated = {
                shareScope.launch {
                    Toast.makeText(context, "正在生成混淆图片…", Toast.LENGTH_SHORT).show()
                    val ok = shareObfuscatedPhoto(context) {
                        ImageObfuscator.decodeBitmap(context, Uri.parse(photo.uri))
                    }
                    if (!ok) {
                        Toast.makeText(context, "混淆失败，图片可能无法读取", Toast.LENGTH_LONG).show()
                    }
                }
            },
        )
        Spacer(Modifier.weight(1f))
        TextButton(
            onClick = { onDelete(photo) },
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            modifier = Modifier.height(36.dp),
        ) {
            Icon(Icons.Filled.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(4.dp))
            Text("删除", style = MaterialTheme.typography.labelLarge)
        }
    }
}

/** 视频详情信息区：不显示图片分类/判断依据/设为壁纸，只保留基础信息、分享与删除 */
@Composable
private fun VideoPageInfo(
    photo: PhotoEntity,
    context: Context,
    fullPath: String?,
    onDelete: (PhotoEntity) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Surface(
            shape = RoundedCornerShape(50),
            color = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ) {
            Text(
                "视频",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
        Text(
            "视频 · ${formatVideoDuration(photo.durationMs)}",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f),
        )
    }

    Spacer(Modifier.height(10.dp))
    Text(
        "${photo.width}×${photo.height} · ${formatVideoDuration(photo.durationMs)} · ${formatSize(photo.size)} · ${formatDate(photo.dateModified)}",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text(
        "位置：${fullPath ?: photo.bucketName ?: photo.displayName}",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    Spacer(Modifier.height(10.dp))
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FilledTonalButton(
            onClick = { sharePhoto(context, photo.uri, "video/*", "分享视频") },
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
            modifier = Modifier.height(36.dp),
        ) {
            Text("分享", style = MaterialTheme.typography.labelLarge)
        }
        Spacer(Modifier.weight(1f))
        TextButton(
            onClick = { onDelete(photo) },
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            modifier = Modifier.height(36.dp),
        ) {
            Icon(Icons.Filled.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(4.dp))
            Text("删除", style = MaterialTheme.typography.labelLarge)
        }
    }
}

/** 详情里的小号分类标签：内边距更紧凑，5 个分类尽量一行放完 */
@Composable
private fun CompactCategoryChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(50)
    val bg = if (selected) MaterialTheme.colorScheme.primaryContainer else androidx.compose.ui.graphics.Color.Transparent
    val fg = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
    val border = if (selected) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    Surface(
        onClick = onClick,
        shape = shape,
        color = bg,
        contentColor = fg,
        border = border,
        modifier = Modifier.height(30.dp),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (selected) {
                Icon(
                    Icons.Filled.Check,
                    contentDescription = null,
                    modifier = Modifier.size(13.dp),
                )
                Spacer(Modifier.width(3.dp))
            }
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

/** 调起系统分享面板（默认分享图片；视频传入 video 类型与对应标题） */
internal fun sharePhoto(
    context: Context,
    uriString: String,
    mimeType: String = "image/*",
    chooserTitle: String = "分享照片",
) {
    try {
        val uri = Uri.parse(uriString)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, chooserTitle))
    } catch (e: Exception) {
        Toast.makeText(context, "无法分享：${e.message ?: "未知错误"}", Toast.LENGTH_SHORT).show()
    }
}

/** 把应用缓存/私有目录里的图片文件通过 FileProvider 调起系统设为壁纸界面 */
internal fun setFileAsWallpaper(context: Context, file: File) {
    try {
        val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
        setAsWallpaper(context, uri.toString())
    } catch (e: Exception) {
        Toast.makeText(context, "无法设为壁纸：${e.message ?: "未知错误"}", Toast.LENGTH_SHORT).show()
    }
}

/** 调起系统设为壁纸界面 */
internal fun setAsWallpaper(context: Context, uriString: String) {
    try {
        val uri = Uri.parse(uriString)
        val intent = Intent(Intent.ACTION_ATTACH_DATA).apply {
            setDataAndType(uri, "image/*")
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*"))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "设为壁纸"))
    } catch (e: Exception) {
        Toast.makeText(context, "无法设为壁纸：${e.message ?: "未知错误"}", Toast.LENGTH_SHORT).show()
    }
}

/** 查照片在设备上的完整路径（/storage/emulated/0/<相对目录><文件名>） */
private fun mediaFullPath(context: Context, uri: Uri): String? {
    return try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            context.contentResolver.query(
                uri,
                arrayOf(MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.DISPLAY_NAME),
                null, null, null,
            )?.use { c ->
                if (!c.moveToFirst()) return null
                val rel = c.getString(0) ?: ""
                val name = c.getString(1) ?: ""
                if (name.isEmpty()) null else "/storage/emulated/0/$rel$name"
            }
        } else {
            @Suppress("DEPRECATION")
            context.contentResolver.query(
                uri,
                arrayOf(MediaStore.MediaColumns.DATA),
                null, null, null,
            )?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }
    } catch (_: Exception) {
        null
    }
}

private fun formatSize(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / 1024f / 1024f)
    bytes >= 1024L -> String.format(Locale.US, "%.0f KB", bytes / 1024f)
    else -> "$bytes B"
}

private fun formatDate(millis: Long): String =
    if (millis <= 0L) "未知时间" else SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(millis))
