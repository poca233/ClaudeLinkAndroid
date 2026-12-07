package io.nekohasekai.sfa.claudelink

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

class LinkConfigTest {
    private val uuid = "11111111-1111-4111-8111-111111111111"
    @Test fun realityAndWebSocketShareLinksKeepSecurityFields() {
        val node = LinkImporter.parse("vless://$uuid@example.com:443?security=reality&pbk=public_key&sid=abcd&fp=chrome&sni=example.org&type=ws&path=%2Ftest&host=ws.example.org#Japan%20A").nodes.single()
        assertEquals("Japan A", node.name)
        assertEquals("public_key", node.outbound.getJSONObject("tls").getJSONObject("reality").getString("public_key"))
        assertEquals("/test", node.outbound.getJSONObject("transport").getString("path"))
        assertEquals("ws.example.org", node.outbound.getJSONObject("transport").getJSONObject("headers").getString("Host"))
    }
    @Test fun base64SubscriptionsAndEncodedCredentialsWork() {
        val links = "trojan://pass%3Aword@example.com:443#First\nsocks5://user:p%40ss@example.org:1080#Second"
        val parsed = LinkImporter.parse(Base64.getEncoder().encodeToString(links.toByteArray()))
        assertEquals(2, parsed.nodes.size)
        assertEquals("pass:word", parsed.nodes[0].outbound.getString("password"))
        assertEquals("p@ss", parsed.nodes[1].outbound.getString("password"))
    }
    @Test fun bothShadowsocksFormatsAreSupported() {
        val auth = Base64.getEncoder().withoutPadding().encodeToString("aes-128-gcm:secret+pass".toByteArray())
        val first = LinkImporter.parse("ss://$auth@example.org:8388#SS").nodes.single()
        val full = Base64.getEncoder().withoutPadding().encodeToString("aes-128-gcm:secret+pass@example.org:8388".toByteArray())
        val second = LinkImporter.parse("ss://$full#SS").nodes.single()
        assertEquals(first.outbound.toString(), second.outbound.toString())
    }
    @Test fun clashUsesSafeYamlAndReportsUnsupportedNodes() {
        val parsed = LinkImporter.parse("""
            proxies:
              - name: Reality
                type: vless
                server: example.com
                port: 443
                uuid: $uuid
                tls: true
                servername: example.org
                reality-opts:
                  public-key: public
                  short-id: abcd
              - name: unsupported
                type: ssr
                server: example.com
                port: 80
        """.trimIndent())
        assertEquals(1, parsed.nodes.size)
        assertEquals(1, parsed.rejected.size)
        assertEquals("public", parsed.nodes.single().outbound.getJSONObject("tls").getJSONObject("reality").getString("public_key"))
    }
    @Test fun identitiesSurviveJsonOrderingAndNameChanges() {
        val first = LinkImporter.parse("""{"type":"http","server":"example.com","server_port":80,"tag":"A"}""", "sub").nodes.single()
        val second = LinkImporter.parse("""{"tag":"B","server_port":80,"server":"example.com","type":"http"}""", "sub").nodes.single()
        assertEquals(first.id, second.id)
        assertNotEquals(first.id, LinkNode.create("A", first.outbound, "another-sub").id)
    }
    @Test fun chainDetoursThroughEntryWithoutFallback() {
        val state = LinkState()
        state.nodes.addAll(LinkImporter.parse("socks5://user:pass@entry.example.com:1080#Entry\nhttp://exit.example.com:8080#Exit").nodes)
        state.chains.add(LinkChain("chain", "Chain", state.nodes[0].id, state.nodes[1].id)); state.selected = "chain"
        val out = LinkConfig.build(state).getJSONArray("outbounds")
        assertEquals("entry", out.getJSONObject(0).getString("tag"))
        assertEquals("entry", out.getJSONObject(1).getString("detour"))
        assertEquals("proxy", out.getJSONObject(1).getString("tag"))
        state.nodes.removeAt(0)
        try { LinkConfig.build(state); fail("Missing entry must fail closed") } catch (_: IllegalStateException) {}
    }
    @Test fun ipv6IsCapturedAndRejectedWhenDisabled() {
        val state = LinkState(); state.nodes.addAll(LinkImporter.parse("http://example.com:80").nodes); state.selected = state.nodes.first().id
        val config = LinkConfig.build(state)
        val tun = config.getJSONArray("inbounds").getJSONObject(1)
        assertEquals(2, tun.getJSONArray("address").length())
        val rules = config.getJSONObject("route").getJSONArray("rules")
        assertTrue((0 until rules.length()).any { rules.getJSONObject(it).optInt("ip_version") == 6 && rules.getJSONObject(it).optString("action") == "reject" })
        assertEquals(1, LinkConfig.build(state, proxyOnly = true).getJSONArray("inbounds").length())
    }
    @Test fun encryptedStatePayloadRoundTripsReferences() {
        val state = LinkState(); state.nodes.addAll(LinkImporter.parse("http://example.com:80").nodes); state.selected = state.nodes.first().id
        val restored = LinkState(JSONObject(state.serialize().toString()))
        assertEquals(state.selected, restored.selected)
        assertEquals("example.com", restored.nodes.first().outbound.getString("server"))
    }
    @Test(expected = IllegalArgumentException::class) fun invalidSubscriptionCannotEraseNodes() { LinkImporter.parse("proxies: []") }
    @Test(expected = IllegalArgumentException::class) fun existingDetourCannotBecomeDirect() { LinkImporter.parse("""{"type":"http","server":"example.com","server_port":80,"detour":"external"}""") }
    @Test fun dnsUsesVerifiedHttpsThroughTheFinalProxyAndDoesNotRequireUdp() {
        val state = LinkState(); state.nodes.addAll(LinkImporter.parse("http://example.com:8080").nodes); state.selected = state.nodes.first().id
        val config = LinkConfig.build(state)
        val server = config.getJSONObject("dns").getJSONArray("servers").getJSONObject(0)
        assertEquals("https", server.getString("type")); assertEquals("proxy", server.getString("detour"))
        assertEquals(443, server.getInt("server_port"))
        assertEquals("cloudflare-dns.com", server.getJSONObject("tls").getString("server_name"))
        assertFalse(server.getJSONObject("tls").optBoolean("insecure"))
        val tun = config.getJSONArray("inbounds").getJSONObject(1)
        assertEquals("hijack", tun.getString("dns_mode")); assertEquals("172.19.0.2", tun.getJSONArray("dns_address").getString(0))
        assertEquals(1, tun.getJSONArray("dns_address").length())
        val firstRule = config.getJSONObject("route").getJSONArray("rules").getJSONObject(0)
        assertEquals(53, firstRule.getInt("port")); assertEquals("hijack-dns", firstRule.getString("action"))
    }
    @Test fun socksChainExitGetsFastQuicFallbackWithoutDroppingOtherUdp() {
        val state = LinkState(); state.nodes.addAll(LinkImporter.parse("socks5://entry.example.com:1080\nsocks5://exit.example.com:1080").nodes)
        state.chains.add(LinkChain("chain", "Chain", state.nodes[0].id, state.nodes[1].id)); state.selected = "chain"
        val rules = LinkConfig.build(state).getJSONObject("route").getJSONArray("rules")
        val udpRules = (0 until rules.length()).map { rules.getJSONObject(it) }.filter { it.optString("network") == "udp" }
        assertEquals(1, udpRules.size); assertEquals(443, udpRules.single().getInt("port")); assertEquals("reject", udpRules.single().getString("action"))
    }
}
