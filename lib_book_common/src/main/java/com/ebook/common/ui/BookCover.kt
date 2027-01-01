package com.ebook.common.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.ebook.common.ui.preview.AppPreview
import com.ebook.common.ui.preview.SAMPLE_COVER_URL

/** 封面裁切填满调用方指定的尺寸，加载中与失败共用占位图。 */
@Composable
fun BookCover(
    url: String,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    shape: Shape = RoundedCornerShape(CommonUiTokens.coverCorner)
) {
    val placeholder = rememberCoverPlaceholderPainter()
    AsyncImage(
        model = url,
        contentDescription = contentDescription,
        modifier = modifier.clip(shape),
        placeholder = placeholder,
        error = placeholder,
        contentScale = ContentScale.Crop
    )
}

/**
 * 预览：条目封面尺寸。宽度按 [BookItemLayout.coverWidth] 从列高推出，正是「三行书条目」里
 * 封面与正文列等高且比例 3:4 的那对关系——预览里成对给出，改列高时能当场看出比例有没有跟上。
 *
 * **这里看到的必然是兜底图**：预览与非设备环境没有可联网的图像加载，Coil 直接落 error/placeholder
 * 那一份。这恰好是有用的一档（真实站点里就有一批书没封面），但「有封面时裁切对不对」只能在设备上看。
 */
@Preview(showBackground = true, widthDp = 200)
@Composable
private fun BookCoverPreview() {
    AppPreview {
        val columnHeight = BookItemLayout.columnHeight
        Row(
            modifier = Modifier.padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            BookCover(
                url = SAMPLE_COVER_URL,
                modifier = Modifier
                    .width(BookItemLayout.coverWidth(columnHeight))
                    .height(columnHeight),
                contentDescription = "条目封面",
            )
            // 小圆角档：搜索结果里的小封面走这一档
            BookCover(
                url = SAMPLE_COVER_URL,
                modifier = Modifier
                    .width(BookItemLayout.coverWidth(56.dp))
                    .height(56.dp),
                shape = RoundedCornerShape(6.dp),
                contentDescription = "小封面",
            )
        }
    }
}
