package com.cangtu.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.cangtu.app.data.PhotoCategory

/** 每个分组的主题色（用于圆点/强调色） */
val PhotoCategory.badgeColor: Color
    get() = when (this) {
        PhotoCategory.ID_PHOTO -> Color(0xFF42A5F5)
        PhotoCategory.ANIME -> Color(0xFFEC407A)
        PhotoCategory.PERSON -> Color(0xFF66BB6A)
        PhotoCategory.SCREENSHOT -> Color(0xFF26A69A)
        PhotoCategory.OTHER -> Color(0xFF9FA8B8)
    }

/** 网格里的小分类标签：半透明深色胶囊 + 分类色圆点 + 文字；large=true 用于详情页标题旁的大号标签 */
@Composable
fun CategoryBadge(category: PhotoCategory, modifier: Modifier = Modifier, large: Boolean = false) {
    if (large) {
        Row(
            modifier = modifier
                .clip(RoundedCornerShape(50))
                .background(category.badgeColor.copy(alpha = 0.20f))
                .padding(horizontal = 8.dp, vertical = 1.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            androidx.compose.foundation.layout.Box(
                modifier = Modifier.size(9.dp).clip(CircleShape).background(category.badgeColor),
            )
            Text(
                text = category.label,
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 13.sp,
                lineHeight = 18.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
        return
    }
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(Color(0x99000000))
            .padding(horizontal = 5.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        androidx.compose.foundation.layout.Box(
            modifier = Modifier.size(5.dp).clip(CircleShape).background(category.badgeColor),
        )
        Text(
            text = category.label,
            color = Color.White,
            fontSize = 10.sp,
            lineHeight = 12.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}

/**
 * 隐藏/恢复批量操作的进度对话框：不可取消、不可点外部/返回键关闭，
 * 只在操作完成后由 opProgress.active=false 收起，避免"弹窗先没了、界面干等"。
 */
@Composable
fun OpProgressDialog(progress: OpProgress) {
    if (!progress.active) return
    val fraction = if (progress.total > 0) {
        (progress.done.toFloat() / progress.total).coerceIn(0f, 1f)
    } else {
        0f
    }
    AlertDialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        title = { Text(progress.title) },
        text = {
            Column(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "${progress.done} / ${progress.total} 张",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        text = "${(fraction * 100).toInt()}%",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(12.dp))
                LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "请稍候，完成后会自动关闭",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {},
    )
}
