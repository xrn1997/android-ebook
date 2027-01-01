package com.ebook.book.reader

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.ebook.db.event.DBCode
import kotlinx.coroutines.CoroutineScope
import kotlin.math.abs

/**
 * 连续滚动列表里的一项：一章的标题，或某章的某个正文块。
 *
 * 章与章在列表里**首尾相接**（本章末块的下一项就是下一章标题），故「跨章」不是一种特殊状态，
 * 只是滚动经过了一个标题项。标题项是它那一章的入口，进度口径上等价于该章第 0 块
 * （见 [ReaderScrollController.anchorBlock]）。
 */
sealed interface ScrollItem {
    val chapterIndex: Int

    /** 章标题项：一章只有一项，随内容滚走 */
    data class Title(override val chapterIndex: Int) : ScrollItem

    /** 正文块项：高恰为一屏（排版实测值），块与块精确无缝拼接 */
    data class Block(override val chapterIndex: Int, val blockIndex: Int) : ScrollItem
}

/**
 * 一次「滚到这里」的要求。
 *
 * [token] 每次要求都自增：同一个落点可能要求两次（跳章时先落章首占位、块数落定后再落到
 * 真正的末块）。上方章段可能还会展开，[item] 到执行滚动时才换算为序号。
 * [animate] 区分两种来路——点击/按键滚一屏是动画滚动，跳章与冷启动恢复是瞬移。
 */
data class ScrollJump(val item: ScrollItem, val animate: Boolean, val token: Int)

/**
 * 滚屏到整本书边界的语义结论：书首再往前 / 书末再往后。
 *
 * 控制器只报「撞到了哪一端」，句子与出口（Toast 等）归页面：控制器不认识资源，
 * 文案才能在页面组合期按当前语言解析（ADR-0061）。
 */
enum class ScrollEdge {
    /** 书末再往后滚：没有下一页 */
    NoNextPage,

    /** 书首再往前滚：没有上一页 */
    NoPrevPage,
}

/**
 * 一章在连续列表里占的段：1 个标题项 + [blockCount] 个块项。
 *
 * `blockCount == 0` 表示这一章的排版还没落定（正文未取回或尚未分块），此时段内只占
 * **1 个占位块**——列表不会因此断开，用户滚过去看到的是加载态/错误态而不是「没有下一章」。
 */
private data class ChapterSection(val chapterIndex: Int, val blockCount: Int, val target: Int = blockCount) {
    /** 段内 item 数：标题恒在，块数未落定时按 1 个占位块算 */
    val itemCount: Int get() = 1 + blockCount.coerceAtLeast(1)
}

/**
 * 上下滚屏模式的控制器：**整本书的一条连续 item 列表** + 滚动落点 + 进度回报。
 *
 * 与 [ReaderPagerController] 是并列的两个前端，共用 [ReaderPageStore]（加载去重与三态）
 * 与 `loadPage`（分块链），差别只在几何：那边是三页窗口 + 横向拖拽，这边是跨章连续滚动。
 * 两边都上报同一个 `onProgress(chapterIndex, pageIndex)`，因此进度落库口径完全一致
 * （`dur_chapter_page` = 章内第几屏），换翻页方式不必改 schema。
 *
 * ## 列表模型
 *
 * 列表按**章段**（[ChapterSection]）拼成，段内是「标题项 + 块项」，扁平序号与
 * `(章, 块)` 双向映射（[itemAt] / [flatIndexOf]）。章段是**惰性物化**的：进入某章即物化
 * 它的相邻两章（[materializeNeighbors]），于是用户滚到章界时下一章早已在列表里、
 * 排版也早已落定，跨章不需要任何「切章」动作。保留各章块数，正文按章距裁剪（[prune]）。
 *
 * ## 锚点存语义值，不存扁平序号
 *
 * 某章的块数要等它的正文取回并排版完才知道，所以「锚点上方插入 item」是常态
 * （相邻章由 1 个占位块展开成 N 块）。扁平序号会随之整体平移，故 [anchorItem] 存的是
 * `(章, 块)` 而不是序号——否则一次上方展开就会让进度整体偏移。
 *
 * 列表按全局唯一的 [itemKey] 保持可见项。LazyColumn 只在锚点附近约 100 项内
 * 查找 key，上方长章超出窗口时由 [resizeAboveAnchor] 分帧调整。
 *
 * ## 加载键一律是具体块号，不用哨兵
 *
 * 与翻页前端不同：翻页的「当前页」是一把键，哨兵键与真实页键在它那里是同一件事；
 * 而滚屏按真实块号渲染，哨兵键（-1/-2）永远不会被读到——那样首屏会停在加载态等到
 * 天荒地老。故块数未知时先探第 0 块（加载器按具体页号处理，同样回出整章的 `pageAll`），
 * 块数落定后再把哨兵落点解析成具体块号并补发它的加载。
 *
 * @param onScrollEdge 滚到整本书边界的结论出口（[ScrollEdge]）：控制器不拼句子，
 *   文案由页面在组合期解析后自行展示（ADR-0061）。
 */
