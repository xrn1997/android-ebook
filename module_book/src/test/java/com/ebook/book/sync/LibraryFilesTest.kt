package com.ebook.book.sync

import com.ebook.book.importer.UnsupportedDocument
import com.ebook.book.importer.documentName
import com.ebook.common.analyze.local.EpubSizeLimitException
import com.ebook.common.domain.FileNameMetadata
import com.ebook.common.domain.ParsedBookMeta
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryFilesTest {
    @Test
    fun `恢复文件名保留标题与作者供本地判重使用`() {
        val name = documentName("《云山》 作者:张三", "txt")
        assertEquals(FileNameMetadata.Parsed("云山", "张三"), FileNameMetadata.parse(name))
    }

    @Test
    fun `服务器给出的文件名不能跳出临时目录或截断扩展名`() {
        val name = documentName("../a\\../\u0000" + "长📚".repeat(150), "epub")
        assertEquals(name, File(name).name)
        assertFalse('\\' in name || '/' in name || '\u0000' in name)
        assertTrue(name.endsWith(".epub"))
        assertTrue(name.toByteArray().size <= 255)
        assertEquals(name, String(name.toByteArray()))
        val exception = runCatching { documentName("title", "pdf/other") }.exceptionOrNull()
        assertTrue(exception is UnsupportedDocument)
    }

    @Test
    fun `解析超限的 EPUB 可按文件名备份，取消与其他读写错误不得被当作元数据缺失`() = runTest {
        val file = File("《山海》 作者：甲.epub")
        val meta = uploadMetadata(file) { throw EpubSizeLimitException() }
        assertEquals(ParsedBookMeta("山海", "甲"), meta)
        val normal = ParsedBookMeta("内嵌书名", "乙")
        assertEquals(normal, uploadMetadata(file) { normal })
        val pdf = uploadMetadata(File("扫描本.pdf")) { error("不解析 PDF") }
        assertEquals(ParsedBookMeta("扫描本", ""), pdf)
        for (issue in listOf(CancellationException("已取消"), java.io.IOException("未能读取"))) {
            val error = runCatching { uploadMetadata(file) { throw issue } }.exceptionOrNull()
            assertTrue(error === issue)
        }
    }

    @Test
    fun `传输原件保留字节且拒绝空或超限输入`() = runTest {
        val input = byteArrayOf(0, 1, 2, -1, -2)
        val output = ByteArrayOutputStream()
        copyDocument(input.inputStream(), output, 5)
        assertArrayEquals(input, output.toByteArray())
        listOf(ByteArray(0), ByteArray(6)).forEach {
            val out = ByteArrayOutputStream()
            val failure = runCatching { copyDocument(it.inputStream(), out, 5) }.exceptionOrNull()
            assertTrue(failure is InvalidDocumentSize)
            assertTrue(out.size() <= 5)
        }
    }
}
