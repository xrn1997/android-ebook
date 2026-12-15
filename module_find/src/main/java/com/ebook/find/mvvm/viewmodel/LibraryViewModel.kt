package com.ebook.find.mvvm.viewmodel

import androidx.lifecycle.viewModelScope
import com.ebook.api.entity.BookSourceRule
import com.ebook.api.entity.SourceDefinition
import com.ebook.common.analyze.source.SourceAdmin
import com.ebook.common.analyze.source.SourceCatalog
import com.ebook.db.entity.LibraryKindBookListEntity
import com.ebook.find.entity.BookType
import com.ebook.find.repository.BookSourceRepository
import com.ebook.find.repository.LibraryLoadPolicy
import com.ebook.source.analyze.BookSourceNotFoundException
import com.xrn1997.common.mvi.MviViewModel
import com.xrn1997.common.mvi.NoEffect
import com.xrn1997.common.mvi.UiIntent
import com.xrn1997.common.mvi.UiState
import com.xrn1997.common.mvi.refresh.RefreshController
import com.xrn1997.common.mvi.refresh.RefreshSnapshot
import com.xrn1997.common.util.Logger
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * 书城「能不能出数据」的状态档，页面据此决定画什么、说哪句话。
 *
 * 前两档立在这里只为把两件**动作完全不同**的事分开（ADR-0016 决策 5 要求「书源已失效」要提示用户）：
 * - [NoSource]：一条启用源都没有 → 去书源管理**启用或导入**；
 * - [BrokenSource]：有源，但当前这个源解析不出来了（行被删 / `rule_json` 读不出）→
 *   在顶部**换一个源**，或到书源管理**重导**那条源。
 *
 * 把后者误报成前者最坏：用户被指去「启用书源」，可他启用的正是那条坏源，怎么点都没用。
 * 判据分别来自两条不同的事实（[SourceCatalog.observeDefaultSource] 与一次加载抛出的
 * [BookSourceNotFoundException]），合成一处由 [librarySourceStateOf] 负责，页面只读不猜。
 *
 * [Unknown] 是另一类东西：它**不是一种处境，而是「还没有结论」**——只作 [LibraryViewModel.sourceState]
 * 的首帧初值使用（见该属性的 KDoc），[librarySourceStateOf] 永不产出它。
 */
enum class LibrarySourceState {
    /** 有可用源，页面按正常书库渲染 */
    Ready,

    /** 没有任何启用中的源 */
    NoSource,

    /** 有源，但当前源取不到解析器 */
    BrokenSource,

    /**
     * 首帧「还不知道」：默认源由 Room 现算，页面组合的那一刻订阅还没回来。
     *
     * 它的唯一身份就是**首帧占位**，与「没有源」（[NoSource]）是两件事：
     * 有源用户的冷启动若拿 [NoSource] 兜底，就会先闪一帧「还没有可用书源」的引导语与导入按钮，
     * 而 Room 下一秒回来说的其实是「有源」。页面因此对 Unknown **整片留空**——既不画引导语、
     * 也不画切换器（那一刻没有源名可写，画半截切换器同样是在猜）。
     */
    Unknown,
}

/**
 * 两路事实 → 一档状态。**无源优先**：没有源时根本不会发请求，也就无所谓「这个源坏没坏」。
 *
 * 本函数**不产生 [LibrarySourceState.Unknown]**：它吃的是两路已经到手的结论，而 Unknown 表达的是
 * 「结论还没到」（见该档 KDoc）——把它当成第三个出口会让「等待中」与「确认为无源」在同一个函数里
 * 混成一件事。首帧初值由 [LibraryViewModel.sourceState] 直接给定，不流经这里。
 *
 * 独立成纯函数是为了让「两句话不混同」这件事在单测里直接可断，而不必去收集一条 StateFlow。
 */
internal fun librarySourceStateOf(currentSource: SourceDefinition?, sourceUnusable: Boolean): LibrarySourceState = when {
    currentSource == null -> LibrarySourceState.NoSource
    sourceUnusable -> LibrarySourceState.BrokenSource
    else -> LibrarySourceState.Ready
}

