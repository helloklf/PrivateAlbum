package com.cangtu.app.ui

import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.cangtu.app.AppFeatures
import com.cangtu.app.data.PhotoCategory
import com.cangtu.app.data.PhotoEntity
import com.cangtu.app.image.ImageTool
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.draw.drawWithContent

/** CPU 超分单次输出像素上限，与 sr-plugin 的 RealEsrganUpscaler.MAX_OUTPUT_PIXELS 保持一致 */
private const val SR_CPU_MAX_OUTPUT_PIXELS = 16_000_000L

/** 骁龙 NPU 超分单次输出像素上限，与 sr-qnn-plugin 的 QnnSrEngine.MAX_OUTPUT_PIXELS 保持一致 */
private const val SR_NPU_MAX_OUTPUT_PIXELS = 216_000_000L

/** 输出位图尺寸上限（超过 JPEG/位图的安全范围） */
private const val SR_MAX_OUTPUT_SIDE = 32766L

/** 按当前降噪模式/插件状态选择本次实际生效的输出像素上限 */
private fun maxOutputPixelsFor(denoiseMode: String): Long =
    if (AppFeatures.hasFastSuperResolution && denoiseMode == ImageTool.DENOISE_STANDARD) {
        SR_NPU_MAX_OUTPUT_PIXELS
    } else {
        SR_CPU_MAX_OUTPUT_PIXELS
    }

private fun outputFits(ow: Long, oh: Long, maxPixels: Long): Boolean =
    ow > 0 && oh > 0 && ow <= SR_MAX_OUTPUT_SIDE && oh <= SR_MAX_OUTPUT_SIDE && ow * oh <= maxPixels

private enum class SrStage { SETTINGS, PROCESSING, DONE }

/**
 * 图片超分独立界面：
 * 1. 设置页：选择超分方式（2×/4× 放大倍数），显示输出分辨率与限制；
 * 2. 处理页：显示本地推理进度；
 * 3. 结果页：左右 2 分格对比原图与超分结果，底部「丢弃结果」「保存到相册」。
 */
