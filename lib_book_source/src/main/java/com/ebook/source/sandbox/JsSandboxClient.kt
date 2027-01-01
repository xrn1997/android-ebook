package com.ebook.source.sandbox

import android.os.Looper
import android.os.SystemClock
import com.ebook.source.script.SandboxProtocolException
import com.xrn1997.common.util.Logger
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock

/** 一个 JS runtime 串行收帧。排队、执行和至多一次断线重放共用同一个单调时钟期限。 */
class JsSandboxClient(
    /** 建一条通道。真实现是 Task 8 的连接器；测试里给假通道，这就是本类能在 JVM 上测透的原因 */
    private val openChannel: () -> JsChannel,
    private val limits: JsLimits = JsLimits(),
    /** 含休眠时间，与沙箱进程的单调时钟可比。 */
    private val clock: () -> Long = { SystemClock.elapsedRealtime() },
    private val isMainThread: () -> Boolean = {
        val main = Looper.getMainLooper()
        main != null && main === Looper.myLooper()
    },
) {

    private val tag = "JsSandboxClient"

    private val inFlight = ReentrantLock()
    private var channel: JsChannel? = null

    // Binder 回调可能运行在其他线程，必须在等锁之前拒绝嵌套脚本。
    private val insideHostCall = ThreadLocal<Boolean>()

    internal fun execute(invocation: JsInvocation, handler: HostHandler): JsOutcome {
        check(!isMainThread()) { "脚本沙箱不能在主线程执行" }
        if (insideHostCall.get() == true) return unavailable("不支持在 host 回调里嵌套执行脚本")
        val deadline = clock() + limits.wallClockMs
        val frame = JsProtocol.encodeRequest(invocation, deadline)
        if (utf8Length(frame) > limits.maxRequestBytes) {
            return JsOutcome(JsStatus.TOO_LARGE, error = "沙箱请求超出 ${limits.maxRequestBytes} 字节上限")
        }
        val acquired = try {
            inFlight.tryLock(deadline - clock(), TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return unavailable("等待沙箱时被中断")
        }
        if (!acquired) return timeout()
        try {
            return send(frame, deadline, handler)
        } finally {
            inFlight.unlock()
        }
    }

    /** 连接、关闭和重放都在同一把锁内，失败清理不会关掉下一次请求的新连接。 */
    private fun send(frame: String, deadline: Long, handler: HostHandler): JsOutcome {
        val relayed = AtomicBoolean()
        var retried = false
        while (clock() < deadline) {
            try {
                if (channel?.isOpen == false) dropChannel()
                val live = channel ?: openChannel().also { channel = it }
                if (clock() >= deadline) return timeout()
                val reply = live.execute(frame) { call ->
                    // Binder 线程可能已经发出网络请求，断线后再执行会重复副作用。
                    relayed.set(true)
                    relay(call, handler)
                }
                return JsProtocol.decodeOutcome(reply, limits)
            } catch (protocol: SandboxProtocolException) {
                dropChannel()
                throw protocol
            } catch (_: ChannelDeadException) {
                dropChannel()
                if (relayed.get()) return unavailable("断连前已转发主进程回调，不能重放")
                if (retried) return unavailable("断连且重连失败")
                retried = true
            } catch (e: Exception) {
                dropChannel()
                Logger.e(tag, "沙箱通道异常（${e.javaClass.simpleName}）")
                return unavailable("通道异常")
            }
        }
        return timeout()
    }

    private fun timeout() = JsOutcome(JsStatus.TIMEOUT, error = "沙箱请求已超时")

    /** 丢掉这条通道。close() 自己抛（对端已经没了）不能把处置打断，所以包在 runCatching 里 */
    private fun dropChannel() {
        val stale = channel
        channel = null
        runCatching { stale?.close() }
    }

    /** 不向 native 执行器抛异常，也不泄露主进程异常中的地址和凭证。 */
    private fun relay(callFrame: String, handler: HostHandler): String {
        insideHostCall.set(true)
        val reply = try {
            val (api, args) = JsProtocol.decodeHostCall(callFrame)
            handler.handle(api, args)
        } catch (t: Throwable) {
            Logger.e(tag, "主进程 host 代理失败，已按 ok=false 回给脚本（${t.javaClass.simpleName}）")
            HostReply(ok = false, data = null, error = "主进程处理失败")
        } finally {
            insideHostCall.remove()
        }
        val frame = JsProtocol.encodeHostReply(reply.ok, reply.data, reply.error)
        return if (utf8Length(frame) > limits.maxHostReplyBytes) {
            Logger.w(tag, "host 回复超出 ${limits.maxHostReplyBytes} 字节上限，按失败回给脚本")
            JsProtocol.encodeHostReply(ok = false, data = null, error = "主进程回复超出字节上限")
        } else {
            frame
        }
    }

    private fun unavailable(reason: String): JsOutcome =
        JsOutcome(JsStatus.UNAVAILABLE, error = "沙箱执行器当前不可用：${reason.take(120)}")
}