/**
 * 书城主 Tab VM（ADR-0016 P3-c：书城顶部书源切换器 + 书库缓存按源分区）。
 *
 * **整页现在是「响应书源」的，不再有一次性快照**：分类入口（[bookTypeList]）与书库数据
 * （[list]）都由 [currentSource] 驱动，用户在顶部切换器换一个源，两件事自动跟着换。
 * 旧写法是 `val bookTypeList = repository.getBookTypeList()` 在构造时同步读一次全局默认源——
 * 那种写法在单书源下没事，多书源下会留下两类毛病：① 切源之后分类胶囊还是上一个源的
 * （点进去拿 A 源的分类 url 让 B 源解析，得到的是不相干的书目）；② 「当前源是谁」被固化在
 * 构造期那一次读取上，用户之后在书源管理页改的东西（换默认源、禁用）不会回流到这一页。
 *
 * 三条流的分工照 [SourceCatalog] 接口的口径来：**切换器候选吃条目、当前源吃定义**——[sources]
 * 把订阅到的 [com.ebook.common.analyze.source.BookSourceItem] 当场塌成 `rule`，只挡禁用项
 * （2e 起脚本行**进**候选，脚本书源已是合法默认源，理由见 [sources]），
 * 「当前源是谁」以 [currentSource] 为唯一事实源，
 * 本 VM 不自行判空回落（回落规则住在 `SourceCatalog.observeDefaultSource`，两处各算一份就会口径分裂）。
 *
 * 页面「该说什么」由 [sourceState] 一次给全，各档各说各的话（见 [LibrarySourceState]）：
 * 无源（[currentSource] 为 null）不发任何请求、不白屏、不无限转圈；
 * 而「有源但那个源坏了」既不是引导态也不该被说成「没源」——那是 [LibrarySourceState.BrokenSource]，
 * 用户的动作是换一个源或重导那条源。两档**不得**互相误报，判据也因此分成两路事实再合成一处。
 * 首帧则落在 [LibrarySourceState.Unknown]：那一刻两路事实都还没到手（见该档 KDoc）。
 *
 * 继承 [MviViewModel]：书库与切换器全部投影在 [LibraryState]，下拉刷新由 [RefreshController] 管理。
 */
data class LibraryState(
    val list: List<LibraryKindBookListEntity> = emptyList(),
    val bookTypeList: List<BookType> = emptyList(),
    val sources: List<BookSourceRule> = emptyList(),
    val currentSource: SourceDefinition? = null,
    val sourceState: LibrarySourceState = LibrarySourceState.Unknown,
    val refresh: RefreshSnapshot = RefreshSnapshot(hasMoreData = false),
) : UiState

sealed interface LibraryIntent : UiIntent {
    data class SwitchSource(val url: String) : LibraryIntent
    data object Refresh : LibraryIntent
}

