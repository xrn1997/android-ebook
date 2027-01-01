package com.ebook.common.util

import java.io.File

/** 汇总目录下普通文件的字节数，忽略不存在或无法列举的目录。 */
fun File.treeSize(): Long =
    listFiles()?.sumOf { entry -> if (entry.isDirectory) entry.treeSize() else entry.length() } ?: 0L
