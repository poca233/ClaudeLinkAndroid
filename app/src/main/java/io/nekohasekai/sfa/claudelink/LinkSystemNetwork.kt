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
    fun vpnNetwork(): android.net.Network? = Application.connectivity.activeNetwork?.takeIf { network ->
        Application.connectivity.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
    }

    suspend fun dnsLeak(ipv6: Boolean): LinkCheck {
        val network = vpnNetwork() ?: return LinkCheck(LinkDnsLeak.TITLE, "当前应用未使用系统 VPN，已跳过，未验证。请先连接 VPN。", label = "未验证")
        val result = LinkDnsLeak.check(ipv6) { url ->
            check(vpnNetwork() == network) { "VPN changed" }
            // Pin every socket AND DNS lookup to the observed VPN. A lost VPN must
            // not silently turn this leak check into a physical-network request.
            LinkNetwork.request(url, false, limit = 64 * 1024, systemRoute = true,
                timeoutMs = 4000, network = network, headers = mapOf("Cache-Control" to "no-store"))
        }
        return if (vpnNetwork() == network) result else LinkCheck(LinkDnsLeak.TITLE,
            "检测期间系统 VPN 已断开或改变，结果作废，未验证。请重新连接后再检测。", label = "未验证")
    }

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
