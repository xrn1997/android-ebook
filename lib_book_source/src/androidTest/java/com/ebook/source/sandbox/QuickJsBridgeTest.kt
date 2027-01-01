package com.ebook.source.sandbox

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** 在设备上验证 JNI 编码、宿主回调、资源限制和任务隔离。 */
@RunWith(AndroidJUnit4::class)
class QuickJsBridgeTest {

    private val bridge = JsRuntimeBridge()

    private fun seg(source: String, vararg bindings: Pair<String, String?>) =
        JsInvocation(JsMode.SEGMENT, source, mapOf(*bindings))

    private fun deadlineAfter(ms: Long) = SystemClock.elapsedRealtime() + ms

    @Before
    fun requireNative() {
        assumeTrue("ebook_js 未加载，${QuickJsNative.loadError}", QuickJsNative.loaded)
    }

    @After
    fun releaseBridge() = bridge.close()

    @Test
    fun 增补平面字符在脚本和绑定中都能往返() {
        val text = "生僻字 𠀋 与 emoji 😀 混排"
        val outcome = bridge.evaluate(seg("result = '$text'"), deadlineAfter(5_000))
        assertEquals(JsStatus.OK, outcome.status)
        assertEquals(text, outcome.text)

        bridge.reset()
        val bound = bridge.evaluate(seg("result", "result" to text), deadlineAfter(5_000))
        assertEquals(text, bound.text)
    }

    @Test
    fun 垫片里的纯计算能力走通一次进程内回调() {
        val outcome = bridge.evaluate(seg("result = java.md5('abc')"), deadlineAfter(5_000))
        assertEquals(JsStatus.OK, outcome.status)
        assertEquals("900150983cd24fb0d6963f7d28e17f72", outcome.text)
    }

    @Test
    fun 忘给result赋值时拿到的是没有值而不是词undefined() {
        val outcome = bridge.evaluate(seg("var ignored = 1 + 1"), deadlineAfter(5_000))
        assertEquals(JsStatus.OK, outcome.status)
        assertNull(outcome.data)
        assertNull(outcome.text)
    }

    @Test
    fun 死循环在挂钟期限内被打断成超时且下一个任务仍然可用() {
        val started = SystemClock.elapsedRealtime()
        val outcome = bridge.evaluate(seg("while (true) {}"), deadlineAfter(400))
        assertEquals(JsStatus.TIMEOUT, outcome.status)
        // 留出轮询和调度余量，同时验证没有提前超时。
        val elapsed = SystemClock.elapsedRealtime() - started
        assertTrue("实际耗时 ${elapsed}ms", elapsed in 300..3_000)
        val next = bridge.evaluate(seg("result = 'ok'"), deadlineAfter(5_000))
        assertEquals(JsStatus.OK, next.status)
        assertEquals("ok", next.text)
    }

    @Test
    fun 深递归以栈耗尽结束而不是撞掉进程() {
        val outcome = bridge.evaluate(seg("function f(n) { return f(n + 1) + 1 } result = f(1)"), deadlineAfter(5_000))
        assertEquals("内核回的错因：${outcome.error}", JsStatus.STACK, outcome.status)
        val next = bridge.evaluate(seg("result = 'ok'"), deadlineAfter(5_000))
        assertEquals("栈耗尽之后同一个桥接层必须还能跑", JsStatus.OK, next.status)
    }

    @Test
    fun 堆超限按内存失败而不是把进程撞没() {
        val outcome = bridge.evaluate(
            seg("var s = ''; while (true) { s += new Array(1024).join('x'); if (s.length > 1e12) break } result = s"),
            deadlineAfter(5_000),
        )
        assertEquals("内核回的错因：${outcome.error}", JsStatus.MEMORY, outcome.status)
        val next = bridge.evaluate(seg("result = 'ok'"), deadlineAfter(5_000))
        assertEquals("堆耗尽之后同一个桥接层必须还能跑", JsStatus.OK, next.status)
    }

    @Test
    fun 语法错误归语法而不是运行时() {
        val outcome = bridge.evaluate(seg("result = "), deadlineAfter(5_000))
        assertEquals(JsStatus.SYNTAX, outcome.status)
    }

    @Test
    fun 绕过垫片直呼白名单外的能力会被就地拒绝() {
        val outcome = bridge.evaluate(seg("result = JSON.stringify(__host_call('cache', '[]'))"), deadlineAfter(5_000))
        assertEquals(JsStatus.OK, outcome.status)
        assertTrue(outcome.text!!.contains("\"ok\":false"))
        assertTrue(outcome.text!!.contains("cache"))
    }

    @Test
    fun 明确拒绝的能力归不支持而不是运行时错误() {
        val outcome = bridge.evaluate(seg("java.cookieManager('a')"), deadlineAfter(5_000))
        assertEquals(JsStatus.UNSUPPORTED_API, outcome.status)
        assertTrue(outcome.error!!.contains("cookieManager"))
    }

    @Test
    fun 返回Promise的脚本按不支持处置而不是折叠成空值() {
        val outcome = bridge.evaluate(seg("result = Promise.resolve('x')"), deadlineAfter(5_000))
        assertEquals(JsStatus.UNSUPPORTED_API, outcome.status)
    }

    @Test
    fun 任务边界的重置清掉上一个任务留下的全局量() {
        val first = bridge.evaluate(seg("globalThis.leftover = 1"), deadlineAfter(5_000))
        assertEquals(JsStatus.OK, first.status)
        bridge.reset()
        val second = bridge.evaluate(seg("result = typeof leftover"), deadlineAfter(5_000))
        assertEquals(JsStatus.OK, second.status)
        assertEquals("undefined", second.text)
    }
}
