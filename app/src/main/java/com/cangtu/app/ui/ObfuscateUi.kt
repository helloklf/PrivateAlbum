package com.cangtu.app.ui

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.cangtu.app.data.ImageObfuscator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** 「马斯克」/面具图标：详情左上角切换解混淆显示 */
@Composable
fun MaskIcon(
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
    cutoutColor: Color = MaterialTheme.colorScheme.surfaceContainerLow,
) {
    Canvas(modifier.size(20.dp)) {
        val s = size.width / 24f
        val mask = Path().apply {
            moveTo(2.5f * s, 8.6f * s)
            cubicTo(5f * s, 5f * s, 9f * s, 5f * s, 12f * s, 7.4f * s)
            cubicTo(15f * s, 5f * s, 19f * s, 5f * s, 21.5f * s, 8.6f * s)
            cubicTo(22.6f * s, 10.2f * s, 21f * s, 14.8f * s, 18.4f * s, 16.4f * s)
            cubicTo(15.8f * s, 18f * s, 13.8f * s, 16f * s, 12f * s, 14f * s)
            cubicTo(10.2f * s, 16f * s, 8.2f * s, 18f * s, 5.6f * s, 16.4f * s)
            cubicTo(3f * s, 14.8f * s, 1.4f * s, 10.2f * s, 2.5f * s, 8.6f * s)
            close()
        }
        drawPath(path = mask, color = tint)
        drawEye(cutoutColor, Offset(5.2f * s, 9.5f * s), Size(5.1f * s, 3.2f * s))
        drawEye(cutoutColor, Offset(13.7f * s, 9.5f * s), Size(5.1f * s, 3.2f * s))
    }
}

private fun DrawScope.drawEye(color: Color, topLeft: Offset, size: Size) {
    drawOval(color = color, topLeft = topLeft, size = size)
}

/** 详情页「分享」按钮：点击弹出 ContextMenu，选择原图分享 / 混淆分享 */
@Composable
fun ShareMenuButton(
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClickOriginal: () -> Unit,
    onClickObfuscated: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier) {
        OutlinedButton(
            onClick = { expanded = true },
            enabled = enabled,
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
            modifier = Modifier.height(36.dp),
        ) {
            Icon(Icons.Filled.Share, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
            Text("分享", style = MaterialTheme.typography.labelLarge)
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            shape = RoundedCornerShape(18.dp),
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 0.dp,
            shadowElevation = 10.dp,
            modifier = Modifier.width(176.dp),
        ) {
            DropdownMenuItem(
                leadingIcon = {
                    Icon(Icons.Filled.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                },
                text = { Text("原图分享") },
                contentPadding = PaddingValues(horizontal = 14.dp),
                onClick = {
                    expanded = false
                    onClickOriginal()
                },
            )
            DropdownMenuItem(
                leadingIcon = {
                    MaskIcon(
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        cutoutColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    )
                },
                text = { Text("混淆分享") },
                contentPadding = PaddingValues(horizontal = 14.dp),
                onClick = {
                    expanded = false
                    onClickObfuscated()
                },
            )
        }
    }
}

/** 把图片混淆（与网站「混淆」方向一致）并保存到缓存，再调起系统分享；失败返回 false */
internal suspend fun shareObfuscatedPhoto(context: Context, loadBitmap: () -> Bitmap?): Boolean {
    return withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "obfuscated").apply { mkdirs() }
        val out = File(dir, "xfq_${System.currentTimeMillis()}.jpg")
        val saved = runCatching { ImageObfuscator.obfuscateToFile(loadBitmap, out) }.getOrDefault(false)
        if (!saved) {
            out.delete()
            return@withContext false
        }
        try {
            val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", out)
            withContext(Dispatchers.Main) { sharePhoto(context, uri.toString()) }
            true
        } catch (_: Exception) {
            false
        }
    }
}

/** 加载原图 → 解混淆 → 保存到缓存文件（详情页切换显示用）；在 IO 线程执行 */
internal suspend fun createDeobfuscatedFile(loadBitmap: () -> Bitmap?, outFile: File): Boolean {
    return withContext(Dispatchers.IO) {
        runCatching { ImageObfuscator.processToFile(loadBitmap, outFile, decode = true) }.getOrDefault(false)
    }
}
