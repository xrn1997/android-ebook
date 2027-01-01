package com.ebook.common.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** 书架和搜索结果共用同一列高，封面按 3:4 显示。 */
object BookItemLayout {
    val columnHeight = 76.dp
    val middleSpacing = 4.dp
    val actionSlot = 24.dp
    fun coverWidth(columnHeight: Dp): Dp = columnHeight * 0.75f
}

/** 为字形实际行高预留余量。剩余空间不足一行时隐藏简介，避免裁字。 */
internal fun bookItemLineCount(
    columnHeight: Dp,
    nameLine: Dp,
    bottomLine: Dp,
    lineHeight: Dp,
    spacing: Dp = 0.dp,
): Int {
    if (lineHeight <= 0.dp) return 0
    val room = columnHeight - nameLine - bottomLine - spacing - lineFitSlop
    if (room <= 0.dp) return 0
    return (room / lineHeight).toInt().coerceAtLeast(0)
}

private val lineFitSlop = 1.dp

/** 使用系统非线性字体缩放。没有作者或来源行时不预留底行。 */
@Composable
fun bookItemLineCount(
    columnHeight: Dp,
    nameStyle: TextStyle,
    bottomStyle: TextStyle?,
    bodyStyle: TextStyle,
    spacing: Dp = 0.dp,
): Int {
    val density = LocalDensity.current
    return bookItemLineCount(
        columnHeight = columnHeight,
        nameLine = with(density) { nameStyle.lineHeight.toDp() },
        bottomLine = with(density) { bottomStyle?.lineHeight?.toDp() ?: 0.dp },
        lineHeight = with(density) { bodyStyle.lineHeight.toDp() },
        spacing = spacing,
    )
}

/** [action] 浮在标题行末尾，下面的正文仍可使用整列宽度。 */
@Composable
fun BookItemFrame(
    coverUrl: String,
    coverDescription: String?,
    title: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    shadowElevation: Dp = 1.dp,
    action: (@Composable BoxScope.() -> Unit)? = null,
    body: @Composable ColumnScope.() -> Unit,
) {
    CommonItemCard(
        modifier = modifier,
        onClick = onClick,
        onLongClick = onLongClick,
        enabled = enabled,
        shadowElevation = shadowElevation,
        contentPadding = PaddingValues(10.dp)
    ) {
        Row(verticalAlignment = Alignment.Top) {
            BookCover(
                url = coverUrl,
                contentDescription = coverDescription,
                modifier = Modifier.size(
                    width = BookItemLayout.coverWidth(BookItemLayout.columnHeight),
                    height = BookItemLayout.columnHeight
                ),
                shape = RoundedCornerShape(6.dp)
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(BookItemLayout.columnHeight)
                    .padding(start = 12.dp)
            ) {
                Column(modifier = Modifier.fillMaxSize()) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth().padding(
                            end = if (action != null) BookItemLayout.actionSlot else 0.dp,
                        ),
                    )
                    body()
                }
                action?.invoke(this)
            }
        }
    }
}

// 限制右列宽度，长来源名与作者各自省略。
@Composable
fun BookItemMetaRow(left: String, right: String) {
    val typography = MaterialTheme.typography
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = left,
            style = typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (right.isNotEmpty()) {
            Text(
                text = right,
                style = typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.End,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .padding(start = 10.dp)
                    .widthIn(max = 120.dp)
            )
        }
    }
}
