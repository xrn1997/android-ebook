package com.ebook.common.domain

import java.security.MessageDigest

/** 作品身份键。归一化规则变更需要升级 [ALGORITHM_VERSION]，避免不同版本分流评论。 */
object CommentKey {

    const val ALGORITHM_VERSION: String = "ck1"
    private const val MAX_FILTER_KEYS = 50

    /** 查询顺序以主键优先，超出服务端上限会整次拒绝。 */
    fun forQuery(keys: Sequence<String>): List<String> =
        keys.filter(String::isNotBlank).distinct().take(MAX_FILTER_KEYS).toList()

    private val authorPlaceholders = setOf(
        "佚名", "侠名", "未知", "不详", "未署名", "作者未知", "n/a", "na", "none", "unknown", "author"
    )

    private val whitespace = Regex("\\s+")
    private val titleNoise = charArrayOf('《', '》', '「', '」', '『', '』', '〈', '〉')

    /** 佚名等占位词与缺失作者同样处理。 */
    fun normalizeAuthor(raw: String?): String =
        normalize(raw.orEmpty()).takeUnless { it in authorPlaceholders }.orEmpty()

    fun compute(title: String?, author: String?): String {
        val normalizedTitle = normalize(title.orEmpty())
        val normalizedAuthor = normalizeAuthor(author)
        // 长度前缀区分「AB」+「C」和「A」+「BC」。
        val joined = "${normalizedTitle.length}:$normalizedTitle${normalizedAuthor.length}:$normalizedAuthor"
        return "$ALGORITHM_VERSION:${sha256Hex(joined)}"
    }

    /** 去掉书名号、折叠全角及空白并转为小写，保留繁简差异。 */
    fun normalize(raw: String): String {
        val folded = buildString(raw.length) {
            for (ch in raw) {
                if (ch in titleNoise) continue
                append(toHalfWidth(ch).lowercaseChar())
            }
        }
        return folded.trim().replace(whitespace, " ")
    }

    private fun toHalfWidth(ch: Char): Char = when {
        ch == '　' -> ' '
        ch.code in 0xFF01..0xFF5E -> (ch.code - 0xFEE0).toChar()
        else -> ch
    }

    private fun sha256Hex(text: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(java.nio.charset.StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
}
