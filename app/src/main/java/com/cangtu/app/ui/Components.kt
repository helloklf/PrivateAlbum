package com.cangtu.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Switch
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.cangtu.app.data.PhotoCategory
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Surface
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Velocity
import kotlin.math.abs

/** 每个分组的主题色（用于圆点/强调色） */
val PhotoCategory.badgeColor: Color
    get() = when (this) {
        PhotoCategory.ID_PHOTO -> Color(0xFF42A5F5)
        PhotoCategory.ANIME -> Color(0xFFEC407A)
        PhotoCategory.PERSON -> Color(0xFF66BB6A)
        PhotoCategory.SCREENSHOT -> Color(0xFF26A69A)
        PhotoCategory.OTHER -> Color(0xFF9FA8B8)
        PhotoCategory.VIDEO -> Color(0xFF7E57C2)
    }

/** 网格里的小分类标签：半透明深色胶囊 + 分类色圆点 + 文字；large=true 用于详情页标题旁的大号标签 */
@Composable
fun CategoryBadge(category: PhotoCategory, modifier: Modifier = Modifier, large: Boolean = false) {
    if (large) {
        Row(
            modifier = modifier
                .clip(RoundedCornerShape(50))
                .background(category.badgeColor.copy(alpha = 0.20f))
                .padding(horizontal = 8.dp, vertical = 1.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            androidx.compose.foundation.layout.Box(
                modifier = Modifier.size(9.dp).clip(CircleShape).background(category.badgeColor),
            )
            Text(
                text = category.label,
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 13.sp,
                lineHeight = 18.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
        return
    }
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(Color(0x99000000))
            .padding(horizontal = 5.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        androidx.compose.foundation.layout.Box(
            modifier = Modifier.size(5.dp).clip(CircleShape).background(category.badgeColor),
        )
        Text(
            text = category.label,
            color = Color.White,
            fontSize = 10.sp,
            lineHeight = 12.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}

/** 网格里的「混淆」小标签：主色胶囊白字，列表自动解混淆缩略图时用来提示原图被混淆过 */
@Composable
fun ObfuscatedBadge(modifier: Modifier = Modifier) {
    Text(
        "混淆",
        color = MaterialTheme.colorScheme.onPrimary,
        style = MaterialTheme.typography.labelSmall,
        maxLines = 1,
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(MaterialTheme.colorScheme.primary)
            .padding(horizontal = 6.dp, vertical = 1.dp),
    )
}

/**
 * 隐藏/恢复/云备份等批量操作的进度对话框：不可点外部/返回键关闭，
 * 只在操作完成后由 opProgress.active=false 收起，避免"弹窗先没了、界面干等"。
 * 云备份（canCancel=true 且提供 onCancel）时底部显示「停止」。
 */
@Composable
fun OpProgressDialog(
    progress: OpProgress,
    onCancel: (() -> Unit)? = null,
    onBackground: (() -> Unit)? = null,
    /** 是否显示「停止」按钮（如媒体库扫描只允许转入后台，不允许取消） */
    showCancel: Boolean = true,
    backgroundLabel: String = "后台进行",
) {
    var stopping by remember(progress.active, progress.canCancel) { mutableStateOf(false) }
    if (!progress.active) return
    val fraction = if (progress.total > 0) {
        (progress.done.toFloat() / progress.total).coerceIn(0f, 1f)
    } else {
        0f
    }
    AlertDialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        title = { Text(progress.title) },
        text = {
            Column(Modifier.fillMaxWidth()) {
                if (progress.indeterminate) {
                    // 总量未知（例如正在获取云端文件列表）：不显示 "0 / 0 张 0%"，走不定态进度条
                    Text(
                        text = "请稍候…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(12.dp))
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                } else {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "${progress.done} / ${progress.total} 张",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            text = "${(fraction * 100).toInt()}%",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                }
            }
        },
        confirmButton = {
            if (progress.canCancel && showCancel && onCancel != null) {
                TextButton(
                    onClick = {
                        stopping = true
                        onCancel()
                    },
                    enabled = !stopping,
                ) { Text(if (stopping) "正在停止…" else "停止") }
            }
        },
        dismissButton = {
            if (progress.canCancel && !stopping && onBackground != null) {
                TextButton(onClick = onBackground) { Text(backgroundLabel) }
            }
        },
    )
}

/** 波浪线加载动画：两条正弦波浪线水平流动，用于云端统计刷新时提示 */
@Composable
fun WaveLoadingIndicator(
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary,
) {
    val transition = rememberInfiniteTransition(label = "wave")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(durationMillis = 1100, easing = LinearEasing)),
        label = "wave_phase",
    )
    Canvas(modifier.size(width = 64.dp, height = 16.dp)) {
        val w = size.width
        val h = size.height
        val amp = h * 0.28f
        val cy = h / 2f
        val wavelength = w / 1.6f
        fun drawWave(phaseOffset: Float, alpha: Float, ampScale: Float) {
            val path = Path()
            val steps = 48
            for (i in 0..steps) {
                val x = w * i / steps
                val angle = (x / wavelength * 2f + phase + phaseOffset) * (2f * kotlin.math.PI.toFloat())
                val y = cy + amp * ampScale * kotlin.math.sin(angle)
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            drawPath(
                path = path,
                color = color.copy(alpha = alpha),
                style = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
        }
        drawWave(0f, 0.8f, 1f)
        drawWave(0.45f, 0.35f, 0.65f)
    }
}

/**
 * 多选底部操作栏公共外壳：左侧 ☑全选 / 反选（图标与首页一致），
 * 传入 [leadingAction] 时可替换「反选」位置（如首页改为「成组」），右侧由调用方放操作按钮。
 */
@Composable
fun SelectionBarShell(
    count: Int,
    totalInView: Int,
    onSelectAll: () -> Unit,
    onInvert: (() -> Unit)?,
    leadingAction: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit,
) {
    val checkState = when {
        count <= 0 -> CheckState.NONE
        count >= totalInView -> CheckState.ALL
        else -> CheckState.PARTIAL
    }
    Surface(tonalElevation = 3.dp, shadowElevation = 10.dp) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .clickable(onClick = onSelectAll)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                CheckBoxGlyph(state = checkState)
                Text("全选", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface)
            }
            if (leadingAction != null) {
                leadingAction()
            } else if (onInvert != null) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .clickable(onClick = onInvert)
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    InvertGlyph(color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("反选", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Spacer(Modifier.weight(1f))
            actions()
        }
    }
}

/**
 * 底栏弹出菜单统一卡片样式：自定义 Popup 紧贴按钮上方，透明边距包住柔和阴影，
 * 避免 Material3 DropdownMenu 在底部留出 48dp 安全边距以及内部滚动容器裁切阴影。
 */
@Composable
fun CompactPopupMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    width: Dp = 172.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    // 保留退场动画期间的 Popup：visibleState 驱动进入/退出，动画播完才真正卸载
    val transition = remember { MutableTransitionState(false) }
    transition.targetState = expanded
    if (!transition.currentState && !transition.targetState) return
    val cardShape = RoundedCornerShape(16.dp)
    val density = LocalDensity.current
    val positionProvider = remember(density) {
        object : PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: IntRect,
                windowSize: IntSize,
                layoutDirection: LayoutDirection,
                popupContentSize: IntSize,
            ): IntOffset {
                val pad = with(density) { 16.dp.roundToPx() }
                val x = (anchorBounds.left - pad).coerceIn(
                    0,
                    (windowSize.width - popupContentSize.width).coerceAtLeast(0),
                )
                val above = anchorBounds.top - popupContentSize.height
                val below = anchorBounds.bottom + with(density) { 2.dp.roundToPx() } - pad
                return IntOffset(x, if (above >= 0) above else below)
            }
        }
    }
    Popup(
        popupPositionProvider = positionProvider,
        onDismissRequest = onDismissRequest,
        properties = PopupProperties(focusable = true),
    ) {
        AnimatedVisibility(
            visibleState = transition,
            // 从底部按钮附近向上滑出并淡入，退出时向下滑出淡出
            enter = slideInVertically(
                initialOffsetY = { it / 3 },
                animationSpec = tween(180),
            ) + fadeIn(animationSpec = tween(140)),
            exit = slideOutVertically(
                targetOffsetY = { it / 4 },
                animationSpec = tween(140),
            ) + fadeOut(animationSpec = tween(100)),
        ) {
        Box(Modifier.padding(16.dp)) {
            Surface(
                modifier = Modifier
                    .width(width)
                    .shadow(
                        elevation = 8.dp,
                        shape = cardShape,
                        clip = false,
                        ambientColor = Color.Black.copy(alpha = 0.55f),
                        spotColor = Color.Black.copy(alpha = 0.65f),
                    ),
                shape = cardShape,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                tonalElevation = 0.dp,
                shadowElevation = 0.dp,
                border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.2f)),
            ) {
                Column(Modifier.padding(vertical = 4.dp), content = content)
            }
        }
        }
    }
}

