package io.nekohasekai.sfa.claudelink

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class LinkDeadlineTest {
    private fun ignoreInterrupts(release: CountDownLatch) {
        while (release.count > 0) try { release.await() } catch (_: InterruptedException) { /* simulate stuck native IO */ }
    }

    @Test fun deadlineReturnsEvenWhenTheWorkerIgnoresInterrupts() = runBlocking {
        val release = CountDownLatch(1)
        val start = System.nanoTime()
        try {
            try { LinkDeadline.run(150) { ignoreInterrupts(release) }; fail("Expected deadline") }
            catch (_: SocketTimeoutException) { }
            assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 1500)
            assertEquals("retry", LinkDeadline.run(1000) { "retry" })
        } finally { release.countDown() }
    }

    @Test fun callerCancellationDoesNotJoinBlockedWorkerOrBlockedDisconnect() = runBlocking {
        val release = CountDownLatch(1)
        val entered = CompletableDeferred<Unit>()
        try {
            val job = launch {
                LinkDeadline.run(10_000) { control ->
                    control.attach { ignoreInterrupts(release) }
                    entered.complete(Unit); ignoreInterrupts(release)
                }
            }
            entered.await()
            withTimeout(1000) { job.cancelAndJoin() }
        } finally { release.countDown() }
    }

    @Test fun diagnosticsPublishesFastResultsAndBoundsTheWholeRound() = runBlocking {
        val release = CountDownLatch(1)
        val updates = mutableListOf<List<LinkCheck>>()
        try {
            val answer = withTimeout(1500) {
                LinkDiagnostics.run(listOf(
                    LinkProbe("fast") { LinkCheck("fast", "ok", 1) },
                    LinkProbe("stuck", 10_000) { ignoreInterrupts(release); LinkCheck("stuck", "late") }
                ), 250) { checks, _, _ -> updates.add(checks) }
            }
            assertTrue(updates.any { it.any { c -> c.title == "fast" && c.detail == "ok" } && it.any { c -> c.title == "stuck" && c.detail == "等待检测…" } })
            assertEquals(-1, answer.single { it.title == "stuck" }.kind)
        } finally { release.countDown() }
    }

    @Test fun cancellingDiagnosticsDoesNotWaitForItsBlockedProbe() = runBlocking {
        val release = CountDownLatch(1)
        val entered = CompletableDeferred<Unit>()
        try {
            val job = launch {
                LinkDiagnostics.run(listOf(LinkProbe("stuck", 10_000) {
                    entered.complete(Unit); ignoreInterrupts(release); LinkCheck("stuck", "late")
                }))
            }
            entered.await()
            withTimeout(1000) { job.cancelAndJoin() }
        } finally { release.countDown() }
    }

    @Test fun speedPlanIncludesMoreThanTwelveNodesAndKeepsChainDetour() {
        val state = LinkState().apply {
            repeat(25) { nodes.addAll(LinkImporter.parse("socks5://node$it.example.com:1080#Node$it").nodes) }
            chains.add(LinkChain("chain", "Chain", nodes[0].id, nodes[1].id))
            selected = nodes[3].id
        }
        val targets = LinkSpeedPlan.ids(state).mapIndexed { index, id -> LinkSpeedPlan.target(state, id, index) }
        assertEquals(26, targets.size)
        val config = LinkSpeedPlan.config(targets, 19999, "secret")
        assertEquals(0, config.getJSONArray("inbounds").length())
        assertEquals(28, config.getJSONArray("outbounds").length())
        val chain = targets.last()
        assertEquals("${chain.tag}-entry", chain.outbounds.last().getString("detour"))
        assertEquals(state.nodes[3].id, state.selected)
    }
}
