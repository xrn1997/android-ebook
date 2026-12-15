package com.ebook.find.mvvm.viewmodel

import com.ebook.source.analyze.BookSourceNotFoundException

/**
 * module_find 两个列表页（搜索页 / 分类选书页）的**一次性失败结论**。
 *
 * 宿主只发语义结论、不拼句子（ADR-0061）：文案由页面解析
 * （唯一映射处见 `com.ebook.find.view.findNoticeText`），页面句子优先进 `strings.xml`；
 * 通用失败档沿用异常自带的人话，取不到才用资源兜底。于是
 * - 结论可断言：结论经各自 ViewModel 的 `UiEffect` 下发，`uiEffect` 是公开只读流，
 *   `AddBookFailureTest` 能在纯 JVM 上锁住分类本身；
 * - 带参/兜底模板都留在 `strings.xml` 里可译。
 *
 * **为什么两个页面共用一套结论**：`SearchViewModel` 与 `ChoiceBookViewModel`
 * 走的是同一条加书架链路（`BookShelfManager.addFromSearch`），同一个失败在两个页面
 * 必须说同一句话。这段「异常类型 → 结论」的分支原先在两个 VM 里逐字重复过（收成一个
 * 函数正是为了防它漂移），分类逻辑因此仍只有一份主人，只是**产出的是结论而不是文案**。
 *
 * 上报口径不变：失败到页面后仍然经共享的 `reportFailure` 落地——「A0230 会话过期已由
 * 网络层全局处置、这里只记日志不重复提示」那条不变量由它收口，本模块不自己判会话过期，
 * 也不得手写 `isSessionExpiredHandled`。故每条结论都带 [cause]。
 */
sealed interface FindNotice {

    /** 结论对应的失败，页面据此走 `reportFailure` 的共享上报口径 */
    val cause: Throwable

    /**
     * 这本书（或这一页整段会话）绑定的书源已不在清单里，或那一行规则读不出。
     *
     * 单独一档而不是混进 [AddBookFailed]：它的 message 形如「书源已失效：<URL>」，
     * 直接上屏等于把内部标识甩给用户，且没告诉他该做什么——这条要的是**重导或换源**，
     * 重试无效。
     */
    data class SourceInvalid(override val cause: Throwable) : FindNotice

    /**
     * 其余加书架失败：沿用异常自身消息，消息为 null 时由页面兜底一句网络超时。
     *
     * [cause] 原样带着异常而不是在这里就把消息取走，是为了让页面的上报出口仍能拿到异常
     * （`reportFailure` 要先判会话过期）；文案取 `message` 这件事也归页面。
     */
    data class AddBookFailed(override val cause: Throwable) : FindNotice
}

/**
 * 异常 → 结论：纯函数、不碰 Context，可 JVM 直测（见 `AddBookFailureTest`）。
 *
 * 只有 [BookSourceNotFoundException] 需要换说法，其余一律 [FindNotice.AddBookFailed]。
 */
internal fun findNoticeOf(e: Throwable): FindNotice =
    if (e is BookSourceNotFoundException) FindNotice.SourceInvalid(e) else FindNotice.AddBookFailed(e)
