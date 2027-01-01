package com.ebook.source.sandbox

import com.ebook.source.script.SandboxProtocolException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/** 由调用方串行驱动。任务间可切换线程，每次 [reset] 都会隔离上一帧的脚本状态。 */
internal class JsRuntimeBridge(private val limits: JsLimits = JsLimits()) {

    /** 与 JNI 同包发布，严格解码以暴露协议不一致。 */
    @Serializable
    private data class NativeDescriptor(
        val kind: String,
        val timedOut: Boolean = false,
        val errorName: String = "",
        val errorMessage: String = "",
        val data: JsonElement? = null,
    )

    private var handle = 0L

    /** 探活不分配运行时。 */
    val isReady: Boolean get() = QuickJsNative.loaded

    fun evaluate(invocation: JsInvocation, deadlineMonoMs: Long): JsOutcome {
        if (!QuickJsNative.loaded) {
            return JsOutcome(
                JsStatus.UNAVAILABLE,
                error = "libebook_js.so 未加载（缺本设备的 ABI，或 .so 与 Kotlin 不同步）",
            )
        }
        if (!ensureRuntime()) {
            return JsOutcome(JsStatus.UNAVAILABLE, error = "沙箱 runtime 创建失败（堆上限 ${limits.heapBytes} 字节）")
        }
        val descriptor = QuickJsNative.nativeEval(
            handle,
            bindingsJson(invocation.bindings),
            // 垫片与绑定落在全局量上之后才是用户脚本；两段同一份文本一次求值，省一次 context 往返
            QuickJsPrelude.BOOTSTRAP + "\n" + invocation.source,
            deadlineMonoMs,
        )
        val parsed = runCatching { Json.decodeFromString(NativeDescriptor.serializer(), descriptor) }
            .getOrElse { throw SandboxProtocolException("桥接层描述符形态不符：${descriptor.take(120)}", it) }
        val status = JsProtocol.mapStatus(parsed.kind, parsed.errorName, parsed.errorMessage, parsed.timedOut)
        if (status == JsStatus.TIMEOUT || status == JsStatus.MEMORY || status == JsStatus.STACK) close()
        return JsOutcome(
            status,
            parsed.data.takeIf { status == JsStatus.OK },
            if (status == JsStatus.OK) null else parsed.errorMessage.ifBlank { "脚本以 ${parsed.errorName} 结束" },
        )
    }

    /** 有残留微任务或无法重建上下文时，下一帧再创建运行时（ADR-0028）。 */
    fun reset() {
        if (handle != 0L && !QuickJsNative.nativeReset(handle, QuickJsPrelude.SOURCE)) close()
    }

    fun close() {
        if (handle != 0L) {
            QuickJsNative.nativeDestroy(handle)
            handle = 0L
        }
    }

    private fun ensureRuntime(): Boolean {
        if (handle != 0L) return true
        handle = QuickJsNative.nativeCreate(limits.heapBytes, limits.stackBytes)
        if (handle == 0L) return false
        if (QuickJsNative.nativeReset(handle, QuickJsPrelude.SOURCE)) return true
        close()
        // 新运行时装不进随包垫片，按协议故障报告。
        throw SandboxProtocolException("沙箱垫片装载失败：QuickJsPrelude 与 js_bridge 不匹配")
    }

    /**
     * 绑定以 **JSON 值**过边界，脚本侧由 `__bind` 落成全局量。
     *
     * 值为 null 的绑定直接不放进对象：垫片的 `__bind` 把「属性不存在」与「属性是 null」都落成
     * `undefined`，这样脚本里的 `typeof result` 判空才真的生效。
     */
    private fun bindingsJson(bindings: Map<String, String?>): String = buildJsonObject {
        bindings.forEach { (key, value) -> if (value != null) put(key, JsonPrimitive(value)) }
    }.toString()
}
