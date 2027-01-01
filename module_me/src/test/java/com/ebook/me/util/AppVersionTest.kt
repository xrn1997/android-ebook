package com.ebook.me.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppVersionTest {
    private fun version(raw: String) = checkNotNull(AppVersion.parse(raw)) { raw }

    @Test
    fun `比较每一段的数值 缺段补零 兼容历史前缀和补发尾缀`() {
        assertEquals(0, version(" V1.2 ").compareTo(version("v1.2.0")))
        assertTrue(version("1.10.0") > version("V1.9.0"))
        assertTrue(version("1.2.3.9") < version("1.2.4"))
        assertTrue(version("V1.1.7alpha") > version("1.1.7"))
        assertTrue(version("1.2beta") < version("1.2.1"))
        assertEquals("1.1.7alpha", normalizeVersionTag("V1.1.7alpha"))
    }

    @Test
    fun `拒绝缺少或越界的数字段以及夹在段间的尾缀`() {
        for (tag in listOf("", "abc", "1.x", "1..2", "1.2.", "v1.-1.0", "1.2beta.3", "1.2.99999999999")) {
            assertNull(tag, AppVersion.parse(tag))
        }
    }
}
