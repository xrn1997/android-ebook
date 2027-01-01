package com.ebook.find.booksource

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Source
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ebook.api.entity.SourceFormat
import com.ebook.common.R as CommonR
import com.ebook.common.analyze.source.BookSourceItem
import com.ebook.common.event.KeyCode
import com.ebook.common.ui.CommonListDivider
import com.ebook.common.ui.CommonListItem
import com.ebook.common.ui.CommonItemCard
import com.ebook.common.ui.CommonUiTokens
import com.ebook.common.ui.EmptyState
import com.ebook.common.ui.InfoChip
import com.ebook.common.util.reportFailure
import com.ebook.find.R
import com.therouter.router.Route
import com.xrn1997.common.mvi.compose.BaseMviComposeActivity
import com.xrn1997.common.util.ToastUtil
import dagger.hilt.android.AndroidEntryPoint
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 页面持有 SAF 选择器，导入预览与待导出的规则由当前 [BookSourceViewModel] 持有。 */
@AndroidEntryPoint
@Route(path = KeyCode.Find.BOOK_SOURCE_PATH)
class BookSourceManageActivity : BaseMviComposeActivity<
    BookSourceViewModel.BookSourcePageState,
    BookSourceIntent,
    BookSourceEffect,
    BookSourceViewModel,
    >() {
    override val viewModel: BookSourceViewModel by viewModels()

    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        toolbarTitle.value = getString(R.string.book_source_title)
    }

    override suspend fun handleEffect(effect: BookSourceEffect) {
        when (effect) {
            is BookSourceEffect.ShowNotice -> showToast(noticeMessage(this, effect.notice))
            is BookSourceEffect.ReportError -> reportFailure(
                TAG, effect.error, getString(R.string.book_source_write_failed)
            ) { showToast(it) }
        }
    }

    @Composable
    override fun PageContent(state: BookSourceViewModel.BookSourcePageState) {
        val context = LocalContext.current
        val resolver = context.contentResolver
        // 协程作用域跟着组合走：SAF 回调回来时页面仍在栈顶，读写完的 Toast 也发得到
        val ioScope = rememberCoroutineScope()

        // 提示文案在组合期解析好再交给一次性命令（回调不是 @Composable 上下文）
        val readFailedText = stringResource(R.string.book_source_read_failed)
        val exportEmptyText = stringResource(R.string.book_source_export_empty)
        val exportSuccessText = stringResource(R.string.book_source_export_success)
        val exportFailedText = stringResource(R.string.book_source_export_failed)

        var readJob by remember { mutableStateOf<Job?>(null) }
        val importLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.OpenDocument()
        ) { uri ->
            if (uri != null) {
                readJob?.cancel()
                readJob = ioScope.launch {
                    // UTF-8 读取：社区书源 JSON 的通行编码；GBK 等少见编码会解不成 JSON、
                    // 由 parseImportJson 走「读不出内容」的提示，不做编码嗅探（MVP 不值得）
                    val text = withContext(Dispatchers.IO) { uri.readJsonText(resolver) }
                    if (text == null) ToastUtil.showShort(context, readFailedText)
                    else viewModel.parseImportJson(text)
                }
            }
        }

        val exportLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument(MIME_JSON)
        ) { uri ->
            val json = viewModel.takeExport()
            if (uri != null && json == null) {
                showToast(exportFailedText)
            } else if (uri != null && json != null) {
                ioScope.launch {
                    val written = withContext(Dispatchers.IO) { uri.writeJsonText(resolver, json) }
                    ToastUtil.showShort(
                        context,
                        if (written) exportSuccessText else exportFailedText
                    )
                }
            }
        }

        fun export(item: BookSourceItem?) {
            ioScope.launch {
                try {
                    val json = withContext(Dispatchers.Default) {
                        if (item == null) viewModel.exportAll() else viewModel.exportSourceJson(item)
                    }
                    if (json.isNullOrBlank()) {
                        showToast(exportEmptyText)
                    } else if (viewModel.stageExport(json)) {
                        try {
                            exportLauncher.launch(buildExportFileName(item?.rule?.name))
                        } catch (e: Exception) {
                            viewModel.takeExport()
                            throw e
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    reportFailure(TAG, e, exportFailedText) { showToast(it) }
                }
            }
        }

        BookSourceManageScreen(
            state = state,
            onImportClick = { importLauncher.launch(arrayOf(MIME_JSON, MIME_TEXT)) },
            onExportAllClick = { export(null) },
            onSetDefault = { url -> viewModel.dispatch(BookSourceIntent.SetDefaultSource(url)) },
            onToggleEnabled = { url, enabled ->
                viewModel.dispatch(BookSourceIntent.SetEnabled(url, enabled))
            },
            onExportSource = ::export,
            onDelete = { url -> viewModel.dispatch(BookSourceIntent.RemoveSource(url)) },
            onConfirmImport = { items -> viewModel.dispatch(BookSourceIntent.ConfirmImport(items)) },
            onDismissPreview = { viewModel.dispatch(BookSourceIntent.DismissPreview) },
        )
    }
}

