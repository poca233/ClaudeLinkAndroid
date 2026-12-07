package io.nekohasekai.sfa.claudelink

import android.net.DnsResolver
import android.net.NetworkCapabilities
import android.os.Build
import android.os.CancellationSignal
import io.nekohasekai.sfa.Application
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.net.InetAddress
import java.net.UnknownHostException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Tests the Android default route and DNS, without the app's explicit HTTP proxy. */
object LinkSystemNetwork {
    private suspend fun resolve(): List<InetAddress> = withTimeout(12_000) {
        if (Build.VERSION.SDK_INT >= 29) {
            suspendCancellableCoroutine { continuation ->
                val signal = CancellationSignal()
                continuation.invokeOnCancellation { signal.cancel() }
                DnsResolver.getInstance().query(null, "www.gstatic.com", DnsResolver.FLAG_EMPTY,
                    Dispatchers.IO.asExecutor(), signal, object : DnsResolver.Callback<Collection<InetAddress>> {
                        override fun onAnswer(answer: Collection<InetAddress>, rcode: Int) {
                            if (rcode == 0 && answer.isNotEmpty()) continuation.resume(answer.toList())
                            else continuation.resumeWithException(UnknownHostException("System DNS returned no address"))
                        }
                        override fun onError(error: DnsResolver.DnsException) {
                            continuation.resumeWithException(UnknownHostException("System DNS query failed"))
                        }
                    })
            }
        } else withContext(Dispatchers.IO) { InetAddress.getAllByName("www.gstatic.com").toList() }
    }

    suspend fun check(control: LinkRequestControl? = null): LinkCheck {
        val connectivity = Application.connectivity
        val network = connectivity.activeNetwork
        if (network == null || connectivity.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) != true) {
            return LinkCheck("系统 VPN 网页访问", "当前应用没有使用系统 VPN 网络。请确认 VPN 连接和应用分流设置；本地代理检测通过不能证明浏览器可用。", -1)
        }
        val servers = connectivity.getLinkProperties(network)?.dnsServers.orEmpty().mapNotNull { it.hostAddress }.joinToString(", ")
        return try {
            resolve()
            val response = LinkNetwork.get("https://www.gstatic.com/generate_204", false, systemRoute = true, readBody = false, control = control)
            if (response.code == 204) LinkCheck("系统 VPN 网页访问", "系统 DNS 与 HTTPS 访问成功 · ${response.elapsed} ms\n按 Android 默认网络访问，未使用本地 HTTP 代理。\nVPN DNS：${servers.ifBlank { "未知" }}", 1)
            else LinkCheck("系统 VPN 网页访问", "系统 DNS 已响应，HTTPS 返回 HTTP ${response.code}。\nVPN DNS：${servers.ifBlank { "未知" }}", 0)
        } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
            LinkCheck("系统 VPN 网页访问", "系统 DNS 查询超时。即使本地代理能检测 IP，浏览器也可能无法打开网页。\nVPN DNS：${servers.ifBlank { "未知" }}", -1)
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { LinkCheck("系统 VPN 网页访问", "${LinkNetwork.failure(e)}。请核对系统 DNS 与 VPN 转发。\nVPN DNS：${servers.ifBlank { "未知" }}", -1) }
    }
}
