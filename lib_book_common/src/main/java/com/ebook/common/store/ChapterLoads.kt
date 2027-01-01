package com.ebook.common.store

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * 同章共享一次读取。强刷可以取代普通请求，失效可摘除在途请求。
 * 读取和准备文件都在锁外，只有当前请求能提交缓存或替换文件。
 */
internal class ChapterLoads<T> {
    private class Request<T>(val force: Boolean) {
        val result = CompletableDeferred<T>()
        var retryOnCancel = false
    }

    private val running = mutableMapOf<String, Request<T>>()

    suspend fun load(
        ref: String,
        force: Boolean,
        whileRefreshing: suspend () -> T?,
        read: suspend (publish: (() -> Unit) -> Unit) -> T,
    ): T {
        while (true) {
            val mine = Request<T>(force)
            val active = synchronized(this) {
                running[ref]?.takeIf { !force || it.force } ?: mine.also { running[ref] = it }
            }
            if (active !== mine) {
                // 普通阅读仍可使用旧副本，但不能把旧内容写回正在刷新的缓存。
                if (!force && active.force) whileRefreshing()?.let { return it }
                try {
                    return active.result.await()
                } catch (e: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    // 可接替被取消的预读，但不能复活已被删书或强刷淘汰的请求。
                    if (!active.retryOnCancel) throw e
                    continue
                }
            }
            val outcome = runCatching {
                val context = currentCoroutineContext()
                read { commit ->
                    synchronized(this) {
                        context.ensureActive()
                        if (running[ref] === mine) commit()
                    }
                }
            }
            mine.retryOnCancel = synchronized(this) { running.remove(ref, mine) }
            outcome.fold(mine.result::complete, mine.result::completeExceptionally)
            return outcome.getOrThrow()
        }
    }

    fun invalidate(marker: String) = synchronized(this) {
        running.keys.removeAll { marker in it }
    }
}
