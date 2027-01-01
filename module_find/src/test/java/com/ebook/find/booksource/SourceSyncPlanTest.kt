package com.ebook.find.booksource

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.ebook.api.entity.BookSourceRule
import com.ebook.api.entity.ContentRule
import com.ebook.api.entity.SearchRule
import com.ebook.api.entity.SourceFormat
import com.ebook.api.entity.SourceDefinition
import com.ebook.api.library.LibrarySource
import com.ebook.api.library.libraryDialect
import com.ebook.api.library.LibraryRevisions
import com.ebook.api.library.MockLibrarySync
import com.ebook.api.utils.CoroutineAdapter.ApiException
import com.ebook.api.utils.MockAssets
import com.ebook.api.utils.NetworkModule
import com.ebook.common.analyze.source.SourceCatalog
import com.ebook.common.ui.preview.sampleScriptSource
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SourceSyncPlanTest {
    private val local = FakeBookSourceManager()
    private val remote by lazy {
        val context = ApplicationProvider.getApplicationContext<Context>()
        MockLibrarySync(context, MockAssets(context, NetworkModule.providesNetworkJson()))
    }
    private val plan by lazy { SourceSyncPlan(local, local, SourceImportPlan(local, local), remote) }

    private val native = BookSourceRule(
        name = "甲站", url = "https://source.example",
        searchUrl = "https://source.example/search",
        ruleSearch = SearchRule(list = ".books"),
        ruleContent = ContentRule(content = ".chapter"),
        enabled = false,
    )

    @Test
    fun `单个文件和混合数组导入保留脚本原文字节，相同远端不再升版`() = runTest {
        val script = sampleScriptSource()
        val raw = script.rawJson.replaceFirst("{", """{ "extra": [{"text":"\"},]{"}],""")
        val imports = SourceImportPlan(local, local)
        val stored = remote.saveSource(script.name, script.url, SourceFormat.SCRIPT.libraryDialect, raw, 0)
        for (input in listOf(raw, """[null, [{}], "}", $raw , {}]""")) {
            val items = (imports.parse(input) as SourceImportPlan.ParseResult.Parsed).items
            val item = items.single { it.format == SourceFormat.SCRIPT }
            assertEquals(1, imports.commit(listOf(item)).success)
            assertEquals(raw, local.scriptRawSources()[script.url])
            assertEquals(SourceChange.Same, plan.prepareUpload(script.url, stored))
        }
    }

    @Test
    fun `批量只新增缺失地址，跳过中途出现的同址版本，重试只提交失败项`() = runTest {
        val tags = (1..4).map { "https://site$it.example" }
        tags.forEach { local.addSource(native.copy(url = it)).getOrThrow() }
        remote.saveSource("已有", tags[0], "android", "{}", 0L)
        suspend fun missing() = SourceSyncState(local.observeSources().first(), remote.sources()).missingTags
        val selected = plan.prepareMissing(missing())
        assertEquals(tags.drop(1), selected.tags.toList())

        val requests = mutableListOf<String>()
        val racing = object : LibraryRevisions by remote {
            override suspend fun saveSource(
                name: String, tag: String, dialect: String, ruleJson: String, baseRevision: Long, baseSourceId: Long,
            ): LibrarySource {
                requests.add(tag)
                assertEquals(0L, baseRevision)
                assertEquals(0L, baseSourceId)
                if (tag == tags[1]) remote.saveSource("并发", tag, "android", "{}", 0L)
                if (tag == tags[2]) throw IOException("offline")
                return remote.saveSource(name, tag, dialect, ruleJson, baseRevision, baseSourceId)
            }
        }
        val batch = SourceSyncPlan(local, local, SourceImportPlan(local, local), racing)
        val progress = mutableListOf<Int>()
        val first = batch.uploadMissing(selected, { true }) { progress.add(it) }
        assertEquals(tags.drop(1), requests)
        assertEquals(listOf(1, 2, 3), progress)
        assertEquals(1, first.uploaded)
        assertEquals(1, first.skipped)
        assertEquals(1, first.failed)
        assertTrue(first.firstFailure is IOException)
        assertEquals(listOf(tags[2]), missing())

        val retry = plan.uploadMissing(plan.prepareMissing(missing()), { true }) {}
        assertEquals(1, retry.uploaded)
        assertTrue(missing().isEmpty())
        assertEquals("已有", remote.sources().single { it.tag == tags[0] }.name)
        assertEquals("并发", remote.sources().single { it.tag == tags[1] }.name)
        assertTrue(remote.sources().all { it.revision == 1L })
    }

    @Test
    fun `批量确认后的同址规则变更必须跳过 再次确认才可上传新原文`() = runTest {
        val next = native.copy(url = "https://next.example")
        local.addSource(native).getOrThrow()
        local.addSource(next).getOrThrow()
        val changed = next.copy(searchUrl = "https://next.example/new")
        val sending = object : LibraryRevisions by remote {
            override suspend fun saveSource(
                name: String, tag: String, dialect: String, ruleJson: String, baseRevision: Long, baseSourceId: Long,
            ): LibrarySource {
                if (tag == native.url) local.addSource(changed).getOrThrow()
                return remote.saveSource(name, tag, dialect, ruleJson, baseRevision, baseSourceId)
            }
        }
        val plan = SourceSyncPlan(local, local, SourceImportPlan(local, local), sending)
        val batch = plan.prepareMissing(listOf(native.url, next.url))
        val result = plan.uploadMissing(batch, { true }) {}
        assertEquals(listOf(native.url), remote.sources().map { it.tag })
        assertEquals(1, result.uploaded)
        assertEquals(1, result.skipped)
        assertEquals(1, result.changed)
        val retry = plan.prepareMissing(listOf(next.url))
        assertEquals(1, plan.uploadMissing(retry, { true }) {}.uploaded)
        val uploaded = remote.sources().single { it.tag == next.url }
        assertEquals(local.exportToJson(changed), remote.source(uploaded.id).ruleJson)
    }

    @Test
    fun `批量预览中单条读取异常不阻止其余项确认，失败项恢复后也不能借用本轮确认`() = runTest {
        val next = native.copy(url = "https://next.example")
        local.addSource(native).getOrThrow()
        local.addSource(next).getOrThrow()
        val failure = IOException("暂时无法读取第一条")
        var fail = true
        val catalog = object : SourceCatalog by local {
            override suspend fun getDefinition(url: String): SourceDefinition? {
                if (url == native.url && fail) throw failure
                return local.getDefinition(url)
            }
        }
        val sync = SourceSyncPlan(catalog, local, SourceImportPlan(local, local), remote)
        val selection = sync.prepareMissing(listOf(native.url, next.url))
        fail = false
        val result = sync.uploadMissing(selection, { true }) {}
        assertEquals(listOf(next.url), remote.sources().map { it.tag })
        assertEquals(1, result.uploaded)
        assertEquals(1, result.failed)
        assertEquals(failure, result.firstFailure)
    }

    @Test
    fun `批量预览后脚本仅增加未知字段也要重新确认`() = runTest {
        val script = sampleScriptSource()
        local.addScriptSource(script.rawJson).getOrThrow()
        val batch = plan.prepareMissing(listOf(script.url))
        val changed = script.rawJson.replaceFirst("{", "{\"extra\":\"@js:1+2\",")
        local.addScriptSource(changed).getOrThrow()
        assertEquals(changed, local.scriptRawSources()[script.url])
        val result = plan.uploadMissing(batch, { true }) {}
        assertEquals(1, result.changed)
        assertTrue(remote.sources().isEmpty())
    }

    @Test
    fun `批量在确认后跳过已存在项，账号切换立即停止`() = runTest {
        val script = sampleScriptSource()
        local.addScriptSource(script.rawJson).getOrThrow()
        local.addSource(native).getOrThrow()
        val tags = listOf("https://taken.example", script.url, native.url)
        val change = plan.prepareMissing(tags)
        remote.saveSource("已在", tags[0], "android", "{}", 0L)
        var done = 0
        val error = runCatching {
            plan.uploadMissing(change, { done < 2 }) { done = it }
        }.exceptionOrNull()
        assertTrue(error is CancellationException)
        assertEquals(2, done)
        assertEquals(tags.take(2), remote.sources().map { it.tag })
        assertEquals(script.rawJson, remote.source(remote.sources().last().id).ruleJson)
    }

    @Test
    fun `手动中止批量后不再上传后续书源`() = runTest {
        val tags = listOf("https://a.example", "https://b.example")
        tags.forEach { local.addSource(native.copy(url = it)).getOrThrow() }
        val job = launch {
            plan.uploadMissing(plan.prepareMissing(tags), { true }) { if (it == 1) cancel() }
        }
        job.join()
        assertTrue(job.isCancelled)
        assertEquals(tags.first(), remote.sources().single().tag)
    }

    @Test
    fun `脚本上传保留原文与未知字段，下载先展示警告再落库，往返后相同内容不升版`() = runTest {
        val script = sampleScriptSource()
        val raw = script.rawJson.replace("\"enabled\": true", "\"enabled\": true, \"custom\": \"\\u003cjs\\u003e1+2\\u003c/js\\u003e\"")
        local.addScriptSource(raw).getOrThrow()
        val upload = plan.prepareUpload(script.url, null) as SourceChange.Upload
        assertEquals(0L, upload.revision)
        assertTrue(remote.sources().isEmpty())
        assertTrue(plan.upload(upload))

        val selection = remote.sources().single()
        assertEquals(SourceFormat.SCRIPT.libraryDialect, selection.dialect)
        assertEquals(raw, remote.source(selection.id).ruleJson)
        val other = FakeBookSourceManager()
        val restore = SourceSyncPlan(other, other, SourceImportPlan(other, other), remote)
        val download = restore.prepareDownload(selection) as SourceChange.Download
        assertTrue(other.scriptRawSources().isEmpty())
        assertTrue(ScriptWarning.HAS_EXECUTABLE_CODE in download.preview.scriptWarnings)
        assertTrue(restore.restore(download))
        assertEquals(raw, other.scriptRawSources()[script.url])
        assertEquals(SourceChange.Same, restore.prepareUpload(script.url, selection))
        assertEquals(SourceChange.Same, restore.prepareDownload(selection))
        assertEquals(1L, remote.sources().single().revision)
    }

    @Test
    fun `原生规则重导保留开关，本地预览后发生变更必须重新确认`() = runTest {
        local.addSource(native).getOrThrow()
        val upload = plan.prepareUpload(native.url, null) as SourceChange.Upload
        assertTrue(plan.upload(upload))
        local.removeSource(native.url).getOrThrow()
        val selection = remote.sources().single()
        assertEquals("android", selection.dialect)
        val download = plan.prepareDownload(selection) as SourceChange.Download
        assertFalse(download.preview.willOverwrite)
        local.addSource(native.copy(name = "本机新版本")).getOrThrow()
        assertFalse(plan.restore(download))
        assertEquals("本机新版本", local.rules().single().name)
        val confirmed = plan.prepareDownload(selection) as SourceChange.Download
        assertEquals(SourceFormat.NATIVE, confirmed.preview.overwriteFormat)
        assertTrue(plan.restore(confirmed))
        assertFalse(local.rules().single().enabled)
    }

    @Test
    fun `预览后仅停用脚本源也必须保留本机状态，重新预览后可确认`() = runTest {
        val old = sampleScriptSource(url = native.url)
        local.addScriptSource(old.rawJson).getOrThrow()
        val raw = old.rawJson.replace(old.name, "云端修订")
        val selection = remote.saveSource("云端修订", old.url, SourceFormat.SCRIPT.libraryDialect, raw, 0)
        val download = plan.prepareDownload(selection) as SourceChange.Download
        local.setEnabled(old.url, false)
        assertFalse(local.observeSources().first().single().rule.enabled)

        assertFalse(plan.restore(download))
        assertEquals(old.rawJson, local.scriptRawSources()[old.url])
        assertFalse(local.observeSources().first().single().rule.enabled)
        assertTrue(plan.restore(plan.prepareDownload(selection) as SourceChange.Download))
        assertEquals(raw, local.scriptRawSources()[old.url])
    }

    @Test
    fun `确认时已有同址写入在途，旧下载不能在它提交后覆盖`() = runTest {
        val selection = remote.saveSource(native.name, native.url, "android", local.exportToJson(native), 0)
        val download = plan.prepareDownload(selection) as SourceChange.Download
        val newer = native.copy(name = "设备上的新规则")
        val pending = whileSaving(newer) {
            async(start = CoroutineStart.UNDISPATCHED) { plan.restore(download) }
        }
        assertFalse(pending.await())
        assertEquals(newer, local.rules().single())
    }

    @Test
    fun `排队等待同址写入时换号，即使本机规则没有变化也要取消下载`() = runTest {
        val localRule = native.copy(name = "本机版本")
        local.addSource(localRule).getOrThrow()
        val selection = remote.saveSource(native.name, native.url, "android", local.exportToJson(native), 0)
        val download = plan.prepareDownload(selection) as SourceChange.Download
        var owned = true
        val pending = whileSaving(localRule) {
            async(start = CoroutineStart.UNDISPATCHED) { plan.restore(download) { owned } }
                .also { owned = false }
        }
        assertTrue(runCatching { pending.await() }.exceptionOrNull() is CancellationException)
        assertEquals(localRule, local.rules().single())
    }

    /** 让另一个写入停在提交前，待下载确认已发起再放行。 */
    private suspend fun <T> whileSaving(rule: BookSourceRule, confirm: () -> T): T = coroutineScope {
        val writing = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        local.beforeNextWrite = {
            writing.complete(Unit)
            release.await()
        }
        launch { local.addSource(rule).getOrThrow() }
        writing.await()
        try {
            confirm()
        } finally {
            release.complete(Unit)
        }
    }

    @Test
    fun `服务端并发修改后旧修订不会自动覆盖，重取清单才允许更新`() = runTest {
        val initial = remote.saveSource(native.name, native.url, "android", local.exportToJson(native), 0L)
        local.addSource(native.copy(name = "本机改名")).getOrThrow()
        val pending = plan.prepareUpload(native.url, initial) as SourceChange.Upload
        assertEquals(1L, pending.revision)
        val changed = native.copy(name = "另一台设备")
        remote.saveSource(changed.name, changed.url, "android", local.exportToJson(changed), 1L, initial.id)

        val conflict = runCatching { plan.upload(pending) }.exceptionOrNull() as ApiException
        assertEquals("A0409", conflict.code)
        assertEquals("另一台设备", remote.sources().single().name)
        assertEquals(SourceChange.Changed, plan.prepareDownload(initial))
        val retry = plan.prepareUpload(native.url, remote.sources().single()) as SourceChange.Upload
        assertEquals(2L, retry.revision)
        assertTrue(plan.upload(retry))
        assertEquals("本机改名", remote.sources().single().name)
    }

    @Test
    fun `预览后同地址书源被删除重建即使同为第一版也不能覆盖`() = runTest {
        val initial = remote.saveSource(native.name, native.url, "android", local.exportToJson(native), 0)
        local.addSource(native.copy(name = "旧设备改名")).getOrThrow()
        val pending = plan.prepareUpload(native.url, initial) as SourceChange.Upload
        assertEquals(initial.id, pending.sourceId)
        remote.deleteSource(initial.id, initial.revision)
        val newer = remote.saveSource("新条目", native.url, "android", local.exportToJson(native), 0)
        assertTrue(initial.id != newer.id)
        assertEquals(pending.revision, newer.revision)
        val failure = runCatching { plan.upload(pending) }.exceptionOrNull()
        assertEquals("A0409", (failure as ApiException).code)
        assertEquals(newer, remote.source(newer.id))
    }

    @Test
    fun `历史脚本确认后以原文生成新版本，保留旧版和本机书源，相同内容不再发布`() = runTest {
        val script = sampleScriptSource(url = native.url)
        val raw = script.rawJson.replace("\"enabled\": true", "\"enabled\": true, \"extra\": \"@js:1+2\"")
        val original = remote.saveSource(script.name, native.url, SourceFormat.SCRIPT.libraryDialect, raw, 0)
        remote.saveSource(native.name, native.url, "android", local.exportToJson(native), 1, original.id)
        local.addSource(native).getOrThrow()
        val head = remote.sources().single()
        val change = plan.prepareRevision(head, 1) as SourceChange.Revision
        assertTrue(ScriptWarning.HAS_EXECUTABLE_CODE in change.preview.scriptWarnings)
        assertFalse(change.unchanged)
        assertEquals(2L, remote.source(head.id).revision)
        assertTrue(plan.publishRevision(change) { true })

        val published = remote.sources().single()
        assertEquals(3L, published.revision)
        assertEquals(raw, remote.source(head.id).ruleJson)
        assertEquals(native.name, remote.sourceRevision(head.id, 2).name)
        assertEquals(native, local.rules().single())
        assertTrue(local.scriptRawSources().isEmpty())
        val same = plan.prepareRevision(published, 1) as SourceChange.Revision
        assertTrue(same.unchanged)
        assertFalse(plan.publishRevision(same) { true })
        assertEquals(3L, remote.source(head.id).revision)
    }

    @Test
    fun `只允许同一书源的历史版本，确认期间换号或头版本已变均不写入`() = runTest {
        val first = remote.saveSource(native.name, native.url, "android", local.exportToJson(native), 0)
        val renamed = native.copy(name = "第二版")
        val head = remote.saveSource(renamed.name, native.url, "android", local.exportToJson(renamed), 1, first.id)
        assertEquals(SourceChange.Invalid, plan.prepareRevision(head, 0))
        assertEquals(SourceChange.Invalid, plan.prepareRevision(head, 2))
        assertEquals(SourceChange.Invalid, plan.prepareRevision(head.copy(tag = "other"), 1))
        val change = plan.prepareRevision(head, 1) as SourceChange.Revision

        var reads = 0
        val switched = object : LibraryRevisions by remote {
            override suspend fun source(id: Long): LibrarySource = remote.source(id).also { reads++ }
        }
        val session = SourceSyncPlan(local, local, SourceImportPlan(local, local), switched)
        val cancelled = runCatching { session.publishRevision(change) { reads == 0 } }.exceptionOrNull()
        assertTrue(cancelled is CancellationException)
        assertEquals(1, reads)
        assertEquals(head, remote.source(head.id))
        val third = native.copy(name = "第三版")
        val newer = remote.saveSource(third.name, native.url, "android", local.exportToJson(third), 2, head.id)
        assertFalse(plan.publishRevision(change) { true })
        assertEquals(newer, remote.source(head.id))
    }

    @Test
    fun `恢复在核对最新版本与最终提交之间发生并发写入也不覆盖或重试`() = runTest {
        val first = remote.saveSource(native.name, native.url, "android", local.exportToJson(native), 0)
        val second = native.copy(name = "第二版")
        val head = remote.saveSource(second.name, native.url, "android", local.exportToJson(second), 1, first.id)
        val change = plan.prepareRevision(head, 1) as SourceChange.Revision
        var writes = 0
        val racing = object : LibraryRevisions by remote {
            override suspend fun saveSource(
                name: String, tag: String, dialect: String, ruleJson: String, baseRevision: Long, baseSourceId: Long,
            ): LibrarySource {
                writes++
                assertEquals(2L, baseRevision)
                assertEquals(head.id, baseSourceId)
                val third = native.copy(name = "并发写入")
                remote.saveSource(third.name, native.url, "android", local.exportToJson(third), 2, head.id)
                return remote.saveSource(name, tag, dialect, ruleJson, baseRevision, baseSourceId)
            }
        }
        val action = SourceSyncPlan(local, local, SourceImportPlan(local, local), racing)
        val conflict = runCatching { action.publishRevision(change) { true } }.exceptionOrNull() as ApiException
        assertEquals("A0409", conflict.code)
        assertEquals(1, writes)
        assertEquals("并发写入", remote.source(head.id).name)
    }

    @Test
    fun `换号、过期修订和网络书关联均阻止删除，删除成功仅清除服务器全部版本`() = runTest {
        local.addSource(native).getOrThrow()
        val first = remote.saveSource(native.name, native.url, "android", local.exportToJson(native), 0)
        val renamed = native.copy(name = "第二版")
        val head = remote.saveSource(renamed.name, native.url, "android", local.exportToJson(renamed), 1, first.id)
        val selected = SourceChange.Delete(head)
        val switched = runCatching { plan.delete(selected) { false } }.exceptionOrNull()
        assertTrue(switched is CancellationException)
        assertEquals(head, remote.source(head.id))
        val stale = runCatching { plan.delete(SourceChange.Delete(first)) { true } }.exceptionOrNull() as ApiException
        assertEquals("A0409", stale.code)
        val book = remote.saveLink("甲", "", native.url, native.url + "/book")
        val blocked = runCatching { plan.delete(selected) { true } }.exceptionOrNull() as ApiException
        assertEquals("A0412", blocked.code)
        assertEquals(first, remote.sourceRevision(head.id, 1))
        remote.deleteBook(book.id)
        plan.delete(selected) { true }
        assertTrue(remote.sources().isEmpty())
        val gone = runCatching { remote.sourceRevision(head.id, 1) }.exceptionOrNull() as ApiException
        assertEquals("A0404", gone.code)
        assertEquals(native, local.rules().single())
    }

    @Test
    fun `不接收伪造的归属地址与脚本出身，拒绝把数组按单条恢复`() = runTest {
        val script = sampleScriptSource()
        val badTag = remote.saveSource(script.name, "https://other.example", SourceFormat.SCRIPT.libraryDialect, script.rawJson, 0)
        assertEquals(SourceChange.Invalid, plan.prepareDownload(badTag))
        val badType = remote.saveSource(script.name, script.url, "android", script.rawJson, 0)
        assertEquals(SourceChange.Invalid, plan.prepareDownload(badType))
        val array = remote.saveSource(script.name, script.url, SourceFormat.SCRIPT.libraryDialect, "[${script.rawJson}]", 1, badType.id)
        assertEquals(SourceChange.Invalid, plan.prepareDownload(array))
        assertTrue(local.scriptRawSources().isEmpty())
    }
}
