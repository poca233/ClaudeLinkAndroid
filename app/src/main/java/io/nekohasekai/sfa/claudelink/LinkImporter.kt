package io.nekohasekai.sfa.claudelink

import org.json.JSONArray
import org.json.JSONObject
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import java.net.URI
import java.net.URLDecoder
import java.util.Base64

data class LinkImport(val nodes: List<LinkNode>, val rejected: List<String>)

object LinkImporter {
    private val protocols = setOf("vless", "vmess", "trojan", "ss", "shadowsocks", "hysteria2", "hy2", "tuic", "socks", "socks5", "http", "https", "anytls")
    private val outboundTypes = setOf("vless", "vmess", "trojan", "shadowsocks", "hysteria2", "tuic", "socks", "http", "anytls")
    private fun decode(s: String) = URLDecoder.decode(s.replace("+", "%2B"), "UTF-8")
    private fun b64(s: String): String {
        val value = s.trim().replace('-', '+').replace('_', '/')
        return String(Base64.getDecoder().decode(value.padEnd((value.length + 3) / 4 * 4, '=')), Charsets.UTF_8)
    }

    fun parse(input: String, subscription: String = ""): LinkImport {
        require(input.length <= 4 * 1024 * 1024) { "导入内容过大（上限 4 MB）" }
        var text = input.trim().removePrefix("\uFEFF")
        require(text.isNotBlank()) { "内容为空，旧节点保持不变" }
        if (!text.startsWith("{") && !text.startsWith("[") && !text.contains("://") && !text.contains("proxies:")) {
            text = runCatching { b64(text.replace(Regex("\\s"), "")) }.getOrElse { error("无法识别配置格式") }
        }
        val result = mutableListOf<LinkNode>()
        val errors = mutableListOf<String>()
        fun add(index: Int, block: () -> Pair<String, JSONObject>) {
            try {
                val (name, outbound) = block()
                require(outbound.optString("type") in outboundTypes) { "不支持此协议" }
                require(outbound.optString("server").isNotBlank() && outbound.optInt("server_port") in 1..65535) { "服务器或端口无效" }
                require(!outbound.has("detour")) { "请使用链路管理导入带 detour 的节点" }
                result.add(LinkNode.create(name, outbound, subscription))
            } catch (e: Exception) { errors.add("第 ${index + 1} 项：${safeReason(e)}") }
        }
        if (text.startsWith("{") || text.startsWith("[")) {
            val root = if (text.startsWith("[")) JSONArray(text) else JSONObject(text)
            val array = when (root) {
                is JSONArray -> root
                is JSONObject -> root.optJSONArray("outbounds") ?: JSONArray().put(root)
                else -> error("无效 JSON")
            }
            for (i in 0 until array.length()) {
                val item = array.getJSONObject(i)
                if (item.optString("type") in setOf("direct", "block", "dns", "selector", "urltest")) continue
                add(i) { item.optString("tag", "节点 ${i + 1}") to JSONObject(item.toString()) }
            }
        } else if (text.contains(Regex("(?m)^\\s*proxies\\s*:"))) {
            val options = LoaderOptions().apply { codePointLimit = 4 * 1024 * 1024; maxAliasesForCollections = 20; nestingDepthLimit = 40 }
            val data = Yaml(SafeConstructor(options)).load<Any>(text) as? Map<*, *> ?: error("无效 YAML")
            val proxies = data["proxies"] as? List<*> ?: error("订阅没有 proxies 列表")
            proxies.forEachIndexed { i, item -> add(i) { clash(item as? Map<*, *> ?: error("无效节点")) } }
        } else {
            text.lineSequence().map { it.trim() }.filter { it.isNotBlank() && !it.startsWith("#") }.forEachIndexed { i, line -> add(i) { share(line) } }
        }
        require(result.isNotEmpty()) { if (errors.isNotEmpty()) errors.take(3).joinToString("\n") else "没有可用节点，旧节点保持不变" }
        return LinkImport(result.distinctBy { it.id }, errors)
    }

    private fun safeReason(e: Exception): String {
        val m = e.message.orEmpty()
        return if (m.contains("://") || m.length > 100 || e is java.net.URISyntaxException || e is org.json.JSONException) "格式或字段无效" else m.ifBlank { "格式无效" }
    }

