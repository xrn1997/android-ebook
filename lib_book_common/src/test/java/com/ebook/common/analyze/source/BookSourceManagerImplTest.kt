package com.ebook.common.analyze.source

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.ebook.api.entity.BookSourceRule
import com.ebook.api.entity.FindRule
import com.ebook.api.entity.KindItem
import com.ebook.api.entity.SourceDefinition
import com.ebook.api.entity.SourceFormat
import com.ebook.db.dao.BookSourceDao
import com.ebook.db.entity.BookShelfEntity
import com.ebook.db.entity.BookSourceEntity
import com.ebook.db.entity.LibraryEntity
import com.ebook.db.entity.SearchBookEntity
import com.ebook.db.entity.WebChapterEntity
import com.ebook.source.analyze.AggregateSearchEvent
import com.ebook.source.analyze.BookParser
import com.ebook.source.analyze.JsoupBookParser
import com.ebook.source.analyze.ScriptBookParser
import com.ebook.source.script.ScriptRuleParseException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BookSourceManagerImplTest {

    private companion object {
        /** 单源用例的主源地址：零内置源下它就是「用户导入的第一条」，因而也就是现算出的默认源 */
        const val PRIMARY_URL = "https://primary.example"

        /** 单源用例里后导入的那条源（默认源回落与清单排序用例的第二条） */
        const val SECOND_URL = "https://second.example"

        /** 聚合搜索那组用例的两条源（URL 字典序即断言里的排序序） */
        const val SOURCE_A = "https://a.example"
        const val SOURCE_B = "https://b.example"

        /** 脚本书源用例的源地址：独占一张「只有脚本行」的表 */
        const val SCRIPT_URL = "https://script.example"
    }

    private lateinit var context: Context
    private lateinit var dao: FakeBookSourceDao

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        dao = FakeBookSourceDao()
    }

    /** 被测对象；[sourceDao] 单独传，便于同一用例里放第二个「库」（模拟二次启动） */
    private fun newManager(sourceDao: BookSourceDao = dao) =
        BookSourceManagerImpl(context, sourceDao, OkHttpClient())

    // region SourceBinding：四档取源结果

    @Test
    fun `resolveSource 对本地书返回 Local`() = runTest {
        assertSame(SourceBinding.Local, newManager().resolveSource(BookShelfEntity.LOCAL_TAG))
    }

    @Test
    fun `resolveSource 对空白与库中无行返回 Missing`() = runTest {
        val manager = newManager()

        assertEquals(SourceBinding.Missing(""), manager.resolveSource(""))
        assertEquals(SourceBinding.Missing(PRIMARY_URL), manager.resolveSource(PRIMARY_URL))
    }

    @Test
    fun `resolveSource 对坏原生行返回 Broken`() = runTest {
        dao.seed(
            BookSourceEntity(
                url = PRIMARY_URL,
                name = "坏行",
                ruleJson = "{not-json",
                format = "native",
            )
        )

        val binding = newManager().resolveSource(PRIMARY_URL)

        assertTrue("坏行必须与缺失分开：实际 $binding", binding is SourceBinding.Broken)
    }


    @Test
    fun `resolveSource 对原生行返回缓存中的同一个 parser`() = runTest {
        dao.seed(entityOf(rule(PRIMARY_URL), addedAt = 1))
        val manager = newManager()

        val first = manager.resolveSource(PRIMARY_URL)
        val second = manager.resolveSource(PRIMARY_URL)

        assertTrue(first is SourceBinding.Found)
        assertTrue(second is SourceBinding.Found)
        assertSame((first as SourceBinding.Found).parser, (second as SourceBinding.Found).parser)
    }

    // endregion

    private fun newManagerWithParserFactory(
        sourceDao: BookSourceDao = dao,
        parserFactory: (SourceDefinition) -> BookParser,
    ) = BookSourceManagerImpl(context, sourceDao, OkHttpClient(), parserFactory = parserFactory)

    /**
     * 现算当前默认源（订阅面首值）；零启用行时为 null。
     *
     * 默认源已**没有同步读面**（同步出口必然要求随包资产或第二份内存缓存），所以「谁是当前默认源」
     * 这个断言在所有用例里都只能走这条挂起路径，别再想一步到位的同步属性。
     */
    private suspend fun currentDefault(manager: BookSourceManager): SourceDefinition? =
        manager.observeDefaultSource().first()

    private fun nativeOnlyFactory(newParser: (BookSourceRule) -> BookParser): (SourceDefinition) -> BookParser =
        { definition ->
            when (definition) {
                is SourceDefinition.Native -> newParser(definition.rule)
                is SourceDefinition.Script -> throw AssertionError(
                    "这组用例只装原生行：脚本行走到工厂说明候选集形状与用例假设不符（脚本源参与聚合已在 2d 落地）",
                )
            }
        }

    private fun rule(url: String, name: String = "源<$url>", enabled: Boolean = true, weight: Int = 0) =
        BookSourceRule(name = name, url = url, enabled = enabled, weight = weight)

    /**
     * 造一行落库实体。
     *
     * 应用不随包携带书源，行的一切实情只住在列上：`addedAt` 必须由调用方给（覆盖导入要沿用旧行时刻），
     * 别无 `isUserImported` 之类的身份位——表里每一行都是用户导入的，任何一行都可删。
     */
    private fun entityOf(rule: BookSourceRule, addedAt: Long) = BookSourceEntity(
        url = rule.url,
        name = rule.name,
        ruleJson = Json.encodeToString(BookSourceRule.serializer(), rule),
        enabled = rule.enabled,
        weight = rule.weight,
        group = rule.group,
        addedAt = addedAt,
    )

    // region 零源与默认源

    /**
     * 零源是本应用**出厂即是的常态**（不随包携带任何书源，见类 KDoc）：空表即空清单，
     * 订阅面必须发 null 让页面进引导态，而不是让用户对着永远加载不出来的空白页。
     */
    @Test
    fun `零源时清单为空且默认源为 null`(): Unit = runTest {
        val manager = newManager()

        assertTrue(manager.getAllSources().isEmpty())
        assertNull("没有任何启用源时订阅面必须发 null，页面据此进引导态", manager.observeDefaultSource().first())
    }

    @Test
    fun `先导入的默认源不会被排序更靠前的源抢走`() = runTest {
        val manager = newManager()
        manager.addSource(rule(PRIMARY_URL, weight = 5)).getOrThrow()
        manager.addSource(rule(SECOND_URL, weight = 1)).getOrThrow()
        assertEquals(PRIMARY_URL, currentDefault(newManager())?.sourceUrl)
    }

    /**
     * 删除不再有身份保护：表里每一行都是用户导入的，所以任意一行都可删。
     * 删掉最后一行即回到零源态，订阅面必须跟着发 null（否则书城还指着一个已经删掉的源）。
     */
    @Test
    fun `任意一条源都可删除`(): Unit = runTest {
        val manager = newManager()
        manager.addSource(rule("https://a.example"))

        assertTrue(manager.removeSource("https://a.example").isSuccess)

        assertTrue(manager.getAllSources().isEmpty())
        assertNull(manager.observeDefaultSource().first())
    }

    // endregion
    // region 增删改

    @Test
    fun `addSource 新 URL 落库`(): Unit = runTest {
        val manager = newManager()

        assertTrue(manager.addSource(rule("https://new.example")).isSuccess)

        val row = dao.getByUrl("https://new.example")!!
        assertEquals("源<https://new.example>", row.name)
    }

    /**
     * REPLACE 整行替换会把未回填的列一起吃实体默认值，`addedAt` 就是其中一个：
     * 它是列表排序的次级键、也是管理页「导入时间」展示的来源，覆盖一次导入就刷成今天等于把用户的
     * 列表位置与历史一起抹掉。故 addSource 必须先把旧行的 `addedAt` 读出来带过去。
     */
    @Test
    fun `addSource 覆盖既有行时保持原入库时间`(): Unit = runTest {
        dao.seed(entityOf(rule(PRIMARY_URL), addedAt = 1L))
        val manager = newManager()

        assertTrue(manager.addSource(rule(PRIMARY_URL, name = "改过的源")).isSuccess)

        val row = dao.getByUrl(PRIMARY_URL)!!
        assertEquals("改过的源", row.name)
        assertEquals("REPLACE 会把 addedAt 吃成当前时间，列表位置与导入时间展示都被刷新", 1L, row.addedAt)
    }

    @Test
    fun `addSource 拒绝空白 URL`(): Unit = runTest {
        val manager = newManager()

        val failure = manager.addSource(rule(url = "  ", name = "没地址")).exceptionOrNull()

        assertTrue(failure is IllegalArgumentException)
        assertTrue(dao.stored().isEmpty())
    }

    /**
     * 删除的失败成因**只剩一条**：这行本就不存在。表里没有受保护的行（应用不随包携带书源），
     * 所以这里不再断言「内置源删不掉」，但要钉住失败话术仍分得清——曾经的实现会拿
     * 「不可删除」去答一个不存在的 URL，用户照着话术找不到任何可操作的东西。
     */
    @Test
    fun `removeSource 对不存在的 URL 报不存在`(): Unit = runTest {
        val manager = newManager()
        manager.addSource(rule("https://user.example"))

        assertTrue(manager.removeSource("https://user.example").isSuccess)
        assertNull(dao.getByUrl("https://user.example"))

        val missingFailure = manager.removeSource("https://never.imported").exceptionOrNull()!!
        assertTrue("不存在的 URL 该报「不存在」而不是别的成因", missingFailure.message!!.contains("不存在"))
    }

    @Test
    fun `禁用默认源后回落，重启并重新启用旧源也不抢回选择`(): Unit = runTest {
        val manager = newManager()
        // 第一条导入即默认源（SP 记下它），第二条只是备用
        manager.addSource(rule(PRIMARY_URL))
        manager.addSource(rule(SECOND_URL, weight = 5))
        assertEquals(PRIMARY_URL, currentDefault(manager)?.sourceUrl)

        manager.setEnabled(PRIMARY_URL, false)

        assertEquals("SP 命中已禁用行 → 回落到第一条启用行", SECOND_URL, currentDefault(manager)?.sourceUrl)
        val restarted = newManager()
        restarted.setEnabled(PRIMARY_URL, true)
        assertEquals(SECOND_URL, currentDefault(restarted)?.sourceUrl)
        assertTrue((currentDefault(manager) as SourceDefinition.Native).rule.enabled)
    }

    @Test
    fun `启用其它源不会抢走默认源`(): Unit = runTest {
        val manager = newManager()
        manager.addSource(rule(PRIMARY_URL))
        manager.addSource(rule(SECOND_URL, weight = 5))
        manager.setEnabled(SECOND_URL, false)

        manager.setEnabled(SECOND_URL, true)

        assertEquals(
            "SP 仍记着 PRIMARY_URL，重新启用别的源不该改写默认源",
            PRIMARY_URL,
            currentDefault(manager)?.sourceUrl,
        )
    }

    @Test
    fun `全部禁用后默认源为空，重新启用即恢复`(): Unit = runTest {
        val manager = newManager()
        manager.addSource(rule(PRIMARY_URL))

        manager.setEnabled(PRIMARY_URL, false)

        assertNull("零启用行即零默认源，订阅面必须给 null（页面据此进引导态）", currentDefault(manager))

        manager.setEnabled(PRIMARY_URL, true)

        assertEquals("启用完必须立刻有可用默认源，否则用户仍是无源可用", PRIMARY_URL, currentDefault(manager)?.sourceUrl)
        assertNotNull(
            "清空-恢复不该打断解析链路：按 URL 仍取到 parser",
            manager.parserOrThrow(PRIMARY_URL),
        )
    }

    @Test
    fun `无可用默认源时新导入的启用源直接顶上`(): Unit = runTest {
        val manager = newManager()
        manager.addSource(rule(PRIMARY_URL))
        manager.setEnabled(PRIMARY_URL, false)
        assertNull(currentDefault(manager))

        assertTrue(manager.addSource(rule("https://fresh.example")).isSuccess)

        assertEquals("https://fresh.example", currentDefault(manager)?.sourceUrl)
    }

    @Test
    fun `重建后保留用户选择，忽略不存在的目标`() = runTest {
        val manager = newManager()
        manager.addSource(rule(PRIMARY_URL))
        manager.addSource(rule("https://default.example", weight = 8))

        manager.setDefaultSource("https://default.example")

        assertEquals("https://default.example", currentDefault(manager)?.sourceUrl)

        manager.setDefaultSource("https://not.in.db")
        assertEquals("库里没有的行不该把默认源指向空气", "https://default.example", currentDefault(manager)?.sourceUrl)
        assertEquals("https://default.example", currentDefault(newManager())?.sourceUrl)
    }

    @Test
    fun `把禁用源设为默认源时顺带启用它`(): Unit = runTest {
        // 不变式「默认源永不为禁用态」：不启用就会被回落规则换掉，用户表现为「点了没换」
        val manager = newManager()
        manager.addSource(rule("https://off.example"))
        manager.setEnabled("https://off.example", false)

        manager.setDefaultSource("https://off.example")

        assertTrue((currentDefault(manager) as SourceDefinition.Native).rule.enabled)
        assertTrue(dao.getByUrl("https://off.example")!!.enabled)
    }

    // endregion
    // region parser 缓存

    @Test
    fun `另一源取数期间删除已提交即使页面退出也不能再解析旧源`() = runTest {
        val reading = CompletableDeferred<Unit>()
        val deleted = CompletableDeferred<Unit>()
        val delayed = object : BookSourceDao by dao {
            override suspend fun getByUrl(url: String): BookSourceEntity? {
                if (url == SECOND_URL) {
                    reading.complete(Unit)
                    awaitCancellation()
                }
                return dao.getByUrl(url)
            }

            override suspend fun deleteByUrl(url: String): Int {
                check(dao.deleteByUrl(url) == 1)
                deleted.complete(Unit)
                awaitCancellation()
            }
        }
        val manager = BookSourceManagerImpl(context, delayed, OkHttpClient())
        manager.addSource(BookSourceRule(name = "A", url = PRIMARY_URL)).getOrThrow()
        assertTrue(manager.resolveSource(PRIMARY_URL) is SourceBinding.Found)
        val other = launch { manager.resolveSource(SECOND_URL) }
        reading.await()
        val deletion = launch {
            manager.removeSource(PRIMARY_URL)
            error("页面退出必须向上传递取消")
        }
        deleted.await()
        deletion.cancelAndJoin()
        other.cancelAndJoin()
        assertNull(dao.getByUrl(PRIMARY_URL))
        assertTrue(manager.resolveSource(PRIMARY_URL) is SourceBinding.Missing)
    }

    @Test
    fun `覆盖默认源规则后解析器和发现缓存版本一起更新`() = runTest {
        val manager = newManager()
        val url = "https://a.example"
        manager.addSource(rule(url, name = "旧名")).getOrThrow()
        val old = manager.bindingOrThrow(url)
        manager.addSource(rule(url, name = "新名")).getOrThrow()
        val fresh = manager.bindingOrThrow(url)

        assertNotSame(old.parser, fresh.parser)
        assertTrue(old.ruleVersion != fresh.ruleVersion)
    }

    @Test
    fun `删除书源后其 parser 缓存被清空`(): Unit = runTest {
        val manager = newManager()
        manager.addSource(rule("https://gone.example"))
        assertNotNull(manager.parserOrThrow("https://gone.example"))

        assertTrue(manager.removeSource("https://gone.example").isSuccess)

        assertTrue(manager.resolveSource("https://gone.example") is SourceBinding.Missing)
    }

    @Test
    fun `parser 缓存最多保留三个并按访问顺序淘汰最久未用源`(): Unit = runTest {
        val manager = newManager()
        val urls = (1..4).map { "https://lru$it.example" }
        urls.forEach { manager.addSource(rule(it)).getOrThrow() }

        val p1 = manager.parserOrThrow(urls[0])
        val p2 = manager.parserOrThrow(urls[1])
        val p3 = manager.parserOrThrow(urls[2])
        assertSame(p1, manager.parserOrThrow(urls[0])) // 刷新 u1，使 u2 成为最久未用
        manager.parserOrThrow(urls[3])

        assertSame(p1, manager.parserOrThrow(urls[0]))
        assertSame(p3, manager.parserOrThrow(urls[2]))
        assertNotSame(p2, manager.parserOrThrow(urls[1]))
    }

    @Test
    fun `修改启用状态后旧 parser 缓存失效`(): Unit = runTest {
        val manager = newManager()
        manager.addSource(rule(PRIMARY_URL)).getOrThrow()
        val before = manager.parserOrThrow(PRIMARY_URL)

        manager.setEnabled(PRIMARY_URL, false)

        assertNotSame(before, manager.parserOrThrow(PRIMARY_URL))
    }

    @Test
    fun `本地停用脚本源后预览同原文不判为未变化`(): Unit = runTest {
        val manager = newManager()
        val raw = """{"bookSourceUrl":"$PRIMARY_URL","bookSourceName":"脚本甲","enabled":true}"""
        manager.addScriptSource(raw).getOrThrow()
        val def = SourceDefinition.Script(raw, name = "脚本甲", url = PRIMARY_URL)
        assertTrue(manager.previewImport(def).unchanged)

        manager.setEnabled(PRIMARY_URL, false)

        assertFalse(manager.previewImport(def).unchanged)
    }

    // endregion
    // region 读取容错

    @Test
    fun `脏行解码失败只跳过该行，不带走整份清单`(): Unit = runTest {
        val manager = newManager()
        dao.seed(entityOf(rule(PRIMARY_URL), addedAt = 1L))
        dao.seed(BookSourceEntity(url = "https://broken.example", name = "坏行", ruleJson = "{ 这不是合法 JSON"))

        assertEquals("一行脏数据不该把整个书源列表打成空", listOf(PRIMARY_URL), manager.getAllSources().map { it.url })
    }

    @Test
    fun `实体列覆盖规则里的同名字段，库里禁用即禁用`(): Unit = runTest {
        val manager = newManager()
        // rule_json 说 enabled=true / weight=0，实体列说 enabled=false / weight=7
        dao.seed(
            entityOf(rule("https://split.example"), addedAt = 3L)
                .copy(enabled = false, weight = 7)
        )

        val split = manager.getAllSources().first { it.url == "https://split.example" }

        assertFalse("库里禁用、内存 rule 却说启用 —— 视图与真值分裂", split.enabled)
        assertEquals(7, split.weight)
        assertEquals("源<https://split.example>", split.name)
        val listed = manager.observeSources().first().single { it.rule.url == "https://split.example" }
        assertFalse("清单条目的展示规则同样按实体列给启用态", listed.rule.enabled)
        assertTrue(
            "observeSources 带禁用行；按 enabled 过滤后的清单（书城切换器口径）不得含它",
            manager.observeSources().first()
                .filter { it.rule.enabled }
                .none { it.rule.url == "https://split.example" },
        )
    }

    @Test
    fun `禁用中的源仍可按 URL 取到 parser，归属不被切断`(): Unit = runTest {
        val manager = newManager()
        manager.addSource(rule("https://off.example"))
        manager.setEnabled("https://off.example", false)

        assertNotNull(manager.parserOrThrow("https://off.example"))
        assertFalse(
            "禁用不切断归属：这行仍在规则类型化读面里（只是 enabled=false）",
            manager.getAllSources().first { it.url == "https://off.example" }.enabled,
        )
    }

    // endregion
    // region 脚本书源（format=script 行）

    private val scriptRuleJson = """{"bookSourceName":"脚本测试源","bookSourceUrl":"$SCRIPT_URL"}"""

    private val communityScriptRuleJson = """
        {
          "bookSourceUrl": "$SCRIPT_URL",
          "bookSourceName": "脚本测试源",
          "bookSourceGroup": "社区",
          "bookSourceType": 0,
          "bookSourceComment": "仅用于单测",
          "customOrder": 0,
          "enabled": true,
          "enabledCookieJar": true,
          "weight": null,
          "lastUpdateTime": "2026-09-01 00:00:00",
          "respondTime": 180000,
          "userAgent": "Mozilla/5.0",
          "headers": [
            {"key": "User-Agent", "value": "Mozilla/5.0"}
          ],
          "searchUrl": "/search.php?keyword={{key}}&page={{page}}",
          "bookUrlPattern": ".*${'$'}/book/[0-9]+.*",
          "ruleSearch": {
            "bookList": "class.bookbox",
            "name": "class.bookname a@text",
            "bookUrl": "class.bookname a@href",
            "checkKey": "bookid=([0-9]+)"
          },
          "ruleBookInfo": {
            "name": "class.name@tag.h1@text",
            "author": "class.writer a@text",
            "coverUrl": "class.cover img@src",
            "tocUrl": "class.intro a.0@href",
            "lastChapter": "class.chapter a.0@text"
          },
          "ruleToc": {
            "chapterList": "class.listmain dd",
            "chapterName": "a@text",
            "chapterUrl": "a@href",
            "nextTocUrl": ["id.next", "text.下一页@href"]
          },
          "ruleContent": {
            "content": "id.content@textNodes",
            "title": "class.content_title@text",
            "nextContentUrl": "text.下一页@href",
            "replaceRegex": "##\\s*[章节卷].*",
            "imageRule": {"image": "tag.img@src"}
          },
          "ruleExplore": {
            "bookList": "class.bookbox",
            "name": "class.bookname a@text",
            "bookUrl": "class.bookname a@href"
          }
        }
    """.trimIndent()

    private fun assertNativeDecodeThrows(json: String, expectedPath: String) {
        val failure = runCatching {
            storageJson.decodeFromString(BookSourceRule.serializer(), json)
        }.exceptionOrNull()
        assertNotNull("前提：这份社区 JSON 按原生规则解要抛（$expectedPath）", failure)
        assertTrue(
            "前提：抛点应在 $expectedPath，实际消息：${failure?.message?.take(200)}",
            failure?.message?.contains(expectedPath) == true,
        )
    }

    private fun seedScriptRow(
        url: String = SCRIPT_URL,
        ruleJson: String = scriptRuleJson,
        enabled: Boolean = true,
    ) {
        dao.seed(
            BookSourceEntity(
                url = url,
                name = "脚本测试源",
                ruleJson = ruleJson,
                format = SourceFormat.SCRIPT.raw,
                enabled = enabled,
            )
        )
    }

    @Test
    fun `script 行出现在 observeSources 清单里且带 SCRIPT 出身`() = runTest {
        seedScriptRow()
        val manager = newManager()

        val item = manager.observeSources().first().single { it.rule.url == SCRIPT_URL }

        assertEquals(SourceFormat.SCRIPT, item.format)
        assertEquals("脚本测试源", item.rule.name)
        assertTrue("禁用开关要能对上库里的真值", item.rule.enabled)
    }

    @Test
    fun `脚本行的 rule_json 与原生类型冲突时仍在清单里且仍能取到桩`() = runTest {
        // 前置条件：这份样本按原生规则解**必然抛**，且两处同名不同形的键各抛一次。
        // 不钉这一步就分不清「清单里看不见」是「解码抛异常丢行」还是「解出一条空规则」，根因会糊。
        assertNativeDecodeThrows(communityScriptRuleJson, "$.weight")
        assertNativeDecodeThrows(communityScriptRuleJson.replace("\"weight\": null,", ""), "$.headers")
        seedScriptRow(ruleJson = communityScriptRuleJson)
        val manager = newManager()

        val item = manager.observeSources().first().single { it.rule.url == SCRIPT_URL }
        assertEquals(SourceFormat.SCRIPT, item.format)
        // 展示字段全部来自实体列（rule_json 根本没被解）
        assertEquals("脚本测试源", item.rule.name)
        assertEquals(SCRIPT_URL, item.rule.url)
        assertTrue(item.rule.enabled)
        assertEquals(
            "展示用 rule 是空壳：没有选择器，页面必须先看 format 再决定渲染什么",
            "",
            item.rule.ruleContent.content,
        )
        assertEquals(SourceFormat.SCRIPT.raw, dao.getByUrl(SCRIPT_URL)?.format)

        assertTrue(
            "看不见 ≠ 解得了：这类行的求值仍必须路由到真解析器，而不是 null（null 在链路上是「书源已失效」）",
            manager.parserOrThrow(SCRIPT_URL) is ScriptBookParser,
        )
        assertEquals(
            "本修复不放宽规则类型化读面的格式边界，否则调用方会拿这条空壳规则去发请求",
            emptyList<BookSourceRule>(),
            manager.getAllSources(),
        )
    }

    @Test
    fun `坏脚本能按归属找到解析器，直到求值才报告规则解析失败`() = runTest {
        seedScriptRow(ruleJson = """{"bookSourceUrl":}""")
        val parser = newManager().parserOrThrow(SCRIPT_URL)
        val failure = runCatching { parser.searchBook("都市", 1) }.exceptionOrNull()
        assertTrue("取源成功后才应在搜索时报规则解析失败，实际为 $failure", failure is ScriptRuleParseException)
    }

    @Test
    fun `script 行不进入规则类型化读面但仍是表里的一行`(): Unit = runTest {
        seedScriptRow()
        val manager = newManager()

        assertEquals("getAllSources 只给原生规则", emptyList<BookSourceRule>(), manager.getAllSources())

        val item = manager.observeSources().first().single { it.rule.url == SCRIPT_URL }
        assertEquals(
            "脚本行仍是表里的一行：条目面（管理页）必须看得见它，才禁用得了、删得掉",
            SourceFormat.SCRIPT,
            item.format,
        )
        assertEquals("脚本测试源", item.rule.name)

        assertNotNull("行必须留在库里——原始规则已导入，待引擎升级后自动生效", dao.getByUrl(SCRIPT_URL))
        assertEquals(SourceFormat.SCRIPT.raw, dao.getByUrl(SCRIPT_URL)?.format)
    }

    /**
     * 2e 反转：脚本行**有**当默认源的资格。
     * 载体是 [SourceDefinition.Script]（展示信息来自实体列），按 URL 取 parser 仍是真解析器——
     * 「被立为默认源」不改变求值路由，改变的只是书城把它当基准。
     * 默认源如今只剩订阅面一个出口（每次现算），所以断言就落在这一个面上。
     */
    @Test
    fun `只有脚本行时它被立为默认源且载体是 Script`(): Unit = runTest {
        seedScriptRow()
        val manager = newManager()

        val observed = manager.observeDefaultSource().first()
        assertTrue("唯一启用行是脚本行，它必须被立为默认源，实际 $observed", observed is SourceDefinition.Script)
        assertEquals(SCRIPT_URL, observed?.sourceUrl)
        assertEquals("展示名来自实体列", "脚本测试源", observed?.displayName)
        assertTrue(
            "立为默认源不改变求值路由：按 URL 仍是真解析器",
            manager.parserOrThrow(SCRIPT_URL) is ScriptBookParser,
        )
    }

    @Test
    fun `setDefaultSource 指向脚本行时生效且 SP 同步`(): Unit = runTest {
        seedScriptRow()
        val manager = newManager()
        manager.addSource(rule("https://native.example", weight = 5))
        manager.setDefaultSource("https://native.example")
        assertEquals("https://native.example", currentDefault(manager)?.sourceUrl)

        manager.setDefaultSource(SCRIPT_URL)

        assertEquals(
            "脚本行是合法的默认源候选：设置必须生效",
            SCRIPT_URL,
            currentDefault(manager)?.sourceUrl,
        )
        assertEquals(SCRIPT_URL, currentDefault(newManager())?.sourceUrl)
    }

    /**
     * 路由走的是 [BookSourceManagerImpl] 唯一的 parser 诞生点（工厂），而不是偷偷 new 一个桩。
     *
     * 「只经本工厂诞生」这条不变式一旦破了，注入假工厂的用例就再也锁不住某条路径的真实构造；
     * 本用例同时钉住原始 JSON **逐字**递出——脚本书源的规则不翻译，一旦被改写就偏离社区格式。
     */
    @Test
    fun `脚本行经工厂诞生且原始 JSON 原样递出`(): Unit = runTest {
        seedScriptRow()
        val seen = mutableListOf<SourceDefinition>()
        val injectedScriptParser = FakeSearchParser(SCRIPT_URL)
        val manager = newManagerWithParserFactory { definition ->
            seen += definition
            when (definition) {
                is SourceDefinition.Script -> injectedScriptParser
                is SourceDefinition.Native -> FakeSearchParser(definition.rule.url)
            }
        }

        assertSame(
            "工厂给什么就诞生什么：格式路由只经 parserFactory 一处，Manager 不在别处偷偷 new 真后端",
            injectedScriptParser,
            manager.parserOrThrow(SCRIPT_URL),
        )

        // 库里只有这一条脚本行，取它 parser 时工厂恰好被叫一次；筛 Script 分支是为了排除任何
        // 「被当成原生行又解一遍规则」的旁路（那时这里会出现 Native 分支的条目）
        val scriptDefinitions = seen.filterIsInstance<SourceDefinition.Script>()
        assertEquals(
            "脚本行只该被路由一次，且必须是 Script 分支而不是又解一遍原生规则",
            1,
            scriptDefinitions.size,
        )
        assertEquals(scriptRuleJson, scriptDefinitions.single().rawJson)
    }

    @Test
    fun `同 URL 改回原生格式后脚本 parser 不残留在缓存里`(): Unit = runTest {
        seedScriptRow()
        val manager = newManager()

        val stub = manager.parserOrThrow(SCRIPT_URL)
        assertTrue("前置条件：先拿到脚本解析器", stub is ScriptBookParser)

        assertTrue(manager.addSource(rule(SCRIPT_URL)).isSuccess)
        val fresh = manager.parserOrThrow(SCRIPT_URL)

        assertTrue("addSource 写的是原生格式且会失效缓存，此处必须换成 JsoupBookParser", fresh is JsoupBookParser)
        assertNotSame(stub, fresh)
    }

    // region 脚本书源导入

    /**
     * 写一条脚本格式的行（URL 用 [SCRIPT_URL]，名称可换）。
     *
     * 消息体只带顶层必需的两个键：`addScriptSource` **不做格式内容校验**（校验与警示归导入 UI），
     * 所以本组用例不需要一份完整的社区 JSON；原样入库这件事由断言里的 `ruleJson` 逐字比较负责。
     */
    private fun scriptSourceJson(name: String = "脚本源A", url: String = SCRIPT_URL) =
        """{"bookSourceName":"$name","bookSourceUrl":"$url"}"""

    /** 带 exploreUrl（JSON 形态）的脚本源 JSON：分类条目读面的用例用 */
    private fun scriptSourceWithExplore(
        name: String = "脚本源A",
        url: String = SCRIPT_URL,
        enabledExplore: Boolean = true,
        exploreUrl: String = """[{"title":"玄幻","url":"/xuanhuan/{{page}}"},{"title":"","url":"/ghost"}]""",
    ) = """{"bookSourceName":"$name","bookSourceUrl":"$url","enabledExplore":$enabledExplore,"exploreUrl":"${exploreUrl.replace("\"", "\\\"")}"}"""

    @Test
    fun `按归属备份给出脚本原文和原生有效列，不偷换成默认书源`(): Unit = runTest {
        val manager = newManager()
        val url = "https://native.example"
        val raw = scriptSourceJson()
        manager.addSource(rule(url)).getOrThrow()
        manager.addScriptSource(raw).getOrThrow()
        manager.setEnabled(url, false)

        assertEquals(SourceDefinition.Script(raw, "脚本源A", SCRIPT_URL), manager.getDefinition(SCRIPT_URL))
        assertEquals(SourceDefinition.Native(rule(url, enabled = false)), manager.getDefinition(url))
        assertEquals(null, manager.getDefinition("https://missing.example"))
    }

    @Test
    fun `addScriptSource 重导同 URL 覆盖原始 JSON`(): Unit = runTest {
        val url = "https://a.example.com"
        val manager = newManager()

        manager.addScriptSource("""{"bookSourceName":"脚本源A","bookSourceUrl":"$url"}""").getOrThrow()
        manager.addScriptSource("""{"bookSourceName":"脚本源A改","bookSourceUrl":"$url"}""").getOrThrow()

        val rows = dao.stored().filter { it.url == url }
        assertEquals("主键 url 命中即 REPLACE，不该多出一行", 1, rows.size)
        assertEquals(
            "社区通常整包重发，重导即更新规则：旧原文必须被换掉",
            """{"bookSourceName":"脚本源A改","bookSourceUrl":"$url"}""",
            rows.single().ruleJson,
        )
        assertEquals("脚本源A改", rows.single().name)
    }

    /**
     * 列保留的取舍（与 [BookSourceManager.addSource] 同构，见其 KDoc 的 REPLACE 陷阱）：
     * 整行 REPLACE 会把未赋值的列一起按实体默认值写回，所以旧行的 `addedAt`（列表位置与「导入时间」
     * 展示）与 `weight`（社区最小模型里没有对应键，冲成 0 就是白丢用户的调整）必须带过来，
     * 「社区 JSON 没写 group 时的旧 group」同理；`name`/`enabled` 由 JSON 说了算（与 addSource 同口径）。
     */
    @Test
    fun `addScriptSource 覆盖既有行时保留入库时间与权重`(): Unit = runTest {
        dao.seed(entityOf(rule("https://native.example"), addedAt = 1L).copy(weight = 42, group = "自定义组"))
        val manager = newManager()

        manager.addScriptSource(scriptSourceJson(name = "脚本化源", url = "https://native.example")).getOrThrow()

        val row = dao.getByUrl("https://native.example")!!
        assertEquals("列表位置与「导入时间」展示都挂在 addedAt 上", 1L, row.addedAt)
        assertEquals("社区最小模型里没有权重字段，旧行的用户调整不该被冲成 0", 42, row.weight)
        assertEquals("JSON 未声明 bookSourceGroup 时沿用旧行，不该悄悄换成默认分组", "自定义组", row.group)
        assertEquals(SourceFormat.SCRIPT.raw, row.format)
    }

    /**
     * 失败形态与 [BookSourceManager.addSource] 对齐（C4）：**带消息的 [IllegalArgumentException]**、
     * 不抛进调用方栈、且失败不留行。Task 9 的导入 UI 直接把 `message` 渲染给用户，
     * 所以三种入参问题都得有中文话术，而不是一个裸 `SerializationException`。
     */
    @Test
    fun `addScriptSource 的入参问题以带消息的失败返回且不落库`(): Unit = runTest {
        val manager = newManager()

        val noUrl = manager.addScriptSource("""{"bookSourceName":"没地址"}""").exceptionOrNull()
        assertTrue("URL 为空应是 IllegalArgumentException（与 addSource 同型），实际 $noUrl", noUrl is IllegalArgumentException)
        assertTrue("消息要指出是哪一行坏：${noUrl?.message}", noUrl?.message?.contains("书源 URL 为空") == true)

        val noName = manager.addScriptSource("""{"bookSourceUrl":"https://x.example"}""").exceptionOrNull()
        assertTrue(noName is IllegalArgumentException)
        assertTrue("名称为空也要报得出原因：${noName?.message}", noName?.message?.contains("书源名称为空") == true)

        val broken = manager.addScriptSource("{ 这不是合法 JSON").exceptionOrNull()
        assertTrue(broken is IllegalArgumentException)
        assertTrue(
            "坏 JSON 要被翻成面向用户的说法（裸 SerializationException 的英文消息没法进 UI）：${broken?.message}",
            broken?.message?.contains("脚本书源") == true,
        )

        assertNull("URL 为空那一条不该留下半个", dao.getByUrl("https://x.example"))
        assertTrue("三种失败都不该留下半个（表本来就空，失败后仍该是空）", dao.stored().isEmpty())
    }

    @Test
    fun `没有可用原生源时脚本导入会被提升为默认源`(): Unit = runTest {
        val manager = newManager()
        manager.addSource(rule(PRIMARY_URL))
        manager.setEnabled(PRIMARY_URL, false)
        assertNull("前置条件：用户把唯一的原生源禁了", currentDefault(manager))

        manager.addScriptSource(scriptSourceJson()).getOrThrow()

        assertEquals(
            "无可用默认源时导入的启用脚本源就地顶上（与 addSource 同一条提升不变式）",
            SCRIPT_URL,
            currentDefault(manager)?.sourceUrl,
        )
        assertTrue(manager.parserOrThrow(SCRIPT_URL) is ScriptBookParser)
    }

    @Test
    fun `原生行被脚本格式覆盖后原生 parser 不残留在缓存里`(): Unit = runTest {
        val manager = newManager()
        manager.addSource(rule(SCRIPT_URL, weight = 5))
        val nativeParser = manager.parserOrThrow(SCRIPT_URL)
        assertTrue("前置条件：先按原生格式拿到真解析器", nativeParser is JsoupBookParser)

        manager.addScriptSource(scriptSourceJson()).getOrThrow()
        val after = manager.parserOrThrow(SCRIPT_URL)

        assertNotSame(nativeParser, after)
        assertTrue("格式已翻转成 script，缓存里留着旧的就等于让 LRU 当第二个格式事实源", after is ScriptBookParser)
    }

    /**
     * 脚本行的分类条目经 [BookSourceManagerImpl.getExploreEntries] 原样递出：
     * 条目不滤空白标题（过滤归 UI 侧），url 承载的是 **URL 规则串**（可含 `{{page}}`），
     * 不是渲染后的地址——渲染发生在解析器的 `getKindBook`，本面纯解析零网络。
     */
    @Test
    fun `getExploreEntries 对脚本行给出 exploreUrl 条目且 url 承载规则串`(): Unit = runTest {
        seedScriptRow(ruleJson = scriptSourceWithExplore())
        val manager = newManager()

        val entries = manager.getExploreEntries(SCRIPT_URL)

        assertEquals(
            "条目原样递出（含空白标题——过滤是 UI 侧的事），url 是 URL 规则串不是渲染后的地址",
            listOf(
                SourceExploreEntry("玄幻", "/xuanhuan/{{page}}"),
                SourceExploreEntry("", "/ghost"),
            ),
            entries,
        )
    }

    /**
     * 原生行的分类条目来自 `ruleFind.kinds` 逐项映射，与脚本行走 `exploreUrl` 切分**共用同一个返回形状**
     * （[SourceExploreEntry]）——消费方（书城 VM）拿到两种出身时不必按格式分岔。
     */
    @Test
    fun `getExploreEntries 对原生行给出 ruleFind kinds`(): Unit = runTest {
        val native = rule("https://native.example").copy(
            ruleFind = FindRule(kinds = listOf(KindItem("科幻", "/kehuan"), KindItem("都市", "/dushi")))
        )
        dao.seed(entityOf(native, addedAt = 1L))
        val manager = newManager()

        val entries = manager.getExploreEntries("https://native.example")

        assertEquals(
            listOf(
                SourceExploreEntry("科幻", "/kehuan"),
                SourceExploreEntry("都市", "/dushi"),
            ),
            entries,
        )
    }

    @Test
    fun `getExploreEntries 对空白 URL 与缺失行给空列表`(): Unit = runTest {
        val manager = newManager()

        assertTrue(manager.getExploreEntries("").isEmpty())
        assertTrue(manager.getExploreEntries("https://no.where").isEmpty())
    }

    /**
     * `enabledExplore=false` 的源在书城不展示发现入口——原生行由 `ruleFind.kinds` 承载分类，
     * 脚本行由 `exploreUrl` 承载；两条格式都必须在这里收口，否则一条源关了发现仍会全出胶囊。
     */
    @Test
    fun `getExploreEntries 对 enabledExplore=false 的原生行给空列表`(): Unit = runTest {
        val native = rule("https://native.explore-off").copy(
            enabledExplore = false,
            ruleFind = FindRule(kinds = listOf(KindItem("科幻", "/kehuan"), KindItem("都市", "/dushi"))),
        )
        dao.seed(entityOf(native, addedAt = 1L))
        val manager = newManager()

        assertTrue(manager.getExploreEntries(native.url).isEmpty())
    }

    @Test
    fun `getExploreEntries 对 enabledExplore=false 的脚本行给空列表`(): Unit = runTest {
        seedScriptRow(ruleJson = scriptSourceWithExplore(enabledExplore = false))
        val manager = newManager()

        assertTrue(manager.getExploreEntries(SCRIPT_URL).isEmpty())
    }

    // endregion

    // endregion
    // region 订阅

    /**
     * 清单是冷流：收集时才查 DAO，所以增删改之后重新收集就该看到新清单。
     * 起点是**空表**（不随包携带书源），第一条与第二条都靠用例自己导入。
     */
    @Test
    fun `observeSources 跟随增删重推清单`(): Unit = runTest {
        val manager = newManager()

        assertTrue("零书源时清单为空", manager.observeSources().first().isEmpty())

        manager.addSource(rule(PRIMARY_URL))
        assertEquals(listOf(PRIMARY_URL), manager.observeSources().first().map { it.rule.url })

        // weight 显式给大，让顺序取决于 weight 而不是 addedAt 的毫秒
        manager.addSource(rule(SECOND_URL, weight = 5))
        assertEquals(
            listOf(PRIMARY_URL, SECOND_URL),
            manager.observeSources().first().map { it.rule.url },
        )
    }

    @Test
    fun `observeSources 对脏行同样只跳过该行`(): Unit = runTest {
        val manager = newManager()
        manager.addSource(rule(PRIMARY_URL))
        dao.seed(BookSourceEntity(url = "https://broken.example", name = "坏行", ruleJson = "{ 这不是合法 JSON"))

        // 订阅面与挂起读共用同一个解码函数，脏行的跳过口径必须一致
        assertEquals(
            listOf(PRIMARY_URL),
            manager.observeSources().first().map { it.rule.url },
        )
        assertEquals(listOf(PRIMARY_URL), manager.getAllSources().map { it.url })
    }

    @Test
    fun `默认源被删除后订阅回落到第一条启用源`(): Unit = runTest {
        val manager = newManager()
        manager.addSource(rule(PRIMARY_URL))
        manager.addSource(rule(SECOND_URL, weight = 5))
        manager.setDefaultSource(SECOND_URL)

        manager.removeSource(SECOND_URL)

        // 删掉的正是用户选中的默认源：订阅面按新清单重算回落，SP 也收敛到新的默认源
        assertEquals(PRIMARY_URL, manager.observeDefaultSource().first()?.sourceUrl)
    }

    // endregion
    // region 聚合搜索 searchAcross

    @Test
    fun `两条源都成功时各自发一组开始-结果-结束且最后收 AllFinished`(): Unit = runTest {
        val manager = aggregatingManager(
            urls = listOf(SOURCE_A, SOURCE_B),
            pages = mapOf(
                SOURCE_A to mapOf(1 to listOf(noteUrl("https://a.example/book/1"))),
                SOURCE_B to mapOf(1 to listOf(noteUrl("https://b.example/book/1"))),
            ),
        )

        val events = manager.searchAcross("都市", 1).toList()

        assertEquals("两条源各 3 个事件 + 一个 AllFinished", 7, events.size)
        assertSame(events.last(), AggregateSearchEvent.AllFinished)
        // 不同源的事件会**交错**（并发路数共用一个下游），所以只能按源断言相对顺序，
        // 断「全局顺序」等于把编排写死成串行，那正是本方法要避免的事
        assertEquals(
            listOf("SourceStarted", "SourceResult", "SourceFinished"),
            events.filter { it.sourceUrlOf() == SOURCE_A }.map { it.javaClass.simpleName },
        )
        assertEquals(
            "每条源的 result 事件带的是它自己的书",
            listOf("https://a.example/book/1", "https://b.example/book/1"),
            events.filterIsInstance<AggregateSearchEvent.SourceResult>()
                .sortedBy { it.sourceUrl }
                .flatMap { result -> result.books.map { it.noteUrl } },
        )
        assertEquals(
            "解析器写入的归属随结果原样递出（tag=源 URL、origin=源名）",
            listOf(SOURCE_A to "源<$SOURCE_A>", SOURCE_B to "源<$SOURCE_B>"),
            events.filterIsInstance<AggregateSearchEvent.SourceResult>()
                .sortedBy { it.sourceUrl }
                .map { result -> result.books.single().let { it.tag to it.origin } },
        )
    }

    @Test
    fun `一条源抛异常时另一条源结果照常到达且聚合流不终止`(): Unit = runTest {
        val boom = IllegalStateException("A 站炸了")
        val manager = aggregatingManager(
            urls = listOf(SOURCE_A, SOURCE_B),
            pages = mapOf(
                SOURCE_A to mapOf(1 to listOf(noteUrl("https://a.example/book/1"))),
                SOURCE_B to mapOf(1 to listOf(noteUrl("https://b.example/book/1"))),
            ),
            failures = mapOf(SOURCE_A to boom),
        )

        val events = manager.searchAcross("都市", 1).toList()

        val failed = events.filterIsInstance<AggregateSearchEvent.SourceFailed>()
        assertEquals("只有炸掉的那条源报失败", listOf(SOURCE_A), failed.map { it.sourceUrl })
        assertSame(boom, failed.single().error)
        assertEquals(
            "另一条源的结果与收尾一个都不少",
            listOf("https://b.example/book/1"),
            events.filterIsInstance<AggregateSearchEvent.SourceResult>()
                .single { it.sourceUrl == SOURCE_B }.books.map { it.noteUrl },
        )
        assertTrue("流必须走到终点，而不是被单源异常带走", events.last() == AggregateSearchEvent.AllFinished)
        assertEquals(
            "失败也要 Finished（hasMore=false）：UI 靠它收进度",
            listOf(SOURCE_A to false, SOURCE_B to true),
            events.filterIsInstance<AggregateSearchEvent.SourceFinished>()
                .sortedBy { it.sourceUrl }
                .map { it.sourceUrl to it.hasMore },
        )
    }

    @Test
    fun `某源该页空结果时只有它被判到底`(): Unit = runTest {
        val manager = aggregatingManager(
            urls = listOf(SOURCE_A, SOURCE_B),
            pages = mapOf(
                // A 的第 1 页有结果、第 2 页空；B 两页都有
                SOURCE_A to mapOf(
                    1 to listOf(noteUrl("https://a.example/book/1")),
                    2 to emptyList(),
                ),
                SOURCE_B to mapOf(
                    1 to listOf(noteUrl("https://b.example/book/1")),
                    2 to listOf(noteUrl("https://b.example/book/2")),
                ),
            ),
        )

        val secondPage = manager.searchAcross("都市", 2).toList()

        assertEquals(
            "空页即该源到底，有结果的源不受影响",
            listOf(SOURCE_A to false, SOURCE_B to true),
            secondPage.filterIsInstance<AggregateSearchEvent.SourceFinished>()
                .sortedBy { it.sourceUrl }
                .map { it.sourceUrl to it.hasMore },
        )
    }

    @Test
    fun `同时在跑的书源不超过并发上限五`(): Unit = runTest {
        // 8 条源，每条挂起 100ms（虚拟时间）：并发度只有「同时被按住在跑的数量」可观测，
        // 用真实时间 sleep 断言既慢又不确定，故这里数数量、不量时间
        val urls = (1..8).map { "https://site$it.example" }
        val counter = ConcurrencyCounter()
        val manager = aggregatingManager(
            urls = urls,
            holdMs = 100,
            counter = counter,
        )

        val events = manager.searchAcross("都市", 1).toList()

        assertEquals(
            "并发上限应为 5（同时打更多第三方站点会触发风控）",
            5,
            counter.maxRunning,
        )
        assertEquals("八条源最终都要被跑完", urls.size, counter.totalStarted)
        assertEquals(
            "八条源各发三个事件",
            urls.size * 3 + 1,
            events.size,
        )
    }

    @Test
    fun `没有任何启用源时只发 AllFinished`(): Unit = runTest {
        // 一条源都不导入（也就是应用的出厂状态）→ enabled 清单为空
        val manager = aggregatingManager(urls = emptyList())

        val events = manager.searchAcross("都市", 1).toList()

        assertEquals(listOf(AggregateSearchEvent.AllFinished), events)
    }

    @Test
    fun `skipSourceUrls 里的源本轮不参与聚合`(): Unit = runTest {
        val manager = aggregatingManager(
            urls = listOf(SOURCE_A, SOURCE_B),
            pages = mapOf(
                SOURCE_A to mapOf(1 to listOf(noteUrl("https://a.example/book/1"))),
                SOURCE_B to mapOf(1 to listOf(noteUrl("https://b.example/book/1"))),
            ),
        )

        val events = manager.searchAcross("都市", 2, skipSourceUrls = setOf(SOURCE_A)).toList()

        assertEquals(
            "已到底的源不该再被请求一次",
            listOf(SOURCE_B),
            events.filterIsInstance<AggregateSearchEvent.SourceStarted>().map { it.sourceUrl },
        )
    }

    @Test
    fun `聚合搜索候选集包含脚本行并产出其结果`(): Unit = runTest {
        val manager = newManagerWithParserFactory { definition ->
            when (definition) {
                is SourceDefinition.Native -> FakeSearchParser(definition.rule.url)
                is SourceDefinition.Script -> FakeSearchParser(
                    sourceUrl = SCRIPT_URL,
                    pagesByNumber = mapOf(1 to listOf(noteUrl("https://s.example/book/1"))),
                )
            }
        }
        seedScriptRow()

        val events = manager.searchAcross("都市", 1).toList()

        assertEquals(
            "唯一的启用源是那条脚本行，它必须进候选集",
            listOf(SCRIPT_URL),
            events.filterIsInstance<AggregateSearchEvent.SourceStarted>().map { it.sourceUrl },
        )
        assertEquals(
            "脚本行的三格事件一个不少，并照常收尾",
            listOf("SourceStarted", "SourceResult", "SourceFinished"),
            events.filter { it.sourceUrlOf() == SCRIPT_URL }.map { it.javaClass.simpleName },
        )
        assertEquals(
            "结果归属写在脚本源 URL 上（tag 由解析器写，聚合只原样递出）",
            listOf(SCRIPT_URL to "https://s.example/book/1"),
            events.filterIsInstance<AggregateSearchEvent.SourceResult>()
                .flatMap { result -> result.books.map { result.sourceUrl to it.noteUrl } },
        )
        assertSame(events.last(), AggregateSearchEvent.AllFinished)
    }

    @Test
    fun `书源抛出取消异常时不被报成单源失败且其它源照常跑完`(): Unit = runTest {
        val manager = aggregatingManager(
            urls = listOf(SOURCE_A, SOURCE_B),
            pages = mapOf(
                SOURCE_B to mapOf(1 to listOf(noteUrl("https://b.example/book/1"))),
            ),
            failures = mapOf(SOURCE_A to CancellationException("这一路被取消（换关键词重搜）")),
        )

        val events = manager.searchAcross("都市", 1).toList()

        assertTrue(
            "取消不该被报成「这条源失败了」，也不该配一个 Failed 的 Finished（events = $events）",
            events.filter {
                it is AggregateSearchEvent.SourceFailed || it is AggregateSearchEvent.SourceFinished
            }.none { it.sourceUrlOf() == SOURCE_A },
        )
        assertEquals(
            "另一条源的结果与收尾一个都不少，聚合流照常走到 AllFinished",
            listOf("SourceStarted", "SourceResult", "SourceFinished"),
            events.filter { it.sourceUrlOf() == SOURCE_B }.map { it.javaClass.simpleName },
        )
        assertSame(events.last(), AggregateSearchEvent.AllFinished)
    }

    // endregion

    /**
     * 装一个「启用源清单可控、parser 全是假件」的 Manager，供聚合搜索那组用例用。
     *
     * 清单起点是**空表**（不随包携带书源），[urls] 逐条导入即构成全部候选——不会再有随包源
     * 混进来把事件数量与「谁失败了」的断言搅浑。[holdMs] 与 [counter] 只用于并发度观测（见对应用例）。
     */
    private suspend fun TestScope.aggregatingManager(
        urls: List<String>,
        pages: Map<String, Map<Int, List<SearchBookEntity>>> = emptyMap(),
        failures: Map<String, Exception> = emptyMap(),
        holdMs: Long = 0,
        counter: ConcurrencyCounter? = null,
    ): BookSourceManager {
        val manager = newManagerWithParserFactory(
            parserFactory = nativeOnlyFactory { rule ->
                FakeSearchParser(
                    sourceUrl = rule.url,
                    pagesByNumber = pages[rule.url].orEmpty(),
                    failure = failures[rule.url],
                    holdMs = holdMs,
                    counter = counter,
                )
            },
        )
        // weight 逐条递增：FakeBookSourceDao 按 weight 排序，固定同权重会让清单顺序取决于 addedAt 毫秒
        urls.forEachIndexed { index, url ->
            manager.addSource(rule(url, weight = index + 1))
        }
        return manager
    }
}

