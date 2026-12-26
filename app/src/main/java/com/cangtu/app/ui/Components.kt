package com.cangtu.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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

/** 网格/详情里的小分类标签：半透明深色胶囊 + 分类色圆点 + 文字 */
@Composable
fun CategoryBadge(category: PhotoCategory, modifier: Modifier = Modifier) {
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
