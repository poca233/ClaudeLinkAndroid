package io.nekohasekai.sfa.claudelink

import org.json.JSONArray
import org.json.JSONObject
import java.net.IDN
import java.net.URI
import java.util.Base64

class ManualNodeError(val field: String, message: String) : IllegalArgumentException(message)

/** Converts typed form values directly to an outbound, without URI-encoding credentials. */
object ManualNode {
    val protocols = linkedMapOf("socks5" to "SOCKS5", "http" to "HTTP", "https" to "HTTPS", "vless" to "VLESS", "vmess" to "VMess",
        "trojan" to "Trojan", "shadowsocks" to "Shadowsocks", "hysteria2" to "Hysteria2", "tuic" to "TUIC", "anytls" to "AnyTLS")
    val transports = linkedMapOf("tcp" to "TCP", "ws" to "WebSocket", "grpc" to "gRPC", "httpupgrade" to "HTTPUpgrade", "http" to "HTTP/2")
    val ciphers = listOf("aes-128-gcm", "aes-256-gcm", "chacha20-ietf-poly1305", "2022-blake3-aes-128-gcm", "2022-blake3-aes-256-gcm", "2022-blake3-chacha20-poly1305")
    val tlsRequired = setOf("https", "trojan", "hysteria2", "tuic", "anytls")
    val transportProtocols = setOf("vless", "vmess", "trojan")
    fun defaultPort(protocol: String) = when (protocol) { "socks5" -> "1080"; "http" -> "8080"; "shadowsocks" -> "8388"; else -> "443" }

