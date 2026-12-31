package com.cangtu.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.cangtu.app.engine.PluginKind
import com.cangtu.app.engine.PluginState
import kotlin.math.roundToInt

/**
 * 插件管理底部弹窗：列出插件运行时 / 识别引擎 / 超分增强的安装状态，
 * 支持应用内下载安装、从本地文件导入（自动识别插件种类）以及移除。
 * 所有插件都不是独立 App，而是下载到私有目录的数据包，由宿主进程内加载。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PluginsDialog(
    states: Map<PluginKind, PluginState>,
    onDismiss: () -> Unit,
    onDownload: (PluginKind) -> Unit,
    onCancelDownload: (PluginKind) -> Unit,
    onImport: () -> Unit,
    onUninstall: (PluginKind) -> Unit,
) {
    var confirmUninstall by remember { mutableStateOf<PluginKind?>(null) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        sheetMaxWidth = LocalConfiguration.current.screenWidthDp.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("插件管理", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(
                "识别引擎、超分等能力以应用内插件提供，插件不会出现在桌面或应用列表，卸载藏图时一并清除。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            for (kind in PluginKind.entries) {
                if (!kind.supportedOnThisDevice) continue
                PluginRow(
                    kind = kind,
                    state = states[kind] ?: PluginState(),
                    onDownload = { onDownload(kind) },
                    onCancelDownload = { onCancelDownload(kind) },
                    onUninstall = { confirmUninstall = kind },
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onImport) { Text("本地导入插件包") }
                TextButton(onClick = onDismiss) { Text("关闭") }
            }
        }
    }

    confirmUninstall?.let { kind ->
        AlertDialog(
            onDismissRequest = { confirmUninstall = null },
            title = { Text("移除${kind.displayName}？") },
            text = {
                Text(
                    when (kind) {
                        PluginKind.RUNTIME -> "运行时插件是识别引擎和超分共用的推理组件，移除后它们也会被一并移除（已有分析结果会保留）。"
                        PluginKind.ENGINE -> "移除后回到轻量扫描模式，已有分析结果会保留；重新安装后可恢复智能分组和找相似功能。"
                        PluginKind.SR -> "移除后图片详情不再显示超分入口，已有的超分结果图片不受影响。"
                        PluginKind.SR_NPU -> "移除后标准降噪超分将回退 CPU 处理，弱降噪不受影响；已生成的超分结果图片不受影响。"
                        PluginKind.WM -> "移除后图片详情不再显示去水印入口，已有的处理结果图片不受影响。"
                    },
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmUninstall = null
                        onUninstall(kind)
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text("移除") }
            },
            dismissButton = { TextButton(onClick = { confirmUninstall = null }) { Text("取消") } },
        )
    }
}

@Composable
private fun PluginRow(
    kind: PluginKind,
    state: PluginState,
    onDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onUninstall: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(kind.displayName, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(
                            pluginStatusText(state),
                            style = MaterialTheme.typography.labelSmall,
                            color = when {
                                state.busy != PluginState.Busy.NONE -> MaterialTheme.colorScheme.primary
                                state.active -> MaterialTheme.colorScheme.primary
                                state.installedVersion != null -> MaterialTheme.colorScheme.error
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                    Text(
                        pluginDescription(kind),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(8.dp))
                when (state.busy) {
                    PluginState.Busy.DOWNLOADING -> {
                        TextButton(onClick = onCancelDownload) { Text("取消下载", style = MaterialTheme.typography.labelMedium) }
                    }
                    PluginState.Busy.INSTALLING, PluginState.Busy.LOADING -> Unit
                    PluginState.Busy.NONE -> {
                        // 已正常加载的插件不再提供重新下载（内容相同没意义），只有未安装或加载失败时才显示下载按钮
                        if (!state.active) {
                            Button(
                                onClick = onDownload,
                                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                                modifier = Modifier.height(32.dp),
                            ) {
                                Text(
                                    if (state.installedVersion != null) "重新下载修复" else "下载安装",
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            }
                        } else {
                            Button(
                                onClick = onUninstall,
                                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.errorContainer,
                                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                                ),
                                modifier = Modifier.height(32.dp),
                            ) {
                                Text("移除", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
            }
            if (state.busy == PluginState.Busy.DOWNLOADING) {
                LinearProgressIndicator(
                    progress = { state.progress },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else if (state.busy == PluginState.Busy.INSTALLING || state.busy == PluginState.Busy.LOADING) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            if (state.error != null) {
                Text(
                    state.error,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

private fun pluginDescription(kind: PluginKind): String = when (kind) {
    PluginKind.RUNTIME -> "ONNX Runtime 推理运行时（约 28MB），识别引擎、超分与去水印共用"
    PluginKind.ENGINE -> "离线图片分类与识别（约 74MB），提供智能分组、找相似、证件/截图识别"
    PluginKind.SR -> "Real-ESRGAN 超分模型（约 14MB），通用/弱降噪/动漫专用，图片详情可 2×/4× 放大"
    PluginKind.SR_NPU -> "骁龙 Hexagon NPU 超分（约 80MB，标准降噪模型，单次最高 2.16 亿像素）；仅骁龙 8 系"
    PluginKind.WM -> "LaMa 智能去水印（约 64MB），自动识别右下角水印或手动框选区域"
}

private fun pluginStatusText(state: PluginState): String = when (state.busy) {
    PluginState.Busy.DOWNLOADING -> "下载中 ${(state.progress * 100).roundToInt()}%"
    PluginState.Busy.INSTALLING -> "安装中…"
    PluginState.Busy.LOADING -> "加载中…"
    PluginState.Busy.NONE -> when {
        state.active -> "v${state.installedVersion.orEmpty()}"
        state.installedVersion != null -> "v${state.installedVersion}（加载失败）"
        else -> "未安装"
    }
}
