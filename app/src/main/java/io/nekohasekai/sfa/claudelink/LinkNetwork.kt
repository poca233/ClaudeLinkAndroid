package io.nekohasekai.sfa.claudelink

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL
import javax.net.ssl.HttpsURLConnection

data class LinkResponse(val code: Int, val body: String, val elapsed: Long, val tls: String, val headers: Map<String, List<String>>)
data class LinkExitReference(val location: String, val timeZone: String?)
data class LinkCheck(val title: String, val detail: String, val kind: Int = 0, val ip: String? = null,
    val pending: Boolean = false, val tlsVerified: Boolean? = null, val reference: LinkExitReference? = null,
    val label: String? = null) {
    val displayLabel: String get() = when {
        pending -> "检测中"
        label == "未验证" -> "未通过"
        label != null -> label
        kind > 0 -> "通过"
        kind < 0 -> "失败"
        else -> "注意"
    }
}

object LinkNetwork {
    fun get(url: String, proxy: Boolean, limit: Int = 256 * 1024, follow: Boolean = false, systemRoute: Boolean = false,
        readBody: Boolean = true, control: LinkRequestControl? = null, headers: Map<String, String> = emptyMap(),
        network: android.net.Network? = null): LinkResponse {
        val address = URL(url)
        require(address.protocol in setOf("http", "https")) { "仅支持 HTTP/HTTPS 地址" }
        val connection = (when {
            network != null -> { require(!proxy); network.openConnection(address, Proxy.NO_PROXY) }
            proxy -> address.openConnection(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", 17890)))
            systemRoute -> address.openConnection(Proxy.NO_PROXY)
            else -> address.openConnection()
        }) as HttpURLConnection
        control?.attach { connection.disconnect() }
        val start = System.nanoTime()
        try {
            connection.connectTimeout = 5000
            connection.readTimeout = 5000
            connection.instanceFollowRedirects = follow
            connection.setRequestProperty("User-Agent", "ClaudeLinkAndroid/0.1 (sing-box)")
            connection.setRequestProperty("Accept", "*/*")
            headers.forEach { (key, value) -> connection.setRequestProperty(key, value) }
            control?.check()
            val code = connection.responseCode
            val source = if (!readBody) null else if (code >= 400) connection.errorStream else connection.inputStream
            val data = ByteArrayOutputStream()
            source?.use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    control?.check()
                    val count = input.read(buffer)
                    if (count < 0) break
                    require(data.size() + count <= limit) { "返回内容超过大小限制" }
                    data.write(buffer, 0, count)
                }
            }
            return LinkResponse(code, data.toString("UTF-8"), (System.nanoTime() - start) / 1_000_000,
                if (connection is HttpsURLConnection) connection.cipherSuite else "", connection.headerFields.filterKeys { it != null })
        } finally { control?.finish(); LinkDeadline.release { connection.disconnect() } }
    }

    suspend fun request(url: String, proxy: Boolean, limit: Int = 256 * 1024, follow: Boolean = false,
        systemRoute: Boolean = false, readBody: Boolean = true, timeoutMs: Long = 12_000,
        headers: Map<String, String> = emptyMap(), network: android.net.Network? = null): LinkResponse = LinkDeadline.run(timeoutMs) { control ->
        get(url, proxy, limit, follow, systemRoute, readBody, control, headers, network)
    }

    suspend fun subscription(url: String, proxy: Boolean): LinkResponse {
        // Resolve redirects explicitly so subscription errors never become a misleading empty import.
        var current = URL(url)
        require(current.protocol in setOf("http", "https")) { "仅支持 HTTP/HTTPS 订阅" }
        repeat(6) {
            val response = request(current.toString(), proxy, 4 * 1024 * 1024, timeoutMs = 15_000)
            if (response.code !in setOf(301, 302, 303, 307, 308)) {
                require(response.code in 200..299) { "订阅服务器返回 HTTP ${response.code}，旧节点保持不变" }
                return response
            }
            val location = response.headers.entries.find { it.key.equals("Location", true) }?.value?.firstOrNull() ?: error("订阅重定向缺少地址")
            val next = URL(current, location)
            require(next.protocol in setOf("http", "https") && !(current.protocol == "https" && next.protocol == "http")) { "订阅重定向不安全，已停止更新" }
            current = next
        }
        error("订阅重定向次数过多，旧节点保持不变")
    }

    fun traffic(header: String?): JSONObject {
        val result = JSONObject()
        header?.split(';')?.forEach { field ->
            val name = field.substringBefore('=').trim().lowercase()
            val value = field.substringAfter('=', "").trim().toLongOrNull()
            if (name in setOf("upload", "download", "total", "expire") && value != null && value >= 0) result.put(name, value)
        }
        return result
    }

    suspend fun checks(ipv6: Boolean, progress: (List<LinkCheck>, Int, Int) -> Unit = { _, _, _ -> }): List<LinkCheck> {
        val probes = listOf(
            LinkProbe("系统 VPN 网页访问", 18_000) { control -> LinkSystemNetwork.check(control) },
            LinkProbe(LinkDnsLeak.TITLE, LinkDnsLeak.TIMEOUT_MS + 1000, workerDeadline = false,
                pendingDetail = "正在查询 50 个随机域名（IPv4-only / IPv6-only 各 25 个），最多 30 秒…") { _ -> LinkSystemNetwork.dnsLeak(ipv6) },
            LinkProbe("普通出口", 14_000) { control ->
                    val r = get("https://api.ipify.org?format=json", true, limit = 4096, control = control)
                    require(r.code == 200)
                    val ip = JSONObject(r.body).getString("ip")
                    var geo = "地区未知"
                    var zone: String? = null
                    runCatching {
                        val info = JSONObject(get("https://ipwho.is/$ip", true, limit = 32 * 1024, control = control).body)
                        if (info.optBoolean("success")) {
                            geo = info.optString("country") + " · " + info.optString("city")
                            zone = info.optJSONObject("timezone")?.optString("id")
                        }
                    }
                    LinkCheck("普通出口", "$ip · ${r.elapsed} ms\n通过本地 HTTP 代理独立检测；不代表系统 VPN 网页可用。", 1, ip,
                        reference = LinkExitReference(geo, zone))
            },
            *listOf("Cloudflare 出口" to "https://www.cloudflare.com/cdn-cgi/trace", "Claude 出口" to "https://api.anthropic.com/cdn-cgi/trace").map { (name, url) ->
                LinkProbe(name) { control ->
                        val r = get(url, true, limit = 16 * 1024, control = control)
                        LinkDiagnostics.trace(name, r)
                }
            }.toTypedArray(),
            *listOf("Anthropic API" to "https://api.anthropic.com/v1/models", "Claude 登录页" to "https://claude.ai/login", "登录跳转域名" to "https://claude.com/", "OAuth 服务域名" to "https://platform.claude.com/").map { (name, url) ->
                LinkProbe(name) { control ->
                        // Only HTTP status/TLS are needed; never wait for a challenge or streaming page body.
                        val r = get(url, true, readBody = false, control = control)
                        LinkDiagnostics.service(name, r)
                }
            }.toTypedArray(),
            LinkProbe("IPv6 出口能力", optional = true) { control ->
                val r = get("https://api6.ipify.org?format=json", true, limit = 4096, control = control)
                if (r.code == 200) LinkCheck("IPv6 出口能力", "代理服务器的 IPv6 出口：${JSONObject(r.body).optString("ip")}\n${if (!ipv6) "手机 IPv6 已在隧道内限制。" else "手机隧道允许 IPv6。"}\n这不是 IPv6 泄露结论。", label = "参考")
                else LinkCheck("IPv6 出口能力", "探测 HTTP ${r.code}；无法确认代理的 IPv6 出口能力。", label = "未验证")
            },
        )
        return LinkDiagnostics.run(probes, progress = progress)
    }

    fun failure(error: Throwable): String = when (error) {
        is java.net.SocketTimeoutException -> "连接超时"
        is javax.net.ssl.SSLException -> "TLS 或证书校验失败"
        is java.net.UnknownHostException -> "域名解析失败"
        is java.net.ConnectException -> "连接失败，请检查节点与连接状态"
        else -> "操作失败（${error.javaClass.simpleName}），请核对配置"
    }
}
