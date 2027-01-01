package com.ebook.common.analyze.source

import com.ebook.api.entity.SourceFormat
import kotlinx.coroutines.CancellationException

/** 同一次读库给出覆盖提示和写入条件。未命中也要记下地址，确认时只能新增。 */
class SourceImportTarget internal constructor(
    internal val url: String,
    internal val previous: Version?,
    val unchanged: Boolean,
) {
    val format: SourceFormat? get() = previous?.format

    // 预览可能一次上千条，只保留摘要和本机列。脚本行的开关不一定与 JSON 原文相同。
    internal data class Version(
        val format: SourceFormat,
        val ruleVersion: String,
        val name: String,
        val enabled: Boolean,
        val weight: Int,
        val group: String,
    )
}

class SourceImportCondition(
    private val target: SourceImportTarget,
    private val stillOwner: () -> Boolean,
) {
    internal fun verify(url: String, current: SourceImportTarget.Version?) {
        if (!stillOwner()) throw CancellationException()
        if (target.url != url || target.previous != current) throw SourceImportConflict()
    }
}

/** 用户确认的行已经变化，调用方需要重新预览。 */
class SourceImportConflict internal constructor() : IllegalStateException()
