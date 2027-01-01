package com.ebook.source.sandbox

/** 与 js_bridge.cpp 对应的实例方法。加载失败由 [JsRuntimeBridge] 映射为 [JsStatus.UNAVAILABLE]。 */
internal object QuickJsNative {

    private val loadResult: Result<Unit> = runCatching { System.loadLibrary("ebook_js") }

    val loaded: Boolean = loadResult.isSuccess

    /** 桌面测试和设备测试据此报告原生库缺席的原因。 */
    val loadError: String? =
        loadResult.exceptionOrNull()?.let { "${it.javaClass.simpleName}: ${it.message}" }

    /** 创建运行时，返回 0 表示失败。首次使用前还需 [nativeReset]。 */
    external fun nativeCreate(heapBytes: Long, stackBytes: Long): Long

    /** 重建上下文并加载垫片。返回 false 时调用方必须销毁运行时。 */
    external fun nativeReset(handle: Long, preludeSource: String): Boolean

    /**
     * @param source 已含 `QuickJsPrelude.BOOTSTRAP` 前缀的完整脚本文本
     * @param bindingsJson 绑定的 JSON 对象；C++ 把它挂成 `__bindings` 交给 BOOTSTRAP 去落成全局量
     * @param deadlineMonoMs `CLOCK_BOOTTIME` 毫秒绝对值，与 `SystemClock.elapsedRealtime()` 同口径
     * @return JSON 格式的执行结果或失败描述
     */
    external fun nativeEval(
        handle: Long,
        bindingsJson: String,
        source: String,
        deadlineMonoMs: Long,
    ): String

    external fun nativeDestroy(handle: Long)
}
