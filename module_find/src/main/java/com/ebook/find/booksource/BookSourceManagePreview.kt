package com.ebook.find.booksource

import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.tooling.preview.PreviewParameterProvider
import com.ebook.api.entity.BookSourceRule
import com.ebook.api.entity.ScriptSourceRule
import com.ebook.api.entity.SourceFormat
import com.ebook.common.analyze.source.BookSourceItem
import com.ebook.common.ui.preview.AppPreview
import com.ebook.common.ui.preview.SAMPLE_SOURCE_URL
import com.ebook.common.ui.preview.sampleNativeSource
import com.ebook.common.ui.preview.sampleScriptSource

@Preview(showBackground = true)
@Composable
private fun BookSourceManageScreenPreview(
    @PreviewParameter(BookSourceFormProvider::class)
    state: BookSourceViewModel.BookSourcePageState,
) {
    AppPreview {
        BookSourceManageScreen(
            state = state,
            onImportClick = {},
            onExportAllClick = {},
            onSetDefault = {},
            onToggleEnabled = { _, _ -> },
            onExportSource = {},
            onDelete = {},
            onConfirmImport = {},
            onDismissPreview = {},
        )
    }
}

internal enum class BookSourcePreviewForm { NoSource, MixedList, ImportPreview, ImportAllRejected }

private class BookSourceFormProvider : PreviewParameterProvider<BookSourceViewModel.BookSourcePageState> {
    override val values: Sequence<BookSourceViewModel.BookSourcePageState>
        get() = BookSourcePreviewForm.entries.asSequence().map { previewBookSourceState(it) }

    override fun getDisplayName(index: Int): String = BookSourcePreviewForm.entries[index].name
}

internal fun previewBookSourceState(form: BookSourcePreviewForm): BookSourceViewModel.BookSourcePageState =
    when (form) {
        BookSourcePreviewForm.NoSource -> BookSourceViewModel.BookSourcePageState()
        BookSourcePreviewForm.MixedList -> BookSourceViewModel.BookSourcePageState(
            sources = listOf(
                BookSourceItem(rule = sampleNativeSource().rule),
                BookSourceItem(
                    rule = BookSourceRule(name = sampleScriptSource().name, url = sampleScriptSource().url),
                    format = SourceFormat.SCRIPT,
                ),
                BookSourceItem(
                    rule = BookSourceRule(name = "已禁用的样例源", url = "$SAMPLE_SOURCE_URL/disabled", enabled = false),
                ),
            ),
            defaultSourceUrl = sampleScriptSource().url,
        )

        BookSourcePreviewForm.ImportPreview -> BookSourceViewModel.BookSourcePageState(
            sources = listOf(BookSourceItem(rule = sampleNativeSource().rule)),
            defaultSourceUrl = SAMPLE_SOURCE_URL,
            preview = previewImportItems(),
        )

        BookSourcePreviewForm.ImportAllRejected -> BookSourceViewModel.BookSourcePageState(
            preview = previewImportItems().map {
                it.copy(
                    validation = ValidationResult.Invalid(
                        listOf(ValidationReason.NO_ENTRY, ValidationReason.NO_PARSE_RULE)
                    ),
                    scriptWarnings = emptyList(),
                    overwriteFormat = null,
                )
            },
        )
    }

private fun previewImportItems(): List<ImportPreviewItem> = listOf(
    ImportPreviewItem(
        format = SourceFormat.NATIVE,
        nativeRule = sampleNativeSource().rule,
        validation = ValidationResult.Valid,
    ),
    ImportPreviewItem(
        format = SourceFormat.SCRIPT,
        scriptRule = ScriptSourceRule(
            bookSourceName = "含脚本的社区源",
            bookSourceUrl = "$SAMPLE_SOURCE_URL/script",
        ),
        scriptRawJson = sampleScriptSource().rawJson,
        scriptWarnings = listOf(
            ScriptWarning.HAS_EXECUTABLE_CODE,
            ScriptWarning.NEEDS_LOGIN,
        ),
        validation = ValidationResult.Valid,
        overwriteFormat = SourceFormat.NATIVE,
    ),
    ImportPreviewItem(
        format = SourceFormat.NATIVE,
        nativeRule = BookSourceRule(name = "", url = "biquge.example.com/search/{{key}}"),
        validation = ValidationResult.Invalid(
            listOf(
                ValidationReason.NAME_BLANK,
                ValidationReason.URL_NOT_HTTP,
                ValidationReason.NO_ENTRY,
                ValidationReason.NO_PARSE_RULE,
            )
        ),
    ),
)