/** 导出用的 MIME：SAF 据此决定默认扩展名与可写的文档类型 */
private const val MIME_JSON = "application/json"

/** 导入侧多带一个 text/plain：不少文件管理器把 .json 归为纯文本，只给 json 会选不到文件 */
private const val MIME_TEXT = "text/plain"

/**
 * 导出文件名：`book_sources_yyyyMMdd.json`（全部）/ `book_source_<书源名>_yyyyMMdd.json`（单条）。
 *
 * 书源名要过一遍清洗：它会成为用户可见的文件名，站点名里出现 `/`、`:` 或空白是常态
 * （「笔趣阁 / 首页」这种），未清洗时 SAF 会直接把创建请求拒掉。
 */
private fun buildExportFileName(sourceName: String?): String {
    val date = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
    val cleaned = sourceName?.trim()
        ?.takeIf { it.isNotEmpty() }
        // 只保留各文种的字母、数字与 . _ -，其余（空格、斜杠、冒号、emoji）一律换成下划线
        ?.replace(Regex("""[^\p{L}\p{N}._-]+"""), "_")
        ?.take(24)
    return if (cleaned == null) "book_sources_$date.json" else "book_source_${cleaned}_$date.json"
}

/** 读 SAF 文本；流打不开或读失败返回 null（调用方提示「无法读取该文件」） */
private fun Uri.readJsonText(resolver: ContentResolver): String? = try {
    resolver.openInputStream(this)?.bufferedReader()?.use { it.readText() }
} catch (_: Exception) {
    null
}

/** 写 SAF 文本；流不可用或写失败返回 false */
private fun Uri.writeJsonText(resolver: ContentResolver, text: String): Boolean = try {
    resolver.openOutputStream(this, "wt")?.use { it.write(text.toByteArray()) } != null
} catch (_: Exception) {
    false
}

/**
 * 书源管理页内容：汇总行（含导入/导出动作）+ 清单 / 空态 + 三个弹层（行操作、导入预览、删除确认）。
 *
 * 纯状态 + 回调，不持有 ViewModel（便于预览与后续复用）。
 */
