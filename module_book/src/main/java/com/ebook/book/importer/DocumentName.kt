package com.ebook.book.importer

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import java.io.IOException

internal class UnsupportedDocument : IOException()

internal fun ContentResolver.documentName(uri: Uri): String {
    val displayName = when (uri.scheme) {
        ContentResolver.SCHEME_CONTENT -> query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
            }
        ContentResolver.SCHEME_FILE -> null
        else -> throw UnsupportedDocument()
    }
    val raw = displayName?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment ?: throw UnsupportedDocument()
    val name = raw.substringAfterLast('/').substringAfterLast('\\').trim()
    return documentName(name.substringBeforeLast('.'), name.substringAfterLast('.', "").lowercase())
}

/** 文档提供方和服务端给出的名字只用于显示与本地判重，不能指定路径或覆盖扩展名。 */
internal fun documentName(title: String, format: String): String {
    if (format != "txt" && format != "epub" && format != "pdf") throw UnsupportedDocument()
    // 保留“作者:”分隔语义，半角冒号在部分文件系统不可用。
    val base = title.replace(':', '：').replace(Regex("""[\\/*?"<>|\p{Cntrl}]"""), "_").trim(' ', '.').ifEmpty { "book" }
    // 文件系统通常限制单段 255 字节。按码点截断，给后缀留空间。
    var end = 0
    var bytes = 0
    while (end < base.length) {
        val next = base.offsetByCodePoints(end, 1)
        bytes += base.substring(end, next).toByteArray().size
        if (bytes > 245) break
        end = next
    }
    return base.substring(0, end) + "." + format
}
