package com.cangtu.app.ui

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cangtu.app.data.QqChatImage
import com.cangtu.app.data.QqChatImageLoader
import com.cangtu.app.data.QqChatManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** QQ 聊天图片查看页（需要 root）：列出 QQ chatpic 里的聊天图/原图，点击查看大图 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QqChatImagesScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val loader = remember { QqChatImageLoader(context.applicationContext) }
    var images by remember { mutableStateOf<List<QqChatImage>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var viewing by remember { mutableStateOf<QqChatImage?>(null) }

    LaunchedEffect(Unit) {
        val list = withContext(Dispatchers.IO) {
            runCatching { QqChatManager.listImages() }.getOrElse { emptyList() }
        }
        images = list
        if (list.isEmpty()) {
            error = "没有找到 QQ 聊天图片\n目录：${QqChatManager.CHATPIC_DIR}\n\n" +
                "请确认手机已 root，且 QQ 目录 chatraw / chatimg 下有图片。"
        }
    }

    BackHandler(enabled = true) {
        if (viewing != null) viewing = null else onBack()
    }

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text(
                                "QQ 聊天图片",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                            )
                            val subtitle = when {
                                images == null -> "正在扫描 QQ 聊天目录…"
                                images.isNullOrEmpty() -> "未找到图片"
                                else -> "共 ${images!!.size} 张 · 原图 + 聊天图"
                            }
                            Text(
                                subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = {
                            if (viewing != null) viewing = null else onBack()
                        }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
                )
            },
        ) { padding ->
            val list = images
            when {
                list == null -> Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
                list.isEmpty() -> Box(
                    Modifier.fillMaxSize().padding(padding).padding(horizontal = 32.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = error ?: "没有找到 QQ 聊天图片",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium,
                        textAlign = TextAlign.Center,
                    )
                }
                else -> LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 112.dp),
                    modifier = Modifier.fillMaxSize().padding(padding),
                    contentPadding = PaddingValues(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    items(list, key = { it.path }) { item ->
                        QqChatCell(item = item, loader = loader, onClick = { viewing = item })
                    }
                }
            }
        }

        viewing?.let { item ->
            QqChatImageViewer(item = item, loader = loader, onClose = { viewing = null })
        }
    }
}

@Composable
private fun QqChatCell(
    item: QqChatImage,
    loader: QqChatImageLoader,
    onClick: () -> Unit,
) {
    var bitmap by remember(item.path) { mutableStateOf(loader.cached(item.path)) }
    var failed by remember(item.path) { mutableStateOf(false) }
    LaunchedEffect(item.path) {
        if (bitmap == null) {
            val bmp = loader.loadThumb(item)
            if (bmp != null) bitmap = bmp else failed = true
        }
    }
    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        val bmp = bitmap
        when {
            bmp != null -> Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = item.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            failed -> Text(
                "无法读取",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            else -> CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                strokeWidth = 2.dp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun QqChatImageViewer(
    item: QqChatImage,
    loader: QqChatImageLoader,
    onClose: () -> Unit,
) {
    var bitmap by remember(item.path) { mutableStateOf<Bitmap?>(null) }
    var failed by remember(item.path) { mutableStateOf(false) }
    LaunchedEffect(item.path) {
        val bmp = loader.loadFull(item)
        if (bmp != null) bitmap = bmp else failed = true
    }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        val bmp = bitmap
        when {
            bmp != null -> Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = item.name,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().statusBarsPadding().padding(vertical = 52.dp),
            )
            failed -> Text(
                "无法读取该图片",
                color = Color.White,
                modifier = Modifier.align(Alignment.Center),
            )
            else -> CircularProgressIndicator(
                color = Color.White,
                modifier = Modifier.align(Alignment.Center),
            )
        }
        IconButton(
            onClick = onClose,
            modifier = Modifier.align(Alignment.TopStart).statusBarsPadding().padding(8.dp),
        ) {
            Icon(Icons.Filled.Close, contentDescription = "关闭", tint = Color.White)
        }
        Text(
            item.name,
            color = Color.White.copy(alpha = 0.85f),
            style = MaterialTheme.typography.bodySmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(Color.Black.copy(alpha = 0.45f))
                .padding(horizontal = 16.dp, vertical = 10.dp),
        )
    }
}
