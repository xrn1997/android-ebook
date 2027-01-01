package com.ebook.common.ui

import androidx.appcompat.content.res.AppCompatResources
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalContext
import androidx.core.graphics.drawable.toBitmap

/** Compose 的 painterResource 不支持 NinePatch，占位封面只需要位图。 */
@Composable
internal fun rememberCoverPlaceholderPainter(): Painter {
    val context = LocalContext.current
    val fallbackColor = MaterialTheme.colorScheme.surfaceVariant
    return remember(context, fallbackColor) {
        AppCompatResources.getDrawable(context, com.ebook.common.R.drawable.img_cover_default)
            ?.toBitmap()
            ?.asImageBitmap()
            ?.let { BitmapPainter(it) }
            ?: ColorPainter(fallbackColor)
    }
}