/**
 * [BookSourceDao] 的内存假件，语义逐条对齐真 DAO（`lib_ebook_db` 的 BookSourceDaoTest 锁真 DAO）：
 * - [upsert] 是整行 REPLACE（未赋值列吃实体默认值）；
 * - [deleteByUrl] 对任何一行都成功（没有删除保护），只对不存在的 URL 返回 0；
 * - 三条列表查询共用 `weight ASC, added_at ASC, url ASC` 排序口径。
 */
private class FakeBookSourceDao : BookSourceDao {
    private val rows = linkedMapOf<String, BookSourceEntity>()
    private val tick = MutableStateFlow(0)

    fun stored(): List<BookSourceEntity> = sorted(rows.values.toList())

    /** 测试直接播种（脏行、脚本行、用户已配好的行），绕过 Manager 的写路径 */
    fun seed(entity: BookSourceEntity) {
        rows[entity.url] = entity
        tick.value++
    }

    private fun sorted(values: List<BookSourceEntity>) =
        values.sortedWith(compareBy({ it.weight }, { it.addedAt }, { it.url }))

    override fun observeAll(): Flow<List<BookSourceEntity>> = tick.map { sorted(rows.values.toList()) }

    override suspend fun getAll(): List<BookSourceEntity> = sorted(rows.values.toList())

