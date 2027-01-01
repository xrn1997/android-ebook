package com.ebook.source.sandbox

import com.ebook.source.script.JsApiTarget
import com.ebook.source.script.JsHostApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class JsHostApiTest {

    @Test
    fun `仅允许指定操作回调主进程`() {
        val host = JsHostApi.entries.filter { it.target == JsApiTarget.HOST }
        assertEquals(
            setOf(
                "ajax", "post", "load", "responseCode", "putVar", "getVar", "rmVar",
                "sourceGetVariable", "sourceSetVariable", "getElements", "getElement",
                "queryString", "putToPage", "setContent", "cookieGet", "cookieSet", "cookieRemove",
                "toast", "log",
            ),
            host.map { it.jsName }.toSet(),
        )
    }

    @Test
    fun `每个协议名只解析到自己的能力，表外名字默认拒绝`() {
        JsHostApi.entries.forEach { assertEquals(it, JsHostApi.byJsName(it.jsName)) }
        assertNull(JsHostApi.byJsName("cache"))
        assertNull(JsHostApi.byJsName("Java"))
    }
}
