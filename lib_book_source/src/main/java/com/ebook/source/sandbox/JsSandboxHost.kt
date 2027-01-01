package com.ebook.source.sandbox

import com.ebook.source.script.EvalContext
import com.ebook.source.script.SandboxScriptJs
import com.ebook.source.script.ScriptJsBridge
import com.ebook.source.script.ScriptTransport
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import okhttp3.OkHttpClient

/** 共享通道，回调代理只随本次执行传入。构造时不绑定沙箱进程。 */
class JsSandboxHost(
    private val client: JsSandboxClient,
    /** `@Named("source")` 纯净客户端：沙箱发起的请求由它派生出守门客户端后代发，永远不带用户 token */
    val baseClient: OkHttpClient,
    internal val limits: JsLimits = JsLimits(),
) {

    internal fun call(proxy: HostHandler, invocation: JsInvocation): JsOutcome =
        client.execute(invocation, proxy)

    /**
     * 为一次解析任务造桥（规则层唯一的入口）。
     *
     * internal 成员可以收 internal 类型：`EvalContext`/`ScriptJsBridge` 都不出模块，
     * `lib_book_common` 只负责把本类的实例递给 `ScriptBookParser`。
     * [transport] 必须是**过守门的**传输（`SourceNetworkExit.sandboxClientFor(baseClient, guard)` 派生出的那条），
     * 否则脚本拼出来的 URL 会绕过 DNS 重绑防护；调用点只有 `ScriptBookParser.sandboxGateway` 一处。
     */
    internal suspend fun bridgeFor(
        ctx: EvalContext,
        guard: JsNetworkGuard,
        transport: ScriptTransport,
        bindings: Map<String, String?> = emptyMap(),
        /** 源级会话罐：与 [transport] 那条客户端挂的同一份；null = 本次装配不带 cookie 面 */
        cookies: SourceCookieJar? = null,
    ): ScriptJsBridge = SandboxScriptJs(
        task = currentCoroutineContext().job,
        executeTask = ::call,
        ctx = ctx,
        guard = guard,
        transport = transport,
        staticBindings = bindings,
        limits = limits,
        // 探测与取体共用一只罐：只在一侧带 cookie 会让「HEAD 探得到、取体拿不到会话」这种
        // 半截会话状态出现在同一轮任务里
        cookies = cookies,
        statusProbe = HeadStatusProbe(SourceNetworkExit.sandboxClientFor(baseClient, guard, cookies))::status,
    )
}
