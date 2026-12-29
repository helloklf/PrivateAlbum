package com.cangtu.app.ui

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.cangtu.app.data.ImageObfuscator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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

/** 图片混淆/解混淆操作方向；两种操作互为逆操作 */
internal enum class ObfuscateMode(val label: String, val fileSuffix: String, val decode: Boolean) {
    OBFUSCATE("混淆", "obf", false),
    DEOBFUSCATE("解混淆", "dec", true),
}

/** 小眼睛菜单：点击后选择混淆 / 解混淆；已有处理结果时还可切回原图 */
@Composable
internal fun ObfuscateMenuButton(
    activeMode: ObfuscateMode?,
    busy: Boolean,
    enabled: Boolean,
    onSelect: (ObfuscateMode) -> Unit,
    onShowOriginal: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    val active = activeMode != null
    Box(modifier) {
        IconButton(
            onClick = { expanded = true },
            enabled = enabled && !busy,
            modifier = Modifier.size(32.dp),
        ) {
            if (busy) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.primary,
                )
            } else {
                // 启用混淆/解混淆时显示实心紫色圆形高亮，避免只改图标颜色看不出来
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(if (active) MaterialTheme.colorScheme.primary else Color.Transparent),
                    contentAlignment = Alignment.Center,
                ) {
                    MaskIcon(
                        modifier = Modifier.size(19.dp),
                        tint = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                        cutoutColor = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerLow,
                    )
                }
            }
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            shape = RoundedCornerShape(14.dp),
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 0.dp,
            shadowElevation = 6.dp,
            modifier = Modifier.width(118.dp),
        ) {
            DropdownMenuItem(
                text = { Text("混淆", style = MaterialTheme.typography.bodyMedium) },
                trailingIcon = if (activeMode == ObfuscateMode.OBFUSCATE) {
                    {
                        Icon(
                            Icons.Filled.Check,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                } else {
                    null
                },
                contentPadding = PaddingValues(horizontal = 10.dp),
                modifier = Modifier.height(36.dp),
                onClick = {
                    expanded = false
                    onSelect(ObfuscateMode.OBFUSCATE)
                },
            )
            DropdownMenuItem(
                text = { Text("解混淆", style = MaterialTheme.typography.bodyMedium) },
                trailingIcon = if (activeMode == ObfuscateMode.DEOBFUSCATE) {
                    {
                        Icon(
                            Icons.Filled.Check,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                } else {
                    null
                },
                contentPadding = PaddingValues(horizontal = 10.dp),
                modifier = Modifier.height(36.dp),
                onClick = {
                    expanded = false
                    onSelect(ObfuscateMode.DEOBFUSCATE)
                },
            )
            if (activeMode != null) {
                HorizontalDivider()
                DropdownMenuItem(
                    text = { Text("显示原图", style = MaterialTheme.typography.bodyMedium) },
                    contentPadding = PaddingValues(horizontal = 10.dp),
                    modifier = Modifier.height(36.dp),
                    onClick = {
                        expanded = false
                        onShowOriginal()
                    },
                )
            }
        }
    }
}

/** 混淆/解混淆处理结果的显示状态：记录当前操作方向、各方向缓存文件和处理中状态 */
@Stable
internal class ObfuscatePreviewState {
    private val activeModes = mutableStateMapOf<String, ObfuscateMode>()
    private val busyKeys = mutableStateMapOf<String, Boolean>()
    private val files = mutableStateMapOf<String, File>()
    private val autoCheckedKeys = mutableSetOf<String>()

    fun modeOf(key: String): ObfuscateMode? = activeModes[key]

    /** 本次详情会话是否已经自动检查过该图的混淆元数据 */
    fun hasAutoChecked(key: String): Boolean = key in autoCheckedKeys

    fun markAutoChecked(key: String) {
        autoCheckedKeys.add(key)
    }

    fun isBusy(key: String): Boolean = busyKeys[key] == true

    fun hasCached(key: String, mode: ObfuscateMode): Boolean =
        files[cacheKey(key, mode)]?.exists() == true

    /** 当前正在显示的变换结果；未选择操作或仍在处理时为 null */
    fun transformedFile(key: String): File? {
        val mode = activeModes[key] ?: return null
        return files[cacheKey(key, mode)]?.takeIf { it.exists() }
    }

    fun setMode(key: String, mode: ObfuscateMode) {
        activeModes[key] = mode
    }

    fun showOriginal(key: String) {
        activeModes.remove(key)
    }

    fun clearActiveIf(key: String, mode: ObfuscateMode) {
        if (activeModes[key] == mode) activeModes.remove(key)
    }

    fun setBusy(key: String, busy: Boolean) {
        if (busy) busyKeys[key] = true else busyKeys.remove(key)
    }

    /** 在 IO 线程生成混淆/解混淆结果并记入缓存，结束后清掉处理中标记 */
    suspend fun transformAndStore(
        key: String,
        mode: ObfuscateMode,
        outFile: File,
        loadBitmap: () -> Bitmap?,
    ): Boolean {
        val ok = createTransformedFile(loadBitmap, outFile, mode)
        if (ok) {
            files[cacheKey(key, mode)] = outFile
        } else {
            clearActiveIf(key, mode)
        }
        setBusy(key, false)
        return ok
    }

    private fun cacheKey(key: String, mode: ObfuscateMode): String = "$key#${mode.name}"
}

@Composable
internal fun rememberObfuscatePreviewState(): ObfuscatePreviewState =
    remember { ObfuscatePreviewState() }

/** 图片显示区域右下角的下载小按钮：把处理后的图片保存到手机相册 Pictures/藏图 */
@Composable
internal fun SaveToGalleryButton(
    file: File,
    displayName: String,
    mode: ObfuscateMode,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var saving by remember(file) { mutableStateOf(false) }
    Box(
        modifier = modifier
            .size(30.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.primary)
            .border(1.dp, MaterialTheme.colorScheme.primary, CircleShape)
            .clickable(enabled = !saving) {
                if (saving) return@clickable
                saving = true
                scope.launch {
                    val ok = saveImageToGallery(context, file, transformedGalleryName(displayName, mode))
                    saving = false
                    Toast.makeText(
                        context,
                        if (ok) "已保存到相册" else "保存失败",
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
            .semantics { contentDescription = "保存到相册" },
        contentAlignment = Alignment.Center,
    ) {
        if (saving) {
            CircularProgressIndicator(
                modifier = Modifier.size(15.dp),
                strokeWidth = 1.6.dp,
                color = MaterialTheme.colorScheme.onPrimary,
            )
        } else {
            DownloadGlyph(
                modifier = Modifier.size(19.dp),
                tint = MaterialTheme.colorScheme.onPrimary,
            )
        }
    }
}

@Composable
private fun DownloadGlyph(modifier: Modifier, tint: Color) {
    Canvas(modifier) {
        val s = size.minDimension / 24f
        val stroke = 2.5f * s
        // 向下箭头 + 底部托盘，尽量撑满画布，减少按钮内留白
        drawLine(tint, Offset(12f * s, 3f * s), Offset(12f * s, 15f * s), stroke, StrokeCap.Round)
        drawLine(tint, Offset(7f * s, 10f * s), Offset(12f * s, 15f * s), stroke, StrokeCap.Round)
        drawLine(tint, Offset(17f * s, 10f * s), Offset(12f * s, 15f * s), stroke, StrokeCap.Round)
        drawLine(tint, Offset(4.5f * s, 20f * s), Offset(19.5f * s, 20f * s), stroke, StrokeCap.Round)
    }
}

/** 生成保存到相册的文件名：<原文件名>_混淆/解混淆_<时间>.jpg */
internal fun transformedGalleryName(displayName: String, mode: ObfuscateMode): String {
    val base = displayName.substringBeforeLast('.', displayName)
        .replace(Regex("""[\\/:*?"<>|]"""), "_")
        .take(40)
        .ifBlank { "image" }
    val ts = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
    return "${base}_${mode.label}_$ts.jpg"
}

/** 把文件写入系统相册 Pictures/藏图，失败时回滚插入的记录 */
internal suspend fun saveImageToGallery(
    context: Context,
    source: File,
    fileName: String,
    mimeType: String = "image/jpeg",
): Boolean =
    withContext(Dispatchers.IO) {
        if (!source.exists() || source.length() <= 0) return@withContext false
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/藏图")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = runCatching {
            resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        }.getOrNull() ?: return@withContext false
        try {
            val copied = source.inputStream().use { input ->
                resolver.openOutputStream(uri)?.use { output ->
                    input.copyTo(output)
                    true
                } ?: false
            }
            if (!copied) error("写入相册失败")
            resolver.update(
                uri,
                ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
                null,
                null,
            )
            true
        } catch (_: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            false
        }
    }

/** 把视频文件写入系统相册 Movies/藏图，失败时回滚插入的记录 */
internal suspend fun saveVideoToGallery(
    context: Context,
    source: File,
    fileName: String,
    mimeType: String = "video/mp4",
): Boolean =
    withContext(Dispatchers.IO) {
        if (!source.exists() || source.length() <= 0) return@withContext false
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/藏图")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = runCatching {
            resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
        }.getOrNull() ?: return@withContext false
        try {
            val copied = source.inputStream().use { input ->
                resolver.openOutputStream(uri)?.use { output ->
                    input.copyTo(output)
                    true
                } ?: false
            }
            if (!copied) error("写入相册失败")
            resolver.update(
                uri,
                ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
                null,
                null,
            )
            true
        } catch (_: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            false
        }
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
        CompactPopupMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            width = 172.dp,
        ) {
            CompactMenuItem(
                text = "原图分享",
                leadingIcon = {
                    Icon(
                        Icons.Filled.Share,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                onClick = {
                    expanded = false
                    onClickOriginal()
                },
            )
            CompactMenuItem(
                text = "混淆分享",
                leadingIcon = {
                    MaskIcon(
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        cutoutColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    )
                },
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

/** 加载原图 → 按指定方向混淆/解混淆 → 保存到缓存文件（详情页切换显示用）；在 IO 线程执行 */
internal suspend fun createTransformedFile(
    loadBitmap: () -> Bitmap?,
    outFile: File,
    mode: ObfuscateMode,
): Boolean {
    return withContext(Dispatchers.IO) {
        runCatching { ImageObfuscator.processToFile(loadBitmap, outFile, decode = mode.decode) }.getOrDefault(false)
    }
}
