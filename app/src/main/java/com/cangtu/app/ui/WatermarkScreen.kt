package com.cangtu.app.ui

import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.cangtu.app.data.PhotoEntity
import com.cangtu.app.image.NormalizedRect
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

private enum class WmStage { SETTINGS, PROCESSING, DONE }

/**
 * 去水印独立界面：
 * 1. 选择页：自动识别右下角水印区域（识别引擎插件提供 OCR 能力；识别不到时提示手动），
 *    也可以直接在图片上拖动重新框选水印区域；
 * 2. 处理页：显示本地图像修复进度，可取消 / 返回打断；
 * 3. 结果页：同一画面内左右分割对比（细线+圆点可拖动），底部「丢弃结果」「保存到相册」。
 */
@Composable
fun WatermarkScreen(
    photo: PhotoEntity,
    vm: AlbumViewModel,
    onClose: () -> Unit,
    /** 从隐私相册进入时非空：结果页额外提供「保存到隐私相册」 */
    privacyTarget: PrivacySaveTarget? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    var stage by remember { mutableStateOf(WmStage.SETTINGS) }
    var region by remember { mutableStateOf<NormalizedRect?>(null) }
    var detecting by remember { mutableStateOf(true) }
    var status by remember { mutableStateOf("正在自动识别水印区域…") }
    var progress by remember { mutableStateOf(0f) }
    var result by remember { mutableStateOf<WatermarkResult?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var savingToPrivacy by remember { mutableStateOf(false) }
    var cancelling by remember { mutableStateOf(false) }
    val cancelFlag = remember { AtomicBoolean(false) }
    var dragStart by remember { mutableStateOf<Pair<Float, Float>?>(null) }
    var dragPrev by remember { mutableStateOf<NormalizedRect?>(null) }

    fun startDetect() {
        if (stage != WmStage.SETTINGS) return
        detecting = true
        status = "正在自动识别水印区域…"
        scope.launch {
            val r = vm.detectWatermark(photo)
            if (r != null) {
                region = r
                status = "已自动识别水印区域，可在图片上拖动重新框选"
            } else {
                status = "未自动识别到水印，请在图片上拖动框选水印区域"
            }
            detecting = false
        }
    }

    LaunchedEffect(photo.uri) { startDetect() }

    fun cancelProcessing() {
        if (stage == WmStage.PROCESSING && !cancelling) {
            cancelling = true
            cancelFlag.set(true)
        }
    }

    fun discardResult() {
        result?.let { vm.discardWatermarkResult(it) }
        result = null
        error = null
        progress = 0f
        cancelling = false
        cancelFlag.set(false)
        stage = WmStage.SETTINGS
    }

    val locked = saving || savingToPrivacy
    val handleBack: () -> Unit = {
        if (!locked) {
            when (stage) {
                WmStage.SETTINGS -> onClose()
                WmStage.DONE -> discardResult()
                WmStage.PROCESSING -> cancelProcessing()
            }
        }
    }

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
                Text("去水印", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            }

            when (stage) {
                WmStage.SETTINGS -> SelectionContent(
                    photo = photo,
                    region = region,
                    detecting = detecting,
                    status = status,
                    error = error,
                    onDetect = { startDetect() },
                    onDragStart = { nx, ny ->
                        dragPrev = region
                        dragStart = nx to ny
                        region = NormalizedRect.of(nx, ny, nx, ny)
                        status = "已手动框选水印区域，可继续拖动调整"
                        error = null
                    },
                    onDrag = { nx, ny ->
                        val s = dragStart
                        if (s != null) {
                            region = NormalizedRect.of(s.first, s.second, nx, ny)
                        }
                    },
                    onDragEnd = {
                        val r = region
                        if (r == null || r.width < 0.02f || r.height < 0.02f) region = dragPrev
                        dragStart = null
                    },
                    onStart = {
                        val r = region ?: return@SelectionContent
                        error = null
                        progress = 0f
                        cancelling = false
                        cancelFlag.set(false)
                        stage = WmStage.PROCESSING
                        scope.launch {
                            vm.removeWatermarkToTemp(
                                photo = photo,
                                region = r,
                                onProgress = { p -> mainHandler.post { progress = p } },
                                isCancelled = { cancelFlag.get() },
                            ).onSuccess {
                                if (cancelFlag.get()) {
                                    vm.discardWatermarkResult(it)
                                    cancelling = false
                                    stage = WmStage.SETTINGS
                                } else {
                                    result = it
                                    stage = WmStage.DONE
                                }
                            }.onFailure {
                                cancelling = false
                                if (cancelFlag.get()) {
                                    error = null
                                    stage = WmStage.SETTINGS
                                } else {
                                    error = "去水印失败：${it.message ?: it.javaClass.simpleName}"
                                    stage = WmStage.SETTINGS
                                }
                            }
                        }
                    },
                )
                WmStage.PROCESSING -> WatermarkProcessingContent(
                    progress = progress,
                    cancelling = cancelling,
                    onCancel = { cancelProcessing() },
                )
                WmStage.DONE -> {
                    val res = result
                    if (res != null) {
                        WatermarkResultContent(
                            photoUri = photo.uri,
                            result = res,
                            saving = saving,
                            savingToPrivacy = savingToPrivacy,
                            canSavePrivacy = privacyTarget != null,
                            error = error,
                            onDiscard = { if (!saving && !savingToPrivacy) discardResult() },
                            onSave = {
                                if (!saving && !savingToPrivacy) {
                                    saving = true
                                    error = null
                                    scope.launch {
                                        vm.saveWatermarkToAlbum(photo, res)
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
                            },
                            onSavePrivacy = {
                                val target = privacyTarget
                                if (target != null && !saving && !savingToPrivacy) {
                                    savingToPrivacy = true
                                    error = null
                                    scope.launch {
                                        vm.saveWatermarkResultToPrivacyAlbum(photo, res, target)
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
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ColumnScope.SelectionContent(
    photo: PhotoEntity,
    region: NormalizedRect?,
    detecting: Boolean,
    status: String,
    error: String?,
    onDetect: () -> Unit,
    onDragStart: (Float, Float) -> Unit,
    onDrag: (Float, Float) -> Unit,
    onDragEnd: () -> Unit,
    onStart: () -> Unit,
) {
    val w = photo.width
    val h = photo.height
    val aspect = if (w > 0 && h > 0) w.toFloat() / h else 1f

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .weight(1f)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        BoxWithConstraints(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            val maxW: Dp = maxWidth
            val maxH: Dp = maxHeight
            val boxW: Dp
            val boxH: Dp
            if (maxW.value / maxH.value.coerceAtLeast(1f) > aspect) {
                boxH = maxH
                boxW = maxH * aspect
            } else {
                boxW = maxW
                boxH = maxW / aspect
            }
            Box(
                modifier = Modifier
                    .size(boxW, boxH)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.Black)
                    .pointerInput(photo.uri) {
                        detectDragGestures(
                            onDragStart = { offset ->
                                val sw = size.width.toFloat().coerceAtLeast(1f)
                                val sh = size.height.toFloat().coerceAtLeast(1f)
                                onDragStart(
                                    (offset.x / sw).coerceIn(0f, 1f),
                                    (offset.y / sh).coerceIn(0f, 1f),
                                )
                            },
                            onDrag = { change, _ ->
                                change.consume()
                                val sw = size.width.toFloat().coerceAtLeast(1f)
                                val sh = size.height.toFloat().coerceAtLeast(1f)
                                onDrag(
                                    (change.position.x / sw).coerceIn(0f, 1f),
                                    (change.position.y / sh).coerceIn(0f, 1f),
                                )
                            },
                            onDragEnd = { onDragEnd() },
                            onDragCancel = { onDragEnd() },
                        )
                    },
            ) {
                AsyncImage(
                    model = photo.uri,
                    contentDescription = "待去水印图片",
                    contentScale = ContentScale.FillBounds,
                    modifier = Modifier.fillMaxSize(),
                )
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val r = region ?: return@Canvas
                    if (r.width <= 0f || r.height <= 0f) return@Canvas
                    val l = r.left * size.width
                    val t = r.top * size.height
                    val rw = r.width * size.width
                    val rh = r.height * size.height
                    drawRect(
                        color = Color(0xFFFF5252).copy(alpha = 0.18f),
                        topLeft = Offset(l, t),
                        size = Size(rw, rh),
                    )
                    drawRect(
                        color = Color(0xFFFF5252),
                        topLeft = Offset(l, t),
                        size = Size(rw, rh),
                        style = Stroke(width = 2.dp.toPx()),
                    )
                }
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                status,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(onClick = onDetect, enabled = !detecting) { Text("重新识别") }
        }
        if (detecting) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        Text(
            "水印通常位于右下角；未识别到时可直接在图片上按住拖动框选水印区域。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (error != null) {
            Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        Spacer(Modifier.height(2.dp))
        Button(
            onClick = onStart,
            enabled = region != null && !detecting,
            modifier = Modifier.fillMaxWidth().height(48.dp),
        ) { Text("开始去水印", style = MaterialTheme.typography.titleSmall) }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun WatermarkProcessingContent(progress: Float, cancelling: Boolean, onCancel: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            if (cancelling) "正在取消…" else "正在去除水印 ${(progress * 100).roundToInt()}%",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(14.dp))
        LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(12.dp))
        Text(
            "正在本地修复画面，可随时取消",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(20.dp))
        TextButton(
            onClick = onCancel,
            enabled = !cancelling,
            modifier = Modifier.height(44.dp),
        ) { Text(if (cancelling) "正在取消…" else "取消去水印", style = MaterialTheme.typography.labelLarge) }
    }
}

@Composable
private fun WatermarkResultContent(
    photoUri: String,
    result: WatermarkResult,
    saving: Boolean,
    savingToPrivacy: Boolean,
    canSavePrivacy: Boolean,
    error: String?,
    onDiscard: () -> Unit,
    onSave: () -> Unit,
    onSavePrivacy: () -> Unit,
) {
    val busy = saving || savingToPrivacy
    Column(modifier = Modifier.fillMaxSize()) {
        BeforeAfterCompare(
            originalModel = photoUri,
            resultModel = File(result.filePath),
            resultLabel = "去水印",
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(horizontal = 10.dp, vertical = 6.dp),
        )
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                "输出 ${result.width} × ${result.height} · 拖动中间圆点调整左右对比范围",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (error != null) {
                Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp, bottom = if (canSavePrivacy) 4.dp else 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = onDiscard,
                    enabled = !busy,
                    modifier = Modifier.weight(1f).height(46.dp),
                ) { Text("丢弃结果") }
                Button(
                    onClick = onSave,
                    enabled = !busy,
                    modifier = Modifier.weight(1f).height(46.dp),
                ) { Text(if (saving) "保存中…" else "保存到相册") }
            }
            if (canSavePrivacy) {
                Button(
                    onClick = onSavePrivacy,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth().height(46.dp),
                ) { Text(if (savingToPrivacy) "保存中…" else "保存到隐私相册") }
                Spacer(Modifier.height(10.dp))
            }
        }
    }
}