@HiltViewModel
class LibraryViewModel @Inject constructor(
    private val bookSourceRepository: BookSourceRepository,
    private val sourceCatalog: SourceCatalog,
    private val sourceAdmin: SourceAdmin,
) : MviViewModel<LibraryState, LibraryIntent, NoEffect>(LibraryState()) {

    private var sourceUnusable: Boolean = false

    private var loadedSourceUrl: String? = null

    private var loadJob: Job? = null

    private var bookTypeJob: Job? = null

    private val refreshController = RefreshController(
        onRefresh = { loadLibrary(currentState.currentSource?.sourceUrl, force = true) },
        onLoadMore = null,
        onSnapshotChanged = { snap -> setState { copy(refresh = snap) } },
    )

    init {
        viewModelScope.launch {
            sourceCatalog.observeSources().collect { items ->
                val enabledRules = items.filter { it.rule.enabled }.map { it.rule }
                setState { copy(sources = enabledRules) }
            }
        }
        viewModelScope.launch {
            // 其他书源的写入也会触发 Room 重发，只有默认源定义变化才重载，以免打断强制刷新。
            sourceCatalog.observeDefaultSource().distinctUntilChanged().collect { source ->
                val isSourceSwitch = source == null || loadedSourceUrl != source.sourceUrl
                if (isSourceSwitch) {
                    sourceUnusable = false
                }
                setState {
                    copy(
                        currentSource = source,
                        sourceState = librarySourceStateOf(source, sourceUnusable),
                    )
                }
                loadBookTypes(source)
                loadLibrary(source?.sourceUrl)
            }
        }
    }

    override fun handleIntent(intent: LibraryIntent) {
        when (intent) {
            is LibraryIntent.SwitchSource -> switchSource(intent.url)
            LibraryIntent.Refresh -> refreshController.requestRefresh()
        }
    }

    private fun loadBookTypes(source: SourceDefinition?) {
        bookTypeJob?.cancel()
        if (source == null) {
            setState { copy(bookTypeList = emptyList()) }
            return
        }
        bookTypeJob = viewModelScope.launch {
            val types = try {
                bookSourceRepository.getBookTypeList(source.sourceUrl)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, "分类入口加载失败: ", e)
                emptyList()
            }
            setState { copy(bookTypeList = types) }
        }
    }

    private fun switchSource(url: String) {
        viewModelScope.launch { sourceAdmin.setDefaultSource(url) }
    }

    /**
     * 拉取 [sourceUrl] 那个源的书库数据。三个分支：
     * - **无源（null）**：不发请求（也不该发），清空上一源残留的书目并收掉刷新态，页面渲染引导态；
     * - **换源**：先清空列表再拉。留着上一源的书目会出现「新书源名 + 旧书目」的画面，
     *   而首次拉新源要走网络（数秒），这个错配比「短暂空页」更值得避免；
     * - **同源重拉**：直接在原列表上更新。
     *
     * 缓存策略归仓库（[BookSourceRepository.getLibraryData] 的 [LibraryLoadPolicy]）：
     * 进页/换源走 SWR——缓存先上屏（秒开），过期则在这同一次收集里重抓再发一次；下拉刷新（[force]）
     * 强制网络。本方法只关心「为哪个源拉、按哪种要法、结果归谁」，并**逐发射**上屏：
     * SWR 的双发射（先缓存后新数据）在这里天然就是「先显示旧屏、再换成新屏」。
     *
     * collect 内**禁止提前 return**：非局部返回会终止整个 launch 并取消流收集，SWR 的第二次
     * 发射（重抓结果）就永远到不了。
     */
    private fun loadLibrary(sourceUrl: String?, force: Boolean = false) {
        if (sourceUrl == null) {
            loadJob?.cancel()
            loadedSourceUrl = null
            // 「没源」与「源坏了」是两件事，这一刻只可能是前者：标记必须落下，否则
            // 用户把源全禁用后看到的还是上一轮那句「当前书源已失效」，指错了动作
            sourceUnusable = false
            setState {
                copy(
                    list = emptyList(),
                    sourceState = librarySourceStateOf(currentSource, false),
                )
            }
            refreshController.finishRefreshSuccess(hasMoreData = false)
            return
        }
        if (loadedSourceUrl != sourceUrl) {
            sourceUnusable = false
            setState {
                copy(
                    list = emptyList(),
                    sourceState = librarySourceStateOf(currentSource, false),
                )
            }
        }
        loadedSourceUrl = sourceUrl
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            try {
                val policy = if (force) LibraryLoadPolicy.ForceNetwork else LibraryLoadPolicy.StaleWhileRevalidate
                bookSourceRepository.getLibraryData(sourceUrl, policy).collect { value ->
                    // 能问到数据（哪怕是空）就说明这个源解得开：清掉可能残留的失效标记。
                    // SWR 双发射时这行会跑两遍，重复清零无害
                    sourceUnusable = false
                    // 空实体 = 源没有发现入口（enabledExplore=false / 未配置分类），是**成功**形态；
                    // 清空列表是它的事实，不是加载失败。保留旧屏会让「胶囊已消失、区块还在」
                    // 这种半关状态一直挂着（仓库已在缓存命中前做过同样的收口）。
                    setState {
                        copy(
                            list = value.kindBooks.orEmpty(),
                            sourceState = librarySourceStateOf(currentSource, false),
                        )
                    }
                    refreshController.finishRefreshSuccess(hasMoreData = false)
                }
            } catch (e: CancellationException) {
                // 因换源/销毁被取消：不该再动列表，也不该收刷新（下一轮自己会收）
                throw e
            } catch (e: BookSourceNotFoundException) {
                // 「有源但该源坏了」：清单变化与本次请求之间那一行的规则读不出了。
                // 页面必须说得出这句话（ADR-0016 决策 5）：置位后 `sourceState` 落进
                // LibrarySourceState.BrokenSource，引导区换成「换一个源 / 重导这条源」那句。
                // 刻意**不**清列表、也不进 NetworkError 覆盖层：这不是网络不通。
                // 自愈路径仍是清单本身：下一次 currentSource 变化会重选源并重拉。
                Logger.w(TAG, "书库加载跳过：当前源取不到解析器 $sourceUrl", e)
                sourceUnusable = true
                setState { copy(sourceState = librarySourceStateOf(currentSource, true)) }
                refreshController.finishRefreshFailure()
            } catch (e: Exception) {
                refreshController.finishRefreshFailure()
                Logger.e(TAG, "onError: ", e)
            }
        }
    }
}
