package com.ebook.source.script

import com.ebook.api.service.source.MAX_SOURCE_PAGE_BYTES
import com.ebook.api.service.source.SourceResponseTooLargeException
import com.ebook.api.service.source.readResponse
import com.ebook.api.service.source.readSourceBytes
import com.ebook.source.sandbox.SourceNetworkExit
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.Locale

internal data class ScriptRequest(
    val url: String,
    val method: String = "GET",
    val headers: Map<String, String> = emptyMap(),
    val body: String? = null,
    val charset: String = "UTF-8",
    val timeoutMs: Long? = null,
    val retry: Int = 0,
    val limitBytes: Int = MAX_SOURCE_PAGE_BYTES,
)

internal fun interface ScriptTransport {
    /** 按请求声明的字符集解码，忽略客户端可能改写的 Content-Type。 */
    suspend fun execute(request: ScriptRequest): String
}

internal class OkHttpScriptTransport(private val client: OkHttpClient) : ScriptTransport {

    override suspend fun execute(request: ScriptRequest): String {
        ScriptUrlOption.checkBudget(request.timeoutMs, request.retry.toLong())
        val target = SourceNetworkExit.withReadTimeout(client, request.timeoutMs)
        val charset = try {
            charset(request.charset)
        } catch (_: IllegalArgumentException) {
            throw RuleSyntaxException("URL 选项 charset 不可识别：${request.charset}")
        }
        val http = try {
            Request.Builder()
                .url(request.url)
                .apply { request.headers.forEach { (k, v) -> header(k, v) } }
                .method(request.method.uppercase(Locale.ROOT), request.body?.toRequestBody())
                .build()
        } catch (_: IllegalArgumentException) {
            throw RuleSyntaxException("${request.method} ${request.url}")
        }

        suspend fun attempt(): String {
            currentCoroutineContext().ensureActive()
            return target.newCall(http).readResponse { response ->
                if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                String(response.body.readSourceBytes(request.limitBytes), charset)
            }
        }

        // 所有尝试共用一个截止时间。自身超时按网络失败上报，外层取消仍交还给调用方。
        return withTimeoutOrNull(ScriptUrlOption.MAX_WAIT_MS) {
            repeat(request.retry) {
                try {
                    return@withTimeoutOrNull attempt()
                } catch (e: SourceResponseTooLargeException) {
                    throw e
                } catch (_: IOException) {
                    currentCoroutineContext().ensureActive()
                }
            }
            attempt()
        } ?: throw SocketTimeoutException("书源请求超时")
    }
}

/** 一次取文的产物：请求落点的绝对地址 + 已按选项 charset 解码的响应文本（2d 加，供字段相对落位与翻页推进） */
internal data class ScriptPage(val url: String, val text: String)

/**
 * 取文门面：URL 规则串 → 解析（插值/页码/落位/选项）→ 请求 → 响应文本。
 *
 * 2d 的 `BookParser` 实现按字段调它；`evaluateInner` 把 `@@规则` 插值接到求值器
 * （与 [ScriptRuleEvaluator] 的递归口同形）。`okHttpClient` 允许 null 仅因为
 * 测试总以假 transport 构造——生产接线（2d 的 DI）必须传真客户端。
 * 两者同时给出时 [transport] 优先生效，`okHttpClient` 被忽略。
 */
internal class ScriptPageFetcher(
    okHttpClient: OkHttpClient?,
    private val sourceRoot: String,
    private val transport: ScriptTransport = OkHttpScriptTransport(okHttpClient ?: error("okHttpClient 未注入")),
) {

    /** 2c 形状的薄壳：只回响应文本；需要请求落点地址的调用方（2d 装配层）走 [fetchPage] */
    suspend fun fetch(
        ruleUrl: String,
        ctx: EvalContext,
        evaluateInner: (String) -> RuleResult,
    ): String = fetchPage(ruleUrl, ctx, evaluateInner = evaluateInner).text

    /**
     * 取文并回传**请求落点地址**：调用方需要它做两件事——字段结果的相对落位基准（§6.5）与
     * 翻页循环的 `ctx.baseUrl` 推进。`fetch` 不回传地址是 2c 的形状（当时没有消费者），
     * 2d 起装配层一律走本方法。
     *
     * URL 选项 `js`/`bodyJs` 在这里执行（而不是在 [ScriptUrlOption.parse] 里）：解析期只识别不执行，
     * 于是 `a||b` 的兜底支不会被前置副作用污染，「本机没沙箱」也报在同一处。
     */
    suspend fun fetchPage(
        ruleUrl: String,
        ctx: EvalContext,
        limitBytes: Int = MAX_SOURCE_PAGE_BYTES,
        evaluateInner: (String) -> RuleResult,
    ): ScriptPage {
        val bridge = ctx.js
        var resolved = ScriptUrlResolver.resolve(ruleUrl, ctx, sourceRoot, evaluateInner)
        resolved.options.js?.let { script ->
            // 没沙箱时在这里抛待执行：选项解析只识别不执行（见 ScriptUrlOption），
            // 于是「跑 js」与「报没沙箱」都收在这一处，且发生在发出请求之前——不会有半个请求的副作用
            val rewritten = (bridge ?: throw JsEvaluationPendingException(script))
                .runUrlJs(script, resolved.url, resolved.options.headers)
            resolved = resolved.copy(
                url = rewritten.url,
                options = resolved.options.copy(headers = rewritten.headers),
            )
        }
        val text = transport.execute(
            ScriptRequest(
                url = resolved.url,
                method = resolved.options.method,
                headers = resolved.options.headers,
                body = resolved.options.body,
                charset = resolved.options.charset,
                timeoutMs = resolved.options.timeoutMs,
                retry = resolved.options.retry,
                limitBytes = limitBytes,
            ),
        )
        val bodyJs = resolved.options.bodyJs
        return ScriptPage(
            url = resolved.url,
            text = bodyJs?.let { script -> (bridge ?: throw JsEvaluationPendingException(script)).runBodyJs(script, resolved.url, text) }
                ?: text,
        )
    }
}