/** 统一弹出菜单里的紧凑菜单项：上下 9dp 内边距，可带左侧小色点 */
@Composable
fun CompactMenuItem(
    text: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    dotColor: Color? = null,
    leadingIcon: (@Composable () -> Unit)? = null,
    /** 文字颜色；传 Color.Unspecified 时按默认主题色（禁用态仍走半透明） */
    textColor: Color = Color.Unspecified,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (leadingIcon != null) {
            Box(Modifier.size(18.dp), contentAlignment = Alignment.Center) { leadingIcon() }
        } else if (dotColor != null) {
            Box(
                Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(if (enabled) dotColor else dotColor.copy(alpha = 0.3f)),
            )
        }
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = when {
                !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                textColor != Color.Unspecified -> textColor
                else -> MaterialTheme.colorScheme.onSurface
            },
        )
    }
}

enum class CheckState { NONE, PARTIAL, ALL }

/** 18dp 复选框图形：未选=空心圆角方框，部分选中=实心+横杠，全选=实心+对勾 */
@Composable
fun CheckBoxGlyph(state: CheckState) {
    val primary = MaterialTheme.colorScheme.primary
    val onPrimary = MaterialTheme.colorScheme.onPrimary
    when (state) {
        CheckState.NONE -> Canvas(Modifier.size(18.dp)) {
            val stroke = 1.7.dp.toPx()
            drawRoundRect(
                color = primary.copy(alpha = 0.7f),
                topLeft = Offset(stroke / 2, stroke / 2),
                size = Size(size.width - stroke, size.height - stroke),
                cornerRadius = CornerRadius(4.dp.toPx()),
                style = Stroke(stroke),
            )
        }
        CheckState.PARTIAL, CheckState.ALL -> Box(
            modifier = Modifier.size(18.dp).clip(RoundedCornerShape(4.dp)).background(primary),
            contentAlignment = Alignment.Center,
        ) {
            if (state == CheckState.ALL) {
                Icon(Icons.Filled.Check, contentDescription = null, tint = onPrimary, modifier = Modifier.size(13.dp))
            } else {
                Box(Modifier.size(width = 8.dp, height = 2.dp).clip(RoundedCornerShape(1.dp)).background(onPrimary))
            }
        }
    }
}

