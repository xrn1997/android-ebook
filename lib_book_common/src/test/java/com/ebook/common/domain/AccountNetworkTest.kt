package com.ebook.common.domain

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.ebook.api.RetrofitBuilder
import com.ebook.api.auth.RefreshUnavailableException
import com.ebook.api.config.ServerAddress
import com.ebook.api.config.ServerAddressNotConfiguredException
import com.ebook.api.config.ServerAddressStore
import com.ebook.api.entity.LoginRequest
import com.ebook.api.service.comment.CommentNetwork
import com.ebook.api.service.user.UserNetwork
import com.ebook.api.testfixture.apiAdapter
import com.ebook.api.utils.CoroutineAdapter
import com.ebook.common.repository.CommentRepository
import com.ebook.common.util.userMessage
import com.xrn1997.common.di.AuthInterceptor
import com.xrn1997.common.di.TokenHolder
import java.io.EOFException
import java.security.MessageDigest
import java.util.Base64
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.logging.HttpLoggingInterceptor
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AccountNetworkTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val request = LoginRequest("user@example.org", "password-marker")

    @Test
    fun `未配置服务器时登录和评论都保留配置提示且不触发网络`() = runBlocking {
        val addresses = ServerAddressStore(app)
        val retrofit = RetrofitBuilder({ error("不应创建 HTTP 客户端") }, Json)
        val api = apiAdapter()
        val login = UserNetwork(retrofit, addresses, api).login(request)
        val comments = CommentRepository(CommentNetwork(retrofit, addresses), api).getUserComments()
        for (result in listOf(login, comments)) {
            val failure = result.exceptionOrNull()
            assertTrue(failure is ServerAddressNotConfiguredException)
            assertTrue(failure!!.userMessage().contains("服务器地址"))
        }
    }

    @Test
    fun `评论过滤先排除空白和重复键，再发送服务端允许的前五十个键`() = runBlocking {
        val sent = mutableListOf<okhttp3.HttpUrl>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            sent += chain.request().url
            val json = """{"code":"00000","data":{"items":[]}}"""
            Response.Builder().protocol(Protocol.HTTP_1_1).request(chain.request())
                .code(200).message("OK").body(json.toResponseBody("application/json".toMediaType())).build()
        }.build()
        val source = CommentNetwork(RetrofitBuilder({ client }, Json), addresses())
        val comments = CommentRepository(source, apiAdapter())
        val keys = (1..51).map { "ck1:k$it#0" }
        comments.getComments(listOf("", "  ", keys.first()) + keys, 1).getOrThrow()
        assertEquals(keys.take(50), sent.single().queryParameter("comment_keys")?.split(","))
    }

    @Test
    fun `调试客户端不记录登录请求和响应正文`() = runBlocking {
        val log = mutableListOf<String>()
        val client = OkHttpClient.Builder()
            .addInterceptor(HttpLoggingInterceptor { log.add(it) }.apply {
                level = HttpLoggingInterceptor.Level.BODY
            })
            .addInterceptor { chain ->
                val json = """{"code":"00000","data":{"token":"response-marker"}}"""
                Response.Builder().protocol(Protocol.HTTP_1_1).request(chain.request())
                    .code(200).message("OK").body(json.toResponseBody("application/json".toMediaType())).build()
            }.build()

        val result = network(client, apiAdapter()).login(request).getOrThrow()
        assertEquals("response-marker", result.token)
        assertTrue(log.none { it.contains(request.password) || it.contains("response-marker") })
    }

    @Test
    fun `操作的两次请求之间重新登录 即使账号相同也不能误用新凭据`() = runBlocking {
        val sessions = AndroidUserSessionManager(app, TokenHolder())
        val user = UserSession(1, "甲", "", "", "first", "refresh")
        sessions.saveSession(user)
        val api = CoroutineAdapter(SessionTokenRefresher(sessions) { error("不应刷新") })
        withContext(sessions.version) {
            sessions.saveSession(user.copy(token = "second"))
            var called = false
            val result = api.safeApiCall<String> {
                called = true
                error("不应再次调用")
            }
            assertEquals(false, called)
            assertTrue(result.exceptionOrNull() is CoroutineAdapter.SessionExpiredException)
        }
    }

    @Test
    fun `请求排队期间换账号不会携带新账号凭据发出旧操作`() = runBlocking {
        val holder = TokenHolder()
        val sessions = AndroidUserSessionManager(app, holder)
        sessions.saveSession(UserSession(1, "甲", "", "", "ta", "ra"))
        val api = CoroutineAdapter(SessionTokenRefresher(sessions) { error("不应刷新") })
        var sent = false
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                runBlocking { sessions.saveSession(UserSession(2, "乙", "", "", "tb", "rb")) }
                chain.proceed(chain.request())
            }
            .addInterceptor(AuthInterceptor(holder, setOf("sync.example")))
            .addInterceptor {
                sent = true
                throw java.io.IOException("已越过会话检查")
            }.build()

        val result = network(client, api).logout()
        assertTrue(result.exceptionOrNull() is CoroutineAdapter.SessionExpiredException)
        assertEquals("tb", holder.token)
        assertEquals(false, sent)
    }

    @Test
    fun `只对支持恢复的服务端补发一次证明，断线后冷启动仍能找回原轮换`() = runBlocking {
        val holder = TokenHolder()
        val sessions = AndroidUserSessionManager(app, holder)
        sessions.saveSession(UserSession(1, "甲", "", "", "old", "once"))
        val sent = mutableListOf<JsonObject>()
        var supported = false
        var successor: String? = null
        var queries = 0
        val auth = AuthInterceptor(holder, setOf("sync.example"))
        val client = OkHttpClient.Builder().addInterceptor(auth).addInterceptor { chain ->
            val request = chain.request()
            val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            val json = if (request.url.encodedPath == "/api/auth/refresh") {
                val body = Buffer().apply { requireNotNull(request.body).writeTo(this) }.readUtf8()
                sent += Json.parseToJsonElement(body).jsonObject
                val next = successor ?: throw EOFException()
                """{"code":"00000","data":{"token":"new","refresh_token":"$next"}}"""
            } else {
                queries++
                if (supported) response.header("X-Refresh-Recovery", "S256")
                if (request.header("Authorization") == "Bearer new") """{"code":"00000"}""" else """{"code":"A0230"}"""
            }
            response.body(json.toResponseBody("application/json".toMediaType())).build()
        }.build()
        val retrofit = RetrofitBuilder({ client }, Json)
        val server = addresses()
        fun comments(manager: AndroidUserSessionManager): CommentRepository {
            lateinit var user: UserNetwork
            val api = CoroutineAdapter(SessionTokenRefresher(manager) { user })
            user = UserNetwork(retrofit, server, api)
            return CommentRepository(CommentNetwork(retrofit, server), api)
        }

        val comments = comments(sessions)
        assertTrue(comments.getUserComments().exceptionOrNull() is RefreshUnavailableException)
        assertEquals(setOf("refresh_token"), sent.single().keys)
        supported = true
        assertTrue(comments.getUserComments().exceptionOrNull() is RefreshUnavailableException)
        assertEquals(3, sent.size)
        assertEquals(2, queries)
        assertTrue("recovery_verifier" !in sent[1])
        val challenge = sent[1].getValue("recovery_challenge").jsonPrimitive.content
        assertTrue("recovery_challenge" !in sent[2])
        val verifier = sent[2].getValue("recovery_verifier").jsonPrimitive.content
        val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray())
        assertEquals(challenge, Base64.getUrlEncoder().withoutPadding().encodeToString(digest))

        successor = "next"
        supported = false // 代理漏传一次能力头，已发起的轮换仍用原证明。
        comments(AndroidUserSessionManager(app, holder)).getUserComments().getOrThrow()
        assertEquals(4, queries)
        assertEquals(verifier, sent.last().getValue("recovery_verifier").jsonPrimitive.content)
        assertEquals("once", sent.last().getValue("refresh_token").jsonPrimitive.content)

        supported = true
        successor = "later"
        comments(AndroidUserSessionManager(app, holder)).getUserComments().getOrThrow()
        assertEquals("next", sent.last().getValue("refresh_token").jsonPrimitive.content)
        assertTrue(sent.last().getValue("recovery_challenge").jsonPrimitive.content != challenge)
        assertTrue("recovery_verifier" !in sent.last())
    }

    private fun addresses(): ServerAddressStore {
        check(ServerAddressStore(app).save(checkNotNull(ServerAddress.parse("https://sync.example"))))
        return ServerAddressStore(app)
    }

    private fun network(client: OkHttpClient, adapter: CoroutineAdapter): UserNetwork =
        UserNetwork(RetrofitBuilder({ client }, Json), addresses(), adapter)
}
