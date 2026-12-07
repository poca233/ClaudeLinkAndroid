package io.nekohasekai.sfa.claudelink

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ManualNodeTest {
    private fun basic() = mutableMapOf("name" to "Manual", "server" to "proxy.example.com", "port" to "1080")
    @Test fun proxyCredentialsPreserveReservedCharactersAndWhitespace() {
        val values = basic().apply { put("username", " user@region:us "); put("password", " p@ss:/?#%+ word ") }
        for (protocol in listOf("socks5", "http", "https")) {
            val node = ManualNode.build(protocol, values)
            assertEquals(values["username"], node.outbound.getString("username"))
            assertEquals(values["password"], node.outbound.getString("password"))
            assertTrue(node.manual)
            assertEquals(protocol == "https", node.outbound.has("tls"))
        }
    }
    @Test fun unauthenticatedSocksDoesNotInventCredentials() {
        val node = ManualNode.build("socks5", basic())
        assertEquals("5", node.outbound.getString("version"))
        assertFalse(node.outbound.has("username")); assertFalse(node.outbound.has("password"))
    }
    @Test fun realityAndGrpcFieldsRoundTripThroughTheEditForm() {
        val values = basic().apply {
            put("port", "443"); put("uuid", "11111111-1111-4111-8111-111111111111"); put("tls_mode", "reality")
            put("public_key", "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"); put("short_id", "ab12")
            put("network", "grpc"); put("service_name", "my-service"); put("sni", "example.org")
        }
        val node = ManualNode.build("vless", values)
        val (protocol, restored) = ManualNode.values(node)
        val edited = ManualNode.build(protocol, restored)
        assertEquals(node.outbound.toString(), edited.outbound.toString())
        assertEquals("chrome", node.outbound.getJSONObject("tls").getJSONObject("utls").getString("fingerprint"))
        assertEquals("my-service", node.outbound.getJSONObject("transport").getString("service_name"))
    }
    @Test fun ipv6HostAndPersistentManualMarkerAreSupportedWithoutChangingOldNodes() {
        val node = ManualNode.build("http", basic().apply { put("server", "[2001:db8::1]") })
        assertEquals("2001:db8::1", node.outbound.getString("server"))
        assertTrue(LinkNode.from(JSONObject(node.json().toString())).manual)
        val old = node.json().apply { remove("manual") }
        assertFalse(LinkNode.from(old).manual)
    }
    @Test fun invalidPortsHaveActionableFieldErrors() {
        for (port in listOf("", "0", "65536", "abc", "-1")) {
            try { ManualNode.build("http", basic().apply { put("port", port) }); fail("Must reject $port") }
            catch (e: ManualNodeError) { assertEquals("port", e.field) }
        }
    }
    @Test fun invalidHostUuidAndRealityParametersAreRejectedBeforeSaving() {
        val cases = listOf(
            Triple("http", basic().apply { put("server", "https://example.com/path") }, "server"),
            Triple("vless", basic().apply { put("uuid", "1-1-1-1-1") }, "uuid"),
            Triple("vless", basic().apply { put("uuid", "11111111-1111-4111-8111-111111111111"); put("tls_mode", "reality"); put("public_key", "bad") }, "public_key"),
        )
        for ((protocol, values, field) in cases) {
            try { ManualNode.build(protocol, values); fail("Must reject invalid $field") }
            catch (e: ManualNodeError) { assertEquals(field, e.field) }
        }
    }
    @Test fun changingProtocolCannotLeakStaleTlsAndTransportFields() {
        val node = ManualNode.build("shadowsocks", basic().apply {
            put("password", "secret"); put("tls_mode", "reality"); put("network", "ws"); put("flow", "xtls-rprx-vision")
        })
        assertFalse(node.outbound.has("tls")); assertFalse(node.outbound.has("transport")); assertFalse(node.outbound.has("flow"))
    }
}
