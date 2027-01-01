package com.ebook.me.library

import com.ebook.api.config.ServerAddress
import com.ebook.api.library.LibraryKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryAccessStateTest {
    @Test
    fun `目录地址使用服务器根路径且支持 IPv6 与自定义端口`() {
        val address = ServerAddress("https", "::1", 8443)
        assertEquals("https://[::1]:8443/opds/v2", LibraryAccessState(address = address).catalog)
        assertNull(LibraryAccessState(address = null).catalog)
    }

    @Test
    fun `凭据名去掉首尾空白并按 Unicode 码点限制长度`() {
        val name = "📖".repeat(100)
        assertEquals(name, opdsKeyName(" $name "))
        assertNull(opdsKeyName(name + "字"))
        assertNull(opdsKeyName("  "))
    }

    @Test
    fun `备份选择器只在原会话有效，相同账号重登或另一个实例也不能接收旧地址`() {
        val address = ServerAddress("https", "own.example", 443)
        val first = LibraryAccessState(7, address)
        val launched = first.sessionId
        assertTrue(first.copy(keyBusy = true).acceptsExport(launched))
        assertFalse(first.copy(exporting = true).acceptsExport(launched))
        assertFalse(first.copy(userId = 0).acceptsExport(launched))
        assertFalse(LibraryAccessState(7, address).acceptsExport(launched))
        assertFalse(LibraryAccessState(7, ServerAddress("https", "new.example", 443)).acceptsExport(launched))
    }

    @Test
    fun `仅签发结果可显示密码且关窗后凭据列表不含密码`() {
        val key = LibraryKey(7, "平板", "2026-12-01", "only-once")
        val state = LibraryAccessState().issued(key)
        assertEquals("only-once", state.password?.value)
        assertFalse(state.toString().contains("only-once"))
        val dismissed = state.copy(password = null)
        assertNull(dismissed.password)
        assertEquals(listOf(key.copy(secret = null)), dismissed.keys)
        assertNull(dismissed.issued(key.copy(secret = null)).password)
    }
}
