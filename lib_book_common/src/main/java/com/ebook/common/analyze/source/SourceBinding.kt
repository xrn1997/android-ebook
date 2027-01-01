package com.ebook.common.analyze.source

import com.ebook.source.analyze.BookParser
import com.ebook.source.analyze.BookSourceNotFoundException

/** 本地、可解析、缺行、原生规则损坏。脚本加载错误只在求值时报告。 */
sealed interface SourceBinding {
    data object Local : SourceBinding

    /** [ruleVersion] 与解析器来自同一行，供发现页识别同一 URL 下的不同规则。 */
    data class Found(val parser: BookParser, val ruleVersion: String = "") : SourceBinding

    data class Missing(val sourceUrl: String) : SourceBinding

    data class Broken(val sourceUrl: String) : SourceBinding
}

/** 本地书误走网络是调用错误，缺源与原生规则损坏交给用户处置。 */
suspend fun SourceResolver.parserOrThrow(
    sourceUrl: String,
    detail: String? = null,
): BookParser = bindingOrThrow(sourceUrl, detail).parser

suspend fun SourceResolver.bindingOrThrow(
    sourceUrl: String,
    detail: String? = null,
): SourceBinding.Found = when (val binding = resolveSource(sourceUrl)) {
    is SourceBinding.Found -> binding
    SourceBinding.Local -> throw IllegalStateException("本地书不应走网络取源：tag=$sourceUrl")
    is SourceBinding.Missing, is SourceBinding.Broken ->
        throw BookSourceNotFoundException(sourceUrl, detail)
}