    override suspend fun getByUrl(url: String): BookSourceEntity? = rows[url]

    override suspend fun getEnabled(): List<BookSourceEntity> = sorted(rows.values.filter { it.enabled })

    override suspend fun upsert(source: BookSourceEntity) = seed(source)

    override suspend fun setEnabled(url: String, enabled: Boolean) {
        rows[url]?.let { seed(it.copy(enabled = enabled)) }
    }

    /**
     * 与真 DAO 同语义：按 URL 删，**不做任何身份判断**——应用不随包携带书源，
     * 表里每一行都是用户导入的，因此没有「删不掉的行」，返回 0 只有「这行本就不存在」一种成因。
     */
    override suspend fun deleteByUrl(url: String): Int {
        if (rows.remove(url) == null) return 0
        tick.value++
        return 1
    }
}

/** 造一条搜索结果：聚合用例只关心 noteUrl 与「归属由解析器写」，其余字段留空 */
private fun noteUrl(url: String) = SearchBookEntity(noteUrl = url)

/**
 * 这条事件属于哪个书源；[AggregateSearchEvent.AllFinished] 不属于任何一条源，故为 null。
 *
 * 聚合事件会**交错**到达（并发路数共用一个下游），按源筛事件是本文件反复要做的动作，
 * 统一走这里，省得每个用例重抄一遍 when 分支。
 */
