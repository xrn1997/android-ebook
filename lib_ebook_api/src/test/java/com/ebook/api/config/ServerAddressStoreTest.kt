package com.ebook.api.config

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.ebook.api.testfixture.FakeSpContext
import com.ebook.api.testfixture.FakeSharedPreferences
import com.ebook.api.utils.NetworkModule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ServerAddressStoreTest {

    private fun context(): Context = ApplicationProvider.getApplicationContext()

    private fun newStore() = ServerAddressStore(context())

    @Test
    fun `地址和重置标记同时保存 仅下次启动改变请求地址和认证白名单`() {
        val store = newStore()
        assertFalse(store.isConfigured)
        assertFalse(store.hasSessionResetPending())
        val address = ServerAddress.parse("192.168.1.8:8080")!!
        assertTrue(store.save(address))
        assertEquals(address, store.current())
        assertTrue(store.pendingRestart)
        assertNull(store.effective())
        assertTrue(NetworkModule.provideAuthAllowedHosts(store).isEmpty())

        val active = newStore()
        assertEquals(address, active.effective())
        assertEquals(setOf(address.host), NetworkModule.provideAuthAllowedHosts(active))
        assertFalse(active.pendingRestart)
        assertTrue(active.hasSessionResetPending())
        assertTrue(active.clearSessionResetPending())
        assertFalse(newStore().hasSessionResetPending())

        assertTrue(active.reset())
        assertNull(active.current())
        assertEquals(address, active.effective())
        assertTrue(active.pendingRestart)
        val cleared = newStore()
        assertTrue(cleared.hasSessionResetPending())
        assertNull(cleared.effective())
        assertTrue(NetworkModule.provideAuthAllowedHosts(cleared).isEmpty())
    }

    @Test
    fun `历史远端明文地址保留供编辑但重新确认并重启前不能接收凭证`() {
        val address = ServerAddress.parse("http://192.168.1.8:9090")!!
        context().getSharedPreferences("server_address", Context.MODE_PRIVATE)
            .edit().putString("address", address.display).commit()

        val store = newStore()
        assertEquals(address, store.current())
        assertNull(store.effective())
        assertTrue(NetworkModule.provideAuthAllowedHosts(store).isEmpty())
        assertTrue(store.hasSessionResetPending())
        assertFalse(store.pendingRestart)

        assertTrue(store.save(address))
        assertTrue(store.pendingRestart)
        assertNull(store.effective())
        assertEquals(address, newStore().effective())
    }

    @Test
    fun `显式 scheme 默认端口保存后原样读回`() {
        newStore().save(ServerAddress.parse("http://host.example:80")!!)

        assertEquals(80, newStore().current()!!.port)
    }

    @Test
    fun `落盘值损坏时注入自愈清掉脏键且不置待清标记`() {
        val sp = context().getSharedPreferences("server_address", Context.MODE_PRIVATE)
        sp.edit().putString("address", "not a url").commit()

        val store = newStore()

        assertNull(store.effective())
        assertNull(store.current())
        assertFalse("解析不了的脏键应被自愈清掉", sp.contains("address"))
        assertFalse("自愈不是换址，不该触发启动补清", store.hasSessionResetPending())
    }

    @Test
    fun `保存和重置写盘失败时重新注入仍使用旧地址 不要求重启或清会话`() {
        val fake = FakeSharedPreferences()
        val old = ServerAddress.parse("original.example")!!
        storeWith(fake).apply {
            assertTrue(save(old))
            assertTrue(clearSessionResetPending())
        }
        val store = storeWith(fake)
        fake.commitSucceeds = false
        assertFalse(store.save(ServerAddress.parse("http://new.example")!!))
        assertEquals(old, storeWith(fake).effective())
        assertFalse(store.reset())
        for (remaining in listOf(store, storeWith(fake))) {
            assertEquals(old, remaining.current())
            assertFalse(remaining.pendingRestart)
            assertFalse(remaining.hasSessionResetPending())
        }
    }

    @Test
    fun `清除待清标记失败时返回 false 且标记仍可重试`() {
        val fake = FakeSharedPreferences()
        val store = storeWith(fake)
        store.save(ServerAddress.parse("192.168.1.8:8080")!!)

        fake.commitSucceeds = false
        assertFalse(store.clearSessionResetPending())

        assertTrue(store.hasSessionResetPending())
        assertTrue(storeWith(fake).hasSessionResetPending())
    }

    private fun storeWith(fake: FakeSharedPreferences) =
        ServerAddressStore(FakeSpContext(context(), fake))
}
