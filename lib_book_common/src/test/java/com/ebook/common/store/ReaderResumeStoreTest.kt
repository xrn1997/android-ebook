package com.ebook.common.store

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReaderResumeStoreTest {
    @Test
    fun `旧阅读器的退出不清除新条目，试读不会触发下次恢复`() {
        val app: Application = ApplicationProvider.getApplicationContext()
        ReaderPreferences.init(app)
        val old = ReaderResumeStore.Entry("book", "first")
        val current = old.copy(entryId = "second")
        ReaderResumeStore.markReading(old.noteUrl, old.entryId)
        ReaderResumeStore.markReading(current.noteUrl, current.entryId)
        ReaderResumeStore.clear(old)
        ReaderPreferences.init(app)
        assertEquals(current, ReaderResumeStore.pending())

        ReaderResumeStore.clear(current)
        assertNull(ReaderResumeStore.pending())
        ReaderResumeStore.markReading(current.noteUrl, current.entryId)
        ReaderResumeStore.markReading("preview", "")
        assertNull(ReaderResumeStore.pending())
    }
}
