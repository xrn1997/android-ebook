package com.ebook.book.reader

import android.content.Intent
import android.content.res.Resources
import android.os.Bundle
import android.text.TextPaint
import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ebook.book.R
import com.ebook.common.R as CommonR
import com.ebook.book.download.DownloadManageActivity
import com.ebook.book.reader.BookReadViewModel.Companion.TAG
import com.ebook.book.view.ReadBookControl
import com.ebook.common.event.KeyCode
import com.ebook.common.event.RouteArgs
import com.ebook.common.repository.CommentKeys
import com.ebook.common.util.reportFailure
import com.ebook.db.entity.BookShelfEntity
import com.ebook.db.event.DBCode
import com.therouter.router.Route
import com.xrn1997.common.mvi.compose.BaseMviComposeActivity
import com.xrn1997.common.ui.LoadingView
import com.xrn1997.common.util.Logger
import com.xrn1997.common.util.ToastUtil
import com.xrn1997.common.util.detectColor
import com.xrn1997.common.util.setStatusBarColor
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import javax.inject.Inject

/** 阅读器宿主负责入口、生命周期和当前窗口的导航。 */
@AndroidEntryPoint
@Route(path = KeyCode.Book.READ_PATH)
class ReadBookActivity : BaseMviComposeActivity<BookReadState, BookReadIntent, BookReadEffect, BookReadViewModel>() {
    override val viewModel: BookReadViewModel by viewModels()

    @Inject
    lateinit var commentKeys: CommentKeys

    /**
     * 阅读器导航：音量键与重分页只经它，不再以「哪个控制器非空」判模式。
     * 由组合期挂入、离开时置空。
     */
    internal var navigation: ReaderNavigation? = null

    /** 测量和切页共用同一份排版快照，控制器无需捕获首次组合的字体。 */
    internal val pagination = ReaderPagination()

    /**
     * 装页管线：组合与失败分档归它，本类只接线（见 [loadPage]）。
     *
     * `reportFailure` 走 ViewModel 的共享上报（会话过期只记日志、不重复提示由它收口），
     * 文案取字符串资源而非 `e.message`（异常消息带内部 URL，不适合上屏）。
     */
    private val pageLoader: ReaderPageLoader by lazy {
        ReaderPageLoader(
            loadChapter = { viewModel.loadChapter(it) },
            pagination = pagination,
            reportFailure = { e ->
                reportFailure(TAG, e, getString(R.string.book_source_invalid)) { msg ->
                    showToast(msg)
                }
            },
        )
    }

    override fun enableToolbar(): Boolean = false

    override fun enableFitsSystemWindows(): Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (viewModel.uiState.value.requestId == 0L) {
            open(intent, savedInstanceState?.getBundle(ENTRY))
        }
        ReaderBrightness.restore(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        clearReadingMarker()
        setIntent(intent)
        open(intent)
    }

    private fun open(intent: Intent, saved: Bundle? = null) {
        val entry = intent.readerEntry(saved)
        if (entry == null) {
            showToast(getString(R.string.reader_load_failed))
            finish()
            return
        }
        viewModel.dispatch(entry)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        viewModel.savedEntry()?.let { outState.putBundle(ENTRY, it) }
        super.onSaveInstanceState(outState)
    }

    suspend fun navToComment() {
        val state = viewModel.uiState.value
        val shelf = state.shelf ?: return
        val chapter = viewModel.chapterAt(state.chapterIndex) ?: return
        val route = try {
            commentKeys.chapterCommentRoute(shelf, chapter)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            reportFailure(TAG, e, getString(R.string.edit_book_meta_load_failed)) { showToast(it) }
            return
        }
        if (viewModel.uiState.value.requestId != state.requestId) return
        route.navigation(this)
    }

    /**
     * 装一页正文：组合归 [ReaderPageLoader]，本类只提供「按章索引取正文」与失败上报的接线。
     *
     * 取正文 → 后台分页 → 哨兵页码解析 → 切片 → 失败分档都在 loader 里；失败分档的口径
     * （书源失效开口、其余静默降级、取消原样上抛）见其 KDoc。断行仍走 [ReaderPagination]
     * （与页面渲染同一引擎、同一份样式，见 [ReaderTypesetter] 的「分页与渲染必须同源」契约）。
     * 返回 null 表示这一页没装成（控制器置为错误态）。
     */
    suspend fun loadPage(chapterIndex: Int, pageIndex: Int): ReaderPageUi.Loaded? =
        pageLoader.load(chapterIndex, pageIndex)

