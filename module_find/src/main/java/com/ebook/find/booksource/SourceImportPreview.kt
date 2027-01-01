package com.ebook.find.booksource

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircleOutline
import androidx.compose.material.icons.outlined.Error
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ebook.api.entity.SourceFormat
import com.ebook.common.R as CommonR
import com.ebook.common.ui.CommonUiTokens
import com.ebook.common.ui.InfoChip
import com.ebook.find.R

/** 只允许确认通过校验的条目，警示和覆盖提示由导入计划提供。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ImportPreviewSheet(
    items: List<ImportPreviewItem>,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val validCount = items.count { it.isValid }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = CommonUiTokens.pagePadding)
                .navigationBarsPadding()
        ) {
            Text(
                text = stringResource(R.string.book_source_preview_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = stringResource(
                    R.string.book_source_preview_desc,
                    items.size,
                    items.size - validCount
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(16.dp))

            LazyColumn(Modifier.weight(1f, fill = false).heightIn(max = 360.dp)) {
                itemsIndexed(items) { index, item ->
                    if (index > 0) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                    ImportPreviewRow(item)
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            Button(
                onClick = onConfirm,
                enabled = validCount > 0,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(stringResource(R.string.book_source_import_confirm, validCount))
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
internal fun ImportPreviewRow(item: ImportPreviewItem, showOverwrite: Boolean = true) {
    val isValid = item.isValid
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.Top
    ) {
        Icon(
            imageVector = if (isValid) Icons.Outlined.CheckCircleOutline else Icons.Outlined.Error,
            contentDescription = stringResource(
                if (isValid) R.string.book_source_validation_pass else R.string.book_source_validation_fail
            ),
            tint = if (isValid) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
            modifier = Modifier.width(20.dp)
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = item.displayName.ifBlank { stringResource(R.string.book_source_unnamed) },
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (item.format == SourceFormat.SCRIPT) {
                    Spacer(modifier = Modifier.width(8.dp))
                    InfoChip(text = stringResource(R.string.book_source_script_badge))
                }
                if (showOverwrite && item.willOverwrite) {
                    Spacer(modifier = Modifier.width(8.dp))
                    InfoChip(
                        text = overwriteText(item),
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                    )
                }
            }
            Text(
                text = item.displayUrl.ifEmpty { stringResource(CommonR.string.not_set) },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            (item.validation as? ValidationResult.Invalid)?.reasons?.let { reasons ->
                Text(
                    text = reasonText(reasons),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            item.scriptWarnings.forEach { warning ->
                Text(
                    text = stringResource(scriptWarningRes(warning)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary
                )
            }
        }
    }
}

@Composable
private fun overwriteText(item: ImportPreviewItem): String {
    val replaced = item.overwriteFormat
    return stringResource(
        when {
            replaced == null || replaced == item.format -> R.string.book_source_will_overwrite
            replaced == SourceFormat.SCRIPT -> R.string.book_source_will_overwrite_script
            else -> R.string.book_source_will_overwrite_native
        },
    )
}

@Composable
private fun reasonText(reasons: List<ValidationReason>): String {
    val texts = reasons.map { stringResource(validationReasonRes(it)) }
    return texts.joinToString(separator = "；")
}

@StringRes
private fun validationReasonRes(reason: ValidationReason): Int = when (reason) {
    ValidationReason.NAME_BLANK -> R.string.book_source_reason_name_blank
    ValidationReason.URL_NOT_HTTP -> R.string.book_source_reason_url_not_http
    ValidationReason.NO_ENTRY -> R.string.book_source_reason_no_entry
    ValidationReason.NO_PARSE_RULE -> R.string.book_source_reason_no_parse_rule
    ValidationReason.SCRIPT_UNPARSABLE -> R.string.book_source_reason_script_unparsable
}

@StringRes
private fun scriptWarningRes(warning: ScriptWarning): Int = when (warning) {
    ScriptWarning.HAS_EXECUTABLE_CODE -> R.string.book_source_warning_executable_code
    ScriptWarning.NEEDS_LOGIN -> R.string.book_source_warning_needs_login
    ScriptWarning.NOT_TEXT_SOURCE -> R.string.book_source_warning_not_text
}