class ReaderScrollController internal constructor(
    scope: CoroutineScope,
    private val chapterSize: () -> Int,
    private val chapterTitle: (Int) -> String,
    loadPage: suspend (chapterIndex: Int, pageIndex: Int) -> ReaderPageUi.Loaded?,
    private val onProgress: (chapterIndex: Int, pageIndex: Int) -> Unit,
    private val onScrollEdge: (ScrollEdge) -> Unit,
) : ReaderTurnController {

    /** 已物化的章段，按章索引升序且连续（只在 [materialize] 里插入） */
    private val sections = mutableStateListOf<ChapterSection>()

    /**
     * 导航目标（语义值，理由见类 KDoc）。按键时先移动，动画期间可能还没显示。
     *
     * 容器把它换算成扁平序号去滚动；进度上报与预取都以它给出的 `(章, 块)` 为基准。
     */
    var anchorItem: ScrollItem by mutableStateOf(ScrollItem.Block(0, 0))
        private set

    private var visibleItem: ScrollItem? by mutableStateOf(null)
    private var titleFullyVisible = false

    /** 当前章索引 */
    val anchorChapter: Int get() = anchorItem.chapterIndex

    /** 当前读到的块号；标题项算该章第 0 块（它就是一章的入口） */
    val anchorBlock: Int get() = (anchorItem as? ScrollItem.Block)?.blockIndex ?: 0

    /** 要求容器滚到的位置；null = 还没有落点（排版未落定且尚未跳转过） */
    var jump: ScrollJump? by mutableStateOf(null)
        private set

    private var jumpToken = 0

    /** 尚未解析的落点（可能是哨兵），所属章的块数落定后解析进 [anchorItem] */
    private var pendingTarget: Int = DBCode.BookContentView.DUR_PAGE_INDEX_BEGIN
    private var pendingChapter: Int = -1

    /**
     * 本次 [setInitData] 是预热（`reportProgress = false`）：落点解析完成时也不许补报。
     *
     * 预热侧此刻没有渲染，按它自己的块数解析完再报回来，会把当前模式刚写的进度盖掉
     * （见 [ReaderNavigation.converge]）。用户真正滚动/翻页时清掉这位，后续加载照常上报。
     */
    private var suppressResolvedProgress = false

    // 仓库必须声明在状态属性之后：它的 onLoaded 直接读写这些状态，
    // 反过来（先声明 store）会形成属性初始化顺序上的循环依赖
    private val store: ReaderPageStore = ReaderPageStore(scope, loadPage).apply {
        onLoaded = onLoaded@{ key, loaded ->
            val index = sections.indexOfFirst { it.chapterIndex == key.chapterIndex }
            if (index < 0) return@onLoaded
            val old = sections[index]
            if (old.target == loaded.pageAll) return@onLoaded
            if (key.chapterIndex < anchorChapter && abs(loaded.pageAll - old.blockCount) > RESIZE_STEP) {
                sections[index] = old.copy(target = loaded.pageAll)
                return@onLoaded
            }
            sections[index] = ChapterSection(key.chapterIndex, loaded.pageAll)
            if (key.chapterIndex != pendingChapter) return@onLoaded
            // 落点是哨兵（END）或越界页号时，此刻才知道它具体是第几块。落定前只能暂记章首，
            // 故「变了」必须补报一次进度：不然跳章到章末会把 dur_chapter_page 存成 0，
            // 冷启动重进又回到章首（块数对而落点错）。预热侧除外——它没有显示，
            // 补报只会把当前模式的进度盖回旧页。
            val resolved = resolveTarget(pendingTarget, loaded.pageAll)
            pendingChapter = -1
            val item = itemForBlock(key.chapterIndex, resolved)
            moveTo(item, reportProgress = !suppressResolvedProgress && !isSameScreen(item))
            suppressResolvedProgress = false
            requestJump(item, animate = false)
            // 探测块（0）通常就是要落的那块，此时这条 ensureLoad 被 Loaded 短路挡下；
            // 落点在章末时它会真正补发末块的加载
            store.ensureLoad(ReaderPageKey(key.chapterIndex, resolved))
        }
    }

    internal val resizing: Boolean get() = sections.any { it.target != it.blockCount }

    internal fun resizeAboveAnchor() {
        val index = sections.indexOfFirst { it.target != it.blockCount }
        if (index < 0) return
        val section = sections[index]
        val delta = (section.target - section.blockCount).coerceIn(-RESIZE_STEP, RESIZE_STEP)
        sections[index] = section.copy(blockCount = section.blockCount + delta)
    }

    /** 列表 item 总数（容器 `items(count = ...)` 用它） */
    val itemCount: Int get() = sections.sumOf { it.itemCount }

    /** 已物化的章索引，升序（章段只增不减，故这是「往回滚不必重新排版」的范围） */
    val materializedChapters: List<Int> get() = sections.map { it.chapterIndex }

    /**
     * 扁平序号 → 列表项；越界返回 null。
     *
     * 每次线性扫章段：段数是「本次会话读过的章数」，扫一遍是几十个整数加法，
     * 换成缓存前缀和就要在每处改动章段后同步失效，不划算。
     */
    fun itemAt(flatIndex: Int): ScrollItem? {
        if (flatIndex < 0) return null
        var rest = flatIndex
        for (section in sections) {
            if (rest < section.itemCount) {
                return if (rest == 0) {
                    ScrollItem.Title(section.chapterIndex)
                } else {
                    ScrollItem.Block(section.chapterIndex, rest - 1)
                }
            }
            rest -= section.itemCount
        }
        return null
    }

    /** 列表项 → 扁平序号；该章未物化（或块号超出已落定的块数）返回 -1 */
    fun flatIndexOf(item: ScrollItem): Int {
        var start = 0
        for (section in sections) {
            if (section.chapterIndex == item.chapterIndex) {
                return when (item) {
                    is ScrollItem.Title -> start
                    is ScrollItem.Block ->
                        if (item.blockIndex < section.blockCount.coerceAtLeast(1)) {
                            start + 1 + item.blockIndex
                        } else {
                            -1
                        }
                }
            }
            start += section.itemCount
        }
        return -1
    }

    /**
     * item 的稳定 key（LazyColumn 的按 key 锚定全靠它，见类 KDoc）。
     *
     * 只由 `(章, 块)` 构成、不含扁平序号：序号会随上方插入平移，拿它当 key 就等于
     * 每次展开都换一遍身份，锚定直接失效。
     */
    fun itemKey(flatIndex: Int): Any = when (val item = itemAt(flatIndex)) {
        is ScrollItem.Title -> "t${item.chapterIndex}"
        is ScrollItem.Block -> "b${item.chapterIndex}-${item.blockIndex}"
        null -> "o$flatIndex"
    }

    /** 某章的块总数；0 = 该章未物化或排版未落定 */
    fun blockCountOf(chapterIndex: Int): Int =
        sections.firstOrNull { it.chapterIndex == chapterIndex }?.blockCount ?: 0

    /** 取某块的渲染状态 */
    fun uiOf(chapterIndex: Int, blockIndex: Int): ReaderPageUi =
        store.uiOf(ReaderPageKey(chapterIndex, blockIndex))

    // 预取与跳转都不能证明已显示。标题和首块同屏，装页完成后再交给会话。
    override fun displayedPage(): ReaderPageUi.Loaded? = visibleItem?.let {
        uiOf(it.chapterIndex, it.blockOrZero()) as? ReaderPageUi.Loaded
    }

    /** 章标题（标题项文案） */
    fun titleOf(chapterIndex: Int): String = chapterTitle(chapterIndex)

    /**
     * 初始化/跳转：取消在途加载，列表收敛到指定章（相邻章随即物化），落点由哨兵解析。
     * 与 [ReaderPagerController.setInitData] 同一语义，故两边可共用调用点。
     *
     * 块数尚未落定时先报**目标页码**（BEGIN 报 0、END 暂报哨兵），不把「解析不出来」的 0
     * 当落点写出去；块数落定后由 `onLoaded` 补报真实块号。本方法会清空章段，故进入时块数总是未知。
     *
     * @param reportProgress false 只收敛落点、不回报进度——给没显示的那一侧预热用
     *   （见 [ReaderNavigation.converge]）。异步落定后的补报也被压住：预热侧没有显示，
     *   按它自己的块数补报只会把当前模式刚写的进度盖回旧页。
     */
    fun setInitData(chapterIndex: Int, pageIndex: Int, reportProgress: Boolean = true) {
        visibleItem = null
        store.clear()
        sections.clear()
        // 同步命中时也要按新锚点判断上方章节，不能把目标章分帧展开。
        anchorItem = ScrollItem.Title(chapterIndex)
        pendingChapter = chapterIndex
        pendingTarget = pageIndex
        suppressResolvedProgress = !reportProgress
        materialize(chapterIndex)
        // 相邻章一并物化：跨章滚动才不必在章界等排版（这也是原设计里「预热」该起的作用）
        materializeNeighbors(chapterIndex)
        val item = itemForBlock(chapterIndex, resolveTarget(pageIndex, blockCountOf(chapterIndex)))
        // 块数未知时 item 只能是章首；进度先报目标页码，不能把「解析不出来」的 0 当落点写出去
        // （BEGIN 的解析值就是 0，可以直接报）。落定后 onLoaded 再补报真实块号。
        moveTo(item, reportProgress = false)
        if (reportProgress) {
            onProgress(
                chapterIndex,
                if (pageIndex == DBCode.BookContentView.DUR_PAGE_INDEX_BEGIN) 0 else pageIndex,
            )
        }
        requestJump(item, animate = false)
    }

    override fun setPosition(chapterIndex: Int, pageIndex: Int, reportProgress: Boolean) =
        setInitData(chapterIndex, pageIndex, reportProgress)

    override fun chapterRefreshed(chapterIndex: Int) {
        if (anchorChapter == chapterIndex) {
            setInitData(chapterIndex, anchorBlock)
            return
        }
        if (sections.none { it.chapterIndex == chapterIndex }) return
        // 保留原块数到新排版就绪，避免先收起再展开整章。
        store.invalidateChapter(chapterIndex)
        if (abs(chapterIndex - anchorChapter) <= RETAIN_CHAPTERS) ensureLoaded(chapterIndex, 0)
    }

    // 导航面把「下一屏/上一屏」统一成同一对语义；音量键在滚屏模式下也走这里
    override fun turnNext() = scrollOneScreen(forward = true)

    override fun turnPrev() = scrollOneScreen(forward = false)

    /**
     * 容器核对可见项的 key 后上报序号，由持有章段的控制器换算。
     *
     * 锚点上方插入 item 会让容器报来一个**平移后的序号**，但它指的仍是同一屏，
     * 故「同一屏」判据是 `(章, 块)` 而不是序号——否则每次相邻章展开都会多写一次进度。
     */
    fun onScrolledToItem(flatIndex: Int, previousFullyVisible: Boolean = false) {
        val item = itemAt(flatIndex) ?: return
        visibleItem = item
        titleFullyVisible = previousFullyVisible && item is ScrollItem.Block && item.blockIndex == 0
        // 用户/容器真的动了位置：此前那次预热落点已不再需要保密，后续加载照常上报
        suppressResolvedProgress = false
        moveTo(item, reportProgress = !isSameScreen(item))
    }

    /**
     * 块进入组合时自行请求加载（由 [ReaderScroll] 的块 item 调）。
     *
     * 为什么不能只靠 [prefetch]：fling 时 `firstVisibleItemIndex` 会**跳过中间块号**，
     * 那些块被 LazyColumn 组合上屏却从没人替它们发过请求，于是一路都是加载态。让「画出来的块
     * 自己请求」才是兜底（与 Paging/Coil 的形态一致），预取随之退化成纯平滑优化。
     *
     * 重复调用是空操作：已 Loaded 的块被 [ReaderPageStore.ensureLoad] 的短路挡下，
     * 在途的块被它的 job 登记挡下，故 item 反复进出组合不会重复抓。
     */
    fun ensureLoaded(chapterIndex: Int, blockIndex: Int) {
        if (blockIndex !in 0 until blockCountOf(chapterIndex).coerceAtLeast(1)) return
        store.ensureLoad(ReaderPageKey(chapterIndex, blockIndex))
    }

    /** 加载失败重试（块数未落定时重试的就是该章的探测块） */
    fun reload(chapterIndex: Int, blockIndex: Int) =
        store.reload(ReaderPageKey(chapterIndex, blockIndex))

    /**
     * 滚一屏（点击左右三分区 / 音量键）。
     *
     * 列表是跨章连续的，所以「下一屏」就是下一项——它可能是下一章的标题项，
     * 于是不需要任何章界特例：标题矮于一屏，滚过去正好露出标题加下一章首块。
     * 只有走到列表尽头且确实没有相邻章（整本书的首末）才上报边界结论（[ScrollEdge]），
     * 判据与 [ReaderPagerController] 的 prevKey/nextKey 为 null 同源。
     */
    fun scrollOneScreen(forward: Boolean) {
        val current = flatIndexOf(anchorItem)
        if (current < 0) return
        // 主动滚动是真实阅读推进，预热期间的「不报进度」到此结束
        suppressResolvedProgress = false
        // 单块末章的标题已经完整露出，回翻时再跳到标题不会移动画面。
        val nextIndex = when {
            forward -> current + 1
            titleFullyVisible && anchorItem == visibleItem -> current - 2
            else -> current - 1
        }
        val next = itemAt(nextIndex)
        if (next != null) {
            // 标题项 ↔ 该章第 0 块是同一屏，来回滚一屏不该各写一次进度
            moveTo(next, reportProgress = !isSameScreen(next))
            requestJump(next, animate = true)
            return
        }
        val edge = if (forward) anchorChapter + 1 else anchorChapter - 1
        if (edge !in 0 until chapterSize()) {
            onScrollEdge(if (forward) ScrollEdge.NoNextPage else ScrollEdge.NoPrevPage)
            return
        }
        // 走到列表尽头但还有相邻章：说明它尚未物化（探测失败，或刚被 clear 掉）。
        // 先物化，落点按哨兵记着，等它的块数落定再由 onLoaded 解析并补一次滚动
        materialize(edge)
        pendingChapter = edge
        pendingTarget =
            if (forward) DBCode.BookContentView.DUR_PAGE_INDEX_BEGIN else DBCode.BookContentView.DUR_PAGE_INDEX_END
        val item = itemForBlock(edge, resolveTarget(pendingTarget, blockCountOf(edge)))
        moveTo(item, reportProgress = !isSameScreen(item))
        requestJump(item, animate = true)
    }

    /**
     * 移动锚点：写进度、按需物化相邻章与裁剪正文、预取邻域块。
     *
     * @param reportProgress 标题项 ↔ 该章第 0 块之间来回不算阅读推进，传 false 只更新锚点
     */
    private fun moveTo(item: ScrollItem, reportProgress: Boolean) {
        val chapterChanged = item.chapterIndex != anchorChapter
        // 离开待定位章后，迟到的排版只能修正列表长度，不能再发起跳转。
        if (item.chapterIndex != pendingChapter) pendingChapter = -1
        anchorItem = item
        if (reportProgress) onProgress(item.chapterIndex, item.blockOrZero())
        if (chapterChanged) {
            materializeNeighbors(item.chapterIndex)
            prune(item.chapterIndex)
        }
        prefetch(item.chapterIndex, item.blockOrZero())
    }

    /** 目标项与当前锚点是否同一屏（标题项与第 0 块同口径） */
    private fun isSameScreen(item: ScrollItem): Boolean =
        item.chapterIndex == anchorChapter && item.blockOrZero() == anchorBlock

    /** 物化一章：插入章段（保持升序）并探它的第 0 块，探测结果回出的 pageAll 即该章块数 */
    private fun materialize(chapterIndex: Int) {
        if (chapterIndex !in 0 until chapterSize()) return
        if (sections.any { it.chapterIndex == chapterIndex }) return
        val at = sections.indexOfFirst { it.chapterIndex > chapterIndex }
        sections.add(if (at < 0) sections.size else at, ChapterSection(chapterIndex, 0))
        store.ensureLoad(ReaderPageKey(chapterIndex, 0))
    }

    private fun materializeNeighbors(chapterIndex: Int) {
        materialize(chapterIndex - 1)
        materialize(chapterIndex + 1)
    }

    /**
     * 预取锚点邻域的块：块内容是原文子串，同章内命中 ChapterLayoutCache 后很便宜。
     * 这一圈只是**平滑优化**，不是唯一的请求来源（兜底见 [ensureLoaded]）。
     */
    private fun prefetch(chapterIndex: Int, blockIndex: Int) {
        val count = blockCountOf(chapterIndex)
        if (count == 0) return
        (blockIndex - PREFETCH..blockIndex + PREFETCH).forEach { i ->
            if (i in 0 until count) store.ensureLoad(ReaderPageKey(chapterIndex, i))
        }
    }

    /**
     * 按**章距**裁剪正文保留集：只留锚点章 ±[RETAIN_CHAPTERS] 的块。
     *
     * 半径的单位必须是章而不是块：章段跨章连续后已加载正文会一路累积，不裁就没有内存上界；
     * 而按块半径裁（曾试过 ±2 块）会把同章刚读过的块丢掉，回滚时重走加载并在 UI 上闪一下
     * 转圈（实测 0→6→0 往返，7 块里 4 块被请求两次）。按章距裁两全：同章内怎么滚都不丢，
     * 跨出几章之外才释放，往回滚的重新加载由 [ensureLoaded] 兜。
     *
     * 章段本身不裁（纯元数据），故列表始终连续、往回滚不必重新排版。
     */
    private fun prune(anchorChapter: Int) {
        val keep = mutableSetOf<ReaderPageKey>()
        sections.forEach { section ->
            if (abs(section.chapterIndex - anchorChapter) > RETAIN_CHAPTERS) return@forEach
            (0 until section.blockCount.coerceAtLeast(1)).forEach {
                keep += ReaderPageKey(section.chapterIndex, it)
            }
        }
        store.retain(keep)
    }

    private fun requestJump(item: ScrollItem, animate: Boolean) {
        jumpToken += 1
        jump = ScrollJump(item, animate, jumpToken)
    }

    /** 块号 → 列表项：第 0 块用标题项（跳章落在章首时该露出章名），其余用块项 */
    private fun itemForBlock(chapterIndex: Int, blockIndex: Int): ScrollItem =
        if (blockIndex <= 0) ScrollItem.Title(chapterIndex) else ScrollItem.Block(chapterIndex, blockIndex)

    /** 哨兵/越界解析：BEGIN → 首块，END → 末块，块数未知时一律先落 0，其余钳到章内 */
    private fun resolveTarget(pageIndex: Int, blockCount: Int): Int = when {
        pageIndex == DBCode.BookContentView.DUR_PAGE_INDEX_BEGIN -> 0
        pageIndex == DBCode.BookContentView.DUR_PAGE_INDEX_END -> (blockCount - 1).coerceAtLeast(0)
        blockCount == 0 -> 0
        else -> pageIndex.coerceIn(0, blockCount - 1)
    }

    private companion object {
        const val RESIZE_STEP = 80

        /** 预取的邻域半径（块） */
        const val PREFETCH = 2

        /** 正文保留半径（章）：锚点章 ±2，共 5 章的正文留在内存里 */
        const val RETAIN_CHAPTERS = 2
    }
}

private fun ScrollItem.blockOrZero(): Int = (this as? ScrollItem.Block)?.blockIndex ?: 0
