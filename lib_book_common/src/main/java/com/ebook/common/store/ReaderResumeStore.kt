package com.ebook.common.store

import androidx.core.content.edit

/** 只记录仍在阅读的条目。章、页和正文锚点归书架进度。 */
object ReaderResumeStore {
    data class Entry(val noteUrl: String, val entryId: String)

    @Synchronized
    fun markReading(noteUrl: String, entryId: String) {
        if (noteUrl.isBlank()) return
        ReaderPreferences.resume.edit(commit = true) {
            if (entryId.isBlank()) {
                clear()
            } else {
                putString("note_url", noteUrl)
                putString("entry_id", entryId)
            }
        }
    }

    @Synchronized
    fun clear(expected: Entry) {
        if (pending() == expected) ReaderPreferences.resume.edit(commit = true) { clear() }
    }

    @Synchronized
    fun pending(): Entry? {
        val prefs = ReaderPreferences.resume
        val url = prefs.getString("note_url", null) ?: return null
        val id = prefs.getString("entry_id", null) ?: return null
        return Entry(url, id)
    }
}
