package com.ebook.common.analyze.source

import com.ebook.api.entity.BookSourceRule
import com.ebook.api.entity.SourceDefinition
import kotlinx.coroutines.flow.Flow

/** 书源清单和默认源都由 Room 提供。书籍内容始终按归属走 [SourceResolver]。 */
interface SourceCatalog {

    /** 导出全部原生规则，包含已禁用行。脚本仅可按归属读取原文。 */
    suspend fun getAllSources(): List<BookSourceRule>

    /** 用户明确选择单条备份时按归属取完整定义。脚本返回原文，不从清单的展示壳反推。 */
    suspend fun getDefinition(url: String): SourceDefinition?

    /** 按权重、导入时间和 URL 排序。脚本条目只提供展示字段，由 [BookSourceItem.format] 区分。 */
    fun observeSources(): Flow<List<BookSourceItem>>

    /** 首选已启用的用户选择，其次是第一条可用的启用行。没有时发 null。 */
    fun observeDefaultSource(): Flow<SourceDefinition?>
}
