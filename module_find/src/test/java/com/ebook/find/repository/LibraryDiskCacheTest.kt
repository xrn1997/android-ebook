package com.ebook.find.repository

import com.ebook.db.entity.LibraryEntity
import com.ebook.db.entity.LibraryKindBookListEntity
import com.ebook.db.entity.SearchBookEntity
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LibraryDiskCacheTest {
    @get:Rule val temp = TemporaryFolder()

    private val source = "https://a.example"
    private val cache by lazy { LibraryDiskCache(temp.root) }
    private val library = LibraryEntity(listOf(
        LibraryKindBookListEntity(
            "玄幻", "/kind", listOf(SearchBookEntity(
                noteUrl = "$source/book", name = "书名", author = "作者", tag = source, origin = "来源",
                coverUrl = "$source/cover", words = 123, state = "连载", lastChapter = "第 3 章",
                kind = "玄幻", desc = "简介",
            )),
        ),
        LibraryKindBookListEntity("都市", "/city"),
    ))

    @Test
    fun `重开缓存后仍能按书源读回书目和写入时间并单独清除`() {
        val other = "https://b.example"
        cache.write(source, library, savedAtMillis = 42)
        cache.write(other, LibraryEntity(emptyList()))

        val reopened = LibraryDiskCache(temp.root)
        val saved = checkNotNull(reopened.read(source))
        assertEquals(library, saved.data)
        assertEquals(42L, saved.savedAtMillis)
        reopened.remove(source)
        assertNull(cache.read(source))
        assertEquals(emptyList<LibraryKindBookListEntity>(), cache.read(other)?.data?.kindBooks)
    }

    @Test
    fun `坏文件按未命中处理并清除`() {
        cache.write(source, library)
        val file = temp.root.listFiles()!!.single()
        file.writeText("{")
        assertNull(cache.read(source))
        assertFalse(file.exists())
    }

    @Test
    fun `覆盖写只留下完整的新缓存并回收中断残留`() {
        cache.write(source, LibraryEntity(emptyList()))
        val target = temp.root.listFiles()!!.single()
        File(temp.root, "${target.name}.tmp").writeText("{")
        File(temp.root, "${target.name}.123.tmp").writeText("{")
        cache.write(source, library)
        assertEquals(listOf(target), temp.root.listFiles()!!.toList())
        assertEquals(library, cache.read(source)?.data)
    }
}
