package com.ebook.source.sandbox

import com.ebook.db.entity.BookShelfEntity
import com.ebook.source.analyze.ScriptBookParser
import com.ebook.source.script.OkHttpScriptTransport
import com.ebook.source.script.ScriptRequest
import com.ebook.source.script.ScriptRuleSet
import com.ebook.source.script.ScriptTransport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import okhttp3.OkHttpClient
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * 仅在显式指定书源时联网录制，结果供 [ScriptedCorpusReplayTest] 离线使用。
 * - 单条用 `-Pcorpus.record=<文件> -Pcorpus.keyword=<关键词>`。
 * - 批量用 `-Pcorpus.batch=<文件>`，可选 `batchOffset`、`batchLimit`、`keywords` 和 `conn`，均带 `corpus.` 前缀。
 */
class ScriptedCorpusRecorderTest {

    private val json = Json { prettyPrint = true }

    @Test
    fun `录制一条真实书源的四链夹具`() = runBlocking {
        val srcPath = System.getProperty("corpus.record")
        assumeTrue("未指定 corpus.record，录制按跳过处置（显式动作，不随常规测试跑）", srcPath != null)
        assumeTrue("libebook_js 未加载，含 JS 的源录不出真产物", QuickJsNative.loaded)
        val keyword = System.getProperty("corpus.keyword") ?: error("录制需要 -Pcorpus.keyword=<关键词>")
        val raw = File(srcPath!!).readText()
        val record = withTimeout(1.minutes) { recordOne(raw, listOf(keyword), dir = null) }
        println("已录制 ${record.slug}  pages=${record.mainPages}  sandbox=${record.sandboxPages}")
    }

    @Test
    fun `批量录制语料夹具`() = runBlocking {
        val batchPath = System.getProperty("corpus.batch")
        assumeTrue("未指定 corpus.batch，批量录制按跳过处置", batchPath != null)
        assumeTrue("libebook_js 未加载，含 JS 的源录不出真产物", QuickJsNative.loaded)
        val offset = System.getProperty("corpus.batchOffset")?.toIntOrNull() ?: 0
        val limit = System.getProperty("corpus.batchLimit")?.toIntOrNull() ?: 0
        val keywords = (System.getProperty("corpus.keywords") ?: "剑来,斗破苍穹,三体").split(',').map { it.trim() }
        val conn = System.getProperty("corpus.conn")?.let(::loadConnectivity) ?: emptyMap()

        val entries = Json.parseToJsonElement(File(batchPath!!).readText()).jsonArray
        val slice = entries.drop(offset).take(if (limit > 0) limit else entries.size)
        println("批量录制: 总 ${entries.size} 条，本片 [$offset, ${offset + slice.size})")

        // 真实网络等待使用挂钟时间，不能让测试调度器跳过等待。
        withTimeout(30.minutes) {
            val summary = mutableListOf<String>()
            var n = 0
            for (element in slice) {
                val obj = element as? JsonObject ?: continue
                val raw = element.toString()
                val name = (obj["bookSourceName"] as? JsonPrimitive)?.content ?: ""
                val url = (obj["bookSourceUrl"] as? JsonPrimitive)?.content ?: ""
                n++
                val tag = "[$n/${slice.size}]"
                val line = withTimeoutOrNull(30.seconds) {
                    recordBatchEntry(raw, name, url, keywords, conn)
                } ?: "FAIL\t${slugOf(url.split('#').first().trim(), name)}\t$name\t$url\t超时（30s）"
                summary += line
                println("$tag $line")
            }
            val out = File("build/corpus-summary-$offset.tsv")
            out.writeText(("category\tslug\tname\turl\tdetail\n" + summary.joinToString("\n")))
            val byCat = summary.groupingBy { it.split('\t').first() }.eachCount()
            println("=== 本片汇总（写入 ${out.absolutePath}）===\n" +
                byCat.entries.sortedByDescending { it.value }.joinToString("\n") { "  ${it.value}\t${it.key}" })
        }
    }

