package com.ebook.book.importer

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ImportScannerTest {
    @get:Rule val temp = TemporaryFolder()

    private fun write(path: String, size: Int = 0): File =
        File(temp.root, path).apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(size))
        }

    @Test
    fun `扫描子目录，接受 EPUB 和超过一百 KiB 的 TXT，排除受限目录`() {
        val txt = write("sub/deep/book.TXT", 100 * 1024 + 1)
        val epub = write("book.EPUB")
        write("small.txt", 100 * 1024)
        write("other.pdf", 200 * 1024)
        write("book.network", 200 * 1024)
        write("Android/data/hidden.epub")
        write("Android/obb/nested/hidden.txt", 200 * 1024)

        assertEquals(setOf(txt, epub), ImportScanner.scan(temp.root).toSet())
    }

    @Test
    fun `进入子目录后取消 保留已找到的书`() {
        val found = write("a.epub")
        val late = write("sub/b.epub")
        var cancelled = false
        val sub = object : File(late.parent!!) {
            override fun listFiles(): Array<File> {
                cancelled = true
                return arrayOf(late)
            }
        }
        val root = object : File(temp.root.path) {
            override fun listFiles() = arrayOf(found, sub)
        }

        assertEquals(listOf(found), ImportScanner.scan(root) { cancelled })
    }

    @Test
    fun `根目录无法列出时返回空结果`() {
        val unreadable = object : File(temp.root.path) {
            override fun listFiles(): Array<File>? = null
        }
        assertTrue(ImportScanner.scan(unreadable).isEmpty())
    }
}