    private fun share(raw: String): Pair<String, JSONObject> {
        val scheme = raw.substringBefore("://").lowercase()
        require(scheme in protocols) { "不支持此协议" }
        if (scheme == "vmess") {
            val j = JSONObject(b64(raw.substringAfter("://")))
            require(j.optString("net", "tcp") !in setOf("kcp", "quic", "xhttp")) { "不支持此传输方式" }
            val out = JSONObject().put("type", "vmess").put("server", j.getString("add")).put("server_port", j.get("port").toString().toInt())
                .put("uuid", j.getString("id")).put("security", j.optString("scy", "auto")).put("alter_id", j.optInt("aid"))
            if (j.optString("tls") == "tls") out.put("tls", tls(j.optString("sni", j.optString("host"))))
            transport(out, j.optString("net", "tcp"), j.optString("path"), j.optString("host"), j.optString("path"))
            return j.optString("ps", "VMess") to out
        }
        if (scheme == "ss") return shadowsocks(raw)
        val uri = URI(raw)
        val q = uri.rawQuery?.split('&')?.associate { decode(it.substringBefore('=')) to decode(it.substringAfter('=', "")) } ?: emptyMap()
        val type = when (scheme) { "socks5" -> "socks"; "https" -> "http"; "hy2" -> "hysteria2"; else -> scheme }
        val host = uri.host?.removePrefix("[")?.removeSuffix("]") ?: error("服务器格式无效")
        val out = JSONObject().put("type", type).put("server", host).put("server_port", if (uri.port > 0) uri.port else when(scheme) { "https" -> 443; "http" -> 80; "hysteria2", "hy2", "tuic", "anytls" -> 443; else -> error("缺少端口") })
        val user = decode(uri.rawUserInfo ?: "")
        when (type) {
            "vless", "tuic" -> { out.put("uuid", user.substringBefore(':')); if (type == "tuic") out.put("password", user.substringAfter(':', "")) }
            "trojan", "hysteria2", "anytls" -> out.put("password", user)
            "socks", "http" -> if (user.isNotBlank()) { out.put("username", user.substringBefore(':')); out.put("password", user.substringAfter(':', "")) }
        }
        q["flow"]?.takeIf { it.isNotBlank() }?.let { out.put("flow", it) }
        require(q["type"] !in setOf("xhttp", "kcp", "quic", "splithttp")) { "不支持此传输方式" }
        val secure = q["security"] ?: if (type in setOf("trojan", "hysteria2", "tuic", "anytls") || scheme == "https") "tls" else "none"
        if (secure != "none" && secure.isNotBlank()) {
            val tls = tls(q["sni"] ?: q["peer"] ?: host)
            if (q["allowInsecure"] == "1" || q["insecure"] == "1") tls.put("insecure", true)
            q["alpn"]?.let { tls.put("alpn", JSONArray(it.split(','))) }
            q["fp"]?.let { tls.put("utls", JSONObject().put("enabled", true).put("fingerprint", it)) }
            if (secure == "reality") tls.put("reality", JSONObject().put("enabled", true).put("public_key", q["pbk"] ?: error("缺少 Reality 公钥")).put("short_id", q["sid"] ?: ""))
            out.put("tls", tls)
        }
        transport(out, q["type"] ?: "tcp", q["path"] ?: "", q["host"] ?: "", q["serviceName"] ?: "")
        if (type == "hysteria2" && q["obfs"] == "salamander") out.put("obfs", JSONObject().put("type", "salamander").put("password", q["obfs-password"] ?: ""))
        if (type == "tuic") { out.put("congestion_control", q["congestion_control"] ?: "cubic"); q["udp_relay_mode"]?.let { out.put("udp_relay_mode", it) } }
        return decode(uri.rawFragment ?: "${type.uppercase()} $host") to out
    }

