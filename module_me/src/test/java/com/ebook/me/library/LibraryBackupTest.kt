package com.ebook.me.library

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LibraryBackupTest {
    @get:Rule val cache = TemporaryFolder()

    @Test
    fun `校验完成后才打开用户文档并逐字节写入且删除私有副本`() = runTest {
        val destination = ByteArrayOutputStream()
        val original = byteArrayOf(0x50, 0x4b, 3, 4, -1, 0)
        var verified = false
        writeLibraryArchive(cache.root, { file ->
            file.writeBytes(original)
            verified = true
        }) {
            assertTrue(verified)
            destination
        }
        assertArrayEquals(original, destination.toByteArray())
        assertTrue(cache.root.listFiles()!!.isEmpty())
    }

    @Test
    fun `下载失败或被取消时保留原始原因且不打开用户文档`() = runTest {
        for (cause in listOf(IOException(), CancellationException())) {
            var opened = false
            val error = runCatching {
                writeLibraryArchive(cache.root, { file ->
                    file.writeText("partial")
                    throw cause
                }) {
                    opened = true
                    ByteArrayOutputStream()
                }
            }.exceptionOrNull()
            assertSame(cause, error)
            assertFalse(opened)
            assertTrue(cache.root.listFiles()!!.isEmpty())
        }
    }

    @Test
    fun `文档提供方写入失败仍关闭输出流并清掉私有备份`() = runTest {
        val failed = IOException("disk full")
        var closed = false
        val error = runCatching {
            writeLibraryArchive(cache.root, { it.writeText("backup") }) {
                object : OutputStream() {
                    override fun write(b: Int) = throw failed
                    override fun close() { closed = true }
                }
            }
        }.exceptionOrNull()
        assertSame(failed, error)
        assertTrue(closed)
        assertTrue(cache.root.listFiles()!!.isEmpty())
    }
}
