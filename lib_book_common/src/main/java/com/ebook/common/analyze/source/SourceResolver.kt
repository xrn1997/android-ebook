package com.ebook.common.analyze.source

import com.ebook.source.analyze.AggregateSearchEvent
import kotlinx.coroutines.flow.Flow

/** 按书籍的 tag 解析来源。默认书源只服务书城首页。 */
interface SourceResolver {
    /** 只需网络解析器时用 [parserOrThrow]。脚本规则错误在求值时报告，见 [SourceBinding]。 */
    suspend fun resolveSource(sourceUrl: String): SourceBinding

    /**
     * 每次收集并发查询启用中的书源，跳过 [skipSourceUrls]。单源失败不影响其他源，取消向上传播。
     * 参与本轮的源使用同一 [page]。调用方负责去重并排除已到底的源，包括越界后重复返回首页的源。
     */
    fun searchAcross(
        keyword: String,
        page: Int,
        skipSourceUrls: Set<String> = emptySet(),
    ): Flow<AggregateSearchEvent>

    /**
     * 只解析分类入口，地址模板留给对应解析器处理。关闭发现入口不影响搜索。
     * 源缺失或原生规则损坏时返回空列表，脚本规则损坏时抛出 ScriptRuleParseException。
     */
    suspend fun getExploreEntries(sourceUrl: String): List<SourceExploreEntry>
}
