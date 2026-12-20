package com.ebook.api

import dagger.Lazy
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.converter.scalars.ScalarsConverterFactory
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Retrofit 构建器
 *
 * 设计原则：
 * - 使用 lib_common 共享的 `Call.Factory`（AuthInterceptor + 白名单 + debug 脱敏日志），
 *   不再自建 OkHttpClient（见 ADR-0014）；`dagger.Lazy` 防 Hilt 循环依赖
 * - 每个 Network 类可以创建自己的 Retrofit 实例
 * - JSON 解析显式注册 kotlinx 转换器（复用 Hilt 的 [Json] 配置，与 mock 链路同一套），
 *   Retrofit 3.x 不内置 JSON 转换器，只挂 Scalars 时 @Serializable 返回类型无法解析，
 *   真实后端一接即崩（此前仅靠 mock 链路开发未暴露）
 */
@Singleton
class RetrofitBuilder @Inject constructor(
    private val okhttpCallFactory: Lazy<Call.Factory>,
    private val networkJson: Json
) {
    /**
     * 获取 Retrofit 对象
     *
     * @param url 基础 URL
     */
    fun getRetrofitObject(url: String): Retrofit = build(url, networkJson) { okhttpCallFactory.get().newCall(it) }

    /**
     * 复用认证白名单、刷新后凭证与连接池。调试版的 BODY 日志会读完整个归档，并写出规则、
     * 私人评论和仅展示一次的 OPDS 密钥，因此书库接口从共享客户端派生并移除日志拦截器。
     * 禁止自动跟随重定向，避免带原件或规则的请求被转发到别的主机。
     */
    internal fun libraryRetrofit(url: String): Retrofit {
        val shared = okhttpCallFactory.get()
        val client = if (shared is OkHttpClient) {
            shared.newBuilder().apply {
                interceptors().removeAll { it is HttpLoggingInterceptor }
                networkInterceptors().removeAll { it is HttpLoggingInterceptor }
                followRedirects(false)
            }.build()
        } else shared
        // 服务端按 locator 在请求中的原始字节数限长，缩进会把本来有效的位置推过上限。
        return build(url, Json(networkJson) { prettyPrint = false }, client)
    }

    private fun build(url: String, json: Json, calls: Call.Factory): Retrofit {
        return Retrofit.Builder()
            .baseUrl(url)
            // kotlinx 转换器优先：复用注入的 Json（ignoreUnknownKeys 等），与 mock 链路配置一致；
            // Scalars 殿后处理 String 返回类型（如书源 HTML）
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .addConverterFactory(ScalarsConverterFactory.create())
            .callFactory(calls)
            .build()
    }
}