    /** 单源处置：跳过类在进网络前判掉，失败类带阶段与原因；成功写夹具 */
    private suspend fun recordBatchEntry(
        raw: String,
        name: String,
        url: String,
        keywords: List<String>,
        conn: Map<String, String>,
    ): String {
        val base = url.split('#').first().trim()
        if (name.contains("🔞")) return "SKIP-成人内容\t-\t$name\t$url\t成人内容 HTML 快照不入仓"
        conn[base]?.let { status ->
            if (status != "200") return "SKIP-不可达\t-\t$name\t$url\t连通性记录 status=$status"
        }
        val slug = slugOf(base, name)
        val dir = File("src/test/resources/scripted_corpus/$slug")
        if (File(dir, "expect.json").isFile) return "SKIP-已录\t$slug\t$name\t$url\t夹具已存在（可续跑）"
        return try {
            val record = recordOne(raw, keywords, dir)
            "OK\t${record.slug}\t$name\t$url\t书=${record.book} 目录=${record.chapters} 正文=${record.contentLen}字" +
                " pages=${record.mainPages} sandbox=${record.sandboxPages} kw=${record.keyword}"
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (t: Exception) {
            "FAIL\t$slug\t$name\t$url\t${t::class.simpleName}: ${t.message?.take(160)}"
        }
    }

    private class Record(
        val slug: String,
        val book: String,
        val chapters: Int,
        val contentLen: Int,
        val mainPages: Int,
        val sandboxPages: Int,
        val keyword: String,
    )

    private suspend fun recordOne(raw: String, keywords: List<String>, dir: File?): Record {
        // 允许清单与解析器内部同源（从规则原文导出），守门口径才一致
        val rules = ScriptRuleSet.load(raw)
        val guard = JsNetworkGuard(
            SourceHostAllowlist.of(
                rules.sourceUrl,
                rules.objects.values.flatMap { it.values } + listOfNotNull(rules.searchUrl, rules.exploreUrl),
            ),
        )
        // 批量录制用短超时（connect 5s / read 10s），避免慢站拖垮整批
        val baseClient = OkHttpClient.Builder()
            .connectTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
            .callTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
            .build()
        val main = RecordingTransport(OkHttpScriptTransport(SourceNetworkExit.contentClientFor(baseClient)))
        val sandbox = RecordingTransport(OkHttpScriptTransport(SourceNetworkExit.sandboxClientFor(baseClient, guard)))
        val probeClient = baseClient.newBuilder().addInterceptor { chain ->
            val request = chain.request()
            chain.proceed(request).also { response ->
                if (request.method == "HEAD") sandbox.pages["HEAD ${request.url}"] = response.code.toString()
            }
        }.build()
        val parser = ScriptBookParser(raw, main, DirectJsRuntime.hostWith(probeClient), sandbox)

        suspend fun <T> stage(name: String, block: suspend () -> T): T = try {
            block()
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (t: Exception) {
            throw IllegalStateException("[$name] ${t::class.simpleName}: ${t.message?.take(160)}", t)
        }

        val (keyword, first) = keywords.firstNotNullOfOrNull { kw ->
            stage("search[$kw]") { parser.searchBook(kw, 1) }.firstOrNull()?.let { kw to it }
        } ?: error("[search] ${keywords.size} 个关键词均无结果")
        val shelf = BookShelfEntity().apply {
            noteUrl = first.noteUrl
            tag = first.tag
        }
        val info = stage("detail") { parser.getBookInfo(shelf) }
        val chapters = stage("toc") { parser.getChapterList(shelf).data.chapterList }
        check(chapters.isNotEmpty()) { "目录为空，夹具录不成" }
        val text = stage("content") { parser.fetchChapterText(chapters.first().contentRef) }

        val expect = buildJsonObject {
            put("keyword", JsonPrimitive(keyword))
            put("search", buildJsonObject {
                put("firstName", JsonPrimitive(first.name))
                put("firstUrl", JsonPrimitive(first.noteUrl))
                put("author", JsonPrimitive(first.author))
            })
            put("detail", buildJsonObject {
                put("name", JsonPrimitive(info.bookInfo?.name ?: ""))
                put("author", JsonPrimitive(info.bookInfo?.author ?: ""))
            })
            put("toc", buildJsonObject {
                put("count", JsonPrimitive(chapters.size))
                put("firstChapterName", JsonPrimitive(chapters.first().durChapterName))
                put("firstContentRef", JsonPrimitive(chapters.first().contentRef))
            })
            put("content", buildJsonObject {
                put("length", JsonPrimitive(text.length))
                put("sample", JsonPrimitive(text.take(60)))
            })
        }

        val slug = slugOf(rules.sourceUrl, rules.name)
        val outDir = dir ?: File("src/test/resources/scripted_corpus/$slug")
        // expect.json 是续录和回放的完成标记。先校验所有内容，最后写标记。
        val files = mapOf(
            "source.json" to scrub(raw),
            "pages.json" to toJsonObject(main.pages),
            "sandbox.json" to toJsonObject(sandbox.pages),
            "expect.json" to expect,
        ).mapValues { (name, value) ->
            json.encodeToString(JsonObject.serializer(), value).also {
                check(!REDLINE.containsMatchIn(it)) { "夹具 $name 命中命名红线词" }
            }
        }
        outDir.mkdirs()
        files.forEach { (name, content) -> outDir.resolve(name).writeText(content) }
        return Record(slug, first.name, chapters.size, text.length, main.pages.size, sandbox.pages.size, keyword)
    }

    /** 连通性记录 TSV（A-connectivity.tsv）：url → status，供批量预跳过不可达站点 */
    private fun loadConnectivity(path: String): Map<String, String> {
        val map = mutableMapOf<String, String>()
        File(path).readLines().drop(1).filter { it.isNotBlank() }.forEach { line ->
            val col = line.split('\t')
            if (col.size >= 3) map[col[1].trim()] = col[2].trim()
        }
        return map
    }

    private class RecordingTransport(private val inner: ScriptTransport) : ScriptTransport {
        val pages = linkedMapOf<String, String>()
        override suspend fun execute(request: ScriptRequest): String {
            val body = inner.execute(request)
            pages[request.url] = body
            return body
        }
    }

    private fun toJsonObject(map: Map<String, String>): JsonObject =
        JsonObject(map.mapValues { JsonPrimitive(it.value) })

    /** 书源备注是「适配某阅读 App」的重灾区：只动备注，不碰规则字段 */
    private fun scrub(raw: String): JsonObject {
        val obj = Json.parseToJsonElement(raw).let { it as? JsonObject ?: error("书源 JSON 不是对象") }
        val comment = obj["bookSourceComment"]?.let { (it as? JsonPrimitive)?.content } ?: ""
        val cleaned = comment.replace(REDLINE, "")
        return if (cleaned == comment) obj else JsonObject(obj + ("bookSourceComment" to JsonPrimitive(cleaned)))
    }

    private fun slugOf(sourceUrl: String, name: String): String {
        val host = sourceUrl.removePrefix("https://").removePrefix("http://")
            .split('#', '/').first().replace(Regex("[^A-Za-z0-9]"), "").lowercase()
        return host.ifBlank { "src" } + "-" + Integer.toHexString(name.hashCode())
    }

    private companion object {
        // 字符类让仓库的命名检查不会命中检查表达式自身。录制的书源夹具仍需过滤。
        val REDLINE = Regex("[l]egado|[g]edoor", RegexOption.IGNORE_CASE)
    }
}