/** 18dp 反选图形：左边实心、右边空心的圆角方块 */
@Composable
fun InvertGlyph(color: Color) {
    Canvas(Modifier.size(18.dp)) {
        val stroke = 1.6.dp.toPx()
        val radius = CornerRadius(4.dp.toPx())
        clipRect(right = size.width / 2f) {
            drawRoundRect(color = color, cornerRadius = radius)
        }
        drawRoundRect(
            color = color,
            topLeft = Offset(stroke / 2, stroke / 2),
            size = Size(size.width - stroke, size.height - stroke),
            cornerRadius = radius,
            style = Stroke(stroke),
        )
    }
}

/**
 * 网格横向滑动框选/取消（与首页一致）：
 * 仅在已有选中项时生效；从未选中格子开始滑=加选，从已选中格子开始滑=取消；垂直滑动仍交给列表滚动。
 * currentKeys 需与网格 items 顺序一致，key 用 items(key = ...) 里的 key。
 */
@Composable
fun <K> Modifier.gridDragSelect(
    gridState: LazyGridState,
    currentKeys: List<K>,
    selected: Set<K>,
    onSelectedChange: (Set<K>) -> Unit,
    requireExistingSelection: Boolean = true,
): Modifier {
    val keysState by rememberUpdatedState(currentKeys)
    val selectedState by rememberUpdatedState(selected)
    val onChangeState by rememberUpdatedState(onSelectedChange)
    val horizontalActivate = with(LocalDensity.current) { 22.dp.toPx() }
    return this.pointerInput(gridState) {
        val touchSlop = viewConfiguration.touchSlop
        awaitPointerEventScope {
            while (true) {
                val first = awaitPointerEvent(PointerEventPass.Initial)
                if (first.type != PointerEventType.Press) continue
                val down = first.changes.firstOrNull() ?: continue
                val downPos = down.position
                val anchor = gridItemAt(gridState, downPos) ?: continue
                val anchorKey = anchor.key ?: continue
                val anchorIndex = anchor.index
                val paintAdd = selectedState.none { it == anchorKey }
                var painting = false
                var baseSet: Set<K> = emptySet()
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull() ?: break
                    if (!change.pressed) break
                    val pos = change.position
                    val dx = abs(pos.x - downPos.x)
                    val dy = abs(pos.y - downPos.y)
                    if (!painting) {
                        if (dx >= horizontalActivate && dx > dy) {
                            if (requireExistingSelection && selectedState.isEmpty()) break
                            painting = true
                            baseSet = selectedState
                        } else if (dy > touchSlop && dy > dx) {
                            break
                        } else {
                            continue
                        }
                    }
                    change.consume()
                    val item = gridItemAt(gridState, pos) ?: continue
                    val keys = rangeKeys(keysState, anchorIndex, item.index)
                    if (keys.isNotEmpty()) {
                        onChangeState(if (paintAdd) baseSet + keys else baseSet - keys)
                    }
                }
            }
        }
    }
}

private fun gridItemAt(state: LazyGridState, pos: Offset) =
    state.layoutInfo.visibleItemsInfo.firstOrNull { item ->
        pos.x >= item.offset.x && pos.x < item.offset.x + item.size.width &&
            pos.y >= item.offset.y && pos.y < item.offset.y + item.size.height
    }

/** 从起点格子到当前格子之间（按行优先顺序，含两端）的所有 key */
private fun <K> rangeKeys(keys: List<K>, indexA: Int, indexB: Int): Set<K> {
    val start = minOf(indexA, indexB).coerceAtLeast(0)
    val end = maxOf(indexA, indexB).coerceAtMost(keys.lastIndex)
    if (start > end) return emptySet()
    val out = HashSet<K>()
    for (i in start..end) out.add(keys[i])
    return out
}

/** 列表照片数不超过这个值时不需要滑动滑块，直接隐藏 */
private const val ScrollbarMinItems = 200

/**
 * 网格右侧的悬浮滚动滑块（只有滑块、没有滑轨）：
 * 滚动时淡入显示当前浏览位置，按住滑块上下拖动可快速拉到任意位置；
 * 内容不足一屏或照片不超过 200 张时不显示。滑块高度固定为较短的一小段，不随内容多少伸缩。
 * 用法：包在 LazyVerticalGrid 外层的 Box 里，和网格同级叠加。
 */
