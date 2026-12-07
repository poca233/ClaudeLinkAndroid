package io.nekohasekai.sfa.claudelink

import org.json.JSONArray
import org.json.JSONObject

data class LinkSpeedTarget(val id: String, val tag: String, val outbounds: List<JSONObject>)

/** All saved nodes and chains, independent of the current search or selected node. */
object LinkSpeedPlan {
    fun ids(state: LinkState) = state.nodes.map { it.id } + state.chains.map { it.id }

    fun target(state: LinkState, id: String, index: Int): LinkSpeedTarget {
        val source = LinkConfig.outbounds(state, id)
        val tag = "speed-$index"
        val names = (0 until source.length()).map { source.getJSONObject(it).getString("tag") }
            .associateWith { name -> if (name == "proxy") tag else if (name == "direct") "direct" else "$tag-$name" }
        val outbounds = (0 until source.length()).map { source.getJSONObject(it) }
            .filter { it.optString("tag") != "direct" }.map { outbound ->
                JSONObject(outbound.toString()).apply {
                    put("tag", names.getValue(getString("tag")))
                    if (has("detour")) put("detour", names.getValue(getString("detour")))
                    optJSONArray("outbounds")?.let { refs -> put("outbounds", JSONArray((0 until refs.length()).map { names.getValue(refs.getString(it)) })) }
                    if (has("default")) put("default", names.getValue(getString("default")))
                }
            }
        return LinkSpeedTarget(id, tag, outbounds)
    }

    fun config(targets: List<LinkSpeedTarget>, port: Int, secret: String): JSONObject {
        require(targets.isNotEmpty()) { "没有可测试节点" }
        val outbounds = JSONArray(targets.flatMap { it.outbounds })
            .put(JSONObject().put("type", "direct").put("tag", "direct"))
        return JSONObject()
            .put("log", JSONObject().put("level", "warn"))
            .put("dns", JSONObject().put("servers", JSONArray().put(JSONObject().put("type", "local").put("tag", "local"))))
            .put("inbounds", JSONArray())
            .put("outbounds", outbounds)
            .put("route", JSONObject().put("final", targets.first().tag).put("auto_detect_interface", true)
                .put("default_domain_resolver", JSONObject().put("server", "local").put("strategy", "ipv4_only")))
            .put("experimental", JSONObject().put("clash_api", JSONObject()
                .put("external_controller", "127.0.0.1:$port").put("secret", secret)
                .put("access_control_allow_origin", JSONArray())))
    }
}
