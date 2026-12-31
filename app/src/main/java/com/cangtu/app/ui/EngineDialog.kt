package com.cangtu.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.cangtu.app.engine.EngineState
import kotlin.math.roundToInt

/**
 * 识别引擎管理弹窗：显示插件安装状态，支持应用内下载安装、从本地文件导入以及移除引擎。
 * 识别引擎不是独立 App，而是下载到私有目录的数据包，由宿主进程内加载。
 */
@Composable
fun EngineDialog(
    state: EngineState,
    onDismiss: () -> Unit,
    onDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onImport: () -> Unit,
    onUninstall: () -> Unit,
) {
    var confirmUninstall by remember { mutableStateOf(false) }
    val busy = state.busy

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("识别引擎") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    "识别引擎以应用内插件形式提供（约 100MB），包含离线分类模型与识别组件；" +
                        "安装后启用智能分组、找相似（画面内容）与证件/截图识别。插件不是独立 App，卸载藏图时一并清除。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        val statusText = when (busy) {
                            EngineState.Busy.DOWNLOADING -> "正在下载 ${(state.progress * 100).roundToInt()}%"
                            EngineState.Busy.INSTALLING -> "正在校验并安装…"
                            EngineState.Busy.LOADING -> "正在加载引擎…"
                            EngineState.Busy.NONE -> when {
                                state.engineActive -> "已安装 v${state.installedVersion.orEmpty()}"
                                state.installedVersion != null -> "已安装 v${state.installedVersion}（加载失败）"
                                else -> "未安装"
                            }
                        }
                        Text(statusText, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        when (busy) {
                            EngineState.Busy.DOWNLOADING -> LinearProgressIndicator(
                                progress = { state.progress },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            EngineState.Busy.INSTALLING, EngineState.Busy.LOADING -> LinearProgressIndicator(
                                modifier = Modifier.fillMaxWidth(),
                            )
                            EngineState.Busy.NONE -> Unit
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
                when (busy) {
                    EngineState.Busy.DOWNLOADING -> {
                        Button(onClick = onCancelDownload, modifier = Modifier.fillMaxWidth()) { Text("取消下载") }
                    }
                    EngineState.Busy.INSTALLING, EngineState.Busy.LOADING -> Unit
                    EngineState.Busy.NONE -> {
                        if (state.engineActive) {
                            OutlinedButton(onClick = onDownload, modifier = Modifier.fillMaxWidth()) { Text("重新下载安装") }
                        } else {
                            Button(onClick = onDownload, modifier = Modifier.fillMaxWidth()) { Text("下载并安装") }
                        }
                        OutlinedButton(onClick = onImport, modifier = Modifier.fillMaxWidth()) { Text("从本地文件导入引擎包") }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
        dismissButton = if (state.installedVersion != null && busy == EngineState.Busy.NONE) {
            {
                TextButton(
                    onClick = { confirmUninstall = true },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text("移除引擎") }
            }
        } else {
            null
        },
    )

    if (confirmUninstall) {
        AlertDialog(
            onDismissRequest = { confirmUninstall = false },
            title = { Text("移除识别引擎？") },
            text = { Text("移除后回到轻量扫描模式，已有分析结果会保留；重新下载安装后可恢复智能分组和找相似功能。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmUninstall = false
                        onUninstall()
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text("移除") }
            },
            dismissButton = { TextButton(onClick = { confirmUninstall = false }) { Text("取消") } },
        )
    }
}
