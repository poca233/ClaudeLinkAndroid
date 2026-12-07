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

    @Test fun unverifiedResultsRenderAsBrightRedNotPassed() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("diagnosticStatusUi") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val before = LinkStore(context).load().serialize().toString()
        val type = ClaudeLinkActivity::class.java
        fun field(name: String) = type.getDeclaredField(name).apply { isAccessible = true }
        val render = type.getDeclaredMethod("render").apply { isAccessible = true }
        var activity: ClaudeLinkActivity? = null
        // The authorized ADB session opens the activity in the foreground on Xiaomi.
        withTimeout(30_000) {
            while (activity == null) {
                instrumentation.runOnMainSync {
                    activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                        .filterIsInstance<ClaudeLinkActivity>().firstOrNull { field("ready").getBoolean(it) }
                }
                if (activity == null) delay(100)
            }
        }
        instrumentation.runOnMainSync {
            val previous = field("result").get(activity)
            val previousTab = field("tab").getInt(activity)
            val fixtures = listOf(
                LinkDiagnostics.consistency(listOf(LinkCheck("普通出口", "", ip = "192.0.2.1"))),
                LinkCheck("账户、套餐与额度", "请在官方客户端确认，未发送账户凭据。", label = "未验证"),
                LinkCheck("IPv6 出口能力", "未获取结果。", label = "未验证"),
                LinkCheck("正在检测", "等待结果。", pending = true, label = "未验证"),
                LinkCheck("出口地区", "仅供参考。", label = "参考"),
                LinkCheck("完整检查", "已完成。", 1),
                LinkCheck("不完整检查", "部分请求未返回。", label = "部分验证")
            )
            try {
                field("result").set(activity, fixtures)
                field("tab").setInt(activity, 3)
                render.invoke(activity)
                val labels = views(field("body").get(activity) as View).filterIsInstance<TextView>()
                fixtures.take(3).forEach { check ->
                    val heading = labels.single { it.text.toString() == "${check.title} · 未通过" }
                    assertEquals(android.graphics.Color.rgb(211, 47, 47), heading.currentTextColor)
                    assertTrue(heading.typeface.isBold)
                    assertTrue(labels.any { it.text.toString() == check.detail })
                }
                assertTrue(labels.none { it.text.toString().endsWith(" · 未验证") })
                assertEquals(android.graphics.Color.rgb(58, 103, 160), labels.single { it.text.toString() == "正在检测 · 检测中" }.currentTextColor)
                assertTrue(labels.any { it.text.toString() == "出口地区 · 参考" })
                assertTrue(labels.any { it.text.toString() == "完整检查 · 通过" })
                assertTrue(labels.any { it.text.toString() == "不完整检查 · 部分验证" })
            } finally {
                field("result").set(activity, previous)
                field("tab").setInt(activity, previousTab)
                render.invoke(activity)
            }
        }
        assertEquals(before, LinkStore(context).load().serialize().toString())
    }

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
