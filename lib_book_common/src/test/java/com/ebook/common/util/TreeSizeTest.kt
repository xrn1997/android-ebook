package com.ebook.common.util

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TreeSizeTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun `只累计文件字节并遍历所有嵌套目录`() {
        val book = folder.newFolder("a")
        book.resolve("1.txt").writeBytes(ByteArray(1000))
        book.resolve("2.txt").writeBytes(ByteArray(500))
        folder.newFolder("b", "nested").resolve("3.txt").writeBytes(ByteArray(250))
        folder.newFolder("empty")

        assertEquals(1750L, folder.root.treeSize())
        assertEquals(0L, folder.root.resolve("absent").treeSize())
    }
}
