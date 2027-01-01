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
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import java.net.ProtocolException
import java.util.concurrent.TimeUnit
import javax.inject.Named
import javax.inject.Singleton

internal fun HttpUrl.sameOriginAs(other: HttpUrl): Boolean =
    scheme == other.scheme && host == other.host && port == other.port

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
        .addNetworkInterceptor { chain ->
            // 每一跳都与初始请求比较。OkHttp 默认只会移除部分敏感头，书源可自定义任意头。
            val initial = chain.call().request()
            val request = chain.request()
            if (request.url.sameOriginAs(initial.url)) {
                chain.proceed(request)
            } else {
                if (request.body != null || initial.header("Host") != null) {
                    throw ProtocolException("书源跨站跳转不能重发请求体或自定义 Host")
                }
                val anonymous = request.newBuilder().removeHeader("Cookie")
                initial.headers.names().forEach { anonymous.removeHeader(it) }
                chain.proceed(anonymous.build())
            }
        }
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
