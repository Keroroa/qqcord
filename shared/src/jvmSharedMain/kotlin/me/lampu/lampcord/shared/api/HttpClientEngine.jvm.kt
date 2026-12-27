package me.lampu.lampcord.shared.api

import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.okhttp.OkHttp
import me.lampu.lampcord.shared.settings.Settings
import okhttp3.ConnectionPool
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.util.concurrent.TimeUnit

private val sharedOkHttpConnectionPool = ConnectionPool(12, 3, TimeUnit.MINUTES).also { pool ->
    DynamicProxyRouter.onEvictConnections = {
        runCatching { pool.evictAll() }
    }
}

private val DIRECT_AI_DOMAINS = setOf(
    "api.deepseek.com",
    "dashscope.aliyuncs.com",
    "ark.cn-beijing.volces.com",
    "open.bigmodel.cn",
    "api.siliconflow.cn",
    "api.siliconflow.com",
    "api.moonshot.cn",
    "api.minimaxi.com",
    "api.minimax.chat",
    "api.hunyuan.cloud.tencent.com"
)

private fun isPrivateOrLocalHost(host: String): Boolean {
    if (host.isEmpty()) return true
    if (host == "127.0.0.1" || host == "localhost" || host == "::1" || host == "[::1]" || host.endsWith(".local")) {
        return true
    }
    if (host.startsWith("10.") || host.startsWith("192.168.")) return true
    if (host.startsWith("172.")) {
        val secondOctet = host.removePrefix("172.").substringBefore('.').toIntOrNull()
        if (secondOctet != null && secondOctet in 16..31) return true
    }
    return false
}

private object DynamicAppProxySelector : ProxySelector() {
    override fun select(uri: URI?): List<Proxy> {
        val host = uri?.host?.lowercase().orEmpty()
        if (isPrivateOrLocalHost(host) || host in DIRECT_AI_DOMAINS) {
            return listOf(Proxy.NO_PROXY)
        }

        if (DynamicProxyRouter.clashEnabled) {
            return listOf(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", DynamicProxyRouter.clashMixedPort)))
        }

        val proxyUrl = runCatching { Settings.shared.httpProxyUrl }.getOrDefault("").ifBlank {
            System.getenv("HTTPS_PROXY")
                ?: System.getenv("https_proxy")
                ?: System.getenv("ALL_PROXY")
                ?: System.getenv("all_proxy")
                ?: System.getenv("HTTP_PROXY")
                ?: System.getenv("http_proxy")
                ?: System.getProperty("https.proxyHost")?.let { envHost ->
                    val port = System.getProperty("https.proxyPort") ?: "8080"
                    "http://$envHost:$port"
                }
                ?: ""
        }

        if (proxyUrl.isNotBlank()) {
            try {
                val formatted = if (!proxyUrl.startsWith("http://") && !proxyUrl.startsWith("https://") && !proxyUrl.startsWith("socks")) {
                    "http://$proxyUrl"
                } else proxyUrl
                val parsed = io.ktor.http.Url(formatted)
                val type = if (formatted.startsWith("socks", ignoreCase = true)) Proxy.Type.SOCKS else Proxy.Type.HTTP
                return listOf(Proxy(type, InetSocketAddress(parsed.host, parsed.port)))
            } catch (_: Exception) {
            }
        }

        return listOf(Proxy.NO_PROXY)
    }

    override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) {
        // Handled by caller retry/error paths.
    }
}

actual fun httpClientEngine(): HttpClientEngine = OkHttp.create {
    config {
        connectionPool(sharedOkHttpConnectionPool)
        proxySelector(DynamicAppProxySelector)
    }
}

actual fun directHttpClientEngine(): HttpClientEngine = OkHttp.create {
    config {
        proxy(Proxy.NO_PROXY)
    }
}
