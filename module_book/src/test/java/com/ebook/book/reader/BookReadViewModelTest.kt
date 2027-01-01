package com.ebook.book.reader

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Parcel
import com.ebook.common.event.RouteArgs
import com.ebook.common.testing.ViewModelRule
import com.ebook.db.entity.BookShelfEntity
import com.ebook.db.entity.ChapterListEntity
import com.ebook.db.entity.SearchBookEntity
import com.ebook.db.event.DBCode
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BookReadViewModelTest {
    @get:Rule val viewModels = ViewModelRule()
    private val shelf = BookShelfEntity(noteUrl = "book", entryId = "edition").apply {
        chapterList = listOf(ChapterListEntity(noteUrl = noteUrl, contentRef = "chapter"))
    }
    private val page = ReaderPageUi.Loaded("章", 0, 3, 5, "正文", "chapter", ReaderTextAnchor.at("正文", 1))

    private fun reader(gateway: ReaderSessionGateway) = BookReadViewModel(gateway) {
        error("无外部导入")
    }.also(viewModels::track)

    @Test
    fun `相邻两次试读各自只交付一次 大目录不写入 Intent`() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val preview = shelf.copy(entryId = "", chapterList = listOf(ChapterListEntity(contentRef = "章".repeat(600_000))))
            activity.openReader(preview)
            val first = shadowOf(activity).nextStartedActivity
            activity.openReader(preview.copy(noteUrl = "other"))
            val second = shadowOf(activity).nextStartedActivity
            val intents = listOf(first, second)
            val opened = intents.map { (it.readerEntry() as BookReadIntent.AdoptBook).shelf.noteUrl }
            assertEquals(listOf("book", "other"), opened)
            intents.forEach { intent ->
                assertNull(intent.readerEntry())
                val parcel = Parcel.obtain()
                try {
                    intent.writeToParcel(parcel, 0)
                    assertTrue(parcel.dataSize() < 100_000)
                } finally {
                    parcel.recycle()
                }
            }
        }
    }

    @Test
    fun `主动打开空目录的网络书仍可换源 不留下冷启动标记`() = runTest {
        val gateway = RecordingReaderGateway().apply {
            detailShelf = shelf.copy(tag = "source", durChapter = 7, chapterList = emptyList())
        }
        val intent = Robolectric.buildActivity(Activity::class.java).setup().use {
            it.get().openReader(BookReadIntent.OpenFromStore("book", "edition", fromShelf = true))
            shadowOf(it.get()).nextStartedActivity
        }
        val vm = reader(gateway)
        vm.dispatch(checkNotNull(intent.readerEntry()))
        runCurrent()
        assertEquals("edition", vm.uiState.value.shelf?.entryId)
        assertTrue(vm.uiState.value.needsSource)
        val restored = reader(gateway)
        restored.dispatch(checkNotNull(Intent().readerEntry(vm.savedEntry())))
        runCurrent()
        assertTrue(restored.uiState.value.needsSource)
        assertEquals(7, restored.uiState.value.chapterIndex)
        assertTrue(gateway.markedNoteUrls.isEmpty())
    }

    @Test
    fun `从文件管理器重开同一原件时按正文锚点恢复`() = runTest {
        val anchor = checkNotNull(ReaderTextAnchor.at("重新排版后的正文", 4))
        val book = shelf.copy(
            tag = BookShelfEntity.LOCAL_TAG,
            progressRef = "chapter",
            progressOffset = anchor.offset,
            progressContext = anchor.contextSha256,
        )
        val vm = BookReadViewModel(RecordingReaderGateway()) { book }.also(viewModels::track)

        vm.dispatch(BookReadIntent.Import(Uri.parse("content://fixture/book.txt")))
        runCurrent()

        assertTrue(vm.uiState.value.inShelf)
        assertEquals(anchor, vm.position()?.anchor)
    }

    @Test
    fun `跨端定位在跳转期间移除目标章时停止打开`() = runTest {
        val entry = BookReadIntent.OpenFromStore("book", "edition", ReaderPosition("chapter", 0, page.anchor))
        val intent = Robolectric.buildActivity(Activity::class.java).setup().use {
            it.get().openReader(entry)
            shadowOf(it.get()).nextStartedActivity
        }
        val gateway = RecordingReaderGateway().apply {
            detailShelf = shelf.copy(chapterList = listOf(ChapterListEntity(contentRef = "another")))
        }
        val vm = reader(gateway)
        vm.dispatch(checkNotNull(intent.readerEntry()))
        val failure = vm.uiEffect.first() as BookReadEffect.Failed
        assertEquals(ReaderOperation.OPEN, failure.operation)
        assertNull(vm.uiState.value.shelf)
    }

    @Test
    fun `重建后按原章恢复末页锚点 同址重加则不恢复`() = runTest {
        val gateway = RecordingReaderGateway().apply {
            row = shelf
            detailShelf = shelf
        }
        val intent = Intent()
        val first = reader(gateway)
        first.dispatch(BookReadIntent.AdoptBook(shelf))
        first.dispatch(BookReadIntent.UpdateProgress(0, DBCode.BookContentView.DUR_PAGE_INDEX_END))
        first.dispatch(BookReadIntent.PageDisplayed(page.copy(pageAll = 4)))
        val saved = first.savedEntry()
        gateway.detailShelf = shelf.copy(chapterList = listOf(ChapterListEntity(contentRef = "intro")) + shelf.chapterList)
        val restored = reader(gateway)
        restored.dispatch(checkNotNull(intent.readerEntry(saved)))
        runCurrent()
        assertEquals(1, restored.uiState.value.chapterIndex)
        assertEquals(3, restored.uiState.value.pageIndex)
        assertEquals(page.anchor, restored.position()?.anchor)

        gateway.detailShelf = shelf.copy(entryId = "replacement")
        restored.dispatch(checkNotNull(intent.readerEntry(saved)))
        val failure = restored.uiEffect.first() as BookReadEffect.Failed
        assertEquals(ReaderOperation.OPEN, failure.operation)
        assertNull(restored.uiState.value.shelf)
    }

    @Test
    fun `超长在架书地址可凭条目身份重建 不会接管同址新书`() = runTest {
        val book = shelf.copy(noteUrl = "书".repeat(600_000))
        val gateway = RecordingReaderGateway().apply { detailShelf = book }
        val vm = reader(gateway)
        vm.dispatch(BookReadIntent.AdoptBook(book))
        val saved = checkNotNull(vm.savedEntry())
        val parcel = Parcel.obtain()
        try {
            parcel.writeBundle(saved)
            assertTrue(parcel.dataSize() < 100_000)
        } finally {
            parcel.recycle()
        }
        val open = checkNotNull(Intent().readerEntry(saved))
        val restored = reader(gateway)
        restored.dispatch(open)
        runCurrent()
        assertEquals(book.noteUrl, restored.uiState.value.shelf?.noteUrl)
        gateway.detailShelf = book.copy(entryId = "another")
        restored.dispatch(open)
        assertEquals(ReaderOperation.OPEN, (restored.uiEffect.first() as BookReadEffect.Failed).operation)
        assertNull(restored.uiState.value.shelf)
    }

    @Test
    fun `旧路由或重建快照只有地址时不能恢复同址的任意条目`() {
        val intent = Intent().putExtra(RouteArgs.RESUME_NOTE_URL, "book")
        assertNull(intent.readerEntry())
        val saved = android.os.Bundle().apply { putString("book", "book") }
        intent.putExtra(RouteArgs.ENTRY_ID, "other")
        assertNull(intent.readerEntry(saved))
        assertEquals(BookReadIntent.OpenFromStore("book", "other"), intent.readerEntry())
    }

    @Test
    fun `重建时即使没有可保存的章节也不能打开同地址的另一条入架记录`() = runTest {
        val gateway = RecordingReaderGateway().apply { detailShelf = shelf.copy(entryId = "replacement") }
        val old = reader(gateway)
        old.dispatch(BookReadIntent.AdoptBook(shelf.copy(chapterList = emptyList())))
        val restored = reader(gateway)
        restored.dispatch(checkNotNull(Intent().readerEntry(old.savedEntry())))
        runCurrent()
        assertNull(restored.uiState.value.shelf)
        assertEquals(ReaderOperation.OPEN, (restored.uiEffect.first() as BookReadEffect.Failed).operation)
    }

    @Test
    fun `新入口打开另一本书后 忽略上一本书的换源结果`() = runTest {
        val finish = CompletableDeferred<BookShelfEntity>()
        val reader = reader(object : ReaderSessionGateway by RecordingReaderGateway() {
            override suspend fun switchSource(shelf: BookShelfEntity, target: SearchBookEntity) =
                withContext(NonCancellable) { Result.success(finish.await()) }
        })
        reader.dispatch(BookReadIntent.AdoptBook(shelf))
        val target = SearchBookEntity(noteUrl = "replacement", tag = "source")
        val request = BookReadIntent.SwitchSource(reader.uiState.value.requestId, target)
        reader.dispatch(request)
        runCurrent()
        assertEquals("replacement", reader.uiState.value.switchingTo)
        reader.dispatch(BookReadIntent.AdoptBook(shelf.copy(noteUrl = "other", entryId = "new")))
        finish.complete(shelf.copy(noteUrl = "replacement", entryId = "target"))
        reader.dispatch(request)
        runCurrent()
        assertEquals("other", reader.uiState.value.shelf?.noteUrl)
        assertNull(reader.uiState.value.switchingTo)
    }

    @Test
    fun `重开换源面板清除旧错误，重试成功后采用新条目并提示原章`() = runTest {
        val failure = IOException("目录读取失败")
        val replacement = shelf.copy(noteUrl = "replacement", entryId = "target")
        val reader = reader(object : ReaderSessionGateway by RecordingReaderGateway() {
            override suspend fun switchSource(shelf: BookShelfEntity, target: SearchBookEntity) =
                if (target.noteUrl == replacement.noteUrl) Result.success(replacement) else Result.failure(failure)
        })
        reader.dispatch(BookReadIntent.AdoptBook(shelf))
        reader.dispatch(BookReadIntent.UpdateProgress(4, 0))
        val id = reader.uiState.value.requestId
        reader.dispatch(BookReadIntent.SwitchSource(id, SearchBookEntity(noteUrl = "failed")))
        runCurrent()
        assertEquals(failure, reader.uiState.value.switchFailure)
        assertEquals(shelf.noteUrl, reader.uiState.value.shelf?.noteUrl)
        reader.dispatch(BookReadIntent.OpenSourceSwitch)
        runCurrent()
        assertNull(reader.uiState.value.switchFailure)
        reader.dispatch(BookReadIntent.SwitchSource(id, SearchBookEntity(noteUrl = "replacement")))
        val effect = reader.uiEffect.first()
        assertEquals(BookReadEffect.SourceSwitched(reader.uiState.value.requestId, 4), effect)
        assertEquals(replacement.entryId, reader.uiState.value.shelf?.entryId)
        assertNull(reader.uiState.value.switchFailure)
    }

    @Test
    fun `下载入口拒绝同址重加的条目且离页不会把旧进度交给它`() = runTest {
        val gateway = RecordingReaderGateway().apply { row = shelf }
        val reader = reader(gateway)
        reader.dispatch(BookReadIntent.AdoptBook(shelf))
        reader.dispatch(BookReadIntent.UpdateProgress(0, 3))
        reader.dispatch(BookReadIntent.PageDisplayed(page))
        runCurrent()
        gateway.detailShelf = shelf.copy(entryId = "new")
        gateway.row = gateway.detailShelf
        reader.dispatch(BookReadIntent.OpenDownloads)
        val effect = reader.uiEffect.first()
        assertTrue(effect is BookReadEffect.Failed && effect.operation == ReaderOperation.ADD)
        reader.dispatch(BookReadIntent.SaveProgress(page))
        runCurrent()
        assertEquals(shelf.entryId, gateway.saved?.entryId)
    }

    @Test
    fun `在加架等待期间换书不会导航到旧书的下载中心`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val gateway = RecordingReaderGateway().apply { addGate = gate }
        val reader = reader(gateway)
        reader.dispatch(BookReadIntent.AdoptBook(shelf.copy(entryId = "")))
        reader.dispatch(BookReadIntent.OpenDownloads)
        runCurrent()
        assertEquals(shelf.noteUrl, gateway.added?.noteUrl)
        reader.dispatch(BookReadIntent.AdoptBook(shelf.copy(noteUrl = "other", entryId = "")))
        gate.complete(Unit)
        reader.dispatch(BookReadIntent.OpenDownloads)
        val effect = reader.uiEffect.first() as BookReadEffect.OpenDownloads
        assertEquals("other", gateway.added?.noteUrl)
        assertEquals(reader.uiState.value.requestId, effect.requestId)
    }

    @Test
    fun `打开、入架、刷新和保存失败都交给当前宿主`() = runTest {
        val problem = IOException("requested failure")
        val gateway = object : ReaderSessionGateway by RecordingReaderGateway() {
            override suspend fun getBookWithDetails(noteUrl: String): BookShelfEntity = throw problem
            override suspend fun getBookByUrl(noteUrl: String): BookShelfEntity = throw problem
            override suspend fun addToShelf(shelf: BookShelfEntity): BookShelfEntity = throw problem
            override suspend fun refreshChapter(shelf: BookShelfEntity, index: Int, contentRef: String): Unit = throw problem
            override suspend fun saveProgress(shelf: BookShelfEntity): Unit = throw problem
        }
        val reader = reader(gateway)
        suspend fun expectFailure(intent: BookReadIntent, operation: ReaderOperation) {
            reader.dispatch(intent)
            val failure = reader.uiEffect.first() as BookReadEffect.Failed
            assertEquals(operation, failure.operation)
            assertEquals(problem.message, failure.cause?.message)
        }

        expectFailure(BookReadIntent.OpenFromStore("book", shelf.entryId), ReaderOperation.OPEN)
        reader.dispatch(BookReadIntent.AdoptBook(shelf.copy(entryId = "")))
        expectFailure(BookReadIntent.OpenDownloads, ReaderOperation.ADD)
        assertFalse(reader.uiState.value.inShelf)
        expectFailure(BookReadIntent.RefreshCurrentChapter, ReaderOperation.REFRESH)
        reader.dispatch(BookReadIntent.UpdateProgress(0, 3))
        expectFailure(BookReadIntent.SaveProgress(page), ReaderOperation.SAVE)
    }

    @Test
    fun `在打开书架条目尚未就绪时主动退出仍清理对应恢复标记`() = runTest {
        val gate = CompletableDeferred<BookShelfEntity?>()
        val cleared = mutableListOf<Pair<String?, String>>()
        val gateway = object : ReaderSessionGateway by RecordingReaderGateway() {
            override suspend fun getBookWithDetails(noteUrl: String): BookShelfEntity? = gate.await()
            override fun clearReading(noteUrl: String?, entryId: String) {
                cleared += noteUrl to entryId
            }
        }
        val reader = reader(gateway)
        reader.dispatch(BookReadIntent.OpenFromStore("book", "entry-1"))
        runCurrent()
        assertNull(reader.uiState.value.shelf)
        reader.clearReadingMarker()
        assertEquals(listOf("book" to "entry-1"), cleared)
    }
}