@Composable
fun FloatingScrollbar(gridState: LazyGridState, modifier: Modifier = Modifier) {
    val density = LocalDensity.current
    // 滑块固定高度：短一点更精致，也能保证手指好按
    val thumbHeight = 44.dp
    val thumbPx = with(density) { thumbHeight.toPx() }
    var containerHeight by remember { mutableStateOf(0) }
    var dragging by remember { mutableStateOf(false) }
    val fraction by remember(gridState) {
        derivedStateOf {
            val info = gridState.layoutInfo
            val total = info.totalItemsCount
            val visibleItems = info.visibleItemsInfo
            val visibleCount = visibleItems.size
            if (total <= 0 || visibleCount == 0 || total <= visibleCount || total <= ScrollbarMinItems) {
                null
            } else {
                val firstIndex = visibleItems.firstOrNull()?.index ?: gridState.firstVisibleItemIndex
                val maxFirst = (total - visibleCount).coerceAtLeast(1)
                (firstIndex.toFloat() / maxFirst).coerceIn(0f, 1f)
            }
        }
    }
    val scope = rememberCoroutineScope()
    var seekJob by remember { mutableStateOf<Job?>(null) }
    // 滚动/拖动时显示，停下约 1.2 秒后淡出
    var holdVisible by remember { mutableStateOf(false) }
    val active = dragging || gridState.isScrollInProgress
    LaunchedEffect(active) {
        if (active) {
            holdVisible = true
        } else {
            delay(1200)
            holdVisible = false
        }
    }
    val shown = active || holdVisible

    Box(modifier.fillMaxSize().onSizeChanged { containerHeight = it.height }) {
        val m = fraction
        if (m != null && containerHeight > 0) {
            val travel = (containerHeight - thumbPx).coerceAtLeast(1f)
            val yPx = (m * travel).roundToInt()
            val alpha by animateFloatAsState(
                targetValue = if (shown) 0.92f else 0f,
                animationSpec = tween(durationMillis = 260),
                label = "floatingScrollbarAlpha",
            )
            val fractionState by rememberUpdatedState(m)
            val travelState by rememberUpdatedState(travel)
            // 拖动滑块时按比例定位到对应条目；取消上一次未完成的滚动，避免旧目标回跳
            val seek by rememberUpdatedState<(Float) -> Unit> { targetFraction ->
                val info = gridState.layoutInfo
                val total = info.totalItemsCount
                val maxFirst = (total - info.visibleItemsInfo.size).coerceAtLeast(1)
                val target = (targetFraction * maxFirst).roundToInt()
                    .coerceIn(0, (total - 1).coerceAtLeast(0))
                seekJob?.cancel()
                seekJob = scope.launch { gridState.scrollToItem(target) }
            }
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset { IntOffset(0, yPx) }
                    .width(36.dp)
                    .height(thumbHeight)
                    .then(
                        if (shown) {
                            Modifier.pointerInput(gridState) {
                                var startFraction = 0f
                                var accumulated = 0f
                                detectDragGestures(
                                    onDragStart = {
                                        dragging = true
                                        startFraction = fractionState
                                        accumulated = 0f
                                    },
                                    onDragEnd = { dragging = false },
                                    onDragCancel = { dragging = false },
                                    onDrag = { change, dragAmount ->
                                        change.consume()
                                        accumulated += dragAmount.y
                                        seek((startFraction + accumulated / travelState).coerceIn(0f, 1f))
                                    },
                                )
                            }
                        } else {
                            Modifier
                        },
                    ),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .width(16.dp)
                        .clip(RoundedCornerShape(50))
                        .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha)),
                ) {
                    // 滑块内上下小箭头：提示可拖动
                    val arrowColor = MaterialTheme.colorScheme.surface.copy(alpha = alpha * 0.65f)
                    Canvas(Modifier.fillMaxSize()) {
                        val cx = size.width / 2f
                        val half = 3.5.dp.toPx()
                        val topY = 8.dp.toPx()
                        val bottomY = size.height - 8.dp.toPx()
                        val stroke = 1.8.dp.toPx()
                        drawLine(arrowColor, Offset(cx - half, topY + half), Offset(cx, topY), stroke, StrokeCap.Round)
                        drawLine(arrowColor, Offset(cx, topY), Offset(cx + half, topY + half), stroke, StrokeCap.Round)
                        drawLine(arrowColor, Offset(cx - half, bottomY - half), Offset(cx, bottomY), stroke, StrokeCap.Round)
                        drawLine(arrowColor, Offset(cx, bottomY), Offset(cx + half, bottomY - half), stroke, StrokeCap.Round)
                    }
                }
            }
        }
    }
}

/** 隐私相册右上角「云备份」图标：实心云朵 + 镂空向上箭头（与首页实心设置图标风格一致） */
@Composable
fun CloudBackupIcon(
    modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    cutoutColor: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
) {
    Canvas(modifier.size(24.dp)) {
        val s = size.width / 24f
        val cloud = Path().apply {
            moveTo(7f * s, 19f * s)
            lineTo(17f * s, 19f * s)
            cubicTo(19.6f * s, 19f * s, 21.5f * s, 17f * s, 21.5f * s, 14.6f * s)
            cubicTo(21.5f * s, 12.4f * s, 19.9f * s, 10.6f * s, 17.7f * s, 10.2f * s)
            cubicTo(17.0f * s, 7.6f * s, 14.7f * s, 5.8f * s, 11.9f * s, 5.8f * s)
            cubicTo(8.7f * s, 5.8f * s, 6.1f * s, 8.2f * s, 5.8f * s, 11.3f * s)
            cubicTo(3.9f * s, 11.7f * s, 2.5f * s, 13.3f * s, 2.5f * s, 15.2f * s)
            cubicTo(2.5f * s, 17.3f * s, 4.3f * s, 19f * s, 7f * s, 19f * s)
            close()
        }
        drawPath(path = cloud, color = tint)
        val arrowStroke = 2.1f * s
        drawLine(
            color = cutoutColor,
            start = Offset(12f * s, 16.1f * s),
            end = Offset(12f * s, 10.2f * s),
            strokeWidth = arrowStroke,
            cap = StrokeCap.Round,
        )
        val arrow = Path().apply {
            moveTo(9.4f * s, 12.4f * s)
            lineTo(12f * s, 9.9f * s)
            lineTo(14.6f * s, 12.4f * s)
        }
        drawPath(
            path = arrow,
            color = cutoutColor,
            style = Stroke(width = arrowStroke, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

/** 隐私相册右上角「过滤」图标：实心漏斗（与实心云备份图标风格一致） */
@Composable
fun FilterIcon(
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
) {
    Canvas(modifier.size(20.dp)) {
        val s = size.width / 24f
        val funnel = Path().apply {
            moveTo(5.5f * s, 4.5f * s)
            lineTo(18.5f * s, 4.5f * s)
            cubicTo(20.2f * s, 4.5f * s, 21f * s, 6.4f * s, 19.8f * s, 7.7f * s)
            lineTo(14.5f * s, 13.2f * s)
            lineTo(14.5f * s, 18.6f * s)
            cubicTo(14.5f * s, 19.6f * s, 13.7f * s, 20.2f * s, 12.8f * s, 19.7f * s)
            lineTo(10.3f * s, 18.3f * s)
            cubicTo(9.8f * s, 18f * s, 9.5f * s, 17.5f * s, 9.5f * s, 16.9f * s)
            lineTo(9.5f * s, 13.2f * s)
            lineTo(4.2f * s, 7.7f * s)
            cubicTo(3f * s, 6.4f * s, 3.8f * s, 4.5f * s, 5.5f * s, 4.5f * s)
            close()
        }
        drawPath(path = funnel, color = tint)
    }
}

/**
 * 弹窗内容里如果有可垂直滚动的子容器（如横屏详情右侧信息栏的 verticalScroll），
 * 子容器滚到边界后剩下的滚动会通过嵌套滚动传给 ModalBottomSheet，把弹窗跟着往下拖甚至关闭；
 * 这里在内容区这一层把剩余的垂直滚动和惯性全部吃掉，不再继续往弹窗传。
 */
private val BlockSheetSwipeNestedScroll = object : NestedScrollConnection {
    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        return Offset(0f, available.y)
    }

    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
        return Velocity(0f, available.y)
    }
}

/**
 * 屏蔽底部详情弹窗内容区的下滑关闭手势（Material3 1.3 还没有 sheetGesturesEnabled 参数）：
 * 直接垂直拖动会被 pointerInput 消费掉，弹窗本身不会随下滑移动；返回键、点遮罩和底部按钮仍可正常关闭。
 * 注意要加在包着 HorizontalPager 的外层 Box 上，直接加在 Pager 的 Modifier 上会干扰其翻页。
 */
fun Modifier.blockSheetSwipe(): Modifier = this
    .nestedScroll(BlockSheetSwipeNestedScroll)
    .pointerInput(Unit) {
        // 不能用 detectVerticalDragGestures：HorizontalPager 松手后的惯性动画会先消费触摸事件，
        // 导致手势检测被取消、这一次下滑就漏给弹窗直接拖走（删图后连续横滑时很容易触发）。
        // 这里无视子节点消费继续累计位移，确认是纵向滑动后消费掉，从手势分发上挡住弹窗拖拽。
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val touchSlop = viewConfiguration.touchSlop
            var totalX = 0f
            var totalY = 0f
            var verticalDrag = false
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Main)
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (!change.pressed) break
                // 用未消费前的原始位移，避免被 Pager 惯性/横向拖拽消费后统计不到纵向位移
                val delta = change.position - change.previousPosition
                totalX += delta.x
                totalY += delta.y
                if (!verticalDrag) {
                    if (kotlin.math.abs(totalY) > touchSlop && kotlin.math.abs(totalY) > kotlin.math.abs(totalX)) {
                        verticalDrag = true
                    } else if (kotlin.math.abs(totalX) > touchSlop && kotlin.math.abs(totalX) >= kotlin.math.abs(totalY)) {
                        // 明确的横向滑动：交给 HorizontalPager 翻页，本手势不再拦截
                        break
                    } else {
                        continue
                    }
                }
                change.consume()
            }
        }
    }

