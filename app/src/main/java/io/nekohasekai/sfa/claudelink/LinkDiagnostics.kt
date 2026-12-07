package io.nekohasekai.sfa.claudelink

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeoutOrNull
import java.util.TimeZone

data class LinkProbe(val title: String, val timeoutMs: Long = 10_000, val workerDeadline: Boolean = true,
    val pendingDetail: String = "等待检测…", val optional: Boolean = false, val check: suspend (LinkRequestControl) -> LinkCheck)

object LinkDiagnostics {
    const val TOTAL_TIMEOUT_MS = 35_000L
    private val exits = listOf("普通出口", "Cloudflare 出口", "Claude 出口")
    private val services = listOf("Anthropic API", "Claude 登录页", "登录跳转域名", "OAuth 服务域名")
    fun consistency(checks: List<LinkCheck>): LinkCheck {
        val ips = exits.mapNotNull { title -> checks.find { it.title == title }?.ip?.takeIf(LinkDnsLeak::isIpv4) }
        return when {
            checks.any { it.title in exits && it.pending } -> LinkCheck("出口一致性", "等待三处 IPv4 出口结果…", pending = true)
            ips.size < 3 -> LinkCheck("出口一致性", "部分 IPv4 出口未获取，无法确认三处结果是否一致。", label = "未验证")
            ips.distinct().size == 1 -> LinkCheck("出口一致性", "ipify、Cloudflare、Claude 三处 IPv4 结果一致。\n这是本次代理出口对照，不代表账号资格或风控结论。", 1)
            else -> LinkCheck("出口一致性", "三处出口结果不同，请核对线路、分流与出口配置。")
        }
    }

    fun trace(title: String, response: LinkResponse): LinkCheck {
        val ip = response.body.lineSequence().find { it.startsWith("ip=") }?.substringAfter('=')?.trim()
        return if (response.code == 200 && ip != null && LinkDnsLeak.isIp(ip)) {
            LinkCheck(title, "$ip · ${response.elapsed} ms" + if (!LinkDnsLeak.isIpv4(ip)) "\n返回的是 IPv6，不纳入三个 IPv4 出口对照。" else "",
                1, ip.takeIf(LinkDnsLeak::isIpv4))
        } else LinkCheck(title, "HTTP ${response.code} · 端点未提供有效 trace，出口 IP 未验证。\n这不等于该服务或网页无法访问。", label = "未验证")
    }

    fun service(title: String, response: LinkResponse): LinkCheck {
        val explanation = when (response.code) {
            401 -> "HTTPS 可达；401 表示未提供认证，未验证账户授权。"
            403 -> "自动请求被拒绝，需用浏览器或 Claude App 确认；不等于证书失败或账号封禁。"
            429 -> "服务器限流，请稍后在官方客户端核对。"
            in 300..399 -> "已收到跳转响应；未跟随登录、未发送凭据或令牌。"
            in 200..299 -> "HTTPS 可达；本项未验证账户登录或可用额度。"
            else -> "服务器已响应；网络响应不代表账号可以使用。"
        }
        return LinkCheck(title, "HTTP ${response.code} · ${response.elapsed} ms\n$explanation\nTLS：${response.tls.ifBlank { "未获取" }}",
            if (response.code in 200..399 || response.code == 401) 1 else 0, tlsVerified = response.tls.isNotBlank())
    }

    /** Stable visual order; network work remains concurrent so a slow DNS check cannot hide other results. */
    fun present(checks: List<LinkCheck>): List<LinkCheck> = buildList {
        listOf("系统 VPN 网页访问", LinkDnsLeak.TITLE).forEach { title -> checks.find { it.title == title }?.let(::add) }
        exits.forEach { title -> checks.find { it.title == title }?.let(::add) }
        add(consistency(checks))
        services.forEach { title -> checks.find { it.title == title }?.let(::add) }
        val core = services.mapNotNull { title -> checks.find { it.title == title } }
        if (core.isNotEmpty()) {
            val verified = core.count { it.tlsVerified == true }
            add(when {
                core.any { it.pending } -> LinkCheck("HTTPS / TLS 校验", "等待核心域名握手结果…", pending = true)
                core.any { it.tlsVerified == false } -> LinkCheck("HTTPS / TLS 校验", "部分核心域名的 TLS 或证书校验失败，请核对系统时间、证书和网络。", -1)
                verified == services.size -> LinkCheck("HTTPS / TLS 校验", "四个核心域名均完成 HTTPS 握手及系统证书校验。\n仅代表当前检测进程；HTTP 403 不等于证书失败，也不代表账号封禁。", 1)
                else -> LinkCheck("HTTPS / TLS 校验", "已验证 $verified/${services.size} 个核心域名；其他域名未完成握手，不能确认。", label = "未验证")
            })
            add(LinkCheck("账户、套餐与额度", "未发送登录凭据、API Key 或令牌。请在官方客户端确认；HTTP 200/401 不能证明账户授权或可用额度。", label = "未验证"))
        }
        val ordinary = checks.find { it.title == "普通出口" }
        if (ordinary != null) {
            val reference = ordinary.reference
            add(LinkCheck("出口地区", reference?.location?.plus("\n第三方 IP 定位，仅供参考；不判定使用资格。") ?: "未获取出口地区。",
                pending = ordinary.pending, label = if (reference == null) "未验证" else "参考"))
            val zone = reference?.timeZone?.takeIf { it in TimeZone.getAvailableIDs() }
            val matches = zone?.let { TimeZone.getDefault().hasSameRules(TimeZone.getTimeZone(it)) }
            add(LinkCheck("系统时区", "手机：${TimeZone.getDefault().id}\n出口参考时区：${zone ?: "未获取"}\n" + when (matches) {
                true -> "时区规则匹配。"
                false -> "时区规则不同，可按需在系统设置手动调整；不代表网络故障。"
                null -> "未验证出口时区，仅展示手机设置。"
            }, if (matches == true) 1 else 0, pending = ordinary.pending, label = if (zone == null) "未验证" else if (matches != true) "参考" else null))
        }
        checks.filter { it.title !in exits + services + listOf("系统 VPN 网页访问", LinkDnsLeak.TITLE) }.forEach(::add)
    }

    suspend fun run(probes: List<LinkProbe>, totalTimeoutMs: Long = TOTAL_TIMEOUT_MS,
        progress: (List<LinkCheck>, Int, Int) -> Unit = { _, _, _ -> }): List<LinkCheck> {
        val results = probes.map { LinkCheck(it.title, it.pendingDetail, pending = true) }.toMutableList()
        var completed = 0
        fun publish() = progress(present(results), completed, probes.size)
        publish()
        withTimeoutOrNull(totalTimeoutMs) {
            supervisorScope {
                probes.mapIndexed { index, probe -> async {
                    val answer = try {
                        if (probe.workerDeadline) LinkDeadline.run(probe.timeoutMs) { control -> runBlocking { probe.check(control) } }
                        else withTimeoutOrNull(probe.timeoutMs) { probe.check(LinkRequestControl()) }
                            ?: LinkCheck(probe.title, "检测超时，未验证", label = "未验证")
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { LinkCheck(probe.title, LinkNetwork.failure(e), if (probe.optional) 0 else -1,
                        tlsVerified = if (e is javax.net.ssl.SSLException) false else null, label = if (probe.optional) "未验证" else null) }
                    results[index] = answer; completed++; publish()
                } }.awaitAll()
            }
        }
        results.indices.filter { results[it].pending }.forEach { index -> results[index] = LinkCheck(probes[index].title, "本轮检测已超时，未验证", -1) }
        completed = probes.size; publish()
        return present(results)
    }
}