@Composable
fun BookSourceManageScreen(
    state: BookSourceViewModel.BookSourcePageState,
    onImportClick: () -> Unit,
    onExportAllClick: () -> Unit,
    onSetDefault: (String) -> Unit,
    onToggleEnabled: (String, Boolean) -> Unit,
    onExportSource: (BookSourceItem) -> Unit,
    onDelete: (String) -> Unit,
    onConfirmImport: (List<ImportPreviewItem>) -> Unit,
    onDismissPreview: () -> Unit,
) {
    // 行操作层与删除确认是两个独立弹层：长按行→选动作→选删除→再确认，
    // 因此状态分开存（Sheet 关掉后才把「删哪条」交给确认框）。
    // 存 BookSourceItem 而不是 rule：操作层要按 format 决定导出入口的取舍（脚本行不给导出），
    // 只留 rule 就等于把刚拿到的元数据在弹层门口扔掉、退回「点了才知道导不出」。
    var actionTarget by remember { mutableStateOf<BookSourceItem?>(null) }
    var pendingDelete by remember { mutableStateOf<BookSourceItem?>(null) }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp)
        ) {
            // 汇总 + 两个动作：基类 Toolbar 没有 actions 插槽，这一行就是「右上角」
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(
                        R.string.book_source_summary,
                        state.sources.size,
                        state.enabledCount
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onImportClick) {
                    Icon(
                        imageVector = Icons.Outlined.FolderOpen,
                        contentDescription = stringResource(R.string.book_source_import),
                        tint = MaterialTheme.colorScheme.onSurface
                    )
                }
                IconButton(onClick = onExportAllClick) {
                    Icon(
                        imageVector = Icons.Outlined.Save,
                        contentDescription = stringResource(R.string.book_source_export),
                        tint = MaterialTheme.colorScheme.onSurface
                    )
                }
            }

            if (state.sources.isEmpty()) {
                // 空态沿用它原来的槽位（占满列表区、内容居中）：共享 EmptyState 只是内容块、
                // 不自带背景，页面底色由外层 Surface 给（旧占位组件自带的覆盖层背景正是同一个色）
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    EmptyState(
                        icon = Icons.Outlined.Source,
                        title = stringResource(R.string.book_source_empty_title),
                        hint = stringResource(R.string.book_source_empty_hint),
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(CommonUiTokens.listSpacing)
                ) {
                    // key 用 url：它是表主键（自然键），清单内必然唯一，禁用项也留在列表里
                    items(state.sources, key = { it.rule.url }) { item ->
                        BookSourceRow(
                            item = item,
                            isDefault = item.rule.url == state.defaultSourceUrl,
                            onToggleEnabled = { enabled -> onToggleEnabled(item.rule.url, enabled) },
                            onOpenActions = { actionTarget = item },
                        )
                    }
                }
            }
        }
    }

    actionTarget?.let { item ->
        BookSourceActionSheet(
            item = item,
            isDefault = item.rule.url == state.defaultSourceUrl,
            onDismiss = { actionTarget = null },
            onSetDefault = { onSetDefault(item.rule.url) },
            onExport = { onExportSource(item) },
            onDelete = { pendingDelete = item },
        )
    }

    state.preview?.let { items ->
        ImportPreviewSheet(
            items = items,
            onDismiss = onDismissPreview,
            onConfirm = { onConfirmImport(items) },
        )
    }

    pendingDelete?.let { item ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(stringResource(R.string.book_source_delete_title)) },
            text = { Text(stringResource(R.string.book_source_delete_confirm, item.rule.name)) },
            confirmButton = {
                TextButton(onClick = {
                    pendingDelete = null
                    onDelete(item.rule.url)
                }) {
                    Text(
                        stringResource(CommonR.string.delete),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    Text(stringResource(CommonR.string.cancel))
                }
            }
        )
    }
}

/**
 * 单条书源行：名称 + URL 副标题 + 「默认」/「脚本」标记 + 启用开关。
 *
 * 不走 [CommonListItem]：它没有副标题槽位（标题只有一个 String），而本页每条源都要同时给出
 * 站点名与 URL 供人核对（导入多个同站源时只有 URL 能区分）。共享组件表达不了的形态一律走
 * 「壳复用、内容自绘」：**壳**仍复用 [CommonItemCard]（圆角、语义色、ripple、点击/长按面
 * 都在壳里），只有内容是本页形状。
 *
 * 两个标记各答一个问题：「默认」= 书城现在用哪个源，「脚本」= 这条是脚本书源格式
 * （[BookSourceItem.rule] 只是按实体列合成的展示用空壳，选择器一类字段一条都没有）。
 * 两者**可以同时命中**（一条脚本书源同样能当默认源），所以不是 when 二选一，而是各自独立的 if 并排。
 * 「脚本」这一位尤其不能省：脚本书源的行在清单里与原生源**长得几乎一样**（都有名字、地址、开关），
 * 差别却全在能力上（不参与书城与聚合搜索、暂时也不能导出），
 * 不标出来就等于让用户去猜——他会反复试那条看起来「坏了」的源。
 * 标色用 [InfoChip] 的中性默认色：出身是事实，不是状态，不该比「默认」那个更抢眼。
 */
