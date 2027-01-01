package com.ebook.common.store

import android.content.Context
import android.content.SharedPreferences

/** 阅读配置可随系统备份，未结束的阅读会话只属于本机。 */
object ReaderPreferences {
    lateinit var config: SharedPreferences
        private set
    internal lateinit var resume: SharedPreferences
        private set

    fun init(context: Context) {
        val app = context.applicationContext
        config = app.getSharedPreferences("CONFIG", Context.MODE_PRIVATE)
        resume = app.getSharedPreferences("reader_resume", Context.MODE_PRIVATE)
    }
}