    internal suspend fun locatePage(state: BookReadState): AnchorLocateResult {
        val anchor = viewModel.position()?.anchor ?: return AnchorLocateResult.Found(state.pageIndex)
        return pageLoader.locate(state.chapterIndex, anchor)
    }

    /**
     * 音量键按下拦截：系统在 key down 即触发音量调整，必须在此消费音量键事件，
     * 否则翻页的同时还会调整音量；翻页动作放在 [onKeyUp]（对齐原实现，避免长按重复翻页）。
     */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (ReadBookControl.canKeyTurn) {
            when (keyCode) {
                KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_UP -> return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    /** 音量键翻页/滚一屏（受"按键翻页"开关控制），其余按键走系统默认 */
    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (ReadBookControl.canKeyTurn) {
            when (keyCode) {
                KeyEvent.KEYCODE_VOLUME_DOWN -> {
                    navigation?.turnNext()
                    return true
                }
                KeyEvent.KEYCODE_VOLUME_UP -> {
                    navigation?.turnPrev()
                    return true
                }
            }
        }
        return super.onKeyUp(keyCode, event)
    }

    override fun onPause() {
        super.onPause()
        // 当前页还没加载好时由会话取最近显示过的位置，首屏未就绪则不写库。
        viewModel.dispatch(BookReadIntent.SaveProgress(navigation?.displayedPage()))
    }

    private fun clearReadingMarker() {
        viewModel.clearReadingMarker()
    }

    override fun onDestroy() {
        // 旋转和系统回收都要保留恢复标记。
        if (isFinishing) clearReadingMarker()
        super.onDestroy()
    }

    @Composable
    override fun PageContent(state: BookReadState) {
        key(state.requestId, state.shelf?.entryId) { ReadBookScreen(this, viewModel, state) }
    }

    override suspend fun handleEffect(effect: BookReadEffect) {
        val state = viewModel.uiState.value
        if (effect.requestId != state.requestId) return
        when (effect) {
            is BookReadEffect.Failed -> {
                val message = getString(when (effect.operation) {
                    ReaderOperation.OPEN -> R.string.reader_load_failed
                    ReaderOperation.IMPORT -> R.string.text_open_failed
                    ReaderOperation.ADD -> R.string.reader_add_failed
                    ReaderOperation.SAVE -> R.string.reader_save_failed
                    ReaderOperation.REFRESH -> R.string.reader_refresh_failed
                })
                if (effect.cause != null) reportFailure(TAG, effect.cause, message) { showToast(it) }
                else showToast(message)
                when (effect.operation) {
                    ReaderOperation.OPEN, ReaderOperation.IMPORT -> finish()
                    else -> Unit
                }
            }
            is BookReadEffect.PageRefreshed -> navigation?.chapterRefreshed(effect.chapterIndex)
            is BookReadEffect.SourceSwitched -> {
                val message = if (effect.previousChapter >= state.chapterCount) {
                    getString(R.string.source_switch_clamped)
                } else {
                    getString(R.string.source_switch_moved_format, state.chapterIndex + 1)
                }
                showToast(message)
            }
            is BookReadEffect.OpenDownloads -> {
                val book = state.shelf ?: return
                startActivity(Intent(this, DownloadManageActivity::class.java).apply {
                    putExtra(RouteArgs.ENTRY_ID, book.entryId)
                    putExtra(DownloadManageActivity.EXTRA_FOCUS_CHAPTER, state.chapterIndex)
                })
            }
        }
    }

    private companion object {
        const val ENTRY = "reader.entry"
    }
}

/**
 * 构造阅读正文排版的 TextPaint（字号与 Compose 正文一致）。
 *
 * 只用于取「单行字高」（descent - ascent）：正文行高 = 字高 + 段距，见 [ReadBookScreen]
 * 的 lineHeight 与 [ReaderTypesetter]。分行与行数测算本身已统一到 Compose 排版引擎
 * （[ReaderTypesetter]），不再用平台 StaticLayout，避免两套引擎行数不一致。
 */
private fun readerTextPaint(resources: Resources): TextPaint = TextPaint().apply {
    textSize = spToPx(resources, ReadBookControl.textSize.toFloat())
    isSubpixelText = true
}

/**
 * sp → px（不用已弃用的 displayMetrics.scaledDensity 字段）。
 *
 * 阅读器字号配置以 sp 存储（ReadBookControl.textSize），绘制与测量需要 px：
 * 经 TypedValue.applyDimension 按当前 density 换算，保证字号随系统字体缩放。
 */
private fun spToPx(resources: Resources, sp: Float): Float =
    android.util.TypedValue.applyDimension(
        android.util.TypedValue.COMPLEX_UNIT_SP, sp, resources.displayMetrics
    )

/**
 * 翻页方式索引 → 导航判据：0 = 左右翻页，其余一律按上下滚屏。
 *
 * 索引是设置与持久化的口径（[ReadBookControl.turnModeIndex]），越界值到不了这里——
 * `ReadBookControl` 在读取与写入时都已回落/拒绝。枚举只有 [ReaderTurnMode] 一份，
 * 页面只在这里做一次换算，不要在调用点再写 `index == 0`。
 */
private fun turnModeOf(index: Int): ReaderTurnMode =
    if (index == 0) ReaderTurnMode.PAGED else ReaderTurnMode.SCROLL

@Composable
internal fun ReaderResumeDialog(
    unavailable: Boolean,
    isLocalBook: Boolean,
    onPanel: (ReaderPanel) -> Unit,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    val title = if (unavailable) R.string.library_progress_unavailable_title else R.string.library_progress_mismatch_title
    val body = if (unavailable) R.string.library_progress_unavailable_body else R.string.library_progress_mismatch
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(stringResource(title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(body))
                if (unavailable) Row {
                    TextButton(onClick = { onPanel(ReaderPanel.CHAPTER) }) {
                        Text(stringResource(R.string.catalogue))
                    }
                    if (!isLocalBook) {
                        TextButton(onClick = { onPanel(ReaderPanel.SOURCE_SWITCH) }) {
                            Text(stringResource(R.string.switch_source))
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(stringResource(if (unavailable) CommonR.string.retry else R.string.library_progress_start))
            }
        },
        dismissButton = {
            TextButton(onClick = onCancel) { Text(stringResource(CommonR.string.cancel)) }
        },
    )
}

@Composable
private fun SwitchBookSource(viewModel: BookReadViewModel, state: BookReadState, onDismiss: () -> Unit) {
    val shelf = state.shelf ?: return
    SourceSwitchSheet(
        viewModel = hiltViewModel(),
        oldShelf = shelf,
        pendingUrl = state.switchingTo,
        failure = state.switchFailure,
        onDismiss = onDismiss,
        onSwitch = { viewModel.dispatch(BookReadIntent.SwitchSource(state.requestId, it)) },
    )
}

@Composable
private fun ReadBookScreen(
    activity: ReadBookActivity,
    viewModel: BookReadViewModel,
    readerState: BookReadState,
) {
    if (readerState.needsSource) {
        SwitchBookSource(viewModel, readerState, activity::finish)
        return
    }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current

    // ---------------- 阅读主题（ReadBookControl 原始色值，正文层豁免深浅色切换） ----------------
    // 设置是可观察快照：面板写入即重组，页面不再维护版本号镜像（见 ReadBookControl.settings）
    val settings by ReadBookControl.settings.collectAsStateWithLifecycle()
    val textColor = Color(settings.textColor)
    val bgColor = Color(settings.textBackground)
    val textSizeSp = settings.textSize.toFloat()
    // 行高 = 单行高度 + 段距（对齐原 lineSpacingExtra 语义）
    val lineHeight: TextUnit = remember(settings.textSize, settings.textExtraDp, density) {
        val paint = readerTextPaint(activity.resources)
        val textHeight = paint.descent() - paint.ascent()
        with(density) { (textHeight + settings.textExtraDp.dp.toPx()).toSp() }
    }
    // 分页排版上下文：行数测算、切行、正文渲染三方共用的唯一样式来源（契约见 ReaderTypesetter）
    val typesetter = rememberReaderTypesetter(textSizeSp, lineHeight)

    // ---------------- 页面级状态 ----------------
    var menuVisible by remember { mutableStateOf(false) }
    var panel by remember { mutableStateOf(ReaderPanel.NONE) }

    fun openPanel(next: ReaderPanel) {
        if (next == ReaderPanel.SOURCE_SWITCH) viewModel.dispatch(BookReadIntent.OpenSourceSwitch)
        panel = next
    }

    // 点击翻页开关直接读 settings.canClickTurn：面板写入即推进快照，页面不再需要即时同步的镜像。
    // canKeyTurn 同样不镜像——onKeyDown/onKeyUp 是 Activity 回调，运行时直读单例即最新值。
    // 章节标题与滑条都由会话状态派生，页面不再各自镜像：位置一变它们随 readerState 重组。
    // 占位文案走 stringResource：context.getString 的读取不随 Configuration 变化失效
    // （lint LocalContextGetResourceValueCall 判 Error）；本页未声明 android:configChanges，
    // 语言切换走 Activity 重建，重建后的新组合自然取到新语言文案。
    val noChapter = stringResource(R.string.no_chapter)
    var pagerStarted by remember { mutableStateOf(false) }
    var previousLineCount by remember { mutableStateOf<Int?>(null) }
    var resumeFailure by remember { mutableStateOf<AnchorLocateResult?>(null) }
    var resumeRetryTick by remember { mutableIntStateOf(0) }
    var addShelfDialogVisible by remember { mutableStateOf(false) }
    val turnModeIndex = settings.turnModeIndex
    var viewport by remember(turnModeIndex) { mutableStateOf(IntSize.Zero) }
    var block by remember { mutableStateOf<ReaderBlockMetrics?>(null) }
    val onMeasured: (Int, Int) -> Unit = { width, height ->
        if (width > 0 && height > 0) viewport = IntSize(width, height)
    }

    val bookShelf = readerState.shelf
    val chapterAll = readerState.chapterCount
    val chapterTitle = readerState.chapterTitle ?: noChapter
    // 追更提示在组合期取模板与资源 locale、回调里再 format：syncAtTailChapter 的回调不是
    // Composable，在那儿调 context.getString 会踩 lint LocalContextGetResourceValueCall（同
    // noChapter 的理由）；显式带 locale 是为了保持 context.getString(id, args) 的资源格式化口径
    val chaptersAppendedFormat = stringResource(R.string.chapters_appended)
    val chaptersAppendedLocale = LocalConfiguration.current.locales[0]

    // 两种翻页模式共用进度回调，只有末章追更成功才需要重排。
    val syncAtTailChapter: () -> Unit = {
        scope.launch {
            // 宿主合同：仓库已把网络/解析失败折成非 Appended 结果；逃出来的只有 DB/IO 失败与取消。
            // 取消必须原样上抛，其余记日志即可——追更是静默后台动作，不向用户报错。
            val result = try {
                viewModel.appendIfAtTail()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, "追更异常（${e.javaClass.simpleName}）")
                null
            }
            if (result is ReaderAppendResult.Appended) {
                val state = viewModel.uiState.value
                activity.navigation?.converge(state.chapterIndex, state.pageIndex)
                ToastUtil.showShort(
                    context,
                    chaptersAppendedFormat.format(chaptersAppendedLocale, result.count),
                )
            }
        }
    }

    // 控制器跨重组复用，取最新的追更回调。
    val currentSyncAtTailChapter by rememberUpdatedState(syncAtTailChapter)
    val navigation = remember {
        ReaderNavigation(
            initialMode = turnModeOf(turnModeIndex),
            ready = { pagerStarted && previousLineCount == null },
            onProgress = { c, p ->
                // 两种方式唯一的进度出口：位置落会话（标题、滑条、章数都从它派生）+ 末章追更。
                // p 为目标页码（可能是哨兵）。实际显示的正文由下方观察，暂停时才落库。
                viewModel.dispatch(BookReadIntent.UpdateProgress(c, p))
                currentSyncAtTailChapter()
            },
        )
    }
    val controller = remember {
        ReaderPagerController(
            scope = scope,
            context = context,
            chapterSize = { viewModel.uiState.value.chapterCount },
            chapterTitle = { viewModel.chapterAt(it)?.durChapterName ?: noChapter },
            loadPage = { c, p -> activity.loadPage(c, p) },
            onProgress = navigation.onProgress,
        )
    }
    // 滚屏撞到书首/书末的两句文案在组合期解析好交给回调：回调不是 Composable，
    // 在里面调 context.getString 会踩 lint LocalContextGetResourceValueCall（同 noChapter 的理由）
    val noNextPageText = stringResource(R.string.no_next_page)
    val noPrevPageText = stringResource(R.string.no_prev_page)
    val scrollController = remember {
        ReaderScrollController(
            scope = scope,
            chapterSize = { viewModel.uiState.value.chapterCount },
            chapterTitle = { viewModel.chapterAt(it)?.durChapterName ?: noChapter },
            loadPage = { c, p -> activity.loadPage(c, p) },
            onProgress = navigation.onProgress,
            // 边界结论 → 句子 → 出口全在这一层；控制器不认识资源（ADR-0061）
            onScrollEdge = { edge ->
                ToastUtil.showShort(
                    context,
                    when (edge) {
                        ScrollEdge.NoNextPage -> noNextPageText
                        ScrollEdge.NoPrevPage -> noPrevPageText
                    },
                )
            },
        )
    }
    // 组合外入口（音量键、重分页）只认识导航；离开阅读器时置空。
    // 装配放在 effect 里：组合期内直接改导航对象的状态会在每次重组重跑，与本文件其余
    // 「写外部对象」的纪律（activity.navigation 同样只在 effect 里赋值）保持一致
    DisposableEffect(navigation, controller, scrollController) {
        navigation.attach(controller, scrollController)
        activity.navigation = navigation
        onDispose { if (activity.navigation === navigation) activity.navigation = null }
    }
    LaunchedEffect(navigation, bookShelf?.noteUrl, bookShelf?.tag, turnModeIndex) {
        snapshotFlow { navigation.displayedPage() }.collect { visible ->
            if (visible != null) viewModel.dispatch(BookReadIntent.PageDisplayed(visible))
        }
    }

    // 首次定位失败时两个控制器都还没启动。选章后按首次打开处理。
    val gotoPage: (chapterIndex: Int, pageIndex: Int) -> Unit = { c, p ->
        if (resumeFailure == null) {
            navigation.setPosition(c, p)
        } else {
            resumeFailure = null
            pagerStarted = true
            navigation.converge(c, p)
        }
    }

    // ---------------- 生命周期与事件 ----------------
    // 屏幕常亮（对齐原 fl_content 的 keepScreenOn）
    DisposableEffect(Unit) {
        activity.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            activity.window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    // 状态栏图标随「压在它下面的那一层」取色：顶栏与目录抽屉都把背景延伸到状态栏后面
    // （避让 padding 写在底色内层），可见时图标要跟 chrome 的 surface 色而非纸张色，
    // 否则深色控制器 + 素白纸张会把深色图标画在深色栏上。收起菜单后回到纸张色。
    // chrome 两处（顶栏 surfaceContainer / 抽屉 surfaceContainerLow）在任一调板里都落在
    // 阈值同一侧，取一处即够；其余面板是底部弹层，其遮罩按亮度叠在纸张上、不改判据方向。
    val chromeSurface = MaterialTheme.colorScheme.surfaceContainer
    LaunchedEffect(settings.textBackground, menuVisible, panel, chromeSurface) {
        val colorUnderStatusBar = if (menuVisible || panel == ReaderPanel.CHAPTER) {
            chromeSurface.toArgb()
        } else {
            settings.textBackground
        }
        activity.setStatusBarColor(colorUnderStatusBar.detectColor())
    }

    // 模式切换先等新容器实测。窗口或字号变化会重新断行，用正文锚点保留阅读位置。
    LaunchedEffect(bookShelf?.noteUrl, viewport, typesetter, resumeRetryTick) {
        if (bookShelf == null || viewport == IntSize.Zero) return@LaunchedEffect
        val pagination = activity.pagination
        val metrics = pagination.measure(typesetter, viewport.width, viewport.height) ?: return@LaunchedEffect
        block = metrics
        val state = viewModel.uiState.value
        val oldLines = previousLineCount
        previousLineCount = null
        if (pagerStarted && oldLines != null) {
            navigation.setPosition(state.chapterIndex, pagination.convertPageIndex(state.pageIndex, oldLines, metrics.lineCount))
            return@LaunchedEffect
        }

        val located = activity.locatePage(state)
        val current = viewModel.uiState.value
        if (current.chapterIndex != state.chapterIndex || current.pageIndex != state.pageIndex) return@LaunchedEffect
        val page = when {
            located is AnchorLocateResult.Found -> located.page
            pagerStarted -> state.pageIndex
            else -> {
                resumeFailure = located
                return@LaunchedEffect
            }
        }
        resumeFailure = null
        pagerStarted = true
        navigation.converge(state.chapterIndex, page)
    }

    resumeFailure?.takeIf { panel == ReaderPanel.NONE }?.let { failure ->
        val unavailable = failure == AnchorLocateResult.Unavailable
        ReaderResumeDialog(
            unavailable = unavailable,
            isLocalBook = bookShelf?.tag == BookShelfEntity.LOCAL_TAG,
            onPanel = ::openPanel,
            onConfirm = {
                if (unavailable) {
                    resumeFailure = null
                    resumeRetryTick++
                } else {
                    gotoPage(readerState.chapterIndex, DBCode.BookContentView.DUR_PAGE_INDEX_BEGIN)
                }
            },
            onCancel = activity::finish,
        )
    }
    // 返回键处置链（对齐原 onBackPressedDispatcher 回调）：
    // 章节目录抽屉（自绘覆盖层）→ 关菜单 → 未加入书架弹确认 → 退出。
    // 其余面板（ModalBottomSheet）与弹窗自带返回处理，优先于本回调消费。
    BackHandler {
        when {
            panel == ReaderPanel.CHAPTER -> panel = ReaderPanel.NONE
            menuVisible -> menuVisible = false
            addShelfDialogVisible -> addShelfDialogVisible = false
            readerState.shelf != null && !readerState.inShelf -> addShelfDialogVisible = true
            else -> activity.finish()
        }
    }

    // ---------------- 下载入口（打开「下载中心」直达该书选章二级页） ----------------
    // 下载任务须挂在书架行上才能被 DownloadService 拉取，且二级页按 note_url 读章目录，
    // 故先确保该书在架（原「确认下载时加架」语义提前到入口），成功后再带参打开。
    // 回调只在会话确认这次写入属于当前书时到来（写库期间换书则不回调），不会为另一本书开二级页。
    val openDownloadCenter = {
        menuVisible = false
        viewModel.dispatch(BookReadIntent.OpenDownloads)
    }

    // ---------------- 布局 ----------------
    val chapters = bookShelf?.chapterList ?: emptyList()

    Box(modifier = Modifier.fillMaxSize()) {
        if (turnModeOf(turnModeIndex) == ReaderTurnMode.PAGED) {
            ReaderPager(
                controller = controller,
                textColor = textColor,
                bgColor = bgColor,
                textSizeSp = textSizeSp,
                lineHeight = lineHeight,
                canClickTurn = settings.canClickTurn,
                onCenterTap = { menuVisible = !menuVisible },
                onBodySizeChanged = onMeasured,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            ReaderScroll(
                controller = scrollController,
                textColor = textColor,
                bgColor = bgColor,
                textSizeSp = textSizeSp,
                lineHeight = lineHeight,
                blockHeightPx = block?.heightPx ?: 0,
                canClickTurn = settings.canClickTurn,
                onCenterTap = { menuVisible = !menuVisible },
                onViewportSizeChanged = onMeasured,
                modifier = Modifier.fillMaxSize()
            )
        }

        // 菜单背景（对齐原 v_menu_bg：菜单可见时点击空白关闭）
        if (menuVisible) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clickable { menuVisible = false }
            )
        }

        // 顶栏（上滑入/出动画对齐原 anim_readbook_top_in/out）
        AnimatedVisibility(
            visible = menuVisible,
            enter = slideInVertically { -it },
            exit = slideOutVertically { -it },
            modifier = Modifier.align(Alignment.TopCenter)
        ) {
            ReaderTopBar(
                title = chapterTitle,
                subtitle = bookShelf?.bookInfo?.name ?: "",
                isLocalBook = bookShelf?.tag == BookShelfEntity.LOCAL_TAG,
                onBack = {
                    // 返回箭头 = 退出阅读器（未加入书架先弹确认），不能走 onBackPressedDispatcher：
                    // 处置链首位是"菜单可见→关菜单"，会把退出语义降级为隐藏控制界面；
                    // 硬件返回键仍走 BackHandler（菜单可见时先收菜单，符合阅读器习惯）
                    if (readerState.shelf != null && !readerState.inShelf) {
                        addShelfDialogVisible = true
                    } else {
                        activity.finish()
                    }
                },
                onDownload = openDownloadCenter,
                onRefresh = {
                    menuVisible = false
                    viewModel.dispatch(BookReadIntent.RefreshCurrentChapter)
                },
                // 换源：收菜单 + 开候选面板，与其他面板共用同一个 panel 状态源
                onSwitchSource = {
                    menuVisible = false
                    openPanel(ReaderPanel.SOURCE_SWITCH)
                },
                onComment = {
                    menuVisible = false
                    scope.launch { activity.navToComment() }
                }
            )
        }

        // 底栏（下滑入/出动画对齐原 anim_readbook_bottom_in/out）
        AnimatedVisibility(
            visible = menuVisible,
            enter = slideInVertically { it },
            exit = slideOutVertically { it },
            modifier = Modifier.align(Alignment.BottomCenter)
        ) {
            ReaderBottomBar(
                chapterAll = chapterAll,
                sliderValue = readerState.sliderValue,
                activePanel = panel,
                onChapterSelected = { index ->
                    val state = viewModel.uiState.value
                    if (index in 0 until state.chapterCount && index != state.chapterIndex) {
                        gotoPage(index, DBCode.BookContentView.DUR_PAGE_INDEX_BEGIN)
                    }
                },
                onPrevChapter = {
                    // 读实时状态：组合快照在同帧连点时还没重组，用它算章号会只步进一次
                    val state = viewModel.uiState.value
                    if (state.shelf != null) {
                        gotoPage(state.chapterIndex - 1, DBCode.BookContentView.DUR_PAGE_INDEX_BEGIN)
                    }
                },
                onNextChapter = {
                    // 同 onPrevChapter：章号必须取会话的实时值，不能用首次组合的旧快照
                    val state = viewModel.uiState.value
                    if (state.shelf != null) {
                        gotoPage(state.chapterIndex + 1, DBCode.BookContentView.DUR_PAGE_INDEX_BEGIN)
                    }
                },
                onCatalog = { panel = ReaderPanel.CHAPTER },
                onLight = { panel = ReaderPanel.LIGHT },
                onFont = { panel = ReaderPanel.FONT },
                onSetting = { panel = ReaderPanel.SETTING }
            )
        }

        // 外部打开文本的导入遮罩：共享 LoadingView（透明遮罩 + 居中卡片，语义对齐原 MoProgressHUD.showLoading）。
        // LoadingView 取当前主题的语义色（chrome 层已随外观主题深浅色），无需自绘 scrim 层
        LoadingView(
            visible = readerState.importing,
            modifier = Modifier.fillMaxSize(),
            txt = stringResource(R.string.importing_text),
        )

        // 章节目录抽屉（左侧滑入，对齐原 ChapterListView 侧滑面板）：
        // 常驻组合、由 panel 状态驱动进出场动画；自绘覆盖层无内置返回处置，
        // 返回键由上方 BackHandler 收口
        ChapterListDrawer(
            visible = panel == ReaderPanel.CHAPTER,
            bookName = bookShelf?.bookInfo?.name ?: "",
            chapters = chapters,
            durChapter = readerState.chapterIndex,
            onChapterClick = { index ->
                panel = ReaderPanel.NONE
                gotoPage(index, DBCode.BookContentView.DUR_PAGE_INDEX_BEGIN)
            },
            onDismiss = { panel = ReaderPanel.NONE }
        )
    }

    // ---------------- 面板与弹窗 ----------------
    when (panel) {
        // CHAPTER 由布局内的 ChapterListDrawer 承载（自绘覆盖层，非 ModalBottomSheet）
        ReaderPanel.CHAPTER -> Unit
        ReaderPanel.LIGHT -> LightPanel(activity = activity, onDismiss = { panel = ReaderPanel.NONE })
        ReaderPanel.FONT -> FontPanel(
            onDismiss = { panel = ReaderPanel.NONE }
        )
        ReaderPanel.SETTING -> MoreSettingPanel(
            onDismiss = { panel = ReaderPanel.NONE },
            onTurnModeChanged = { index ->
                if (index != turnModeIndex) {
                    previousLineCount = block?.lineCount
                    navigation.setMode(turnModeOf(index))
                }
            }
        )
        ReaderPanel.SOURCE_SWITCH -> SwitchBookSource(viewModel, readerState) { panel = ReaderPanel.NONE }
        ReaderPanel.NONE -> Unit
    }

    // 加入书架确认（对齐原 CheckAddShelfPop）
    if (addShelfDialogVisible) {
        AddShelfDialog(
            bookName = bookShelf?.bookInfo?.name ?: stringResource(R.string.unknown_book),
            onExit = {
                addShelfDialogVisible = false
                activity.finish()
            },
            onAddShelf = {
                viewModel.dispatch(BookReadIntent.AddToShelf)
                addShelfDialogVisible = false
            },
            onDismiss = { addShelfDialogVisible = false }
        )
    }
}
