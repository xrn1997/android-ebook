package com.ebook.api

import com.ebook.api.service.user.REFRESH_PATH
import com.ebook.api.utils.RequestSession
import com.xrn1997.common.di.AuthInterceptor
import dagger.Lazy
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.RequestBody
import okhttp3.logging.HttpLoggingInterceptor
import okio.BufferedSink
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.converter.scalars.ScalarsConverterFactory

@Singleton
class RetrofitBuilder @Inject constructor(
    private val okhttpCallFactory: Lazy<Call.Factory>,
    private val networkJson: Json
) {
    // 保留共享客户端的白名单鉴权和连接池。旧版 common 在调试时可能装配 BODY 日志。
    private val calls by lazy {
        val shared = okhttpCallFactory.get()
        check(shared is OkHttpClient) { "账号请求必须经过可配置的 OkHttp 客户端" }
        val client = shared.newBuilder().apply {
            interceptors().removeAll { it is HttpLoggingInterceptor }
            networkInterceptors().removeAll { it is HttpLoggingInterceptor }
            followRedirects(false)
            // 在鉴权读取令牌前记录发送版本，避免排队期间轮换后的令牌被误判为旧版本。
            val authIndex = interceptors().indexOfLast { it is AuthInterceptor }
            if (authIndex >= 0) {
                interceptors().add(authIndex, Interceptor { chain ->
                    chain.request().tag(RequestSession::class.java)?.captureOutbound()
                    chain.proceed(chain.request())
                })
            }
            // 在鉴权附加请求头之后检查，挡住排队期间发生的换号。
            val afterAuth = interceptors().indexOfLast { it is AuthInterceptor } + 1
            interceptors().add(afterAuth, Interceptor { chain ->
                val request = chain.request()
                val session = request.tag(RequestSession::class.java)
                if (session?.isCurrent() == false) {
                    throw IOException("请求所属会话已失效")
                }
                chain.proceed(request).also {
                    session?.supportsRecovery = it.header("X-Refresh-Recovery") == "S256"
                }
            })
        }.build()
        Call.Factory { request ->
            val builder = request.newBuilder().tag(RequestSession::class.java, RequestSession.current.get())
            val body = request.body
            // 禁止 OkHttp 原样重发。恢复由会话层另发带证明的请求。
            if (body != null && request.url.encodedPath == REFRESH_PATH) {
                builder.method(request.method, SingleUseBody(body))
            }
            client.newCall(builder.build())
        }
    }

    fun getRetrofitObject(url: String): Retrofit =
        Retrofit.Builder()
            .baseUrl(url)
            .addConverterFactory(networkJson.asConverterFactory("application/json".toMediaType()))
            .addConverterFactory(ScalarsConverterFactory.create())
            .callFactory { calls.newCall(it) }
            .build()
}

private class SingleUseBody(private val body: RequestBody) : RequestBody() {
    override fun isOneShot() = true
    override fun contentType() = body.contentType()
    override fun contentLength() = body.contentLength()
    override fun writeTo(sink: BufferedSink) = body.writeTo(sink)
}
