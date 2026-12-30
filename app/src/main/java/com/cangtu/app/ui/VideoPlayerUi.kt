package com.cangtu.app.ui

import android.content.Context
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.net.Uri
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import java.io.File

/** 统一的视频播放源：本地文件 / 远端直链 / MediaStore content URI */
internal sealed interface VideoInput {
    data class Local(val file: File) : VideoInput
    data class Remote(val url: String, val headers: Map<String, String> = emptyMap()) : VideoInput
    data class Content(val uri: Uri) : VideoInput
}

/**
 * 全应用统一的视频播放器（首页详情、隐私相册本地 / 云端、Telegram 视频页共用）：
 * - 自定义底部控制条：进度条 + 当前时间 / 总时长 + 中央播放/暂停按钮 + 倍速选择 + 静音开关
 * - 默认自动播放；requireTapToStart = true 时先显示封面与播放按钮，点击后才创建播放器
 * - 首帧准备完成前显示封面占位，避免黑屏；loading / failed 状态显示封面占位或重试入口
 */
@Composable
internal fun UnifiedVideoPlayer(
    input: VideoInput?,
    modifier: Modifier = Modifier,
    placeholder: Any? = null,
    loading: Boolean = false,
    failed: Boolean = false,
    initialDurationMs: Long = 0L,
    requireTapToStart: Boolean = false,
    onRetry: () -> Unit = {},
    onPlaybackError: () -> Unit = {},
) {
    val context = LocalContext.current
    val key = when (input) {
        is VideoInput.Local -> "file:${input.file.absolutePath}"
        is VideoInput.Remote -> "url:${input.url}"
        is VideoInput.Content -> "uri:${input.uri}"
        null -> "none"
    }
    var started by remember(key, requireTapToStart) { mutableStateOf(!requireTapToStart) }
    var prepared by remember(key) { mutableStateOf(false) }
    var playing by remember(key) { mutableStateOf(false) }
    var durationMs by remember(key) { mutableStateOf(initialDurationMs) }
    var positionMs by remember(key) { mutableStateOf(0L) }
    var seeking by remember(key) { mutableStateOf(false) }
    var playError by remember(key) { mutableStateOf(false) }
    var speed by remember(key) { mutableStateOf(1f) }
    var speedMenuExpanded by remember(key) { mutableStateOf(false) }
    var muted by remember(key) { mutableStateOf(false) }
    var controlsVisible by remember(key) { mutableStateOf(true) }
    var reloadTick by remember(key) { mutableStateOf(0) }
    val currentOnPlaybackError by rememberUpdatedState(onPlaybackError)
    // 播放器负责与应用层解耦，自行管理 MediaPlayer 生命周期，便于设置倍速与单路音量静音
    val controller = remember(key, reloadTick) {
        VideoPlayerController(context, input).apply {
            onPrepared = { duration ->
                if (duration > 0) durationMs = duration.toLong()
                prepared = true
                playing = true
            }
            onCompletion = {
                playing = false
                positionMs = durationMs
            }
            onError = {
                playing = false
                prepared = false
                playError = true
                currentOnPlaybackError()
            }
        }
    }
    val textureHolder = remember(key, reloadTick) { arrayOfNulls<FitTextureView>(1) }

    LaunchedEffect(key, initialDurationMs) {
        if (initialDurationMs > 0L) durationMs = initialDurationMs
    }
    LaunchedEffect(started, playing, seeking, key, reloadTick) {
        while (started && playing && !seeking) {
            positionMs = controller.currentPosition().toLong()
            delay(200)
        }
    }
    // 倍速变化应用到当前播放器（未准备好时由 controller 记录，prepare 完成后再套用）
    LaunchedEffect(speed) {
        controller.setSpeed(speed)
    }
    // 播放中且没有拖动进度条 / 打开倍速菜单时，2 秒后自动隐藏控件；暂停或播放结束时重新显示
    LaunchedEffect(controlsVisible, playing, seeking, speedMenuExpanded) {
        if (controlsVisible && playing && !seeking && !speedMenuExpanded) {
            delay(2000)
            controlsVisible = false
        }
    }
    LaunchedEffect(playing) {
        if (!playing) controlsVisible = true
    }
    DisposableEffect(key, reloadTick) {
        onDispose { controller.release() }
    }

    fun toggleMute() {
        muted = !muted
        controller.setMuted(muted)
    }

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(Color.Black),
        contentAlignment = Alignment.Center,
    ) {
        // 未点击播放（requireTapToStart）或自动播放尚未首帧就绪时显示封面/首帧占位，避免黑屏
        val showPlaceholder = !started || !prepared || loading || failed || input == null
        if (showPlaceholder && placeholder != null) {
            AsyncImage(
                model = placeholder,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        }
        when {
            loading || (input == null && !failed) -> {
                CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
            }
            failed || input == null || playError -> {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("视频加载失败", color = Color.White, style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = {
                        playError = false
                        prepared = false
                        playing = false
                        positionMs = 0L
                        reloadTick++
                        onRetry()
                    }) { Text("重试", color = Color.White) }
                }
            }
            !started -> {
                // 封面 + 大播放按钮，点击后才创建播放器
                Box(
                    modifier = Modifier
                        .size(64.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.45f))
                        .clickable {
                            playError = false
                            started = true
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    VideoPlayPauseGlyph(playing = false, tint = Color.White, modifier = Modifier.size(28.dp))
                }
            }
            else -> {
                // 切换照片/视频时必须重建原生视图（否则 AndroidView 会复用上一个视频的画面）
                key(key, reloadTick) {
                    AndroidView(
                        factory = { ctx ->
                            FitTextureView(ctx).apply {
                                textureHolder[0] = this
                                controller.onVideoSize = { w, h -> setVideoSize(w, h) }
                                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                                    override fun onSurfaceTextureAvailable(
                                        st: SurfaceTexture,
                                        width: Int,
                                        height: Int,
                                    ) {
                                        controller.attachSurface(st)
                                    }

                                    override fun onSurfaceTextureSizeChanged(
                                        st: SurfaceTexture,
                                        width: Int,
                                        height: Int,
                                    ) = Unit

                                    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                                        controller.detachSurface()
                                        return true
                                    }

                                    override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                                }
                            }
                        },
                        // 首帧准备完成前隐藏视频画面（默认黑底会盖住封面），准备好后再显示
                        modifier = Modifier
                            .fillMaxSize()
                            .then(if (prepared) Modifier else Modifier.alpha(0f)),
                        onRelease = { controller.detachSurface() },
                    )
                }
                // 点击画面切换控件显示/隐藏（控件隐藏时也能点画面重新唤出）
                if (prepared) {
                    Box(
                        modifier = Modifier
                            .matchParentSize()
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) { controlsVisible = !controlsVisible },
                    )
                }
                if (controlsVisible) {
                    // 中央播放 / 暂停按钮
                    Box(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .size(56.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.38f))
                            .clickable {
                                if (playing) {
                                    controller.pause()
                                    playing = false
                                } else {
                                    if (durationMs > 0 && positionMs >= durationMs) {
                                        controller.seekTo(0)
                                        positionMs = 0L
                                    }
                                    controller.play()
                                    playing = true
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        VideoPlayPauseGlyph(playing = playing, tint = Color.White, modifier = Modifier.size(24.dp))
                    }
                    // 底部进度条 + 时间 + 倍速 / 静音
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            // 底部用渐隐黑色遮罩而不是硬边色块，避免遮罩上沿突兀
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(
                                        Color.Transparent,
                                        Color.Black.copy(alpha = 0.72f),
                                    ),
                                ),
                            )
                            // 顶部留出进度条与遮罩上沿的间距，底部适当留白但不至于离画面底边太远
                            .padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 8.dp),
                    ) {
                        // 自定义细进度条（替代 Material Slider 的粗大轨道/大滑块）
                        VideoProgressBar(
                            positionMs = positionMs,
                            durationMs = durationMs,
                            modifier = Modifier.fillMaxWidth(),
                            onSeekStart = { seeking = true },
                            onSeek = { positionMs = it },
                            onSeekEnd = { ms ->
                                controller.seekTo(ms.toInt())
                                positionMs = ms
                                seeking = false
                            },
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                formatVideoDuration(positionMs),
                                color = Color.White,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Spacer(Modifier.weight(1f))
                            // 倍速选择（无底色的纯文字按钮，与整体渐隐遮罩更协调）
                            Box {
                                Box(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .clickable { speedMenuExpanded = true }
                                        .padding(horizontal = 8.dp, vertical = 6.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        formatVideoSpeed(speed),
                                        color = Color.White,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                                // 紧凑两行三列倍速菜单：沿用分享菜单的圆角卡片弹出样式，但比 6 行长列表更矮
                                CompactPopupMenu(
                                    expanded = speedMenuExpanded,
                                    onDismissRequest = { speedMenuExpanded = false },
                                    width = 184.dp,
                                ) {
                                    Column(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        VIDEO_SPEEDS.chunked(3).forEach { rowSpeeds ->
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            ) {
                                                rowSpeeds.forEach { s ->
                                                    val selected = s == speed
                                                    Box(
                                                        modifier = Modifier
                                                            .weight(1f)
                                                            .clip(RoundedCornerShape(10.dp))
                                                            .background(
                                                                if (selected) {
                                                                    MaterialTheme.colorScheme.primaryContainer
                                                                } else {
                                                                    MaterialTheme.colorScheme.surfaceContainerHighest
                                                                },
                                                            )
                                                            .clickable {
                                                                speedMenuExpanded = false
                                                                speed = s
                                                            }
                                                            .padding(vertical = 7.dp),
                                                        contentAlignment = Alignment.Center,
                                                    ) {
                                                        Text(
                                                            formatVideoSpeed(s),
                                                            color = if (selected) {
                                                                MaterialTheme.colorScheme.onPrimaryContainer
                                                            } else {
                                                                MaterialTheme.colorScheme.onSurfaceVariant
                                                            },
                                                            style = MaterialTheme.typography.labelMedium,
                                                            fontWeight = if (selected) {
                                                                FontWeight.Bold
                                                            } else {
                                                                FontWeight.Medium
                                                            },
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            Spacer(Modifier.width(2.dp))
                            // 静音 / 取消静音（无底色的纯图标按钮）
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .clickable { toggleMute() },
                                contentAlignment = Alignment.Center,
                            ) {
                                VideoMuteGlyph(
                                    muted = muted,
                                    tint = Color.White,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            Spacer(Modifier.width(6.dp))
                            Text(
                                formatVideoDuration(durationMs),
                                color = Color.White,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 播放器自定义进度条：5dp 细轨道 + 小圆点滑块，按下/拖动即时 seek，点按也可跳转 */
@Composable
private fun VideoProgressBar(
    positionMs: Long,
    durationMs: Long,
    modifier: Modifier = Modifier,
    onSeekStart: () -> Unit = {},
    onSeek: (Long) -> Unit = {},
    onSeekEnd: (Long) -> Unit = {},
) {
    var barWidthPx by remember { mutableStateOf(0) }
    var dragging by remember { mutableStateOf(false) }
    val widthState = rememberUpdatedState(barWidthPx)
    val durationState = rememberUpdatedState(durationMs)
    val onSeekStartState = rememberUpdatedState(onSeekStart)
    val onSeekState = rememberUpdatedState(onSeek)
    val onSeekEndState = rememberUpdatedState(onSeekEnd)
    val fraction = if (durationMs > 0L) {
        positionMs.coerceIn(0L, durationMs).toFloat() / durationMs
    } else {
        0f
    }
    Canvas(
        modifier = modifier
            .height(22.dp)
            .onSizeChanged { barWidthPx = it.width }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    fun xToMs(x: Float): Long {
                        val w = widthState.value
                        val d = durationState.value
                        if (w <= 0 || d <= 0L) return 0L
                        return ((x / w).coerceIn(0f, 1f) * d).toLong()
                    }
                    dragging = true
                    onSeekStartState.value()
                    var lastMs = xToMs(down.position.x)
                    onSeekState.value(lastMs)
                    down.consume()
                    drag(down.id) { change ->
                        lastMs = xToMs(change.position.x)
                        onSeekState.value(lastMs)
                        change.consume()
                    }
                    dragging = false
                    onSeekEndState.value(lastMs)
                }
            },
    ) {
        val trackH = 5.dp.toPx()
        val cy = size.height / 2f
        val corner = CornerRadius(trackH / 2f)
        // 底轨
        drawRoundRect(
            color = Color.White.copy(alpha = 0.28f),
            topLeft = Offset(0f, cy - trackH / 2f),
            size = Size(size.width, trackH),
            cornerRadius = corner,
        )
        // 已播放进度
        val progressW = size.width * fraction
        if (progressW > 0f) {
            drawRoundRect(
                color = Color.White,
                topLeft = Offset(0f, cy - trackH / 2f),
                size = Size(progressW, trackH),
                cornerRadius = corner,
            )
        }
        // 小圆点滑块：拖动时稍微放大
        val thumbR = (if (dragging) 9.dp else 7.dp).toPx()
        val cx = progressW.coerceIn(thumbR, (size.width - thumbR).coerceAtLeast(thumbR))
        drawCircle(color = Color.White, radius = thumbR, center = Offset(cx, cy))
    }
}

/**
 * 基于 MediaPlayer 的播放控制器：相比 VideoView 可直接设置倍速（PlaybackParams）与单路静音（setVolume），
 * 首帧就绪后通过回调更新界面状态。
 */
private class VideoPlayerController(
    private val context: Context,
    private val input: VideoInput?,
) {
    private var player: MediaPlayer? = null
    private var surface: Surface? = null
    private var prepared = false
    private var speed = 1f
    private var muted = false
    private var pendingSeekMs: Int? = null

    var onPrepared: (durationMs: Int) -> Unit = {}
    var onCompletion: () -> Unit = {}
    var onError: () -> Unit = {}
    var onVideoSize: (width: Int, height: Int) -> Unit = { _, _ -> }

    fun attachSurface(surfaceTexture: SurfaceTexture) {
        releasePlayer()
        val src = input ?: run {
            onError()
            return
        }
        val s = Surface(surfaceTexture)
        surface = s
        val mp = MediaPlayer()
        player = mp
        try {
            when (src) {
                is VideoInput.Local -> mp.setDataSource(src.file.absolutePath)
                is VideoInput.Remote -> mp.setDataSource(context, Uri.parse(src.url), src.headers)
                is VideoInput.Content -> mp.setDataSource(context, src.uri)
            }
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build(),
            )
            mp.setSurface(s)
            mp.setOnPreparedListener { p ->
                if (player !== p) return@setOnPreparedListener
                prepared = true
                val w = p.videoWidth
                val h = p.videoHeight
                if (w > 0 && h > 0) onVideoSize(w, h)
                if (speed != 1f) runCatching { p.playbackParams = p.playbackParams.setSpeed(speed) }
                val volume = if (muted) 0f else 1f
                runCatching { p.setVolume(volume, volume) }
                pendingSeekMs?.let {
                    runCatching { p.seekTo(it) }
                    pendingSeekMs = null
                }
                onPrepared(if (p.duration > 0) p.duration else 0)
                runCatching { p.start() }
            }
            mp.setOnCompletionListener { p ->
                if (player === p) onCompletion()
            }
            mp.setOnErrorListener { p, _, _ ->
                if (player === p) {
                    prepared = false
                    onError()
                }
                true
            }
            mp.prepareAsync()
        } catch (_: Throwable) {
            prepared = false
            onError()
        }
    }

    fun detachSurface() {
        releasePlayer()
    }

    private fun releasePlayer() {
        runCatching { player?.setOnPreparedListener(null) }
        runCatching { player?.setOnCompletionListener(null) }
        runCatching { player?.setOnErrorListener(null) }
        runCatching { player?.release() }
        player = null
        prepared = false
        runCatching { surface?.release() }
        surface = null
    }

    fun release() = detachSurface()

    fun currentPosition(): Int = runCatching { player?.currentPosition ?: 0 }.getOrDefault(0)

    fun play() {
        val p = player ?: return
        if (!prepared) return
        runCatching { p.start() }
    }

    fun pause() {
        val p = player ?: return
        runCatching { p.pause() }
    }

    fun seekTo(ms: Int) {
        val p = player
        if (p != null && prepared) {
            runCatching { p.seekTo(ms) }
        } else {
            pendingSeekMs = ms
        }
    }

    fun setSpeed(value: Float) {
        speed = value
        val p = player ?: return
        if (!prepared) return
        val wasPlaying = runCatching { p.isPlaying }.getOrDefault(false)
        runCatching {
            p.playbackParams = p.playbackParams.setSpeed(value)
            // 暂停状态下设置倍速可能触发起播，按原状态恢复
            if (!wasPlaying) p.pause()
        }
    }

    fun setMuted(value: Boolean) {
        muted = value
        val volume = if (value) 0f else 1f
        runCatching { player?.setVolume(volume, volume) }
    }
}

/** 按视频宽高比等比缩放居中的 TextureView（模拟 VideoView 的 Fit 显示效果） */
private class FitTextureView(context: Context) : TextureView(context) {
    private var videoWidth = 0
    private var videoHeight = 0

    fun setVideoSize(width: Int, height: Int) {
        if (width == videoWidth && height == videoHeight) return
        videoWidth = width
        videoHeight = height
        applyFit()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        applyFit()
    }

    private fun applyFit() {
        if (videoWidth <= 0 || videoHeight <= 0 || width <= 0 || height <= 0) return
        val scaleX = width.toFloat() / videoWidth
        val scaleY = height.toFloat() / videoHeight
        val scale = minOf(scaleX, scaleY)
        val matrix = Matrix()
        matrix.setScale(
            videoWidth * scale / width,
            videoHeight * scale / height,
            width / 2f,
            height / 2f,
        )
        setTransform(matrix)
    }
}

/** 播放器中央按钮的小图标：播放三角 / 暂停双竖条 */
@Composable
internal fun VideoPlayPauseGlyph(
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
                size = Size(barWidth, size.height * 0.76f),
                cornerRadius = CornerRadius(barWidth * 0.3f),
            )
            drawRoundRect(
                color = tint,
                topLeft = Offset(left + barWidth + gap, size.height * 0.12f),
                size = Size(barWidth, size.height * 0.76f),
                cornerRadius = CornerRadius(barWidth * 0.3f),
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

/** 播放器静音 / 取消静音小图标：喇叭 + 声波 / 叉号 */
@Composable
private fun VideoMuteGlyph(
    muted: Boolean,
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val speaker = Path().apply {
            moveTo(w * 0.08f, h * 0.36f)
            lineTo(w * 0.28f, h * 0.36f)
            lineTo(w * 0.52f, h * 0.15f)
            lineTo(w * 0.52f, h * 0.85f)
            lineTo(w * 0.28f, h * 0.64f)
            lineTo(w * 0.08f, h * 0.64f)
            close()
        }
        drawPath(speaker, tint)
        if (muted) {
            val sw = w * 0.09f
            drawLine(
                tint,
                Offset(w * 0.66f, h * 0.36f),
                Offset(w * 0.94f, h * 0.64f),
                strokeWidth = sw,
                cap = StrokeCap.Round,
            )
            drawLine(
                tint,
                Offset(w * 0.94f, h * 0.36f),
                Offset(w * 0.66f, h * 0.64f),
                strokeWidth = sw,
                cap = StrokeCap.Round,
            )
        } else {
            val sw = w * 0.08f
            drawArc(
                color = tint,
                startAngle = -50f,
                sweepAngle = 100f,
                useCenter = false,
                topLeft = Offset(w * 0.38f, h * 0.32f),
                size = Size(w * 0.30f, h * 0.36f),
                style = Stroke(width = sw, cap = StrokeCap.Round),
            )
            drawArc(
                color = tint,
                startAngle = -50f,
                sweepAngle = 100f,
                useCenter = false,
                topLeft = Offset(w * 0.42f, h * 0.20f),
                size = Size(w * 0.48f, h * 0.60f),
                style = Stroke(width = sw, cap = StrokeCap.Round),
            )
        }
    }
}

private val VIDEO_SPEEDS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)

private fun formatVideoSpeed(speed: Float): String =
    speed.toString().removeSuffix(".0") + "x"
