package com.ebook.api.utils

import com.ebook.api.config.ServerAddressStore
import com.ebook.api.intercepter.EncodingInterceptor
import com.xrn1997.common.di.AuthAllowedHosts
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.serialization.json.Json
import okhttp3.ConnectionSpec
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import javax.inject.Named
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {
    @Provides
    @Singleton
    fun providesNetworkJson(): Json = Json { ignoreUnknownKeys = true }

    /** 认证白名单与 Retrofit 共用本进程冻结的基址。 */
    @Provides
    @Singleton
    @AuthAllowedHosts
    fun provideAuthAllowedHosts(store: ServerAddressStore): Set<String> =
        store.effective()?.host?.let { setOf(it) } ?: emptySet()

    /** 书源请求永不携带登录凭证。 */
    @Provides
    @Singleton
    @Named("source")
    fun provideSourceOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .addInterceptor(EncodingInterceptor("UTF-8"))
        .build()

    /** 发布接口走独立的匿名 HTTPS 客户端，不使用书源的编码拦截器。 */
    @Provides
    @Singleton
    @Named("release")
    fun provideReleaseOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
        .connectionSpecs(listOf(ConnectionSpec.MODERN_TLS))
        .followSslRedirects(false)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()
}
