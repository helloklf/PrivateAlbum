package com.cangtu.app.ui

import android.net.Uri
import android.widget.Toast
import com.cangtu.app.AppFeatures
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect

/**
 * 启动权限门禁：
 * 1. 必须获得完整的相册读取权限；
 * 2. 必须通过系统目录选择器持久授权 Pictures 目录。
 * 两项都完成前不渲染主界面，所有功能不可用；任一项在系统设置中被撤销后回到向导。
 */
@Composable
fun PermissionGate(
    vm: AlbumViewModel,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    var hasAlbumAccess by remember { mutableStateOf(PermissionUtil.hasFullAccess(context)) }
    var hasPartialAccess by remember { mutableStateOf(PermissionUtil.hasPartialAccess(context)) }
    var hasPicturesTree by remember { mutableStateOf(vm.hasSafTree()) }

    fun refreshState() {
        hasAlbumAccess = PermissionUtil.hasFullAccess(context)
        hasPartialAccess = PermissionUtil.hasPartialAccess(context)
        hasPicturesTree = vm.hasSafTree()
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        hasAlbumAccess = PermissionUtil.hasFullAccess(context)
        hasPartialAccess = PermissionUtil.hasPartialAccess(context)
    }

    val treeLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri == null) {
            Toast.makeText(context, "需要选择 Pictures 目录才能继续使用", Toast.LENGTH_LONG).show()
            return@rememberLauncherForActivityResult
        }
        if (!vm.isPicturesTree(uri)) {
            Toast.makeText(context, "请选择 Pictures 文件夹本身，不要选择子目录或其他文件夹", Toast.LENGTH_LONG).show()
            return@rememberLauncherForActivityResult
        }
        vm.saveSafTree(uri)
        hasPicturesTree = vm.hasSafTree()
        if (!hasPicturesTree) {
            Toast.makeText(context, "Pictures 目录授权未生效，请重新选择", Toast.LENGTH_LONG).show()
        }
    }

    // 从系统设置/文件选择器返回时重新检查，权限被撤销会立即回到向导
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refreshState() }

    // 权限齐全后扫描隐藏目录，找回卸载重装后数据库缺失的隐藏照片记录
    LaunchedEffect(hasAlbumAccess, hasPicturesTree) {
        if (hasAlbumAccess && hasPicturesTree) vm.recoverHiddenPhotosFromStorage()
    }

    if (hasAlbumAccess && hasPicturesTree) {
        content()
        return
    }

    PermissionWizardScreen(
        hasAlbumAccess = hasAlbumAccess,
        hasPartialAccess = hasPartialAccess,
        hasPicturesTree = hasPicturesTree,
        onRequestAlbum = {
            try {
                permissionLauncher.launch(PermissionUtil.requiredPermissions())
            } catch (e: Exception) {
                Toast.makeText(context, "无法打开权限弹窗：${e.message}", Toast.LENGTH_SHORT).show()
            }
        },
        onOpenSettings = { PermissionUtil.openAppSettings(context) },
        onPickPictures = {
            val initial = Uri.parse("content://com.android.externalstorage.documents/document/primary%3APictures")
            try {
                treeLauncher.launch(initial)
            } catch (e: Exception) {
                Toast.makeText(context, "无法打开目录选择器：${e.message}", Toast.LENGTH_SHORT).show()
            }
        },
    )
}

/** 未完成权限向导时展示的全屏引导页，不渲染任何主界面功能 */
@Composable
private fun PermissionWizardScreen(
    hasAlbumAccess: Boolean,
    hasPartialAccess: Boolean,
    hasPicturesTree: Boolean,
    onRequestAlbum: () -> Unit,
    onOpenSettings: () -> Unit,
    onPickPictures: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = "开始使用藏图前，请先完成权限设置",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = if (AppFeatures.HAS_RECOGNITION_ENGINE) {
                    "完成以下两项后才能进入藏图，照片分析和分类全程在本机离线处理。"
                } else {
                    "完成以下两项后才能进入藏图，照片扫描和展示全程在本机离线处理。"
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            SetupStepCard(
                step = "1",
                title = "允许访问相册",
                description = when {
                    hasAlbumAccess -> "已获得完整的相册读取权限。"
                    hasPartialAccess -> "当前只允许访问部分照片，请在权限弹窗中选择「允许访问所有照片」，或到系统设置中开启完整访问。"
                    else -> if (AppFeatures.HAS_RECOGNITION_ENGINE) {
                        "需要读取相册中的照片和视频，用于离线扫描、分类、展示与播放。"
                    } else {
                        "需要读取相册中的照片和视频，用于扫描、展示与播放。"
                    }
                },
                done = hasAlbumAccess,
                actionLabel = when {
                    hasAlbumAccess -> "重新授权相册"
                    hasPartialAccess -> "重新授权相册"
                    else -> "授权访问相册"
                },
                onAction = onRequestAlbum,
                secondaryLabel = if (!hasAlbumAccess) "打开系统设置" else null,
                onSecondary = onOpenSettings,
            )

            SetupStepCard(
                step = "2",
                title = "选择 Pictures 目录",
                description = if (hasPicturesTree) {
                    "已授权 Pictures 目录。"
                } else {
                    "隐藏、恢复、删除和云备份都需要访问 Pictures 文件夹。请在系统选择器中选中 Pictures 文件夹本身，再点「使用此文件夹」并允许。"
                },
                done = hasPicturesTree,
                actionLabel = if (hasPicturesTree) "重新选择 Pictures 目录" else "选择 Pictures 目录",
                onAction = onPickPictures,
                secondaryLabel = null,
                onSecondary = null,
            )

            Spacer(Modifier.height(4.dp))
            Text(
                text = "两项权限缺一不可；在系统设置中撤销任一权限后，下次打开会重新回到此页面。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SetupStepCard(
    step: String,
    title: String,
    description: String,
    done: Boolean,
    actionLabel: String,
    onAction: () -> Unit,
    secondaryLabel: String?,
    onSecondary: (() -> Unit)?,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "$step. $title",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = if (done) "已完成" else "未完成",
                    style = MaterialTheme.typography.labelLarge,
                    color = if (done) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (done) {
                    OutlinedButton(onClick = onAction) { Text(actionLabel) }
                } else {
                    Button(onClick = onAction) { Text(actionLabel) }
                }
                if (secondaryLabel != null && onSecondary != null) {
                    OutlinedButton(onClick = onSecondary) { Text(secondaryLabel) }
                }
            }
        }
    }
}
