package com.ebook.find.booksource

import androidx.test.core.app.ApplicationProvider
import com.ebook.api.entity.BookSourceRule
import com.ebook.api.entity.SourceFormat
import com.ebook.common.analyze.source.BookSourceManagerImpl
import com.ebook.common.analyze.source.SourceAdmin
import com.ebook.common.analyze.source.SourceCatalog
import com.ebook.common.analyze.source.SourceCodec
import com.ebook.db.dao.BookSourceDao
import com.ebook.db.entity.BookSourceEntity
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.OkHttpClient

/** 只替换存储，编解码、同址互斥、预览核验和默认源都走生产实现。 */
internal class FakeBookSourceManager private constructor(
    private val dao: SourceRows,
    manager: BookSourceManagerImpl,
) : SourceCatalog by manager, SourceAdmin by manager, SourceCodec by manager {

    private constructor(dao: SourceRows) : this(
        dao,
        BookSourceManagerImpl(ApplicationProvider.getApplicationContext(), dao, OkHttpClient(), sandboxHost = null),
    )

    constructor(initial: List<BookSourceRule> = emptyList()) : this(SourceRows()) {
        initial.forEachIndexed { index, rule ->
            dao.seed(
                BookSourceEntity(
                    url = rule.url, name = rule.name, ruleJson = exportToJson(rule),
                    enabled = rule.enabled, group = rule.group, weight = rule.weight, addedAt = index.toLong(),
                )
            )
        }
    }

    var failingAddUrls by dao::failingAddUrls
    var failingRemoveUrls by dao::failingRemoveUrls
    var beforeNextWrite by dao::beforeNextWrite

    suspend fun rules() = getAllSources()

    fun scriptRawSources() = dao.rows.value
        .filter { it.format == SourceFormat.SCRIPT.raw }
        .associate { it.url to it.ruleJson }

    private class SourceRows : BookSourceDao {
        val rows = MutableStateFlow<List<BookSourceEntity>>(emptyList())
        var failingAddUrls = emptySet<String>()
        var failingRemoveUrls = emptySet<String>()
        var beforeNextWrite: (suspend () -> Unit)? = null

        fun seed(row: BookSourceEntity) {
            rows.value = (rows.value.filterNot { it.url == row.url } + row)
                .sortedWith(compareBy({ it.weight }, { it.addedAt }, { it.url }))
        }

        override fun observeAll() = rows
        override suspend fun getAll() = rows.value
        override suspend fun getByUrl(url: String) = rows.value.find { it.url == url }
        override suspend fun getEnabled() = rows.value.filter { it.enabled }

        override suspend fun upsert(source: BookSourceEntity) {
            val pending = beforeNextWrite
            beforeNextWrite = null
            pending?.invoke()
            check(source.url !in failingAddUrls) { "写入失败" }
            seed(source)
        }


        override suspend fun setEnabled(url: String, enabled: Boolean) {
            getByUrl(url)?.let { seed(it.copy(enabled = enabled)) }
        }

        override suspend fun deleteByUrl(url: String): Int {
            check(url !in failingRemoveUrls) { "删除失败" }
            val target = getByUrl(url) ?: return 0
            rows.value -= target
            return 1
        }
    }
}