private fun AggregateSearchEvent.sourceUrlOf(): String? = when (this) {
    is AggregateSearchEvent.SourceStarted -> sourceUrl
    is AggregateSearchEvent.SourceResult -> sourceUrl
    is AggregateSearchEvent.SourceFailed -> sourceUrl
    is AggregateSearchEvent.SourceFinished -> sourceUrl
    AggregateSearchEvent.AllFinished -> null
}

/**
 * 「同时在跑几路」的观测器。
 *
 * 并发上限这件事**只能数数量**：断言耗时会在慢机器上假红、在快机器上假绿。
 * 所有事件都发生在本组用例的单一测试调度器上（[FakeSearchParser] 挂的是虚拟时间的
 * [kotlinx.coroutines.delay]），所以普通 Int 就够，不需要原子类。
 */
private class ConcurrencyCounter {
    var running = 0
        private set
    var maxRunning = 0
        private set

    /** 累计进入过解析的次数：断言「每条源最终都被跑过」，防止「上限之外直接被丢弃」混过并发断言 */
    var totalStarted = 0
        private set

    fun enter() {
        running++
        totalStarted++
        if (running > maxRunning) maxRunning = running
    }

    fun leave() {
        running--
    }
}

/**
 * [BookParser] 的搜索假件：按页码给定好的结果，可配置成直接抛异常，也可挂起以观测并发。
 *
 * 它同时替 [JsoupBookParser] 承担一条真解析器已有的行为——**把 `tag`/`origin` 写成自己所属的书源**
 * （见 `JsoupBookParser.parseSearchBookWithRule`）。聚合搜索的结果归属完全靠解析器写这两个字段，
 * 假件不写就等于把「结果自带归属」这条契约从测试面上抹掉。
 *
 * 其余成员未实现即抛：假件静默返回空值会让「其实没走到那条路径」的断言假绿。
 *
 * @param pagesByNumber 页码 → 该页结果；缺省为空页（等价于「这一页没结果」）
 * @param failure 非空则该源直接抛它，用来锁「单源异常不外溢」
 * @param holdMs 每次解析前先挂起这么久（虚拟时间），配合 [counter] 把并发度变成可断言的数字
 */
