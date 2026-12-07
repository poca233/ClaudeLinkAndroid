package io.nekohasekai.sfa.claudelink

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

data class LinkNode(val id: String, var name: String, val outbound: JSONObject, val subscription: String = "", val manual: Boolean = false) {
    fun json() = JSONObject().put("id", id).put("name", name).put("outbound", outbound).put("subscription", subscription).put("manual", manual)
    companion object {
        fun from(j: JSONObject) = LinkNode(j.getString("id"), j.getString("name"), j.getJSONObject("outbound"), j.optString("subscription"), j.optBoolean("manual", false))
        fun create(name: String, outbound: JSONObject, subscription: String = ""): LinkNode {
            val copy = JSONObject(outbound.toString()).apply { remove("tag"); remove("detour") }
            val hash = MessageDigest.getInstance("SHA-256").digest((subscription + canonical(copy)).toByteArray()).take(16).joinToString("") { "%02x".format(it) }
            return LinkNode(hash, name.ifBlank { copy.optString("server", "未命名节点") }, copy, subscription)
        }
        private fun canonical(value: Any?): String = when (value) {
            is JSONObject -> value.keys().asSequence().toList().sorted().joinToString(prefix = "{", postfix = "}") { JSONObject.quote(it) + ":" + canonical(value.get(it)) }
            is JSONArray -> (0 until value.length()).joinToString(prefix = "[", postfix = "]") { canonical(value.get(it)) }
            is String -> JSONObject.quote(value)
            else -> value.toString()
        }
    }
}

data class LinkChain(val id: String, var name: String, val entries: List<String>, val exit: String, val strategy: String = "fallback") {
    constructor(id: String, name: String, entry: String, exit: String) : this(id, name, listOf(entry), exit)
    val entry: String get() = entries.firstOrNull().orEmpty()
    val strategyName: String get() = if (strategy == "latency") "最低延迟" else "断线顺延"
    fun json() = JSONObject().put("id", id).put("name", name).put("entry", entry).put("entries", JSONArray(entries)).put("exit", exit).put("strategy", strategy)
    companion object {
        fun from(j: JSONObject): LinkChain {
            val entries = j.optJSONArray("entries")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: listOf(j.getString("entry"))
            return LinkChain(j.getString("id"), j.getString("name"), entries, j.getString("exit"), j.optString("strategy", "fallback"))
        }
    }
}

class LinkState(val json: JSONObject = JSONObject()) {
    val nodes = json.optJSONArray("nodes")?.let { a -> (0 until a.length()).map { LinkNode.from(a.getJSONObject(it)) }.toMutableList() } ?: mutableListOf()
    val chains = json.optJSONArray("chains")?.let { a -> (0 until a.length()).map { LinkChain.from(a.getJSONObject(it)) }.toMutableList() } ?: mutableListOf()
    val subscriptions = json.optJSONArray("subscriptions")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) }.toMutableList() } ?: mutableListOf()
    var selected: String = json.optString("selected")
    var ipv6: Boolean = json.optBoolean("ipv6", false)
    var lanBypass: Boolean = json.optBoolean("lanBypass", true)
    var profileId: Long = json.optLong("profileId", -1)
    fun serialize() = JSONObject().put("nodes", JSONArray(nodes.map { it.json() })).put("chains", JSONArray(chains.map { it.json() }))
        .put("subscriptions", JSONArray(subscriptions)).put("selected", selected).put("ipv6", ipv6).put("lanBypass", lanBypass).put("profileId", profileId)
    fun selectedName() = nodes.find { it.id == selected }?.name ?: chains.find { it.id == selected }?.name ?: "请选择节点"
    fun referenced(id: String) = chains.any { id in it.entries || it.exit == id }
}

