package com.ebook.book.importer

import com.ebook.common.analyze.local.BookFormat
import java.io.File
import java.nio.file.Files

internal object ImportScanner {
    /** 取消时返回已找到的文件。跳过受限目录和可能绕回上级的符号链接。 */
    fun scan(root: File, isCancelled: () -> Boolean = { false }): List<File> {
        if (!root.isDirectory) return emptyList()
        val data = File(root, "Android/data")
        val obb = File(root, "Android/obb")
        return root.walkTopDown()
            .onEnter { it == root || it != data && it != obb && !Files.isSymbolicLink(it.toPath()) }
            .takeWhile { !isCancelled() }
            .filter { file ->
                file.isFile && when (BookFormat.fromExtension(file.extension)) {
                    BookFormat.EPUB -> true
                    BookFormat.TXT -> file.length() > 100L * 1024
                    else -> false
                }
            }
            .toList()
    }
}
