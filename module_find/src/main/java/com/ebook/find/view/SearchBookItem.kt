package com.ebook.find.view

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.LibraryAdd
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import com.ebook.common.ui.BookItemFrame
import com.ebook.common.ui.BookItemLayout
import com.ebook.common.ui.BookItemMetaRow
import com.ebook.common.ui.CommonUiTokens
import com.ebook.common.ui.bookItemLineCount
import com.ebook.common.ui.preview.AppPreview
import com.ebook.common.ui.preview.sampleSearchBook
import com.ebook.db.entity.SearchBookEntity
import com.ebook.find.R

/** 聚合搜索标明书源，分类页的结果来自同一书源，可以隐藏来源。 */
@Composable
fun SearchBookItem(
    searchBook: SearchBookEntity,
    onItemClick: () -> Unit,
    onAddShelf: () -> Unit,
    onShelf: Boolean,
    showOrigin: Boolean = true,
) {
    val blurb = searchBook.desc.ifEmpty { searchBook.lastChapter }
    val origin = if (showOrigin) searchBook.origin else ""
    val hasMeta = searchBook.author.isNotEmpty() || origin.isNotEmpty()
    val typography = MaterialTheme.typography
    val spacing = if (hasMeta) BookItemLayout.middleSpacing else 0.dp
    val lines = bookItemLineCount(
        columnHeight = BookItemLayout.columnHeight,
        nameStyle = typography.titleSmall,
        bottomStyle = typography.labelSmall.takeIf { hasMeta },
        bodyStyle = typography.bodySmall,
        spacing = spacing,
    )
    val hasBlurb = blurb.isNotEmpty() && lines > 0

    BookItemFrame(
        coverUrl = searchBook.coverUrl,
        coverDescription = searchBook.name,
        title = searchBook.name,
        onClick = onItemClick,
        action = {
            IconButton(
                onClick = onAddShelf,
                enabled = !onShelf,
                modifier = Modifier.align(Alignment.TopEnd).size(BookItemLayout.actionSlot),
                colors = IconButtonDefaults.iconButtonColors(contentColor = MaterialTheme.colorScheme.primary),
            ) {
                Icon(
                    imageVector = if (onShelf) Icons.Filled.Check else Icons.Filled.LibraryAdd,
                    contentDescription = stringResource(
                        if (onShelf) R.string.already_on_shelf else R.string.add_to_shelf
                    ),
                )
            }
        },
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = if (hasBlurb && hasMeta) Arrangement.SpaceBetween else Arrangement.Center,
        ) {
            if (hasBlurb) {
                Text(
                    text = blurb,
                    style = typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = lines,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth().padding(top = spacing),
                )
            }
            if (hasMeta) BookItemMetaRow(searchBook.author, origin)
        }
    }
}

@PreviewLightDark
@Composable
private fun SearchBookItemPreview() {
    AppPreview {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(CommonUiTokens.listSpacing),
        ) {
            SearchBookItem(sampleSearchBook(1), {}, {}, onShelf = false)
            SearchBookItem(sampleSearchBook(2), {}, {}, onShelf = true)
            SearchBookItem(sampleSearchBook(3, desc = ""), {}, {}, onShelf = false, showOrigin = false)
            SearchBookItem(sampleSearchBook(4, desc = "", lastChapter = ""), {}, {}, onShelf = false)
            SearchBookItem(sampleSearchBook(5, desc = "", author = ""), {}, {}, onShelf = false, showOrigin = false)
        }
    }
}
