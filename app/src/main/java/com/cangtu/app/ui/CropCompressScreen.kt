package com.cangtu.app.ui

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.cangtu.app.data.CropCompressor
import com.cangtu.app.data.PhotoEntity
import com.cangtu.app.image.NormalizedRect
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.hypot
import kotlin.math.roundToInt

/** 裁剪框最小尺寸（归一化比例），避免拖成 0 宽/高 */
private const val MIN_CROP_SIZE = 0.02f

/** 裁剪框可拖拽的命中类型 */
private enum class CropHandle {
    MOVE, LEFT, TOP, RIGHT, BOTTOM, TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT,
}

/**
 * 压缩裁剪独立界面：
 * 1. 上方预览图可直接拖动四角/四边调整裁剪范围，拖动选区内整体移动；
 * 2. 下方显示裁切后分辨率、输出格式（PNG / JPG），选 JPG 时显示压缩质量滑块；
 * 3. 实时估算输出文件大小，底部「保存到相册」按当前设置编码并保存到 Pictures/CangTu/。
 */
@Composable
fun CropCompressScreen(
    photo: PhotoEntity,
    vm: AlbumViewModel,
    onClose: () -> Unit,
    /** 从隐私相册进入时非空：底部额外提供「保存到隐私相册」 */
    privacyTarget: PrivacySaveTarget? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.screenWidthDp > configuration.screenHeightDp
    var crop by remember { mutableStateOf(NormalizedRect(0f, 0f, 1f, 1f)) }
    var format by remember { mutableStateOf(CropCompressor.FORMAT_JPG) }
    var quality by remember { mutableStateOf(95) }
    // 输出缩放百分比（1%–100%，默认 100% 不缩放；只允许缩小，不允许放大）
    var scaleText by remember { mutableStateOf("100") }
    val scalePercent = (scaleText.toIntOrNull() ?: 100).coerceIn(1, 100)
    var saving by remember { mutableStateOf(false) }
    var savingToPrivacy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var estimatedBytes by remember { mutableStateOf<Long?>(null) }
    var estimating by remember { mutableStateOf(true) }

    val w = photo.width
    val h = photo.height
    val sizeKnown = w > 0 && h > 0
    val pixelRect = remember(crop, w, h) {
        if (sizeKnown) CropCompressor.pixelRect(w, h, crop) else null
    }
    val outputSize = remember(pixelRect, scalePercent) {
        pixelRect?.let { CropCompressor.scaledSize(it.width(), it.height(), scalePercent) }
    }

    // 裁剪框/格式/质量/缩放变化后防抖估算文件大小（拖动过程中不频繁编码）
    LaunchedEffect(crop, format, quality, scalePercent, photo.uri) {
        estimating = true
        delay(220)
        estimatedBytes = vm.estimateCropSize(photo, crop, format, quality, scalePercent)
        estimating = false
    }

    val locked = saving || savingToPrivacy
    val handleBack: () -> Unit = { if (!locked) onClose() }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        BackHandler { handleBack() }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = handleBack, enabled = !locked) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                }
                Text("压缩裁剪", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Spacer(Modifier.weight(1f))
                TextButton(
                    onClick = {
                        // 重置裁剪框，同时恢复默认输出格式、压缩质量与缩放比例
                        crop = NormalizedRect(0f, 0f, 1f, 1f)
                        format = CropCompressor.FORMAT_JPG
                        quality = 95
                        scaleText = "100"
                    },
                    enabled = !locked,
                ) { Text("重置") }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val aspect = if (sizeKnown) w.toFloat() / h else 1f
                // 预览区域尽量放大：底部只给分辨率输入框留出高度，其余设置项滚动查看
                // 额外留出 24dp 给预览区四周的手势热区，因此扣除高度时一并减去
                val maxPreviewH: Dp = (
                    configuration.screenHeightDp.dp - if (isLandscape) 224.dp else 260.dp
                    ).coerceAtLeast(if (isLandscape) 120.dp else 220.dp)
                val maxPreviewW: Dp = (configuration.screenWidthDp.dp - 32.dp).coerceAtLeast(120.dp)
                val boxW: Dp
                val boxH: Dp
                if (maxPreviewW / maxPreviewH > aspect) {
                    boxH = maxPreviewH
                    boxW = maxPreviewH * aspect
                } else {
                    boxW = maxPreviewW
                    boxH = maxPreviewW / aspect
                }
                // 裁剪预览区不做圆角，边界就是真实裁剪框
                CropPreviewArea(
                    photoUri = photo.uri,
                    boxW = boxW,
                    boxH = boxH,
                    crop = crop,
                    onCropChange = { crop = it },
                )
                // 图片显示区与分辨率输入框之间多留一点间距
                Spacer(Modifier.height(8.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = scaleText,
                        onValueChange = { input ->
                            val digits = input.filter { it.isDigit() }.take(3)
                            // 缩放不超过 100%，输入超过时回落到 100
                            scaleText = if (digits.isEmpty()) "" else minOf(digits.toInt(), 100).toString()
                        },
                        singleLine = true,
                        label = { Text("缩放") },
                        suffix = { Text("%") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = if (outputSize != null) {
                            "${outputSize.first} × ${outputSize.second}"
                        } else {
                            "未知分辨率"
                        },
                        onValueChange = {},
                        readOnly = true,
                        singleLine = true,
                        label = { Text("裁切后分辨率") },
                        modifier = Modifier.weight(1f),
                    )
                }

                Text("输出格式", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    FormatOption(
                        title = "PNG",
                        desc = "无损画质，文件较大",
                        selected = format == CropCompressor.FORMAT_PNG,
                        enabled = !locked,
                        onClick = { format = CropCompressor.FORMAT_PNG },
                        modifier = Modifier.weight(1f),
                    )
                    FormatOption(
                        title = "JPG",
                        desc = "有损压缩，文件较小",
                        selected = format == CropCompressor.FORMAT_JPG,
                        enabled = !locked,
                        onClick = { format = CropCompressor.FORMAT_JPG },
                        modifier = Modifier.weight(1f),
                    )
                }

                if (format == CropCompressor.FORMAT_JPG) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "压缩质量",
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                "$quality%",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        Slider(
                            value = quality.toFloat(),
                            onValueChange = { quality = it.roundToInt() },
                            valueRange = 10f..100f,
                            enabled = !locked,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text(
                            "质量越高画质越好、文件越大；95% 接近原图",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "预计大小",
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            when {
                                estimating -> "正在估算…"
                                estimatedBytes != null -> "约 ${formatEstimateSize(estimatedBytes!!)}"
                                else -> "无法估算"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                Text(
                    "原图不会被修改；预计大小按采样编码估算，实际保存大小可能略有差异。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                error?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                Spacer(Modifier.height(2.dp))
                val saveEnabled = !locked && pixelRect != null
                val saveToGallery: () -> Unit = {
                    if (!locked) {
                        saving = true
                        error = null
                        scope.launch {
                            vm.saveCropCompressToAlbum(photo, crop, format, quality, scalePercent)
                                .onSuccess {
                                    saving = false
                                    Toast.makeText(context, "已保存到相册 Pictures/CangTu", Toast.LENGTH_LONG).show()
                                    // 媒体库已扫描完成，再触发应用内增量扫描，让新图立即出现在首页列表
                                    vm.startAnalysis()
                                    onClose()
                                }
                                .onFailure {
                                    saving = false
                                    error = "保存失败：${it.message ?: it.javaClass.simpleName}"
                                }
                        }
                    }
                }
                val saveToPrivacy: () -> Unit = {
                    val target = privacyTarget
                    if (target != null && !locked) {
                        savingToPrivacy = true
                        error = null
                        scope.launch {
                            vm.saveCropCompressToPrivacyAlbum(photo, crop, format, quality, scalePercent, target)
                                .onSuccess {
                                    savingToPrivacy = false
                                    Toast.makeText(context, "已保存到隐私相册", Toast.LENGTH_LONG).show()
                                    onClose()
                                }
                                .onFailure {
                                    savingToPrivacy = false
                                    error = "保存失败：${it.message ?: it.javaClass.simpleName}"
                                }
                        }
                    }
                }
                if (privacyTarget != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Button(
                            onClick = saveToGallery,
                            enabled = saveEnabled,
                            modifier = Modifier.weight(1f).height(48.dp),
                        ) { Text(if (saving) "保存中…" else "保存到相册", style = MaterialTheme.typography.titleSmall) }
                        Button(
                            onClick = saveToPrivacy,
                            enabled = saveEnabled,
                            modifier = Modifier.weight(1f).height(48.dp),
                        ) { Text(if (savingToPrivacy) "保存中…" else "保存到隐私相册", style = MaterialTheme.typography.titleSmall) }
                    }
                } else {
                    Button(
                        onClick = saveToGallery,
                        enabled = saveEnabled,
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                    ) { Text(if (saving) "保存中…" else "保存到相册", style = MaterialTheme.typography.titleSmall) }
                }
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}

/** 输出格式选项卡 */
@Composable
private fun FormatOption(
    title: String,
    desc: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(14.dp)
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = shape,
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier.then(
            if (selected) Modifier.border(1.dp, MaterialTheme.colorScheme.primary, shape) else Modifier,
        ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = selected, onClick = null, enabled = enabled)
            Column(Modifier.padding(start = 2.dp)) {
                Text(
                    title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                )
                Text(
                    desc,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                )
            }
        }
    }
}

/**
 * 裁剪预览区：图片 + 遮罩，并把拖拽手势热区向外扩 12dp，
 * 这样裁切边界贴住图片边缘时（例如未裁剪全图），手指从图片外侧也能拖到边线/角。
 */
@Composable
private fun CropPreviewArea(
    photoUri: String,
    boxW: Dp,
    boxH: Dp,
    crop: NormalizedRect,
    onCropChange: (NormalizedRect) -> Unit,
) {
    val currentCrop by rememberUpdatedState(crop)
    val currentOnChange by rememberUpdatedState(onCropChange)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(boxH + 24.dp)
            .pointerInput(boxW, boxH) {
                // 放宽拖拽命中范围，手指不用精确压在线条上也能拖到边/角
                val cornerRadius = 48.dp.toPx()
                val edgeRadius = 44.dp.toPx()
                val padY = 12.dp.toPx()
                val bw = boxW.toPx().coerceAtLeast(1f)
                val bh = boxH.toPx().coerceAtLeast(1f)
                // 把外层热区坐标换算为图片内部坐标
                fun toImagePos(pos: Offset): Offset {
                    val offsetX = (size.width - bw) / 2f
                    return Offset(pos.x - offsetX, pos.y - padY)
                }
                var handle: CropHandle? = null
                var startRect: NormalizedRect? = null
                var startImagePos: Offset? = null
                detectDragGestures(
                    onDragStart = { pos ->
                        val p = toImagePos(pos)
                        handle = hitTestCrop(currentCrop, p, bw, bh, cornerRadius, edgeRadius)
                        startRect = if (handle != null) currentCrop else null
                        startImagePos = p
                    },
                    onDrag = { change, _ ->
                        val h = handle ?: return@detectDragGestures
                        val start = startRect ?: return@detectDragGestures
                        val p0 = startImagePos ?: return@detectDragGestures
                        change.consume()
                        val p = toImagePos(change.position)
                        val dx = (p.x - p0.x) / bw
                        val dy = (p.y - p0.y) / bh
                        currentOnChange(applyCropDrag(start, h, dx, dy))
                    },
                    onDragEnd = {
                        handle = null
                        startRect = null
                        startImagePos = null
                    },
                    onDragCancel = {
                        handle = null
                        startRect = null
                        startImagePos = null
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(boxW, boxH)
                .background(ComposeColor.Black),
        ) {
            AsyncImage(
                model = photoUri,
                contentDescription = "待裁剪图片",
                contentScale = ContentScale.FillBounds,
                modifier = Modifier.fillMaxSize(),
            )
            CropOverlay(crop = crop, modifier = Modifier.fillMaxSize())
        }
    }
}

/** 裁剪遮罩层：暗化选区外区域、绘制边框/四角/四边手柄 */
@Composable
private fun CropOverlay(
    crop: NormalizedRect,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val l = crop.left * size.width
        val t = crop.top * size.height
        val r = crop.right * size.width
        val b = crop.bottom * size.height
        if (r <= l || b <= t) return@Canvas

        // 选区外遮罩
        val dim = ComposeColor.Black.copy(alpha = 0.55f)
        drawRect(dim, Offset(0f, 0f), Size(size.width, t))
        drawRect(dim, Offset(0f, b), Size(size.width, size.height - b))
        drawRect(dim, Offset(0f, t), Size(l, b - t))
        drawRect(dim, Offset(r, t), Size(size.width - r, b - t))

        // 选区边框
        drawRect(
            color = ComposeColor.White,
            topLeft = Offset(l, t),
            size = Size(r - l, b - t),
            style = Stroke(width = 2.dp.toPx()),
        )

        // 四角 L 形加粗角标
        val cornerLen = 22.dp.toPx().coerceAtMost(minOf(r - l, b - t) / 2f)
        val cornerStroke = 4.dp.toPx()
        if (cornerLen > 0f) {
            // 左上
            drawLine(ComposeColor.White, Offset(l, t), Offset(l + cornerLen, t), cornerStroke)
            drawLine(ComposeColor.White, Offset(l, t), Offset(l, t + cornerLen), cornerStroke)
            // 右上
            drawLine(ComposeColor.White, Offset(r, t), Offset(r - cornerLen, t), cornerStroke)
            drawLine(ComposeColor.White, Offset(r, t), Offset(r, t + cornerLen), cornerStroke)
            // 左下
            drawLine(ComposeColor.White, Offset(l, b), Offset(l + cornerLen, b), cornerStroke)
            drawLine(ComposeColor.White, Offset(l, b), Offset(l, b - cornerLen), cornerStroke)
            // 右下
            drawLine(ComposeColor.White, Offset(r, b), Offset(r - cornerLen, b), cornerStroke)
            drawLine(ComposeColor.White, Offset(r, b), Offset(r, b - cornerLen), cornerStroke)
        }

        // 四边中点短手柄（提示边线可拖动）
        val barHalf = 18.dp.toPx().coerceAtMost(minOf(r - l, b - t) / 2f)
        val barStroke = 6.dp.toPx()
        val midX = (l + r) / 2f
        val midY = (t + b) / 2f
        if (barHalf > 0f) {
            drawLine(ComposeColor.White, Offset(l, midY - barHalf), Offset(l, midY + barHalf), barStroke)
            drawLine(ComposeColor.White, Offset(r, midY - barHalf), Offset(r, midY + barHalf), barStroke)
            drawLine(ComposeColor.White, Offset(midX - barHalf, t), Offset(midX + barHalf, t), barStroke)
            drawLine(ComposeColor.White, Offset(midX - barHalf, b), Offset(midX + barHalf, b), barStroke)
        }
    }
}

/** 判断按下的位置命中哪个拖拽手柄（四角优先 → 四边 → 选区内整体移动） */
private fun hitTestCrop(
    rect: NormalizedRect,
    pos: Offset,
    w: Float,
    h: Float,
    cornerRadius: Float,
    edgeRadius: Float,
): CropHandle? {
    val l = rect.left * w
    val t = rect.top * h
    val r = rect.right * w
    val b = rect.bottom * h
    fun d(x: Float, y: Float): Float = hypot(pos.x - x, pos.y - y)

    // 四角
    val corners = listOf(
        d(l, t) to CropHandle.TOP_LEFT,
        d(r, t) to CropHandle.TOP_RIGHT,
        d(l, b) to CropHandle.BOTTOM_LEFT,
        d(r, b) to CropHandle.BOTTOM_RIGHT,
    )
    corners.minByOrNull { it.first }?.let { (dist, handle) ->
        if (dist <= cornerRadius) return handle
    }

    // 四边：点到线段的距离
    fun distToSegment(ax: Float, ay: Float, bx: Float, by: Float): Float {
        val px = pos.x
        val py = pos.y
        val dx = bx - ax
        val dy = by - ay
        val len2 = dx * dx + dy * dy
        if (len2 <= 0f) return hypot(px - ax, py - ay)
        val u = (((px - ax) * dx + (py - ay) * dy) / len2).coerceIn(0f, 1f)
        return hypot(px - (ax + u * dx), py - (ay + u * dy))
    }
    val edges = listOf(
        distToSegment(l, t, l, b) to CropHandle.LEFT,
        distToSegment(r, t, r, b) to CropHandle.RIGHT,
        distToSegment(l, t, r, t) to CropHandle.TOP,
        distToSegment(l, b, r, b) to CropHandle.BOTTOM,
    )
    edges.minByOrNull { it.first }?.let { (dist, handle) ->
        if (dist <= edgeRadius) return handle
    }

    // 选区内整体移动
    if (pos.x in l..r && pos.y in t..b) return CropHandle.MOVE
    return null
}

/** 根据起始裁剪框、拖拽手柄和归一化位移计算新的裁剪框 */
private fun applyCropDrag(start: NormalizedRect, handle: CropHandle, dx: Float, dy: Float): NormalizedRect {
    var l = start.left
    var t = start.top
    var r = start.right
    var b = start.bottom
    when (handle) {
        CropHandle.MOVE -> {
            val mx = dx.coerceIn(-l, 1f - r)
            val my = dy.coerceIn(-t, 1f - b)
            l += mx
            r += mx
            t += my
            b += my
        }
        CropHandle.LEFT -> l = (l + dx).coerceIn(0f, r - MIN_CROP_SIZE)
        CropHandle.RIGHT -> r = (r + dx).coerceIn(l + MIN_CROP_SIZE, 1f)
        CropHandle.TOP -> t = (t + dy).coerceIn(0f, b - MIN_CROP_SIZE)
        CropHandle.BOTTOM -> b = (b + dy).coerceIn(t + MIN_CROP_SIZE, 1f)
        CropHandle.TOP_LEFT -> {
            l = (l + dx).coerceIn(0f, r - MIN_CROP_SIZE)
            t = (t + dy).coerceIn(0f, b - MIN_CROP_SIZE)
        }
        CropHandle.TOP_RIGHT -> {
            r = (r + dx).coerceIn(l + MIN_CROP_SIZE, 1f)
            t = (t + dy).coerceIn(0f, b - MIN_CROP_SIZE)
        }
        CropHandle.BOTTOM_LEFT -> {
            l = (l + dx).coerceIn(0f, r - MIN_CROP_SIZE)
            b = (b + dy).coerceIn(t + MIN_CROP_SIZE, 1f)
        }
        CropHandle.BOTTOM_RIGHT -> {
            r = (r + dx).coerceIn(l + MIN_CROP_SIZE, 1f)
            b = (b + dy).coerceIn(t + MIN_CROP_SIZE, 1f)
        }
    }
    return NormalizedRect(l, t, r, b)
}

private fun formatEstimateSize(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / 1024f / 1024f)
    bytes >= 1024L -> String.format(Locale.US, "%.0f KB", bytes / 1024f)
    else -> "$bytes B"
}