@Composable
fun UpscaleScreen(
    photo: PhotoEntity,
    vm: AlbumViewModel,
    onClose: () -> Unit,
    /** 从隐私相册进入时非空：结果页额外提供「保存到隐私相册」 */
    privacyTarget: PrivacySaveTarget? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    var stage by remember { mutableStateOf(SrStage.SETTINGS) }
    var scale by remember { mutableStateOf(2) }
    var denoiseMode by remember {
        // 动漫分类照片默认选动漫专用模型（需 CPU 超分插件）；否则有 NPU 默认标准降噪，没有则弱降噪
        val animeDefault = photo.category == PhotoCategory.ANIME.key && AppFeatures.hasCpuSuperResolution
        mutableStateOf(
            when {
                animeDefault -> ImageTool.DENOISE_ANIME
                AppFeatures.hasFastSuperResolution -> ImageTool.DENOISE_STANDARD
                else -> ImageTool.DENOISE_WEAK
            }
        )
    }
    var progress by remember { mutableStateOf(0f) }
    var result by remember { mutableStateOf<UpscaleResult?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var savingToPrivacy by remember { mutableStateOf(false) }
    var cancelling by remember { mutableStateOf(false) }
    val cancelFlag = remember { AtomicBoolean(false) }

    val w = photo.width
    val h = photo.height
    val sizeKnown = w > 0 && h > 0
    val maxOutputPixels = maxOutputPixelsFor(denoiseMode)
    val fits2 = !sizeKnown || outputFits(w.toLong() * 2, h.toLong() * 2, maxOutputPixels)
    val fits4 = !sizeKnown || outputFits(w.toLong() * 4, h.toLong() * 4, maxOutputPixels)

    fun cancelProcessing() {
        if (stage == SrStage.PROCESSING && !cancelling) {
            cancelling = true
            cancelFlag.set(true)
        }
    }

    fun discardResult() {
        result?.let { vm.discardUpscaleResult(it) }
        result = null
        error = null
        progress = 0f
        cancelling = false
        cancelFlag.set(false)
        stage = SrStage.SETTINGS
    }

    val locked = saving || savingToPrivacy
    val handleBack: () -> Unit = {
        if (!locked) {
            when (stage) {
                SrStage.SETTINGS -> onClose()
                SrStage.DONE -> discardResult()
                // 处理中点击返回/取消：打断当前分块推理并回到设置页
                SrStage.PROCESSING -> cancelProcessing()
            }
        }
    }

    // 直接在宿主 Activity 窗口内铺满显示（不走独立 Dialog 窗口），状态栏/导航栏背景和图标颜色与主界面一致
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
                    Text("图片超分", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                }

                when (stage) {
                    SrStage.SETTINGS -> SettingsContent(
                        photo = photo,
                        scale = scale,
                        fits2 = fits2,
                        fits4 = fits4,
                        denoiseMode = denoiseMode,
                        maxOutputPixels = maxOutputPixels,
                        error = error,
                        onSelectScale = { scale = it },
                        onSelectDenoise = { mode ->
                            denoiseMode = mode
                            // 从 NPU 切回 CPU 时上限缩小，若当前 4× 已超限则自动回到 2×
                            if (scale == 4 && !outputFits(w.toLong() * 4, h.toLong() * 4, maxOutputPixelsFor(mode))) {
                                scale = 2
                            }
                        },
                        onStart = {
                            error = null
                            progress = 0f
                            cancelling = false
                            cancelFlag.set(false)
                            stage = SrStage.PROCESSING
                            scope.launch {
                                vm.upscaleToTemp(
                                    photo = photo,
                                    scale = scale,
                                    onProgress = { p -> mainHandler.post { progress = p } },
                                    isCancelled = { cancelFlag.get() },
                                    denoiseMode = denoiseMode,
                                ).onSuccess {
                                    if (cancelFlag.get()) {
                                        vm.discardUpscaleResult(it)
                                        cancelling = false
                                        stage = SrStage.SETTINGS
                                    } else {
                                        result = it
                                        stage = SrStage.DONE
                                    }
                                }.onFailure {
                                    cancelling = false
                                    if (cancelFlag.get()) {
                                        // 用户主动取消：直接回到设置页，不提示错误
                                        error = null
                                        stage = SrStage.SETTINGS
                                    } else {
                                        error = "超分失败：${it.message ?: it.javaClass.simpleName}"
                                        stage = SrStage.SETTINGS
                                    }
                                }
                            }
                        },
                    )
                    SrStage.PROCESSING -> ProcessingContent(
                        progress = progress,
                        cancelling = cancelling,
                        onCancel = { cancelProcessing() },
                    )
                    SrStage.DONE -> {
                        val res = result
                        if (res != null) {
                            ComparisonContent(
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
                                            vm.saveUpscaleToAlbum(photo, res)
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
                                            vm.saveUpscaleResultToPrivacyAlbum(photo, res, target)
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
private fun SettingsContent(
    photo: PhotoEntity,
    scale: Int,
    fits2: Boolean,
    fits4: Boolean,
    denoiseMode: String,
    maxOutputPixels: Long,
    error: String?,
    onSelectScale: (Int) -> Unit,
    onSelectDenoise: (String) -> Unit,
    onStart: () -> Unit,
) {
    val w = photo.width
    val h = photo.height
    val sizeKnown = w > 0 && h > 0

    fun optionDesc(s: Int): String {
        if (!sizeKnown) return "放大 $s 倍"
        val ow = w.toLong() * s
        val oh = h.toLong() * s
        return if (!outputFits(ow, oh, maxOutputPixels)) {
            "输出 $ow × $oh（超出单次上限）"
        } else {
            "输出 $ow × $oh"
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        AsyncImage(
            model = photo.uri,
            contentDescription = "原图",
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxWidth()
                .height(200.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(ComposeColor.Black),
        )
        Text(
            if (sizeKnown) "原图 $w × $h" else "原图",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Spacer(Modifier.height(2.dp))
        Text("超分方式", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        ScaleOption(
            title = "2 倍放大（标准）",
            desc = optionDesc(2),
            selected = scale == 2,
            enabled = fits2,
            onClick = { onSelectScale(2) },
        )
        ScaleOption(
            title = "4 倍放大（标准）",
            desc = optionDesc(4),
            selected = scale == 4,
            enabled = fits4,
            onClick = { onSelectScale(4) },
        )
        Spacer(Modifier.height(2.dp))
        Text("超分模型", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        ScaleOption(
            title = "标准降噪",
            desc = "Real-ESRGAN general-x4v3，适合真实照片，去噪更充分",
            selected = denoiseMode == ImageTool.DENOISE_STANDARD,
            enabled = true,
            onClick = { onSelectDenoise(ImageTool.DENOISE_STANDARD) },
        )
        ScaleOption(
            title = "弱降噪",
            desc = if (AppFeatures.hasCpuSuperResolution) {
                "general-x4v3-dn50，去噪更轻、保留更多纹理与细节"
            } else {
                "general-x4v3-dn50，需要安装「超分增强」CPU 插件"
            },
            selected = denoiseMode == ImageTool.DENOISE_WEAK,
            enabled = AppFeatures.hasCpuSuperResolution,
            onClick = { onSelectDenoise(ImageTool.DENOISE_WEAK) },
        )
        ScaleOption(
            title = "动漫专用",
            desc = if (AppFeatures.hasCpuSuperResolution) {
                "Real-ESRGAN animevideov3 + 20% 原图细节，线条柔和并保留瞳色/纹理"
            } else {
                "Real-ESRGAN animevideov3，需要安装「超分增强」CPU 插件"
            },
            selected = denoiseMode == ImageTool.DENOISE_ANIME,
            enabled = AppFeatures.hasCpuSuperResolution,
            onClick = { onSelectDenoise(ImageTool.DENOISE_ANIME) },
        )
        if (AppFeatures.hasFastSuperResolution) {
            Text(
                if (AppFeatures.hasCpuSuperResolution) {
                    "已安装骁龙 NPU 超分加速：标准降噪走 Hexagon NPU 快速通道；弱降噪与动漫专用由 CPU 插件处理。"
                } else {
                    "已安装骁龙 NPU 超分加速：标准降噪走 Hexagon NPU 快速通道；未安装 CPU 超分插件，弱降噪与动漫专用不可用。"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        Text(
            if (maxOutputPixels == SR_NPU_MAX_OUTPUT_PIXELS) {
                "使用 Real-ESRGAN 超分模型在本地处理，原图不会被修改；当前标准降噪走 Hexagon NPU 加速，单次输出上限约 2.16 亿像素（最长边不超过 $SR_MAX_OUTPUT_SIDE），耗时取决于图片大小与设备性能。"
            } else {
                "使用 Real-ESRGAN 超分模型在本地处理，原图不会被修改；当前走 CPU 处理，单次输出上限约 1600 万像素，耗时取决于图片大小与设备性能。"
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (!fits2) {
            Text(
                "当前图片分辨率过大，2×/4× 均超出单次上限，暂不支持超分。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        if (error != null) {
            Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        Spacer(Modifier.height(4.dp))
        Button(
            onClick = onStart,
            enabled = (scale == 2 && fits2) || (scale == 4 && fits4),
            modifier = Modifier.fillMaxWidth().height(48.dp),
        ) { Text("开始超分", style = MaterialTheme.typography.titleSmall) }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun ScaleOption(
    title: String,
    desc: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = shape,
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (selected) {
                    Modifier.border(1.dp, MaterialTheme.colorScheme.primary, shape)
                } else {
                    Modifier
                },
            ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = selected, onClick = null, enabled = enabled)
            Column(Modifier.padding(start = 4.dp)) {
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

@Composable
private fun ProcessingContent(progress: Float, cancelling: Boolean, onCancel: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            if (cancelling) "正在取消…" else "正在超分 ${(progress * 100).roundToInt()}%",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(14.dp))
        LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(12.dp))
        Text(
            "正在本地处理，可随时取消",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(20.dp))
        TextButton(
            onClick = onCancel,
            enabled = !cancelling,
            modifier = Modifier.height(44.dp),
        ) { Text(if (cancelling) "正在取消…" else "取消超分", style = MaterialTheme.typography.labelLarge) }
    }
}

@Composable
private fun ComparisonContent(
    photoUri: String,
    result: UpscaleResult,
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
            resultLabel = "超分 ${result.scale}×",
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