    private fun shadowsocks(raw: String): Pair<String, JSONObject> {
        require(!raw.contains("plugin=")) { "暂不支持 Shadowsocks 插件" }
        val fragment = raw.substringAfter('#', "Shadowsocks")
        val base = raw.substringAfter("://").substringBefore('#').substringBefore('?').trimEnd('/')
        val authority = if (base.contains('@')) base else b64(base)
        val credentials = authority.substringBeforeLast('@').let { if (it.contains(':')) decode(it) else b64(it) }
        val address = URI("ss://" + authority.substringAfterLast('@'))
        val out = JSONObject().put("type", "shadowsocks").put("server", address.host?.removeSurrounding("[", "]") ?: error("服务器格式无效"))
            .put("server_port", address.port).put("method", credentials.substringBefore(':')).put("password", credentials.substringAfter(':', ""))
        return decode(fragment) to out
    }

    private fun tls(server: String) = JSONObject().put("enabled", true).apply { if (server.isNotBlank()) put("server_name", server) }
    private fun transport(out: JSONObject, type: String, path: String, host: String, service: String) {
        if (type in setOf("tcp", "none", "")) return
        val normalized = when (type) { "h2" -> "http"; "httpupgrade" -> "httpupgrade"; else -> type }
        require(normalized in setOf("ws", "grpc", "http", "httpupgrade")) { "不支持此传输方式" }
        val tr = JSONObject().put("type", normalized)
        when (normalized) {
            "grpc" -> tr.put("service_name", service)
            "http" -> { tr.put("path", path.ifBlank { "/" }); if (host.isNotBlank()) tr.put("host", JSONArray(host.split(','))) }
            "ws" -> { tr.put("path", path.ifBlank { "/" }); if (host.isNotBlank()) tr.put("headers", JSONObject().put("Host", host)) }
            "httpupgrade" -> { tr.put("path", path.ifBlank { "/" }); if (host.isNotBlank()) tr.put("host", host) }
        }
        out.put("transport", tr)
    }

    private fun clash(m: Map<*, *>): Pair<String, JSONObject> {
        fun s(k: String, default: String = "") = m[k]?.toString() ?: default
        fun enabled(k: String) = m[k] == true || s(k) == "true"
        val type = when(s("type")) { "ss" -> "shadowsocks"; "socks5" -> "socks"; else -> s("type") }
        require(type in outboundTypes) { "不支持此协议" }
        require(!m.containsKey("plugin") && !m.containsKey("dialer-proxy") && !m.containsKey("ports")) { "不支持插件、多端口或外部链路，请单独配置" }
        val out = JSONObject().put("type", type).put("server", s("server")).put("server_port", s("port").toInt())
        for (key in listOf("uuid", "password", "username", "flow")) if (s(key).isNotBlank()) out.put(key, s(key))
        when(type) {
            "shadowsocks" -> out.put("method", s("cipher"))
            "vmess" -> out.put("security", s("cipher", "auto")).put("alter_id", s("alterId", "0").toInt())
            "hysteria2" -> if (s("obfs") == "salamander") out.put("obfs", JSONObject().put("type", "salamander").put("password", s("obfs-password")))
            "tuic" -> out.put("congestion_control", s("congestion-controller", "cubic")).put("udp_relay_mode", s("udp-relay-mode", "native"))
        }
        val reality = m["reality-opts"] as? Map<*, *>
        if (enabled("tls") || reality != null || type in setOf("trojan", "hysteria2", "tuic", "anytls")) {
            val t = tls(s("servername", s("sni", s("server")))).put("insecure", enabled("skip-cert-verify"))
            (m["alpn"] as? List<*>)?.let { t.put("alpn", JSONArray(it)) }
            if (s("client-fingerprint").isNotBlank()) t.put("utls", JSONObject().put("enabled", true).put("fingerprint", s("client-fingerprint")))
            if (reality != null) t.put("reality", JSONObject().put("enabled", true).put("public_key", reality["public-key"]).put("short_id", reality["short-id"] ?: ""))
            out.put("tls", t)
        }
        val network = s("network", "tcp")
        val opts = m["${network}-opts"] as? Map<*, *> ?: emptyMap<Any, Any>()
        val headers = opts["headers"] as? Map<*, *>
        transport(out, network, opts["path"]?.toString() ?: "", (headers?.get("Host") ?: opts["host"])?.let { if (it is List<*>) it.joinToString(",") else it.toString() } ?: "", opts["grpc-service-name"]?.toString() ?: "")
        return s("name", "未命名节点") to out
    }
}