object LinkConfig {
    fun outbounds(state: LinkState, selected: String = state.selected): JSONArray {
        val direct = JSONObject().put("type", "direct").put("tag", "direct")
        val node = state.nodes.find { it.id == selected }
        if (node != null) return JSONArray().put(JSONObject(node.outbound.toString()).put("tag", "proxy")).put(direct)
        val chain = state.chains.find { it.id == selected } ?: error("尚未选择有效节点")
        require(chain.entries.isNotEmpty() && chain.entries.distinct().size == chain.entries.size) { "请选择有效且不重复的入口节点" }
        require(chain.strategy in setOf("fallback", "latency")) { "入口切换规则无效" }
        val entries = chain.entries.map { id -> state.nodes.find { it.id == id } ?: error("链路入口已失效，请重新编辑链路") }
        val exit = state.nodes.find { it.id == chain.exit } ?: error("链路出口已失效，请重新编辑链路")
        require(entries.none { it.id == exit.id }) { "入口和出口不能相同" }
        require(exit.outbound.optString("type") !in setOf("hysteria2", "tuic")) { "双跳出口暂不支持基于 UDP 的协议" }
        val result = JSONArray()
        if (entries.size == 1) result.put(JSONObject(entries.single().outbound.toString()).put("tag", "entry"))
        else {
            entries.forEachIndexed { index, entry -> result.put(JSONObject(entry.outbound.toString()).put("tag", "entry-$index")) }
            val group = JSONObject().put("type", "urltest").put("tag", "entry")
                .put("outbounds", JSONArray(entries.indices.map { "entry-$it" }))
                .put("url", "https://www.gstatic.com/generate_204").put("interval", "30s").put("idle_timeout", "30m")
                .put("tolerance", 1).put("interrupt_exist_connections", false)
            if (chain.strategy == "fallback") group.put("selection_strategy", "fallback")
            result.put(group)
        }
        return result.put(JSONObject(exit.outbound.toString()).put("tag", "proxy").put("detour", "entry")).put(direct)
    }

    fun build(state: LinkState, selected: String = state.selected, proxyOnly: Boolean = false, port: Int = 17890): JSONObject {
        val rules = JSONArray().put(JSONObject().put("port", 53).put("action", "hijack-dns"))
            .put(JSONObject().put("action", "sniff"))
            .put(JSONObject().put("protocol", "dns").put("action", "hijack-dns"))
        if (!state.ipv6) rules.put(JSONObject().put("ip_version", 6).put("action", "reject"))
        val exit = state.nodes.find { it.id == selected }
            ?: state.chains.find { it.id == selected }?.let { chain -> state.nodes.find { it.id == chain.exit } }
        // HTTP has no UDP; SOCKS exits frequently disable UDP ASSOCIATE. Fast QUIC
        // rejection lets browsers retry HTTPS over TCP instead of waiting for timeout.
        if (exit?.outbound?.optString("type") in setOf("http", "socks")) {
            rules.put(JSONObject().put("network", "udp").put("port", 443).put("action", "reject"))
        }
        if (state.lanBypass) rules.put(JSONObject().put("ip_is_private", true).put("outbound", "direct"))
        val inbounds = JSONArray().put(JSONObject().put("type", "mixed").put("tag", "local").put("listen", "127.0.0.1").put("listen_port", port))
        if (!proxyOnly) {
            // Capture both families; rejected IPv6 must not escape to the physical network.
            inbounds.put(JSONObject().put("type", "tun").put("tag", "tun-in").put("address", JSONArray(listOf("172.19.0.1/30", "fdfe:dcba:9876::1/126")))
                // Xiaomi Android 17: mixed/system TCP stalls while the local proxy
                // remains healthy. The userspace stack works for actual VPN traffic.
                .put("mtu", 1400).put("auto_route", true).put("stack", "gvisor").put("dns_mode", "hijack")
                .put("dns_address", JSONArray(if (state.ipv6) listOf("172.19.0.2", "fdfe:dcba:9876::2") else listOf("172.19.0.2"))))
        }
        val dns = JSONObject().put("servers", JSONArray()
            // DNS itself must work over a TCP-only final exit. IP bootstrap avoids a
            // recursive lookup, while server_name keeps normal TLS certificate checks.
            .put(JSONObject().put("type", "https").put("tag", "remote").put("server", "1.1.1.1").put("server_port", 443)
                .put("path", "/dns-query").put("tls", JSONObject().put("enabled", true).put("server_name", "cloudflare-dns.com")).put("detour", "proxy"))
            .put(JSONObject().put("type", "local").put("tag", "local")))
            .put("final", "remote").put("strategy", if (state.ipv6) "prefer_ipv4" else "ipv4_only")
        val route = JSONObject().put("rules", rules).put("final", "proxy").put("auto_detect_interface", true)
            .put("default_domain_resolver", JSONObject().put("server", "local").put("strategy", "ipv4_only"))
        return JSONObject().put("log", JSONObject().put("level", "warn").put("timestamp", true))
            .put("dns", dns).put("inbounds", inbounds).put("outbounds", outbounds(state, selected)).put("route", route)
    }
}
