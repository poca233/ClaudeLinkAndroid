package io.nekohasekai.sfa.claudelink

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.net.URI
import java.util.UUID

data class LinkDnsServer(val ip: String, val country: String, val location: String, val provider: String)

/** Native random-host observations using BrowserLeaks' DNS test service, not a DNS-settings check.
 * The service is third-party and has no stable public API contract; failures stay unverified.
 * No account, subscription, node configuration, browser cookie or authentication is sent.
 */
object LinkDnsLeak {
    const val TITLE = "DNS 泄露检测"
    const val TIMEOUT_MS = 30_000L
    const val PAGE = "https://browserleaks.com/dns"
    const val QUERY_COUNT = 50

    fun queryUrls(): List<String> = (0 until QUERY_COUNT).map { index ->
        val token = UUID.randomUUID().toString().replace("-", "").take(12)
        "https://$token.dns${if (index % 2 == 0) 4 else 6}.browserleaks.${if (index < 4) "net" else "org"}"
    }

    fun isIpv4(value: String): Boolean = value.split('.').let { fields ->
        fields.size == 4 && fields.all { it.isNotEmpty() && it.length <= 3 && it.all(Char::isDigit) && (it.toIntOrNull() ?: -1) in 0..255 }
    }

    fun isIp(value: String): Boolean = isIpv4(value) || (':' in value && '%' !in value &&
        runCatching { URI("http://[$value]/").host != null }.getOrDefault(false))

    fun parse(body: String): List<LinkDnsServer> {
        val json = JSONObject(body)
        require(json.length() <= 128) { "Too many DNS observations" }
        return json.keys().asSequence().filter(::isIp).map { ip ->
            val info = json.getJSONArray(ip)
            require(info.length() >= 3)
            fun field(index: Int) = info.getString(index).replace(Regex("[\\p{Cntrl}]"), " ").take(200)
            LinkDnsServer(ip, field(0), field(1), field(2))
        }.toList()
    }

    suspend fun check(ipv6: Boolean, timeoutMs: Long = TIMEOUT_MS,
        request: suspend (String) -> LinkResponse): LinkCheck = coroutineScope {
        val servers = linkedMapOf<String, LinkDnsServer>()
        val permits = Semaphore(6)
        var completed = 0
        var responses4 = 0
        var responses6 = 0
        val finished = withTimeoutOrNull(timeoutMs) {
            queryUrls().mapIndexed { index, url -> async {
                permits.withPermit {
                    try {
                        val response = request(url)
                        require(response.code == 200)
                        val observed = parse(response.body)
                        require(observed.isNotEmpty())
                        observed.forEach { server -> if (servers.size < 128) servers[server.ip] = server }
                        if (index % 2 == 0) responses4++ else responses6++
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { /* A failed query is never evidence of no leak. */ }
                    finally { completed++ }
                }
            } }.awaitAll()
            true
        } ?: false
        summarize(servers.values.toList(), completed, responses4, responses6, finished, ipv6)
    }

    fun summarize(servers: List<LinkDnsServer>, completed: Int, responses4: Int, responses6: Int,
        finished: Boolean, ipv6: Boolean): LinkCheck {
        val expected = servers.isNotEmpty() && servers.all { it.provider.equals("Cloudflare", true) }
        val complete = finished && responses4 == 25 && (!ipv6 || responses6 == 25)
        val verdict = when {
            servers.isEmpty() -> "未获取解析器，未验证；检测服务不可达、IPv6 限制或接口变化都可能导致此结果。"
            !expected -> "发现预期之外的 DNS 解析器，请核对私人 DNS、浏览器安全 DNS 和 VPN 分流；不能仅凭地区不同判定泄露。"
            !complete -> "已观察到的解析器均为 Cloudflare，但部分查询未返回，本轮覆盖不完整。"
            else -> "本次已完成的查询未发现预期之外的 DNS 解析器。"
        }
        val detail = buildString {
            appendLine(verdict)
            appendLine("随机域名：50 个（IPv4-only / IPv6-only 各 25 个）")
            appendLine("${if (finished) "查询结束" else "达到 30 秒上限，已停止"} · 已结束 $completed/50 · 有效响应 IPv4-only $responses4/25，IPv6-only $responses6/25")
            appendLine("发现 ${servers.size} 个解析器 · ${servers.map { it.provider }.distinct().size} 家服务商 · ${servers.map { it.location }.distinct().size} 个地区")
            servers.take(32).forEach { appendLine("${it.ip} | ${it.provider} | ${it.country} · ${it.location}") }
            if (servers.size > 32) appendLine("仅展示前 32 个解析器。")
            appendLine("预期：当前配置的 Cloudflare HTTPS DNS 经完整代理链路访问。解析器 IP 与网页出口 IP 不必相同。")
            if (!ipv6) appendLine("手机隧道限制 IPv6，IPv6-only 查询可能无法返回；这不等于泄露，也不代表已验证 IPv6 通路。")
            append("来源：BrowserLeaks DNS Test。结果仅覆盖本应用的系统 VPN 解析路径；浏览器自带安全 DNS 需到原网页另行核对。")
        }
        return LinkCheck(TITLE, detail, if (expected && complete) 1 else 0, label = if (servers.isEmpty()) "未验证" else if (!complete && expected) "部分验证" else null)
    }
}
