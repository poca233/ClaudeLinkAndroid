package io.nekohasekai.sfa.claudelink

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class LinkDiagnosticsTest {
    private fun response(body: String, code: Int = 200) = LinkResponse(code, body, 10, "TLS_AES_128_GCM_SHA256", emptyMap())
    private val dns = """{"162.158.188.71":["SG","Singapore, Singapore","Cloudflare"]}"""

    @Test fun randomQueriesAreFreshAndCoverBothFamilies() {
        val first = LinkDnsLeak.queryUrls()
        assertEquals(50, first.size)
        assertEquals(50, first.distinct().size)
        assertEquals(25, first.count { ".dns4." in it })
        assertEquals(25, first.count { ".dns6." in it })
        assertTrue(first.none { it in LinkDnsLeak.queryUrls() })
        assertTrue(first.all { java.net.URI(it).host.endsWith(".browserleaks.net") || java.net.URI(it).host.endsWith(".browserleaks.org") })
    }

    @Test fun actualResolverObservationsAreDeduplicatedAndAttributed() = runBlocking {
        val count = AtomicInteger()
        val result = LinkDnsLeak.check(true) { count.incrementAndGet(); response(dns) }
        assertEquals(50, count.get())
        assertEquals(1, result.kind)
        assertTrue(result.detail.contains("发现 1 个解析器"))
        assertTrue(result.detail.contains("Cloudflare"))
        assertTrue(result.detail.contains("IPv6-only 25/25"))
    }

    @Test fun failedRequestsAndMalformedDataNeverProduceANoLeakPass() = runBlocking {
        val failed = LinkDnsLeak.check(true) { response("{}", 503) }
        assertEquals(0, failed.kind)
        assertEquals("未验证", failed.label)
        assertTrue(LinkDnsLeak.parse("""{"error":"no data","example.org":["CN","x","y"]}""").isEmpty())
        assertFalse(LinkDnsLeak.isIp("999.1.2.3"))
        assertFalse(LinkDnsLeak.isIp(":::1"))
        assertTrue(LinkDnsLeak.isIp("2001:4860:4860::8888"))
    }

    @Test fun unexpectedResolverAndPartialCoverageRemainWarnings() {
        val other = LinkDnsServer("8.8.8.8", "US", "United States", "Google")
        val result = LinkDnsLeak.summarize(listOf(other), 50, 25, 25, true, true)
        assertEquals(0, result.kind)
        assertTrue(result.detail.contains("预期之外"))
        val partial = LinkDnsLeak.summarize(LinkDnsLeak.parse(dns), 50, 24, 25, true, true)
        assertEquals(0, partial.kind)
        assertEquals("部分验证", partial.label)
        // A different DNS country must not by itself trigger a leak finding.
        val anotherCountry = LinkDnsServer("1.0.0.1", "US", "United States", "Cloudflare")
        assertEquals(1, LinkDnsLeak.summarize(listOf(anotherCountry), 50, 25, 25, true, true).kind)
    }

    @Test fun blockedIpv6IsExplainedWithoutClaimingIpv6WasVerified() = runBlocking {
        val result = LinkDnsLeak.check(false) { url ->
            if (".dns6." in url) throw java.net.UnknownHostException()
            response(dns)
        }
        assertEquals(1, result.kind)
        assertTrue(result.detail.contains("IPv6-only 0/25"))
        assertTrue(result.detail.contains("不代表已验证 IPv6"))
    }

    @Test fun dnsRoundHasDeadlineAndSupportsCancellation() = runBlocking {
        val started = System.nanoTime()
        val result = withTimeout(1500) { LinkDnsLeak.check(true, 100) { delay(10_000); response(dns) } }
        assertEquals("未验证", result.label)
        assertTrue((System.nanoTime() - started) / 1_000_000 < 1200)
        val entered = CompletableDeferred<Unit>()
        val job = launch { LinkDnsLeak.check(true) { entered.complete(Unit); delay(10_000); response(dns) } }
        entered.await()
        withTimeout(1000) { job.cancelAndJoin() }
    }

    @Test fun diagnosticsKeepsVpnAndDnsFirstThroughPartialAndFinalUpdates() = runBlocking {
        val probes = listOf(
            LinkProbe("系统 VPN 网页访问") { LinkCheck("系统 VPN 网页访问", "ok", 1) },
            LinkProbe(LinkDnsLeak.TITLE, workerDeadline = false) { delay(80); LinkCheck(LinkDnsLeak.TITLE, "done") },
            *listOf("普通出口", "Cloudflare 出口", "Claude 出口").map { title -> LinkProbe(title) { LinkCheck(title, "ok", 1, "1.2.3.4") } }.toTypedArray()
        )
        val updates = mutableListOf<List<LinkCheck>>()
        val result = LinkDiagnostics.run(probes) { checks, _, _ -> updates.add(checks) }
        (updates + listOf(result)).forEach { checks ->
            assertEquals(listOf("系统 VPN 网页访问", LinkDnsLeak.TITLE), checks.take(2).map { it.title })
            assertEquals("出口一致性", checks[5].title)
        }
        assertEquals(1, result.single { it.title == "出口一致性" }.kind)
    }

    @Test fun http403IsNotATlsFailureAnd401DoesNotVerifyAuthorization() {
        val forbidden = LinkDiagnostics.service("Claude 登录页", response("", 403))
        assertEquals(0, forbidden.kind)
        assertEquals(true, forbidden.tlsVerified)
        assertTrue(forbidden.detail.contains("浏览器"))
        val api = LinkDiagnostics.service("Anthropic API", response("", 401))
        assertEquals(1, api.kind)
        assertTrue(api.detail.contains("未验证账户授权"))
        val checks = listOf(api, forbidden, LinkDiagnostics.service("登录跳转域名", response("")), LinkDiagnostics.service("OAuth 服务域名", response("")))
        val presented = LinkDiagnostics.present(checks)
        assertEquals(1, presented.single { it.title == "HTTPS / TLS 校验" }.kind)
        assertEquals("未验证", presented.single { it.title == "账户、套餐与额度" }.label)
    }

    @Test fun unavailableTraceIsUnverifiedAndIpv6CannotPassThreeIpv4Comparison() {
        assertEquals("未验证", LinkDiagnostics.trace("Claude 出口", response("<html>challenge</html>", 403)).label)
        assertNull(LinkDiagnostics.trace("Claude 出口", response("ip=2001:db8::1\n")).ip)
        assertEquals("未验证", LinkDiagnostics.consistency(listOf(LinkCheck("普通出口", "", ip = "1.2.3.4"), LinkCheck("DNS", "", ip = "1.2.3.4"))).label)
    }
}
