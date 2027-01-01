package com.ebook.common.store

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * 同章共享一次读取。强刷可以取代普通请求，失效可摘除在途请求。
 * 读取和准备文件都在锁外，只有当前请求能提交缓存或替换文件。
 */
internal class ChapterLoads<T> {
    // 读者加载内存时可能嵌套一次网络取章。两层各用自己的 key，切到 IO 后仍能识别发布者。
    private val requestKey = object : CoroutineContext.Key<Request<T>> {}

    private class Request<T>(val force: Boolean, key: CoroutineContext.Key<Request<T>>) :
        AbstractCoroutineContextElement(key) {
        val result = CompletableDeferred<T>()
    }

    private val running = mutableMapOf<String, Request<T>>()
    // 预读取消后，等待读者可能还没恢复。直到它接替时，删书或强刷仍能撤销它的重试资格。
    private val waiting = mutableMapOf<Request<T>, String>()

    /** 持锁调用。登记等待读者，或由当前调用接手加载。 */
    private fun claim(ref: String, mine: Request<T>): Request<T> {
        val active = running[ref]
        if (active != null && (!mine.force || active.force)) {
            waiting[mine] = ref
            return active
        }
        if (active != null) waiting.values.removeAll { it == ref }
        running[ref] = mine
        return mine
    }

    suspend fun load(
        ref: String,
        force: Boolean,
        whileRefreshing: suspend () -> T?,
        read: suspend (publish: (() -> Unit) -> Boolean) -> T,
    ): T {
        val mine = Request(force, requestKey)
        var active = synchronized(this) { claim(ref, mine) }
        try {
            while (active !== mine) {
                // 普通阅读仍可使用旧副本，但不能把旧内容写回正在刷新的缓存。
                if (!force && active.force) whileRefreshing()?.let { return it }
                try {
                    return active.result.await()
                } catch (e: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    active = synchronized(this) {
                        if (waiting.remove(mine) == null) throw e
                        claim(ref, mine)
                    }
                }
            }
        } finally {
            if (active !== mine) synchronized(this) { waiting.remove(mine) }
        }
        val outcome = runCatching {
            withContext(mine) {
                read { commit ->
                    synchronized(this@ChapterLoads) {
                        coroutineContext.ensureActive()
                        if (running[ref] !== mine) return@synchronized false
                        commit()
                        true
                    }
                }
            }
        }
        synchronized(this) { running.remove(ref, mine) }
        outcome.fold(mine.result::complete, mine.result::completeExceptionally)
        return outcome.getOrThrow()
    }

    /** 被取代的普通请求可以等正在发布的新版，但不得在删书或取消后自行重新抓取。 */
    suspend fun awaitRefresh(ref: String): T? {
        val active = synchronized(this) { running[ref]?.takeIf { it.force } } ?: return null
        return try {
            active.result.await()
        } catch (_: CancellationException) {
            currentCoroutineContext().ensureActive()
            null
        }
    }

    fun invalidateOther(ref: String, publisher: CoroutineContext) = synchronized(this) {
        // 外部下载换了文件，旧读取不能写回，但等待者仍可接替被取消的预读，读取新文件。
        if (running[ref] !== publisher[requestKey]) running.remove(ref)
    }

    fun invalidate(marker: String) = synchronized(this) {
        running.keys.removeAll { marker in it }
        waiting.values.removeAll { marker in it }
    }
}
