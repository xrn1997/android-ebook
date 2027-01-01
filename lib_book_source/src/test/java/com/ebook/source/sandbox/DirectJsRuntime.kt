package com.ebook.source.sandbox

import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference

/** 桌面测试用进程内通道替代 Binder。录制和回放共享一个客户端，串行使用同一内核。 */
internal object DirectJsRuntime {

    private val limits = JsLimits()
    private val bridge = JsRuntimeBridge(limits)

    /** 当前在飞事务的 host 回调口（帧进帧出）；null 表示没有事务在飞 */
    private val hostCallback = AtomicReference<((String) -> String)?>(null)

    init {
        // 与 SandboxService 同一条接线：relay 收 (api, argsJson)，编成 host 调用帧递给
        // 主进程侧的回调口，回帧解回 HostReply。真机走 binder，这里走函数调用。
        HostDispatcher.installRelay { api, argsJson ->
            val callback = hostCallback.get()
                ?: return@installRelay HostReply(false, null, "桌面执行器没有在飞的 host 回调（$api）")
            JsProtocol.decodeHostReply(callback(JsProtocol.encodeHostCall(api, argsJson)))
        }
    }

    private val channel = object : JsChannel {
        override val isOpen: Boolean get() = true

        override fun execute(requestFrame: String, hostCallback: (String) -> String): String {
            this@DirectJsRuntime.hostCallback.set(hostCallback)
            return try {
                runSandboxTask(
                    requestFrame = requestFrame,
                    limits = limits,
                    now = bootNow,
                    eval = { invocation, deadline -> bridge.evaluate(invocation, deadline) },
                    onTaskBoundary = { bridge.reset() },
                )
            } finally {
                this@DirectJsRuntime.hostCallback.set(null)
            }
        }

        override fun close() = bridge.close()
    }

    private val client by lazy {
        JsSandboxClient(
            openChannel = { channel },
            limits = limits,
            clock = bootNow,
            isMainThread = { false },
        )
    }

    private val offlineClient = OkHttpClient()
    val host by lazy { replayHost(emptyMap()) }

    fun hostWith(http: OkHttpClient) = JsSandboxHost(client, http, limits)

    /** 取文走回放传输，responseCode 单独发 HEAD。两条路径都不能连接真实站点。 */
    fun replayHost(pages: Map<String, String>): JsSandboxHost {
        val http = offlineClient.newBuilder().addInterceptor { chain ->
            val request = chain.request()
            val code = pages["HEAD ${request.url}"]?.toIntOrNull()
            if (request.method != "HEAD" || code == null) throw IOException("缺少离线响应 ${request.method}")
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message("Replay")
                .body("".toResponseBody())
                .build()
        }.build()
        return hostWith(http)
    }

    /*
     * 时钟：native 侧 boot_time_ms() 是「含休眠的开机毫秒」（Windows=GetTickCount64，
     * Linux=CLOCK_BOOTTIME），Java 拿不到同一时基。办法：二分把「此刻的开机毫秒」校准出来
     * （每次探针是一次空 eval），之后按已流逝的单调时间外推。校准失败退回常数时钟——
     * 那会让 deadline 恒远大于 now（等于失去超时保护），但不会错杀正常执行。
     */
    val bootNow: () -> Long = { bootBase + (System.nanoTime() - calibratedAtNano) / 1_000_000 }

    private val bootBase: Long by lazy { calibrateBootMs() }
    private val calibratedAtNano: Long by lazy { System.nanoTime() }

    /**
     * 判据：native 侧 `boot_time_ms() >= deadline` 即打断，故「deadline=X 的探针 TIMEOUT」⇔ X ≤ boot。
     * **探针必须带循环**：内核只在循环回边/语句边界查中断，单语句程序（`"0"`）一次跑完、
     * 从不触碰检查点——拿它校准会得到「永远 OK」、把 boot 塌缩成 1，之后所有真实求值的
     * deadline 都在过去，多语句脚本一进解析就被打断（现场是 `expecting ';'`+TIMEOUT，极难读）。
     */
    private fun calibrateBootMs(): Long {
        val probe = JsInvocation(JsMode.SEGMENT, BOOT_PROBE, emptyMap())
        var hi = 1L shl 34            // ≈194 天，比绝大多数机器的开机时长都大
        var guard = 0
        while (bridge.evaluate(probe, hi).status == JsStatus.TIMEOUT) {
            hi = hi shl 1
            if (++guard > 8) return 0L
        }
        var lo = 0L
        while (hi - lo > 1 && guard++ < 64) {
            val mid = (lo + hi) ushr 1
            if (bridge.evaluate(probe, mid).status == JsStatus.TIMEOUT) lo = mid else hi = mid
        }
        return hi
    }

    /** 20 万次空转：足够多次触碰中断检查点，又在正常求值预算内一次跑得完 */
    private const val BOOT_PROBE = "for (var i = 0; i < 200000; i++);"
}
