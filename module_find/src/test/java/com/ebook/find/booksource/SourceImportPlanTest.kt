package com.ebook.find.booksource

import com.ebook.api.entity.BookSourceRule
import com.ebook.api.entity.SourceFormat
import com.ebook.common.ui.preview.SAMPLE_SOURCE_URL
import com.ebook.common.ui.preview.sampleScriptSource
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 用真实编解码和写锁验证混合导入，DAO 可以在预览后注入并发变更。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SourceImportPlanTest {

    private fun planWith(fake: FakeBookSourceManager) =
        SourceImportPlan(fake, fake)

    @Test
    fun `整段读不出书源对象时返回 Unreadable`() = runTest {
        val result = planWith(FakeBookSourceManager()).parse("这不是 JSON")

        assertEquals(SourceImportPlan.ParseResult.Unreadable, result)
    }

    @Test
    fun `数组与单对象都按顶层形态解析并逐条判出身`() = runTest {
        val fake = FakeBookSourceManager()
        val plan = planWith(fake)

        val single = plan.parse(nativeJson(name = "甲站", url = "$SAMPLE_SOURCE_URL/a"))
        assertTrue(single is SourceImportPlan.ParseResult.Parsed)
        val singleItem = (single as SourceImportPlan.ParseResult.Parsed).items.single()
        assertEquals(SourceFormat.NATIVE, singleItem.format)
        assertTrue(singleItem.isValid)

        val mixed = plan.parse(
            "[${nativeJson(name = "乙站", url = "$SAMPLE_SOURCE_URL/b")}, ${sampleScriptSource().rawJson}]"
        )
        assertTrue(mixed is SourceImportPlan.ParseResult.Parsed)
        val items = (mixed as SourceImportPlan.ParseResult.Parsed).items
        assertEquals(listOf(SourceFormat.NATIVE, SourceFormat.SCRIPT), items.map { it.format })
    }

    @Test
    fun `同 URL 已存在时标记将覆盖并带回被覆盖的出身`() = runTest {
        val fake = FakeBookSourceManager(
            initial = listOf(BookSourceRule(name = "旧原生源", url = sampleScriptSource().url))
        )

        val result = planWith(fake).parse(sampleScriptSource().rawJson)

        val item = (result as SourceImportPlan.ParseResult.Parsed).items.single()
        assertTrue("库里同 URL 有原生行，预览必须标将覆盖", item.willOverwrite)
        assertEquals(SourceFormat.NATIVE, item.overwriteFormat)
    }

    @Test
    fun `预览后同址新增或删除只跳过变动项，其余照常导入`() = runTest {
        val deleted = "$SAMPLE_SOURCE_URL/deleted"
        val added = "$SAMPLE_SOURCE_URL/added"
        val stable = "$SAMPLE_SOURCE_URL/stable"
        val fake = FakeBookSourceManager(listOf(BookSourceRule(name = "甲", url = deleted)))
        val plan = planWith(fake)
        val json = listOf(added, deleted, stable).joinToString(prefix = "[", postfix = "]") { nativeJson("导入", it) }
        val items = (plan.parse(json) as SourceImportPlan.ParseResult.Parsed).items
        fake.addSource(BookSourceRule(name = "本地", url = added)).getOrThrow()
        fake.removeSource(deleted).getOrThrow()

        val result = plan.commit(items)

        assertEquals(mapOf(added to "本地", stable to "导入"), fake.rules().associate { it.url to it.name })
        assertEquals(1, result.success)
        assertEquals(0, result.overwritten)
        assertEquals(2, result.failed)
        assertEquals(2, result.conflicts)
        assertTrue(result.failures.isEmpty())
    }

    @Test
    fun `只覆盖确认过的同址行，写入失败时继续处理混合包`() = runTest {
        val native = "$SAMPLE_SOURCE_URL/old"
        val failing = "$SAMPLE_SOURCE_URL/fail"
        val script = sampleScriptSource()
        val fake = FakeBookSourceManager(listOf(BookSourceRule(name = "旧站", url = native)))
        fake.failingAddUrls = setOf(failing)
        val plan = planWith(fake)
        val json = """[${nativeJson("新站", native)}, {}, ${nativeJson("失败", failing)}, ${script.rawJson}]"""
        val items = (plan.parse(json) as SourceImportPlan.ParseResult.Parsed).items

        val result = plan.commit(items)

        assertEquals(2, result.success)
        assertEquals(1, result.overwritten)
        assertEquals(2, result.failed)
        assertEquals(0, result.conflicts)
        assertEquals(1, result.failures.size)
        assertEquals("新站", fake.rules().single().name)
        assertEquals(items.last().scriptRawJson, fake.scriptRawSources()[script.url])
    }

    private fun nativeJson(name: String, url: String): String = """
        {
          "name": "$name",
          "url": "$url",
          "searchUrl": "$url/search?q={{key}}",
          "ruleSearch": { "list": ".item" },
          "ruleContent": { "content": ".content" }
        }
    """.trimIndent()
}
