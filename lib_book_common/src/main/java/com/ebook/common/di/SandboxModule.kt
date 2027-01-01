package com.ebook.common.di

import android.content.Context
import com.ebook.source.sandbox.JsLimits
import com.ebook.source.sandbox.JsSandboxClient
import com.ebook.source.sandbox.JsSandboxConnector
import com.ebook.source.sandbox.JsSandboxHost
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Named
import javax.inject.Singleton
import okhttp3.OkHttpClient

/** 用无账号凭证的书源客户端装配沙箱。首次脚本求值才建立连接。 */
@Module
@InstallIn(SingletonComponent::class)
object SandboxModule {

    @Provides
    @Singleton
    fun provideJsSandboxHost(
        @ApplicationContext context: Context,
        @Named("source") sourceClient: OkHttpClient,
    ): JsSandboxHost {
        val limits = JsLimits()
        return JsSandboxHost(
            client = JsSandboxClient(
                openChannel = { JsSandboxConnector(context, limits).open() },
                limits = limits,
            ),
            baseClient = sourceClient,
            limits = limits,
        )
    }
}