private class FakeSearchParser(
    val sourceUrl: String,
    private val pagesByNumber: Map<Int, List<SearchBookEntity>> = emptyMap(),
    private val failure: Exception? = null,
    private val holdMs: Long = 0,
    private val counter: ConcurrencyCounter? = null,
) : BookParser {

    /** 被请求过哪些页（按调用顺序） */
    val searchCalls = mutableListOf<Int>()

    override suspend fun searchBook(content: String, page: Int): List<SearchBookEntity> {
        searchCalls += page
        val hold = holdMs > 0
        if (hold) counter?.enter()
        try {
            if (hold) delay(holdMs)
            failure?.let { throw it }
            return pagesByNumber[page].orEmpty().map { it.copy(tag = sourceUrl, origin = "源<$sourceUrl>") }
        } finally {
            if (hold) counter?.leave()
        }
    }

    private fun unsupported(who: String): Nothing =
        throw UnsupportedOperationException("FakeSearchParser 未实现 $who")

    override suspend fun getBookInfo(bookShelf: BookShelfEntity): BookShelfEntity =
        unsupported("getBookInfo")

    override suspend fun getChapterList(bookShelf: BookShelfEntity): WebChapterEntity<BookShelfEntity> =
        unsupported("getChapterList")

    override suspend fun getKindBook(url: String, page: Int): List<SearchBookEntity> =
        unsupported("getKindBook")

    override suspend fun fetchLibraryData(): LibraryEntity = unsupported("fetchLibraryData")
}