/** 分类栏右侧排序按钮的菜单选项 */
data class SortOption(
    val key: String,
    val label: String,
    val selected: Boolean,
)

/** 分类栏右侧的排序按钮：只显示一个大号排序图标（不展示当前排序方式），点开紧凑菜单切换字段/倒序开关（首页与隐私相册共用） */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SortMenuButton(
    label: String,
    descending: Boolean,
    options: List<SortOption>,
    onSelectOption: (String) -> Unit,
    onDescendingChange: (Boolean) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        val interaction = remember { MutableInteractionSource() }
        val pressed by interaction.collectIsPressedAsState()
        // 仅作为点击反馈：按下或菜单展开时图标高亮为主色，平时保持中性色；不显示水波纹
        val content by animateColorAsState(
            targetValue = if (pressed || expanded) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            label = "sortIconColor",
        )
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(CircleShape)
                .clickable(
                    interactionSource = interaction,
                    indication = null,
                ) { expanded = true }
                .semantics { contentDescription = "排序：$label" },
            contentAlignment = Alignment.Center,
        ) {
            SortGlyph(
                modifier = Modifier.size(26.dp),
                color = content,
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            shape = RoundedCornerShape(18.dp),
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 0.dp,
            shadowElevation = 10.dp,
            modifier = Modifier.width(196.dp),
        ) {
            // 排序字段按 2 列网格对齐（每行两个、等宽）；不显示分组标题、说明文字和分割线，菜单更紧凑
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                options.chunked(2).forEach { rowOptions ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        rowOptions.forEach { option ->
                            SortChoiceChip(
                                label = option.label,
                                selected = option.selected,
                                // 点选排序字段后不关闭菜单，方便接着切「倒序显示」开关
                                onClick = { onSelectOption(option.key) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        // 奇数个选项时最后一个不拉伸，保持两列网格对齐
                        if (rowOptions.size == 1) {
                            Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onDescendingChange(!descending) }
                    .padding(start = 14.dp, end = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "倒序显示",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                Switch(
                    checked = descending,
                    onCheckedChange = onDescendingChange,
                )
            }
        }
    }
}

/** 排序图标：三条由长到短、左对齐的横线（与 Material 排序图标一致） */
@Composable
private fun SortGlyph(
    modifier: Modifier = Modifier,
    color: Color = LocalContentColor.current,
) {
    Canvas(modifier) {
        val s = size.width / 24f
        val stroke = 2.2f * s
        fun line(y: Float, endX: Float) {
            drawLine(
                color = color,
                start = Offset(3f * s, y * s),
                end = Offset(endX * s, y * s),
                strokeWidth = stroke,
                cap = StrokeCap.Round,
            )
        }
        line(6f, 21f)
        line(12f, 15f)
        line(18f, 9f)
    }
}

/** 排序菜单里的紧凑单选胶囊：选中时填充主色并加粗，不加对勾图标，宽度按网格等分 */
@Composable
private fun SortChoiceChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(50),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
        contentColor = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
        border = if (selected) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier.height(30.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp),
            horizontalArrangement = Arrangement.Center,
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

/** 首页顶栏「分组展示」开关图标：几张错开叠放的照片卡片 */
@Composable
fun MenuGroupIcon(
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
    iconSize: Dp = 18.dp,
) {
    Canvas(modifier.size(iconSize)) {
        val s = size.width / 24f
        drawRoundRect(
            color = tint.copy(alpha = 0.5f),
            topLeft = Offset(8f * s, 3.5f * s),
            size = Size(12f * s, 11.5f * s),
            cornerRadius = CornerRadius(2.8f * s),
            style = Stroke(width = 1.7f * s, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
        drawRoundRect(
            color = tint.copy(alpha = 0.75f),
            topLeft = Offset(5.5f * s, 6.2f * s),
            size = Size(12.2f * s, 12f * s),
            cornerRadius = CornerRadius(2.8f * s),
            style = Stroke(width = 1.8f * s, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
        drawRoundRect(
            color = tint,
            topLeft = Offset(3f * s, 9f * s),
            size = Size(12.2f * s, 11.5f * s),
            cornerRadius = CornerRadius(2.8f * s),
            style = Stroke(width = 2.0f * s, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

/** 设置菜单「隐私相册」图标：线性锁（线宽与菜单里 Check/Refresh 图标一致） */
@Composable
fun MenuLockIcon(
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
    iconSize: Dp = 20.dp,
) {
    Canvas(modifier.size(iconSize)) {
        val s = size.width / 24f
        val stroke = 2.0f * s
        val style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val shackle = Path().apply {
            moveTo(8.5f * s, 11f * s)
            lineTo(8.5f * s, 8.5f * s)
            cubicTo(8.5f * s, 6.6f * s, 10.1f * s, 5f * s, 12f * s, 5f * s)
            cubicTo(13.9f * s, 5f * s, 15.5f * s, 6.6f * s, 15.5f * s, 8.5f * s)
            lineTo(15.5f * s, 11f * s)
        }
        drawPath(shackle, tint, style = style)
        drawRoundRect(
            color = tint,
            topLeft = Offset(5f * s, 11f * s),
            size = Size(14f * s, 9f * s),
            cornerRadius = CornerRadius(2.5f * s),
            style = style,
        )
        drawCircle(color = tint, radius = 1.25f * s, center = Offset(12f * s, 15.3f * s))
        drawLine(
            color = tint,
            start = Offset(12f * s, 16.1f * s),
            end = Offset(12f * s, 17.2f * s),
            strokeWidth = 1.6f * s,
            cap = StrokeCap.Round,
        )
    }
}

/** 设置菜单「回收站」图标：线性垃圾桶（线宽与菜单里 Check/Refresh 图标一致） */
@Composable
fun MenuTrashIcon(
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
    iconSize: Dp = 20.dp,
) {
    Canvas(modifier.size(iconSize)) {
        val s = size.width / 24f
        val stroke = 2.0f * s
        val style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawLine(tint, Offset(4.5f * s, 7f * s), Offset(19.5f * s, 7f * s), strokeWidth = stroke, cap = StrokeCap.Round)
        val handle = Path().apply {
            moveTo(9.5f * s, 7f * s)
            lineTo(9.5f * s, 5.6f * s)
            cubicTo(9.5f * s, 5.1f * s, 9.9f * s, 4.8f * s, 10.4f * s, 4.8f * s)
            lineTo(13.6f * s, 4.8f * s)
            cubicTo(14.1f * s, 4.8f * s, 14.5f * s, 5.1f * s, 14.5f * s, 5.6f * s)
            lineTo(14.5f * s, 7f * s)
        }
        drawPath(handle, tint, style = style)
        val body = Path().apply {
            moveTo(6.5f * s, 7f * s)
            lineTo(7.35f * s, 19.1f * s)
            cubicTo(7.42f * s, 20f * s, 8.15f * s, 20.6f * s, 9f * s, 20.6f * s)
            lineTo(15f * s, 20.6f * s)
            cubicTo(15.85f * s, 20.6f * s, 16.58f * s, 20f * s, 16.65f * s, 19.1f * s)
            lineTo(17.5f * s, 7f * s)
        }
        drawPath(body, tint, style = style)
        drawLine(tint, Offset(10.3f * s, 11f * s), Offset(10.55f * s, 16.8f * s), strokeWidth = 1.6f * s, cap = StrokeCap.Round)
        drawLine(tint, Offset(13.7f * s, 11f * s), Offset(13.45f * s, 16.8f * s), strokeWidth = 1.6f * s, cap = StrokeCap.Round)
    }
}

/** 设置菜单「相册瘦身」图标：抽象扫把（斜手柄 + 简洁梯形扫把头，不画毛刷细节） */
@Composable
fun MenuBroomIcon(
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
) {
    Canvas(modifier.size(24.dp)) {
        val s = size.width / 24f
        val stroke = 2.4f * s
        val style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round)
        // 手柄：右上 → 左下
        drawLine(tint, Offset(19.8f * s, 4.6f * s), Offset(13.4f * s, 11.0f * s), strokeWidth = stroke, cap = StrokeCap.Round)
        // 扫把头：简洁梯形，不加毛刷细节，线条更粗、整体略大
        val head = Path().apply {
            moveTo(11.8f * s, 9.2f * s)
            lineTo(15.2f * s, 12.6f * s)
            lineTo(11.2f * s, 20.4f * s)
            lineTo(3.8f * s, 13.0f * s)
            close()
        }
        drawPath(head, tint, style = style)
    }
}

/** 设置菜单「QQ图片」图标：抽象企鹅（蛋形身体 + 眼睛 + 小嘴） */
@Composable
fun MenuQqIcon(
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
) {
    Canvas(modifier.size(24.dp)) {
        val s = size.width / 24f
        val stroke = 2.0f * s
        val style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round)
        // 企鹅身体轮廓（头身一体）
        val body = Path().apply {
            moveTo(12f * s, 3.2f * s)
            cubicTo(15.7f * s, 3.2f * s, 18.2f * s, 6.2f * s, 18.2f * s, 10.0f * s)
            cubicTo(18.2f * s, 11.2f * s, 17.8f * s, 12.3f * s, 17.3f * s, 13.1f * s)
            cubicTo(19.4f * s, 14.3f * s, 20.2f * s, 16.8f * s, 19.4f * s, 19.1f * s)
            cubicTo(18.4f * s, 21.5f * s, 15.5f * s, 22.0f * s, 12f * s, 22.0f * s)
            cubicTo(8.5f * s, 22.0f * s, 5.6f * s, 21.5f * s, 4.6f * s, 19.1f * s)
            cubicTo(3.8f * s, 16.8f * s, 4.6f * s, 14.3f * s, 6.7f * s, 13.1f * s)
            cubicTo(6.2f * s, 12.3f * s, 5.8f * s, 11.2f * s, 5.8f * s, 10.0f * s)
            cubicTo(5.8f * s, 6.2f * s, 8.3f * s, 3.2f * s, 12f * s, 3.2f * s)
            close()
        }
        drawPath(body, tint, style = style)
        // 眼睛
        drawCircle(tint, radius = 0.9f * s, center = Offset(9.9f * s, 9.6f * s))
        drawCircle(tint, radius = 0.9f * s, center = Offset(14.1f * s, 9.6f * s))
        // 小嘴
        val beak = Path().apply {
            moveTo(10.8f * s, 11.2f * s)
            lineTo(13.2f * s, 11.2f * s)
            lineTo(12f * s, 13.0f * s)
            close()
        }
        drawPath(beak, tint, style = Stroke(width = 1.5f * s, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

/** 设置菜单「微信图片」图标：两个叠放的聊天气泡 */
@Composable
fun MenuWechatIcon(
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
) {
    val bg = MaterialTheme.colorScheme.surface
    Canvas(modifier.size(24.dp)) {
        val s = size.width / 24f
        val stroke = 2.0f * s
        val style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round)
        // 后面的气泡（左上）及左下角尾巴
        drawRoundRect(
            color = tint,
            topLeft = Offset(2.8f * s, 4.0f * s),
            size = Size(13.0f * s, 10.0f * s),
            cornerRadius = CornerRadius(4.8f * s, 4.8f * s),
            style = style,
        )
        drawLine(tint, Offset(6.4f * s, 13.6f * s), Offset(5.0f * s, 16.5f * s), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(tint, Offset(5.0f * s, 16.5f * s), Offset(9.2f * s, 14.0f * s), strokeWidth = stroke, cap = StrokeCap.Round)
        // 前面的气泡（右下）：先用卡片背景盖住后面气泡，再描边
        drawRoundRect(
            color = bg,
            topLeft = Offset(9.2f * s, 9.2f * s),
            size = Size(12.0f * s, 9.6f * s),
            cornerRadius = CornerRadius(4.6f * s, 4.6f * s),
        )
        drawRoundRect(
            color = tint,
            topLeft = Offset(9.2f * s, 9.2f * s),
            size = Size(12.0f * s, 9.6f * s),
            cornerRadius = CornerRadius(4.6f * s, 4.6f * s),
            style = style,
        )
        // 前面的尾巴（右下）
        drawLine(tint, Offset(16.6f * s, 18.2f * s), Offset(18.4f * s, 20.8f * s), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(tint, Offset(18.4f * s, 20.8f * s), Offset(14.0f * s, 18.7f * s), strokeWidth = stroke, cap = StrokeCap.Round)
    }
}

/** 设置菜单「微信公众号」图标：两片叶子 */
@Composable
fun MenuOfficialIcon(
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
) {
    Canvas(modifier.size(24.dp)) {
        val s = size.width / 24f
        val stroke = 2.0f * s
        val style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round)
        // 左叶：从底部中心向左上方展开
        val leftLeaf = Path().apply {
            moveTo(12f * s, 20f * s)
            cubicTo(8.8f * s, 17.0f * s, 6.4f * s, 12.4f * s, 5.2f * s, 6.8f * s)
            cubicTo(9.6f * s, 8.2f * s, 12.4f * s, 12.6f * s, 12f * s, 20f * s)
            close()
        }
        drawPath(leftLeaf, tint, style = style)
        // 右叶：与左叶对称，向右上方展开
        val rightLeaf = Path().apply {
            moveTo(12f * s, 20f * s)
            cubicTo(15.2f * s, 17.0f * s, 17.6f * s, 12.4f * s, 18.8f * s, 6.8f * s)
            cubicTo(14.4f * s, 8.2f * s, 11.6f * s, 12.6f * s, 12f * s, 20f * s)
            close()
        }
        drawPath(rightLeaf, tint, style = style)
    }
}

/** 视频时长格式化：不足 1 小时显示 m:ss，否则 h:mm:ss */
internal fun formatVideoDuration(ms: Long): String {
    val totalSec = (ms.coerceAtLeast(0L) / 1000L)
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return if (h > 0) String.format(java.util.Locale.US, "%d:%02d:%02d", h, m, s)
    else String.format(java.util.Locale.US, "%d:%02d", m, s)
}

/** 宫格视频封面中央的播放角标 */
@Composable
internal fun VideoPlayBadge(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(34.dp)
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.42f)),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(14.dp)) {
            val triangle = Path().apply {
                moveTo(size.width * 0.14f, 0f)
                lineTo(size.width, size.height / 2f)
                lineTo(size.width * 0.14f, size.height)
                close()
            }
            drawPath(triangle, Color.White)
        }
    }
}

/** 宫格视频封面右下角的时长标签 */
@Composable
internal fun VideoDurationBadge(durationMs: Long, modifier: Modifier = Modifier) {
    if (durationMs <= 0L) return
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(4.dp))
            .background(Color.Black.copy(alpha = 0.62f))
            .padding(horizontal = 4.dp, vertical = 1.dp),
    ) {
        Text(
            text = formatVideoDuration(durationMs),
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
            color = Color.White,
            maxLines = 1,
        )
    }
}

/** 设置菜单「Telegram」图标：纸飞机（线宽与菜单里其它线性图标一致） */
@Composable
fun MenuTelegramIcon(
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
) {
    Canvas(modifier.size(24.dp)) {
        val s = size.width / 24f
        val stroke = 2.0f * s
        val style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round)
        // 纸飞机外轮廓：机头右上 → 左翼 → 中心折点 → 机尾 → 机头
        val plane = Path().apply {
            moveTo(21.2f * s, 3.4f * s)
            lineTo(3.0f * s, 10.6f * s)
            lineTo(10.0f * s, 13.4f * s)
            lineTo(13.4f * s, 20.6f * s)
            close()
        }
        drawPath(plane, tint, style = style)
        // 机头到中心折点的折痕
        drawLine(tint, Offset(21.2f * s, 3.4f * s), Offset(10.0f * s, 13.4f * s), strokeWidth = stroke, cap = StrokeCap.Round)
    }
}

/** 设置菜单「QQ 聊天图片」图标：聊天气泡里带一张小图（线宽与菜单里其它线性图标一致） */
@Composable
fun MenuChatIcon(
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
) {
    Canvas(modifier.size(20.dp)) {
        val s = size.width / 24f
        val stroke = 2.0f * s
        val style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val bubble = Path().apply {
            moveTo(6f * s, 4.8f * s)
            lineTo(18f * s, 4.8f * s)
            cubicTo(19.7f * s, 4.8f * s, 21f * s, 6.1f * s, 21f * s, 7.8f * s)
            lineTo(21f * s, 14.6f * s)
            cubicTo(21f * s, 16.3f * s, 19.7f * s, 17.6f * s, 18f * s, 17.6f * s)
            lineTo(10.2f * s, 17.6f * s)
            lineTo(6.4f * s, 20.4f * s)
            lineTo(6.4f * s, 17.6f * s)
            cubicTo(4.7f * s, 17.6f * s, 3.4f * s, 16.3f * s, 3.4f * s, 14.6f * s)
            lineTo(3.4f * s, 7.8f * s)
            cubicTo(3.4f * s, 6.1f * s, 4.3f * s, 4.8f * s, 6f * s, 4.8f * s)
            close()
        }
        drawPath(bubble, tint, style = style)
        // 气泡里的图片：太阳 + 山
        drawCircle(tint, radius = 1.15f * s, center = Offset(8.7f * s, 9.1f * s))
        val mountain = Path().apply {
            moveTo(6.8f * s, 14.6f * s)
            lineTo(10.2f * s, 11.4f * s)
            lineTo(12.6f * s, 13.6f * s)
            lineTo(14.4f * s, 12f * s)
            lineTo(17.6f * s, 14.6f * s)
        }
        drawPath(mountain, tint, style = style)
    }
}

/** 隐私相册格子右下角的小云朵角标：表示该照片已备份到云端（淡蓝色） */
@Composable
fun CloudMarkIcon(
    modifier: Modifier = Modifier,
    tint: Color = Color(0xFFA9D3FF),
) {
    Canvas(modifier.size(14.dp)) {
        val s = size.width / 24f
        val cloud = Path().apply {
            moveTo(7f * s, 19f * s)
            lineTo(17f * s, 19f * s)
            cubicTo(19.6f * s, 19f * s, 21.5f * s, 17f * s, 21.5f * s, 14.6f * s)
            cubicTo(21.5f * s, 12.4f * s, 19.9f * s, 10.6f * s, 17.7f * s, 10.2f * s)
            cubicTo(17.0f * s, 7.6f * s, 14.7f * s, 5.8f * s, 11.9f * s, 5.8f * s)
            cubicTo(8.7f * s, 5.8f * s, 6.1f * s, 8.2f * s, 5.8f * s, 11.3f * s)
            cubicTo(3.9f * s, 11.7f * s, 2.5f * s, 13.3f * s, 2.5f * s, 15.2f * s)
            cubicTo(2.5f * s, 17.3f * s, 4.3f * s, 19f * s, 7f * s, 19f * s)
            close()
        }
        drawPath(path = cloud, color = tint)
    }
}
/** 分类标签栏：首页与隐私相册共用（双行显示标题与数量，选中项加粗并高亮为主色，宽度紧凑，可横向滚动） */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CategoryTabs(
    total: Int,
    counts: Map<PhotoCategory, Int>,
    selected: Int,
    onSelect: (Int) -> Unit,
    categories: List<PhotoCategory> = PhotoCategory.entries,
    /** 追加在分类后面的额外标签页（如「视频」），默认空 */
    extraTabs: List<Pair<String, Int>> = emptyList(),
) {
    val labels = buildList {
        add("全部" to total)
        categories.forEach { add(it.label to (counts[it] ?: 0)) }
        extraTabs.forEach { add(it) }
    }
    val scrollState = rememberScrollState()
    val bringIntoView = remember(categories.size, extraTabs.size) {
        List(categories.size + extraTabs.size + 1) { BringIntoViewRequester() }
    }
    LaunchedEffect(selected, bringIntoView.size) {
        bringIntoView.getOrNull(selected)?.bringIntoView()
    }
    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(scrollState),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            labels.forEachIndexed { index, (label, count) ->
                val isSelected = index == selected
                Column(
                    modifier = Modifier
                        .bringIntoViewRequester(bringIntoView[index])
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
                        text = count.toString(),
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

