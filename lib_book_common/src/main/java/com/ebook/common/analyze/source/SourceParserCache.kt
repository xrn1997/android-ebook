package com.ebook.common.analyze.source

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** 一条源的查库建缓存与写入互斥。其它源只在访问 LRU 或领取锁时短暂共享监视器。 */
internal class SourceParserCache {
    private class Gate {
        val mutex = Mutex()
        var users = 0
    }

    private val gates = mutableMapOf<String, Gate>()
    private val entries = object : LinkedHashMap<String, SourceBinding.Found>(4, 1f, true) {
        // 只保留近期阅读的热源，聚合搜索经过的所有启用源不必常驻。
        override fun removeEldestEntry(eldest: Map.Entry<String, SourceBinding.Found>?): Boolean = size > 3
    }

    suspend fun resolve(url: String, load: suspend () -> SourceBinding): SourceBinding = withSource(url) {
        synchronized(entries) { entries[url] } ?: load().also { binding ->
            if (binding is SourceBinding.Found) synchronized(entries) { entries[url] = binding }
        }
    }

    suspend fun <T> write(url: String, change: suspend () -> T): T = withSource(url) {
        try {
            change().also { currentCoroutineContext().ensureActive() }
        } finally {
            // DAO 返回前也可能已提交却收到取消。这里不挂起，下一次取源必须重新读库。
            synchronized(entries) { entries.remove(url) }
        }
    }

    private suspend fun <T> withSource(url: String, block: suspend () -> T): T {
        val gate = synchronized(gates) { gates.getOrPut(url, ::Gate).also { it.users++ } }
        return try {
            gate.mutex.withLock {
                currentCoroutineContext().ensureActive()
                block()
            }
        } finally {
            synchronized(gates) { if (--gate.users == 0) gates.remove(url) }
        }
    }
}
