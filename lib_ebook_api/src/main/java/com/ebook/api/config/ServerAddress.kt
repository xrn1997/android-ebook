package com.ebook.api.config

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * ebook-server 基址（scheme + 主机 + 端口），登录与评论接口共用同一份。
 *
 * 只描述「打到哪台机的哪个口」，不允许路径/查询/凭据：Retrofit 接口是相对路径，
 * 基址带路径会让落位漂移；凭据写进配置没有正当用途（见 ADR-0052）。
 */
data class ServerAddress(
    val scheme: String,
    val host: String,
    val port: Int,
) {
    /** Retrofit baseUrl：恒以 `/` 结尾；IPv6 由 [HttpUrl] 负责加方括号。 */
    val baseUrl: String
        get() = HttpUrl.Builder().scheme(scheme).host(host).port(port).build().toString()

    /** 设置页展示与预填用：`scheme://host:port`（IPv6 带方括号），可被 [parse] 原样读回。 */
    val display: String
        get() = "$scheme://${if (':' in host) "[$host]" else host}:$port"

    /** 仅本机回环免确认。模拟器宿主别名在真机上可能指向局域网设备。 */
    val isCleartextToRemoteHost: Boolean
        get() = scheme == "http" && host != "localhost" && host != "::1" && !isLoopbackV4(host)

    companion object {
        private const val DEFAULT_HTTP_PORT = 9090

        private fun isLoopbackV4(host: String): Boolean {
            if (!host.startsWith("127.")) return false
            val octets = host.split('.')
            return octets.size == 4 && octets.all { it.toIntOrNull()?.toString() == it && it.toInt() in 0..255 }
        }

        /** 省略协议默认 HTTPS。显式 HTTP 未给端口时兼容 ebook-server 的 9090。 */
        fun parse(input: String): ServerAddress? {
            val raw = input.trim()
            if (raw.isEmpty() || raw.any { it.isWhitespace() }) return null

            val scheme = when {
                raw.startsWith("http://", ignoreCase = true) -> "http"
                raw.startsWith("https://", ignoreCase = true) -> "https"
                raw.contains("://") -> return null
                else -> "https"
            }
            val rest = if (raw.contains("://")) raw.substringAfter("://") else raw
            // 反斜杠必须提前拒绝：OkHttp 会把它当路径分隔符，`http://a.com\api` 会被静默
            // 削成主机 a.com，等于放行了一条带路径的基址。
            if (rest.any { it == '@' || it == '?' || it == '#' || it == '\\' }) return null

            val slash = rest.indexOf('/')
            // 只允许一个收尾的 `/`，其余路径一律拒绝
            if (slash >= 0 && rest.substring(slash) != "/") return null
            val authority = if (slash >= 0) rest.substring(0, slash) else rest
            if (authority.isEmpty() || authority.endsWith(":")) return null

            val url = "$scheme://$authority/".toHttpUrlOrNull() ?: return null
            val hasExplicitPort = if (authority.startsWith("[")) {
                authority.contains("]:")
            } else {
                authority.count { it == ':' } == 1
            }
            val port = when {
                hasExplicitPort -> url.port
                scheme == "http" -> DEFAULT_HTTP_PORT
                else -> 443
            }
            return ServerAddress(scheme, url.host, port)
        }
    }
}
