package com.ebook.api.service.user

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.ebook.api.RetrofitBuilder
import com.ebook.api.config.ServerAddress
import com.ebook.api.config.ServerAddressStore
import com.ebook.api.entity.LoginRequest
import com.ebook.api.entity.RefreshTokenRequest
import com.ebook.api.testfixture.apiAdapter
import com.ebook.api.utils.CoroutineAdapter
import com.ebook.api.utils.NetworkModule
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketEffect
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UserNetworkTest {
    private var reply = """{"code":"00000","data":null}"""
    private val sent = mutableListOf<Request>()
    private val network by lazy {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            sent += chain.request()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(reply.toResponseBody("application/json".toMediaType())).build()
        }.build()
        network("https://account.example", client)
    }

    private fun network(url: String, client: OkHttpClient): UserNetwork {
        val context = ApplicationProvider.getApplicationContext<Context>()
        check(ServerAddressStore(context).save(checkNotNull(ServerAddress.parse(url))))
        val retrofit = RetrofitBuilder({ client }, NetworkModule.providesNetworkJson())
        return UserNetwork(retrofit, ServerAddressStore(context), apiAdapter())
    }

    @Test
    fun `空载荷能确认退出，登录时交给页面提示，业务拒绝保留原始错误`() = runTest {
        network.logout().getOrThrow()
        val request = LoginRequest("reader@example.org", "pw")
        val missing = network.login(request).missingPayloadAs("请重新登录").exceptionOrNull()
        assertTrue(missing is MissingPayloadException)
        assertEquals("请重新登录", missing?.message)

        reply = """{"code":"A0201","error":"账户不存在"}"""
        val rejected = network.login(request).missingPayloadAs("请重新登录").exceptionOrNull()
        assertEquals("A0201", (rejected as CoroutineAdapter.ApiException).code)
        assertEquals("账户不存在", rejected.message)
    }

    @Test
    fun `头像作为 JPEG 上传，成功响应仍须给出可用地址`() = runTest {
        val bytes = byteArrayOf(1, 2, 3)
        reply = """{"code":"00000","data":{"url":" "}}"""
        val missing = network.uploadAvatar(bytes, "photo.jpg").exceptionOrNull()
        assertTrue(missing is MissingPayloadException)
        val request = sent.single()
        assertEquals("/api/uploads/avatar", request.url.encodedPath)
        val part = (request.body as MultipartBody).parts.single()
        val disposition = requireNotNull(part.headers?.get("Content-Disposition"))
        assertTrue(disposition.contains("name=\"avatar\""))
        assertTrue(disposition.contains("filename=\"photo.jpg\""))
        assertEquals("image/jpeg", part.body.contentType().toString())
        assertArrayEquals(bytes, Buffer().apply { part.body.writeTo(this) }.readByteArray())

        reply = """{"code":"00000","data":{"url":"https://account.example/avatar.jpg"}}"""
        assertEquals("https://account.example/avatar.jpg", network.uploadAvatar(bytes, "photo.jpg").getOrThrow())
    }

    @Test
    fun `续期请求已送达但响应丢失时不重发旧凭证`() = runTest {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse(body = """{"code":"00000","data":{"user":{"uid":1},"token":"old","refresh_token":"once"}}"""))
            server.enqueue(MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build())
            server.enqueue(MockResponse(body = """{"code":"A0230","error":"已轮换"}"""))
            val account = network(server.url("/").toString(), OkHttpClient())
            val login = account.login(LoginRequest("reader@example.org", "pw")).getOrThrow()
            server.takeRequest()
            val result = account.refresh(RefreshTokenRequest(requireNotNull(login.refreshToken)))

            assertEquals(2, server.requestCount)
            val request = server.takeRequest()
            assertEquals("/api/auth/refresh", request.target)
            val body = Json.parseToJsonElement(requireNotNull(request.body).utf8())
            assertEquals(Json.parseToJsonElement("""{"refresh_token":"once"}"""), body)
            assertEquals(TokenRefresh.TransportFailure, result)
        }
    }

    @Test
    fun `仅旧协议可只更新 access，缺凭据与明确拒绝分开处理`() = runTest {
        val request = RefreshTokenRequest("old")
        reply = """{"code":"00000","data":{"token":"new","refresh_token":"renew"}}"""
        assertEquals(TokenRefresh.Rotated("new", "renew"), network.refresh(request))
        reply = """{"code":"00000","data":{"token":"new"}}"""
        assertEquals(TokenRefresh.Rotated("new", null), network.refresh(request))
        val recovery = RefreshTokenRequest("old", recoveryVerifier = "v".repeat(43))
        assertEquals(TokenRefresh.NotEstablished, network.refresh(recovery))
        reply = """{"code":"00000","data":{"token":" "}}"""
        assertEquals(TokenRefresh.NotEstablished, network.refresh(request))
        reply = """{"code":"B0001","error":"系统暂时不可用"}"""
        assertEquals(TokenRefresh.NotEstablished, network.refresh(request))
        for (code in listOf("A0230", "A0201")) {
            sent.clear()
            reply = """{"code":"$code","error":"登录已失效"}"""
            assertEquals(TokenRefresh.Rejected(code, "登录已失效"), network.refresh(request))
            assertEquals(1, sent.size)
        }
    }
}
