package io.nekohasekai.sfa.claudelink

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LinkMultiChainTest {
    private fun state() = LinkState().apply {
        nodes.addAll(LinkImporter.parse("http://entry-a.example.com:8080\nhttp://entry-b.example.com:8080\nsocks5://exit.example.com:1080").nodes)
        chains.add(LinkChain("chain", "Multi", nodes.take(2).map { it.id }, nodes.last().id))
        selected = "chain"
    }

    @Test fun oldSingleEntryStateMigratesWithoutChangingReferences() {
        val old = JSONObject().put("id", "old").put("name", "Legacy").put("entry", "a").put("exit", "b")
        val chain = LinkChain.from(old)
        assertEquals(listOf("a"), chain.entries)
        assertEquals("fallback", chain.strategy)
        assertEquals(chain, LinkChain.from(chain.json()))
    }

    @Test fun orderedEntriesAndStrategySurviveEncryptedPayloadRoundTrip() {
        val state = state()
        state.chains[0] = state.chains[0].copy(entries = state.chains[0].entries.reversed(), strategy = "latency")
        val recovered = LinkState(JSONObject(state.serialize().toString()))
        assertEquals(state.chains, recovered.chains)
        assertTrue(recovered.referenced(state.nodes[1].id))
        assertTrue(recovered.referenced(state.nodes.last().id))
    }

    @Test fun fallbackKeepsFinalExitBehindOnlyTheOrderedEntryGroup() {
        val state = state()
        val all = LinkConfig.outbounds(state)
        val group = all.getJSONObject(2)
        assertEquals("fallback", group.getString("selection_strategy"))
        assertEquals(listOf("entry-0", "entry-1"), (0 until 2).map { group.getJSONArray("outbounds").getString(it) })
        assertEquals("entry", all.getJSONObject(3).getString("detour"))
        assertEquals("exit.example.com", all.getJSONObject(3).getString("server"))
        assertEquals("proxy", LinkConfig.build(state).getJSONObject("route").getString("final"))
    }

    @Test fun latencyPolicyDoesNotBecomeOrderedFallback() {
        val state = state(); state.chains[0] = state.chains[0].copy(strategy = "latency")
        val group = LinkConfig.outbounds(state).getJSONObject(2)
        assertEquals("urltest", group.getString("type"))
        assertFalse(group.has("selection_strategy"))
    }

    @Test fun missingAnyEntryAndExitAsEntryFailClosed() {
        val state = state()
        state.nodes.removeAt(1)
        try { LinkConfig.outbounds(state); fail("Missing second entry must fail") } catch (_: IllegalStateException) { }
        val duplicateExit = state()
        duplicateExit.chains[0] = duplicateExit.chains[0].copy(entries = listOf(duplicateExit.nodes.last().id))
        try { LinkConfig.outbounds(duplicateExit); fail("Exit cannot also be entry") } catch (_: IllegalArgumentException) { }
    }

    @Test fun batchSpeedGroupsCannotReferenceAnotherChainsEntries() {
        val state = state()
        state.chains.add(state.chains[0].copy(id = "other", strategy = "latency"))
        val targets = state.chains.mapIndexed { index, chain -> LinkSpeedPlan.target(state, chain.id, index) }
        val tags = targets.flatMap { it.outbounds }.map { it.getString("tag") }
        assertEquals(tags.size, tags.distinct().size)
        targets.forEach { target ->
            val own = target.outbounds.map { it.getString("tag") }.toSet()
            target.outbounds.forEach { outbound ->
                outbound.optJSONArray("outbounds")?.let { refs -> (0 until refs.length()).forEach { assertTrue(refs.getString(it) in own) } }
                if (outbound.has("detour")) assertTrue(outbound.getString("detour") in own)
            }
        }
    }
}
