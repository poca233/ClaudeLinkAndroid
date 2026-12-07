package io.nekohasekai.sfa.claudelink

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL
import java.util.TimeZone
import javax.net.ssl.HttpsURLConnection

data class LinkResponse(val code: Int, val body: String, val elapsed: Long, val tls: String, val headers: Map<String, List<String>>)
data class LinkCheck(val title: String, val detail: String, val kind: Int = 0, val ip: String? = null)

object LinkNetwork {
    fun get(url: String, proxy: Boolean, limit: Int = 256 * 1024, follow: Boolean = false, systemRoute: Boolean = false,
        readBody: Boolean = true, control: LinkRequestControl? = null, headers: Map<String, String> = emptyMap()): LinkResponse {
        val address = URL(url)
        require(address.protocol in setOf("http", "https")) { "仅支持 HTTP/HTTPS 地址" }
        val connection = (when {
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
        headers: Map<String, String> = emptyMap()): LinkResponse = LinkDeadline.run(timeoutMs) { control ->
        get(url, proxy, limit, follow, systemRoute, readBody, control, headers)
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
            LinkProbe("出口与时区", 14_000) { control ->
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
                    val zoneText = zone?.takeIf { it in TimeZone.getAvailableIDs() }?.let {
                        val matches = TimeZone.getDefault().hasSameRules(TimeZone.getTimeZone(it))
                        "\n出口参考时区：$it\n手机时区：${TimeZone.getDefault().id}\n时区规则：${if (matches) "匹配" else "不同，可按需手动调整"}"
                    } ?: "\n未获取出口时区"
                    LinkCheck("出口与时区", "$ip\n$geo$zoneText", 1, ip)
            },
            LinkProbe("IPv6") { control ->
                    val r = get("https://api6.ipify.org?format=json", true, limit = 4096, control = control)
                    if (r.code == 200) LinkCheck("IPv6", "通过当前代理可访问 IPv6 出口：${JSONObject(r.body).optString("ip")}" + if (!ipv6) "\n这是代理服务器的出口能力；手机 IPv6 已在隧道内限制。" else "", 0)
                    else LinkCheck("IPv6", "IPv6 出口探测 HTTP ${r.code}；${if (ipv6) "隧道允许 IPv6" else "隧道限制 IPv6"}", 0)
            },
            *listOf("Cloudflare 出口" to "https://www.cloudflare.com/cdn-cgi/trace", "Claude 出口" to "https://api.anthropic.com/cdn-cgi/trace").map { (name, url) ->
                LinkProbe(name) { control ->
                        val r = get(url, true, limit = 16 * 1024, control = control)
                        val ip = r.body.lineSequence().find { it.startsWith("ip=") }?.substringAfter('=')?.trim()
                        require(r.code == 200 && !ip.isNullOrBlank())
                        LinkCheck(name, "$ip · ${r.elapsed} ms", 1, ip)
                }
            }.toTypedArray(),
            *listOf("Claude API" to "https://api.anthropic.com/v1/models", "Claude 登录页" to "https://claude.ai/login", "登录跳转域名" to "https://claude.com/", "OAuth 服务域名" to "https://platform.claude.com/").map { (name, url) ->
                LinkProbe(name) { control ->
                        // Only HTTP status/TLS are needed; never wait for a challenge or streaming page body.
                        val r = get(url, true, readBody = false, control = control)
                        val explanation = when {
                            r.code == 401 -> "服务器已响应，需要账户授权"
                            r.code == 403 -> "请求被拒绝，请用 Claude App 实际核对"
                            r.code == 429 -> "服务器限流"
                            r.code in 300..399 -> "收到跳转响应"
                            r.code in 200..299 -> "可达"
                            else -> "服务器已响应，结果不代表登录成功"
                        }
                        LinkCheck(name, "HTTP ${r.code} · ${r.elapsed} ms\n$explanation\nTLS：${r.tls.ifBlank { "未获取" }}", if (r.code in 200..399 || r.code == 401) 1 else 0)
                }
            }.toTypedArray(),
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
