package com.ebook.common.analyze.local

import com.ebook.common.text.TextNormalizer
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/** 保留原始段落，仅清洗章名。无正文的章节不占索引。 */
class ChapterSplitter(private val titleRule: Regex = DEFAULT_TITLE_RULE) {

    /** @param index 从 0 起的章序号 */
    data class RawChapter(val index: Int, val title: String, val paragraphs: List<String>)

    fun split(lines: Sequence<String>): Flow<RawChapter> = flow {
        var index = 0
        var title: String? = null
        val paragraphs = ArrayList<String>()

        for (line in lines) {
            currentCoroutineContext().ensureActive()
            // 原文行判空白：折叠空白不会让非空白行变空白，判定与清洗后等价
            if (line.isBlank()) continue
            val match = titleRule.find(line)
            if (match != null) {
                // 标题同一行的前缀属于上一章。
                line.substring(0, match.range.first).takeIf { it.isNotBlank() }?.let(paragraphs::add)
                if (paragraphs.isNotEmpty()) {
                    emit(RawChapter(index, title ?: normalizeTitle(match.value), paragraphs.toList()))
                    index++
                    paragraphs.clear()
                }
                title = normalizeTitle(match.value)
            } else {
                if (title == null) title = normalizeTitle(line)
                paragraphs.add(line)
            }
        }

        if (paragraphs.isNotEmpty()) {
            emit(RawChapter(index, title ?: "", paragraphs.toList()))
        }
    }

    /** 章名规范化：剥行首缩进、折叠行内空白、去行尾空白（章名是元数据，不进"原文切片"契约） */
    private fun normalizeTitle(raw: String): String = TextNormalizer.cleanParagraph(raw)

    companion object {
        /** 默认标题规则，与旧实现 `Pattern.compile("第.{1,7}章.*")` 等价 */
        val DEFAULT_TITLE_RULE: Regex = Regex("第.{1,7}章.*")
    }
}