    fun build(protocol: String, values: Map<String, String>): LinkNode {
        fun value(key: String) = values[key].orEmpty().trim()
        fun requireField(key: String, message: String): String = value(key).also { if (it.isEmpty()) throw ManualNodeError(key, message) }
        fun fail(key: String, message: String): Nothing = throw ManualNodeError(key, message)
        if (protocol !in protocols) fail("protocol", "请选择支持的协议")
        var server = requireField("server", "请输入服务器域名或 IP").removeSurrounding("[", "]")
        if (server.any { it.isWhitespace() || it in "/\\@?#" }) fail("server", "服务器只填写域名或 IP，不包含协议、端口或路径")
        if (server.contains(':')) {
            if (!runCatching { URI("http://[$server]").host != null }.getOrDefault(false)) fail("server", "IPv6 地址格式无效；端口请填写在下方")
        } else {
            server = runCatching { IDN.toASCII(server) }.getOrElse { fail("server", "域名格式无效") }
            if (server.isBlank()) fail("server", "请输入服务器域名或 IP")
        }
        val port = value("port").toIntOrNull()?.takeIf { it in 1..65535 } ?: fail("port", "端口必须是 1–65535 的整数")
        val out = JSONObject().put("type", when(protocol) { "socks5" -> "socks"; "https" -> "http"; else -> protocol })
            .put("server", server).put("server_port", port)
        if (protocol in setOf("socks5", "http", "https")) {
            if (protocol == "socks5") out.put("version", "5")
            // Passwords and usernames are opaque strings; spaces and reserved URI characters are valid.
            val username = values["username"].orEmpty()
            val password = values["password"].orEmpty()
            if (username.isNotEmpty() || password.isNotEmpty()) out.put("username", username).put("password", password)
        }
        if (protocol in setOf("vless", "vmess", "tuic")) {
            val uuid = requireField("uuid", "请输入 UUID")
            if (!uuid.matches(Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"))) fail("uuid", "UUID 格式无效，应为 8-4-4-4-12 位十六进制字符")
            out.put("uuid", uuid)
        }
        if (protocol in setOf("trojan", "shadowsocks", "hysteria2", "tuic", "anytls")) {
            val password = values["password"].orEmpty()
            if (password.isEmpty()) fail("password", "请输入密码")
            out.put("password", password)
        }
        if (protocol == "shadowsocks") {
            val method = value("method").ifBlank { ciphers.first() }
            if (method !in ciphers) fail("method", "请选择支持的加密方式")
            out.put("method", method)
        }
        if (protocol == "vmess") {
            val security = value("security").ifBlank { "auto" }
            if (security !in setOf("auto", "none", "zero", "aes-128-gcm", "chacha20-poly1305")) fail("security", "VMess 加密方式无效")
            val alterId = value("alter_id").ifBlank { "0" }.toIntOrNull()?.takeIf { it in 0..65535 } ?: fail("alter_id", "Alter ID 必须是 0–65535 的整数")
            out.put("security", security).put("alter_id", alterId)
        }
        if (protocol == "vless" && value("flow").isNotEmpty()) {
            if (value("flow") != "xtls-rprx-vision") fail("flow", "Flow 留空或填写 xtls-rprx-vision")
            out.put("flow", value("flow"))
        }
        val mode = if (protocol in tlsRequired) "tls" else if (protocol in setOf("vless", "vmess", "socks5")) value("tls_mode").ifBlank { "none" } else "none"
        if (mode !in setOf("none", "tls", "reality") || (mode == "reality" && protocol != "vless")) fail("tls_mode", "此协议不支持所选 TLS 模式")
        if (mode != "none") {
            val tls = JSONObject().put("enabled", true).put("server_name", value("sni").ifBlank { server })
            if (value("insecure") == "true") tls.put("insecure", true)
            val alpn = value("alpn").split(',').map { it.trim() }.filter { it.isNotEmpty() }
            if (alpn.isNotEmpty()) tls.put("alpn", JSONArray(alpn))
            val fingerprint = value("fingerprint").ifBlank { if (mode == "reality") "chrome" else "" }
            if (fingerprint.isNotBlank() && protocol !in setOf("hysteria2", "tuic")) tls.put("utls", JSONObject().put("enabled", true).put("fingerprint", fingerprint))
            if (mode == "reality") {
                val publicKey = requireField("public_key", "请输入 Reality 公钥")
                if (!runCatching { Base64.getUrlDecoder().decode(publicKey).size == 32 }.getOrDefault(false)) fail("public_key", "Reality 公钥必须是 32 字节的 Base64URL 字符串")
                val shortId = value("short_id")
                if (shortId.length > 16 || shortId.length % 2 != 0 || !shortId.matches(Regex("[0-9a-fA-F]*"))) fail("short_id", "Short ID 应为空或不超过 16 位的偶数位十六进制字符")
                tls.put("reality", JSONObject().put("enabled", true).put("public_key", publicKey).put("short_id", shortId))
            }
            out.put("tls", tls)
        }
        if (protocol in transportProtocols) {
            val network = value("network").ifBlank { "tcp" }
            if (network !in transports) fail("network", "请选择支持的传输方式")
            if (network != "tcp") {
                val transport = JSONObject().put("type", network)
                if (network == "grpc") transport.put("service_name", value("service_name"))
                else {
                    val path = value("path").ifBlank { "/" }
                    if (!path.startsWith('/')) fail("path", "路径应以 / 开头")
                    transport.put("path", path)
                    if (value("host").isNotEmpty()) when(network) {
                        "ws" -> transport.put("headers", JSONObject().put("Host", value("host")))
                        "http" -> transport.put("host", JSONArray(value("host").split(',').map { it.trim() }))
                        else -> transport.put("host", value("host"))
                    }
                }
                out.put("transport", transport)
            }
        }
        if (protocol == "hysteria2" && value("obfs") == "salamander") {
            val password = values["obfs_password"].orEmpty()
            if (password.isEmpty()) fail("obfs_password", "请输入 Salamander 混淆密码")
            out.put("obfs", JSONObject().put("type", "salamander").put("password", password))
        }
        if (protocol == "tuic") {
            val congestion = value("congestion_control").ifBlank { "cubic" }
            val relay = value("udp_relay_mode").ifBlank { "native" }
            if (congestion !in setOf("cubic", "bbr", "new_reno")) fail("congestion_control", "拥塞控制方式无效")
            if (relay !in setOf("native", "quic")) fail("udp_relay_mode", "UDP 转发模式无效")
            out.put("congestion_control", congestion).put("udp_relay_mode", relay)
        }
        return LinkNode.create(value("name").ifBlank { "${protocols[protocol]} $server" }, out).copy(manual = true)
    }

    fun values(node: LinkNode): Pair<String, MutableMap<String, String>> {
        val out = node.outbound
        val tls = out.optJSONObject("tls")
        val reality = tls?.optJSONObject("reality")
        val protocol = when(out.optString("type")) { "socks" -> "socks5"; "http" -> if (tls?.optBoolean("enabled") == true) "https" else "http"; else -> out.optString("type") }
        val v = mutableMapOf("name" to node.name, "server" to out.optString("server"), "port" to out.optInt("server_port").toString())
        for (key in listOf("username", "password", "uuid", "method", "security", "alter_id", "flow", "congestion_control", "udp_relay_mode")) if (out.has(key)) v[key] = out.get(key).toString()
        v["tls_mode"] = when { reality?.optBoolean("enabled") == true -> "reality"; tls?.optBoolean("enabled") == true -> "tls"; else -> "none" }
        if (tls != null) {
            v["sni"] = tls.optString("server_name"); v["insecure"] = tls.optBoolean("insecure").toString()
            v["fingerprint"] = tls.optJSONObject("utls")?.optString("fingerprint").orEmpty()
            tls.optJSONArray("alpn")?.let { a -> v["alpn"] = (0 until a.length()).joinToString(",") { a.getString(it) } }
        }
        if (reality != null) { v["public_key"] = reality.optString("public_key"); v["short_id"] = reality.optString("short_id") }
        val transport = out.optJSONObject("transport")
        v["network"] = transport?.optString("type") ?: "tcp"
        if (transport != null) {
            v["path"] = transport.optString("path"); v["service_name"] = transport.optString("service_name")
            v["host"] = when(val host = transport.opt("host")) {
                is JSONArray -> (0 until host.length()).joinToString(",") { host.getString(it) }
                is String -> host
                else -> transport.optJSONObject("headers")?.optString("Host").orEmpty()
            }
        }
        out.optJSONObject("obfs")?.let { v["obfs"] = it.optString("type"); v["obfs_password"] = it.optString("password") }
        return protocol to v
    }
}
