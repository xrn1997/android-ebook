package com.ebook.common.analyze.source

import com.ebook.api.entity.BookSourceRule
import com.ebook.api.entity.SourceDefinition

/**
 * 书源管理。预览后的写入须携带 [SourceImportCondition]。同址行变化返回 [SourceImportConflict]，
 * 取消向上传递。直接写入仍支持按 URL 替换。写入后对应解析器失效，默认源按清单重新选择。
 */
interface SourceAdmin {

    /** 同一行提供覆盖提示和提交依据，脚本的本机开关也参与核验。 */
    suspend fun previewImport(source: SourceDefinition): SourceImportTarget

    /** 原生书源覆盖时保留导入时间，其他列遵从导入规则。 */
    suspend fun addSource(rule: BookSourceRule, condition: SourceImportCondition? = null): Result<Unit>

    /** 原样保存脚本 JSON。保留导入时间与权重，未指定分组时沿用本机分组。 */
    suspend fun addScriptSource(rawJson: String, condition: SourceImportCondition? = null): Result<Unit>

    /**
     * 删除书源；**任何一行都可删**（应用不随包携带书源，表里每行都是用户导入的），
     * 唯一的**业务**失败是这行本就不存在，由返回的 [Result] 表达；写库异常同样经
     * [Result.failure] 返回。
     *
     * 成功后失效该 URL 的 parser 缓存，删掉的若是当前默认源则回落到下一条启用源。
     */
    suspend fun removeSource(url: String): Result<Unit>

    /** 禁用后不用于聚合搜索和默认源，已绑定的书仍可解析。 */
    suspend fun setEnabled(url: String, enabled: Boolean): Result<Unit>

    /** 选择时一并启用。清单已变化、目标消失时忽略请求。 */
    suspend fun setDefaultSource(url: String): Result<Unit>
}