@Composable
private fun BookSourceRow(
    item: BookSourceItem,
    isDefault: Boolean,
    onToggleEnabled: (Boolean) -> Unit,
    onOpenActions: () -> Unit,
) {
    val rule = item.rule
    CommonItemCard(
        onClick = onOpenActions,
        onLongClick = onOpenActions,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = rule.name.ifBlank { stringResource(R.string.book_source_unnamed) },
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = rule.url.ifEmpty { stringResource(CommonR.string.not_set) },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (isDefault || item.format == SourceFormat.SCRIPT) {
                Spacer(modifier = Modifier.width(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (item.format == SourceFormat.SCRIPT) {
                        InfoChip(text = stringResource(R.string.book_source_script_badge))
                    }
                    if (isDefault) {
                        InfoChip(
                            text = stringResource(R.string.book_source_default_badge),
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.width(8.dp))
            // 开关单独吃自己的点击，不冒泡到行：拨开关不该顺手弹操作层
            Switch(checked = rule.enabled, onCheckedChange = onToggleEnabled)
        }
    }
}

/**
 * 行操作层：设为默认 / 导出该源 / 删除。
 *
 * 点击与长按都打开它（长按是这条链路的常规手势，但只有长按入口的话新用户找不到）。
 * 「设为默认」对当前默认源不出现——它是幂等的，摆在那里只会让人以为能再点出别的什么。
 *
 * 「导出该源」对**脚本书源整项不出现**：脚本行的导出物现在还做不出来——它的
 * [BookSourceItem.rule] 只是展示用空壳，导出去就是一份「看着成功、实则什么都解析不出来」的
 * 空规则文件；真正的脚本源导出（原样吐出 `rule_json`）随 Plan 2 的解释器一起补。
 * 不渲染只是表现层，事实上的守卫在 [BookSourceViewModel.exportSourceJson]（按 `format` 拒绝并记日志）。
 *
 * 「删除」对每一行都可用：`book_source` 表里每一行都是用户导入的，删除无保护。
 * 失败只可能是该行已不存在（多为另一处界面刚删过），由 [BookSourceViewModel.removeSource]
 * 翻成「已不在清单中」的提示。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BookSourceActionSheet(
    item: BookSourceItem,
    isDefault: Boolean,
    onDismiss: () -> Unit,
    onSetDefault: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit,
) {
    val rule = item.rule
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(modifier = Modifier.padding(bottom = 24.dp)) {
            Text(
                text = rule.name.ifBlank { stringResource(R.string.book_source_unnamed) },
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 2.dp)
            )
            Text(
                text = rule.url,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 8.dp)
            )
            if (!isDefault) {
                CommonListItem(
                    icon = Icons.Outlined.StarOutline,
                    title = stringResource(R.string.book_source_set_default),
                    showArrow = false,
                    iconContainerColor = MaterialTheme.colorScheme.primaryContainer,
                    iconContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    onClick = {
                        onDismiss()
                        // 不必先拨启用开关：setDefaultSource 对禁用源会顺带启用（见其接口 KDoc）
                        onSetDefault()
                    }
                )
                CommonListDivider()
            }
            // 脚本书源不给导出入口（见上方 KDoc），连同一条分隔线一起省掉，否则两行之间会多空一档
            if (item.format == SourceFormat.NATIVE) {
                CommonListItem(
                    icon = Icons.Outlined.Save,
                    title = stringResource(R.string.book_source_export_one),
                    showArrow = false,
                    iconContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                    iconContentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    onClick = {
                        onDismiss()
                        onExport()
                    }
                )
                CommonListDivider()
            }
            CommonListItem(
                icon = Icons.Outlined.DeleteOutline,
                title = stringResource(R.string.book_source_delete),
                showArrow = false,
                iconContainerColor = MaterialTheme.colorScheme.errorContainer,
                iconContentColor = MaterialTheme.colorScheme.onErrorContainer,
                onClick = {
                    onDismiss()
                    onDelete()
                }
            )
        }
    }
}

/**
 * 一次性提示 → 文案。
 *
 * ViewModel 侧的 [BookSourceViewModel.Notice] 只带语义与数字，资源解析放在这里，
 * 于是「导入结果统计」这类带参文案的模板也留在 `strings.xml` 里可译。
 */
private fun noticeMessage(context: Context, notice: BookSourceViewModel.Notice): String = when (notice) {
    BookSourceViewModel.Notice.ImportUnreadable ->
        context.getString(R.string.book_source_import_unreadable)

    BookSourceViewModel.Notice.DeleteMissing ->
        context.getString(R.string.book_source_delete_missing)

    is BookSourceViewModel.Notice.Imported -> {
        val summary = context.getString(
            R.string.book_source_import_result,
            notice.success,
            notice.overwritten,
            notice.failed,
        )
        if (notice.conflicts == 0) summary
        else context.getString(R.string.book_source_import_conflicts, summary, notice.conflicts)
    }
}
