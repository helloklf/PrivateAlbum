package com.cangtu.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlin.math.roundToInt

/**
 * 处理前后对比画面：同一个画面框内叠放原图与处理结果（相同位置与缩放，完整对齐），
 * 分割线左侧显示原图、右侧显示处理结果；中间 1dp 细白线 + 可按住拖动的圆点调整左右比例，
 * 可一直拖到最左/最右（0%~100%）。
 */
@Composable
fun BeforeAfterCompare(
    originalModel: Any,
    resultModel: Any,
    resultLabel: String,
    modifier: Modifier = Modifier,
) {
    var ratio by remember { mutableStateOf(0.5f) }
    BoxWithConstraints(modifier = modifier) {
        val density = LocalDensity.current
        val totalWidthPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val splitX = totalWidthPx * ratio
        val handleWidth = 36.dp
        val handleWidthPx = with(density) { handleWidth.toPx() }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(12.dp))
                .background(Color.Black),
        ) {
            AsyncImage(
                model = originalModel,
                contentDescription = "原图",
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
            AsyncImage(
                model = resultModel,
                contentDescription = resultLabel,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .drawWithContent {
                        // 只绘制分割线右侧的处理结果
                        clipRect(left = splitX) {
                            this@drawWithContent.drawContent()
                        }
                    },
            )
            Surface(
                modifier = Modifier.align(Alignment.TopStart).padding(8.dp),
                shape = RoundedCornerShape(8.dp),
                color = Color.Black.copy(alpha = 0.6f),
            ) {
                Text(
                    "原图",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
            Surface(
                modifier = Modifier.align(Alignment.TopEnd).padding(8.dp),
                shape = RoundedCornerShape(8.dp),
                color = Color.Black.copy(alpha = 0.6f),
            ) {
                Text(
                    resultLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
        }
        // 分割线 + 拖动圆点放在裁剪容器外，拖到最左/最右时圆点不会被裁掉一半
        Box(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .offset { IntOffset((splitX - handleWidthPx / 2f).roundToInt(), 0) }
                .width(handleWidth)
                .fillMaxHeight()
                .pointerInput(totalWidthPx) {
                    detectHorizontalDragGestures { change, dragAmount ->
                        change.consume()
                        ratio = (ratio + dragAmount / totalWidthPx).coerceIn(0f, 1f)
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .width(1.dp)
                    .fillMaxHeight()
                    .background(Color.White.copy(alpha = 0.9f)),
            )
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primary,
                shadowElevation = 3.dp,
                modifier = Modifier.size(26.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.onPrimary),
                    )
                }
            }
        }
    }
}
