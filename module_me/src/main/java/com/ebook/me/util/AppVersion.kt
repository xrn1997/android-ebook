package com.ebook.me.util

/** 按数值逐段比较，缺段补零。同号尾缀沿用历史补发规则，见 ADR-0021。 */
internal class AppVersion private constructor(
    private val numbers: List<Int>,
    private val suffix: String,
) : Comparable<AppVersion> {
    override fun compareTo(other: AppVersion): Int {
        for (index in 0 until maxOf(numbers.size, other.numbers.size)) {
            val order = numbers.getOrElse(index) { 0 }.compareTo(other.numbers.getOrElse(index) { 0 })
            if (order != 0) return order
        }
        return suffix.compareTo(other.suffix)
    }

    companion object {
        fun parse(raw: String): AppVersion? {
            val text = normalizeVersionTag(raw)
            val core = text.takeWhile { it == '.' || it in '0'..'9' }
            val suffix = text.substring(core.length)
            if (suffix.any { !it.isLetterOrDigit() && it !in "-_+" }) return null
            val numbers = core.split('.').map { it.toIntOrNull() ?: return null }
            return AppVersion(numbers, suffix)
        }
    }
}

internal fun normalizeVersionTag(raw: String): String {
    val tag = raw.trim()
    return if (tag.startsWith('v', ignoreCase = true)) tag.drop(1) else tag
}
