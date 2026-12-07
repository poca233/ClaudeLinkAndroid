package io.nekohasekai.sfa.claudelink

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeoutOrNull

data class LinkProbe(val title: String, val timeoutMs: Long = 10_000, val check: suspend (LinkRequestControl) -> LinkCheck)

object LinkDiagnostics {
    const val TOTAL_TIMEOUT_MS = 20_000L
    private const val PENDING = "等待检测…"
    fun consistency(checks: List<LinkCheck>): LinkCheck {
        val ips = checks.mapNotNull { it.ip }
        return when {
            ips.size < 3 -> LinkCheck("出口一致性", "部分出口未获取，无法确认三处结果是否一致。")
            ips.distinct().size == 1 -> LinkCheck("出口一致性", "ipify、Cloudflare、Claude 三处 IPv4 结果一致。", 1)
            else -> LinkCheck("出口一致性", "三处出口结果不同，请核对线路、分流与出口配置。")
        }
    }

    suspend fun run(probes: List<LinkProbe>, totalTimeoutMs: Long = TOTAL_TIMEOUT_MS,
        progress: (List<LinkCheck>, Int, Int) -> Unit = { _, _, _ -> }): List<LinkCheck> {
        val results = probes.map { LinkCheck(it.title, PENDING) }.toMutableList()
        var completed = 0
        fun publish() = progress(listOf(consistency(results)) + results, completed, probes.size)
        publish()
        withTimeoutOrNull(totalTimeoutMs) {
            supervisorScope {
                probes.mapIndexed { index, probe -> async {
                    val answer = try {
                        LinkDeadline.run(probe.timeoutMs) { control -> runBlocking { probe.check(control) } }
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { LinkCheck(probe.title, LinkNetwork.failure(e), -1) }
                    results[index] = answer; completed++; publish()
                } }.awaitAll()
            }
        }
        results.indices.filter { results[it].detail == PENDING }.forEach { index -> results[index] = LinkCheck(probes[index].title, "本轮检测已超时，未验证", -1) }
        completed = probes.size; publish()
        return listOf(consistency(results)) + results
    }
}
