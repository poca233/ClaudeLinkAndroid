package io.nekohasekai.sfa.claudelink

import android.content.Intent
import android.net.VpnService
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import io.nekohasekai.sfa.bg.BoxService
import io.nekohasekai.sfa.database.Settings
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView

/** Opt-in live diagnostics. Reads the existing encrypted state; never writes nodes or profiles. */
@RunWith(AndroidJUnit4::class)
class DiagnosticsDeviceTest {
    private fun views(root: View): List<View> = listOf(root) + if (root is ViewGroup) (0 until root.childCount).flatMap { views(root.getChildAt(it)) } else emptyList()

    @Test fun liveSystemVpnDnsAndDiagnosticOrdering() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("diagnosticsLive") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val stored = LinkStore(context).load()
        val before = stored.serialize().toString()
        assertTrue("Use the existing selected configuration", stored.selected.isNotBlank())
        assertNull("VPN authorization must already be granted", VpnService.prepare(context))
        // Keep the app visible for foreground-service restrictions on newer Android versions.
        context.startActivity(Intent(context, ClaudeLinkActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        Settings.dataStore.initialize()
        if (LinkSystemNetwork.vpnNetwork() == null) BoxService.start().join()
        withTimeout(20_000) { while (LinkSystemNetwork.vpnNetwork() == null) delay(200) }
        val start = SystemClock.elapsedRealtime()
        val result = withTimeout(40_000) {
            LinkNetwork.checks(stored.ipv6) { checks, _, _ ->
                assertEquals(listOf("系统 VPN 网页访问", LinkDnsLeak.TITLE), checks.take(2).map { it.title })
            }
        }
        assertFalse(result.any { it.pending })
        assertTrue(SystemClock.elapsedRealtime() - start < 40_000)
        // Local-only report for USB debugging. Never commits IPs to source or test output.
        File(context.cacheDir, "diagnostics-usb.json").writeText(JSONObject()
            .put("elapsedMs", SystemClock.elapsedRealtime() - start)
            .put("nodes", stored.nodes.size).put("subscriptions", stored.subscriptions.size).put("chains", stored.chains.size)
            .put("checks", JSONArray(result.map { JSONObject().put("title", it.title).put("kind", it.kind).put("label", it.label).put("detail", it.detail) }))
            .toString())
        assertEquals("Existing encrypted configuration must remain unchanged", before, LinkStore(context).load().serialize().toString())
        assertEquals("System VPN HTTPS must work", 1, result.first().kind)
        assertTrue("DNS service must return actual resolver observations", result[1].detail.contains(" | "))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        var activity: ClaudeLinkActivity? = null
        withTimeout(10_000) {
            while (activity == null) {
                instrumentation.runOnMainSync {
                    activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).filterIsInstance<ClaudeLinkActivity>().firstOrNull()
                }
                if (activity == null) delay(100)
            }
        }
        val type = ClaudeLinkActivity::class.java
        fun field(name: String) = type.getDeclaredField(name).apply { isAccessible = true }
        val render = type.getDeclaredMethod("render").apply { isAccessible = true }
        instrumentation.runOnMainSync {
            field("result").set(activity, result)
            field("tab").setInt(activity, 3)
            render.invoke(activity)
            val body = field("body").get(activity) as View
            val labels = views(body).filterIsInstance<TextView>().map { it.text.toString() }
            val vpnIndex = labels.indexOfFirst { it.startsWith("系统 VPN 网页访问 ·") }
            val dnsIndex = labels.indexOfFirst { it.startsWith("DNS 泄露检测 ·") }
            val exitIndex = labels.indexOfFirst { it.startsWith("普通出口 ·") }
            assertTrue(vpnIndex >= 0 && dnsIndex > vpnIndex && exitIndex > dnsIndex)
            assertTrue(views(body).filterIsInstance<Button>().any { it.text.toString() == "用浏览器核对 DNS 泄露" })
            views(body).filterIsInstance<Button>().single { it.text.toString() == "开始检测" }.performClick()
        }
        delay(200)
        instrumentation.runOnMainSync {
            views(field("body").get(activity) as View).filterIsInstance<Button>().single { it.text.toString() == "取消任务" }.performClick()
        }
        withTimeout(3000) {
            var idle = false
            while (!idle) {
                instrumentation.runOnMainSync { idle = field("busy").get(activity) == "" }
                if (!idle) delay(50)
            }
        }
        assertEquals(before, LinkStore(context).load().serialize().toString())
    }
}
