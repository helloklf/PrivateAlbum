package com.cangtu.app.ui

import android.net.Uri
import android.widget.VideoView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.layout.ContentScale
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
 * - 自定义底部控制条：进度条 + 当前时间 / 总时长 + 中央播放/暂停按钮
 * - requireTapToStart = true 时先显示封面与播放按钮，点击后才创建播放器（首页详情避免翻页时多路解码）
 * - loading / failed 状态显示封面占位或重试入口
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
    val key = when (input) {
        is VideoInput.Local -> "file:${input.file.absolutePath}"
        is VideoInput.Remote -> "url:${input.url}"
        is VideoInput.Content -> "uri:${input.uri}"
        null -> "none"
    }
    var started by remember(key, requireTapToStart) { mutableStateOf(!requireTapToStart) }
    var playing by remember(key) { mutableStateOf(false) }
    var durationMs by remember(key) { mutableStateOf(initialDurationMs) }
    var positionMs by remember(key) { mutableStateOf(0L) }
    var seeking by remember(key) { mutableStateOf(false) }
    var playError by remember(key) { mutableStateOf(false) }
    val videoHolder = remember(key) { arrayOfNulls<VideoView>(1) }

    LaunchedEffect(key, initialDurationMs) {
        if (initialDurationMs > 0L) durationMs = initialDurationMs
    }
    LaunchedEffect(started, playing, seeking, key) {
        while (started && playing && !seeking) {
            val vv = videoHolder[0]
            if (vv != null && vv.isPlaying) positionMs = vv.currentPosition.toLong()
            delay(200)
        }
    }
    DisposableEffect(key) {
        onDispose {
            runCatching { videoHolder[0]?.stopPlayback() }
            videoHolder[0] = null
        }
    }

    Box(
        modifier = modifier
            .clip(androidx.compose.foundation.shape.RoundedCornerShape(14.dp))
            .background(Color.Black),
        contentAlignment = Alignment.Center,
    ) {
        val showPlaceholder = loading || failed || input == null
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
                        onRetry()
                    }) { Text("重试", color = Color.White) }
                }
            }
            !started -> {
                // 封面 + 大播放按钮，点击后才创建 VideoView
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
                AndroidView(
                    factory = { ctx ->
                        VideoView(ctx).apply {
                            when (input) {
                                is VideoInput.Local -> setVideoPath(input.file.absolutePath)
                                is VideoInput.Remote -> setVideoURI(Uri.parse(input.url), input.headers)
                                is VideoInput.Content -> setVideoURI(input.uri)
                                null -> {}
                            }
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
                                playError = true
                                onPlaybackError()
                                true
                            }
                            videoHolder[0] = this
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                    onRelease = { it.stopPlayback() },
                )
                // 中央播放 / 暂停按钮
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
                // 底部进度条 + 两个时间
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
                        colors = SliderDefaults.colors(
                            thumbColor = Color.White,
                            activeTrackColor = Color.White,
                            inactiveTrackColor = Color.White.copy(alpha = 0.3f),
                            activeTickColor = Color.Transparent,
                            inactiveTickColor = Color.Transparent,
                        ),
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
