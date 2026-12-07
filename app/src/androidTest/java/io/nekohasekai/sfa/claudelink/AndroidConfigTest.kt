package io.nekohasekai.sfa.claudelink

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.nekohasekai.libbox.Libbox
import org.junit.Assert.*
import org.junit.Test
import org.junit.Assume.assumeTrue
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class AndroidConfigTest {
    @Test fun nativeCoreAcceptsMultipleEntriesAndBothPolicies() {
        val state = LinkState().apply {
            nodes.addAll(LinkImporter.parse("http://entry-a.example.com:8080\nhttp://entry-b.example.com:8080\nsocks5://exit.example.com:1080").nodes)
            chains.add(LinkChain("multi", "Multi", nodes.take(2).map { it.id }, nodes.last().id)); selected = "multi"
        }
        for (policy in listOf("fallback", "latency")) {
            state.chains[0] = state.chains[0].copy(strategy = policy)
            Libbox.checkConfig(LinkConfig.build(state).toString())
            Libbox.checkConfig(LinkSpeedPlan.config(listOf(LinkSpeedPlan.target(state, "multi", 0)), 19999, "test").toString())
        }
    }

    @Test fun provisionMultiEntryFixtureOnlyWhenExplicitlyRequested() {
        val policy = InstrumentationRegistry.getArguments().getString("multiEntryFixture")
        assumeTrue(policy in setOf("fallback", "latency"))
        check(android.os.Build.HARDWARE in setOf("ranchu", "goldfish"))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val state = LinkState().apply {
            nodes.addAll(LinkImporter.parse("http://10.0.2.2:18084#Entry-A\nhttp://10.0.2.2:18085#Entry-B\nsocks5://127.0.0.1:18082#Fixed-exit").nodes)
            chains.add(LinkChain("multi-fallback", "Multi fallback", nodes.take(2).map { it.id }, nodes.last().id, "fallback"))
            chains.add(LinkChain("multi-latency", "Multi latency", nodes.take(2).map { it.id }, nodes.last().id, "latency"))
            selected = "multi-$policy"
        }
        LinkStore(context).save(state)
    }

    @Test fun nativeCoreAcceptsFullSpeedPlan() {
        val state = LinkState().apply {
            repeat(25) { nodes.addAll(LinkImporter.parse("socks5://node$it.example.com:1080#Node$it").nodes) }
            chains.add(LinkChain("chain", "Chain", nodes[0].id, nodes[1].id))
        }
        val targets = LinkSpeedPlan.ids(state).mapIndexed { index, id -> LinkSpeedPlan.target(state, id, index) }
        Libbox.checkConfig(LinkSpeedPlan.config(targets, 19999, "test-secret").toString())
    }

    @Test fun provisionSpeedFixtureOnlyWhenExplicitlyRequested() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("speedFixture") == "true")
        check(android.os.Build.HARDWARE in setOf("ranchu", "goldfish"))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val state = LinkState().apply {
            repeat(20) { nodes.addAll(LinkImporter.parse("http://speed$it@10.0.2.2:18080#Speed$it").nodes) }
            nodes.addAll(LinkImporter.parse("http://10.0.2.2:18083#Timeout").nodes)
            nodes.addAll(LinkImporter.parse("socks5://127.0.0.1:18081#Chain-exit-only").nodes)
            chains.add(LinkChain("speed-chain", "Speed chain", nodes[0].id, nodes.last().id))
            selected = nodes[5].id
        }
        LinkStore(context).save(state)
    }

    @Test fun provisionPrivateChainOnlyWhenExplicitlyRequested() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("privateVpnFixture") == "true")
        check(android.os.Build.HARDWARE in setOf("ranchu", "goldfish")) { "Private fixture is restricted to a disposable emulator" }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.filesDir, "private-chain-fixture.json")
        try {
            val payload = org.json.JSONObject(file.readText())
            val imported = LinkImporter.parse(payload.getString("subscriptionContent")).nodes
            val region = Regex("新加坡|Singapore|\\bSG\\b", RegexOption.IGNORE_CASE)
            val entry = imported.firstOrNull { region.containsMatchIn(it.name) } ?: imported.first()
            val exit = LinkImporter.parse(payload.getString("exitLink")).nodes.single()
            val state = LinkState().apply {
                nodes.add(entry.copy(name = "授权测试入口", subscription = ""))
                nodes.add(exit.copy(name = "授权测试出口", subscription = ""))
                chains.add(LinkChain("private-validation", "授权测试双跳", nodes[0].id, nodes[1].id))
                selected = "private-validation"
            }
            Libbox.checkConfig(LinkConfig.build(state).toString())
            LinkStore(context).save(state)
        } catch (e: Exception) { throw AssertionError("Private fixture setup failed: ${e.javaClass.simpleName}") }
        finally { file.delete() }
    }

    @Test fun nativeCoreAcceptsEveryManualProtocol() {
        val values = mapOf("name" to "Native manual test", "server" to "proxy.example.com", "port" to "443",
            "uuid" to "11111111-1111-4111-8111-111111111111", "password" to "test-password", "username" to "test-user")
        for (protocol in ManualNode.protocols.keys) {
            val node = ManualNode.build(protocol, values)
            val state = LinkState().apply { nodes.add(node); selected = node.id }
            try { Libbox.checkConfig(LinkConfig.build(state, proxyOnly = true).toString()) }
            catch (e: Exception) { throw AssertionError("Manual protocol rejected by native core: $protocol", e) }
        }
    }

    @Test fun nativeCoreAcceptsVpnAndProxyOnlyConfigurations() {
        val state = LinkState()
        state.nodes.addAll(LinkImporter.parse("socks5://user:password@entry.example.com:1080#Entry\nhttp://exit.example.com:8080#Exit").nodes)
        state.selected = state.nodes.first().id
        Libbox.checkConfig(LinkConfig.build(state).toString())
        state.ipv6 = true
        Libbox.checkConfig(LinkConfig.build(state).toString())
        state.chains.add(LinkChain("chain", "Chain", state.nodes[0].id, state.nodes[1].id)); state.selected = "chain"
        Libbox.checkConfig(LinkConfig.build(state).toString())
        Libbox.checkConfig(LinkConfig.build(state, proxyOnly = true).toString())
    }

    @Test fun keystoreEncryptsAndRecoversPrivateConfiguration() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val filename = "claudelink-instrumentation-test.enc"
        val file = File(context.noBackupFilesDir, filename)
        try {
            val state = LinkState()
            state.nodes.addAll(LinkImporter.parse("socks5://testuser:never-store-this-in-plaintext@example.com:1080#Test").nodes)
            state.selected = state.nodes.first().id
            val store = LinkStore(context, filename)
            store.save(state)
            val bytes = file.readBytes()
            assertFalse(String(bytes, Charsets.ISO_8859_1).contains("never-store-this-in-plaintext"))
            assertFalse(String(bytes, Charsets.ISO_8859_1).contains("example.com"))
            val recovered = store.load()
            assertEquals(state.selected, recovered.selected)
            assertEquals("never-store-this-in-plaintext", recovered.nodes.single().outbound.getString("password"))
            store.save(recovered)
            assertFalse(bytes.contentEquals(file.readBytes()))
        } finally { file.delete(); File(file.path + ".bak").delete() }
    }
}
