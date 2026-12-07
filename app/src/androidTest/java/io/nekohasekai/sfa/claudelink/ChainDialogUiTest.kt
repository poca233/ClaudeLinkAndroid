package io.nekohasekai.sfa.claudelink

import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.*
import androidx.test.filters.SdkSuppress
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Uses synthetic in-memory nodes only; never saves or changes the real device selection. */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class ChainDialogUiTest {
    private fun onActivity(block: (ClaudeLinkActivity) -> Unit) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).filterIsInstance<ClaudeLinkActivity>().first()
            block(activity)
        }
    }
    private fun views(root: View): List<View> = listOf(root) + if (root is ViewGroup) (0 until root.childCount).flatMap { views(root.getChildAt(it)) } else emptyList()
    private fun root(title: String) = WindowInspector.getGlobalWindowViews().last { view -> views(view).any { it is TextView && it.text.toString() == title } }
    private fun button(root: View, label: String) = views(root).filterIsInstance<Button>().last { it.text.toString() == label }
    private fun state() = LinkState().apply {
        nodes.addAll(LinkImporter.parse("http://entry-a.example.com:8080#Entry-A\nhttp://entry-b.example.com:8080#Entry-B\nsocks5://exit.example.com:1080#Fixed-exit").nodes)
    }

    @Test fun createIsEmptyMultiSelectionKeepsOrderAndEditRefillsChoices() {
        assumeTrue(Build.VERSION.SDK_INT >= 29)
        assumeTrue(InstrumentationRegistry.getArguments().getString("chainDialogUi") == "true")
        val state = state()
        var saved: LinkChain? = null
        // Launch the app from the authorized ADB session, avoiding OEM restrictions
        // on background launches and ActivityScenario's wait-for-idle behavior.
        val end = SystemClock.elapsedRealtime() + 30_000
        var resumed = false
        while (!resumed && SystemClock.elapsedRealtime() < end) {
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                resumed = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).any { it is ClaudeLinkActivity }
            }
            if (!resumed) Thread.sleep(100)
        }
        check(resumed) { "Open Claude Link while running this opt-in test" }
        run {
            onActivity { activity ->
                LinkChainDialog.show(activity, state, null) { saved = it }
            }
            onActivity {
                val main = root("多入口 → 固定出口")
                assertTrue(views(main).filterIsInstance<Spinner>().last().selectedItem.toString() == "请选择最终出口")
                button(main, "保存").performClick()
                assertNull(saved)
                button(main, "选择入口节点（已选 0 个）").performClick()
            }
            onActivity {
                val chooser = root("选择多个第一跳入口")
                val search = views(chooser).filterIsInstance<EditText>().single()
                search.setText("Entry")
                button(chooser, "全选当前结果").performClick()
                search.setText("missing")
                search.setText("Entry")
                assertEquals(2, views(chooser).filterIsInstance<ListView>().single().checkedItemCount)
                button(chooser, "确定").performClick()
            }
            onActivity {
                val main = root("多入口 → 固定出口")
                button(main, "选择入口节点（已选 2 个）")
                views(main).filterIsInstance<Button>().first { it.text.toString() == "↑" && it.isEnabled }.performClick()
                val spinners = views(main).filterIsInstance<Spinner>()
                spinners[0].setSelection(1)
                spinners[1].setSelection(3)
                button(main, "保存").performClick()
            }
            assertEquals(state.nodes.take(2).map { it.id }.reversed(), saved!!.entries)
            assertEquals("latency", saved!!.strategy)
            assertEquals(state.nodes.last().id, saved!!.exit)
            onActivity { activity ->
                LinkChainDialog.show(activity, state, saved) { error("Editing must not save until requested") }
                val edit = root("多入口 → 固定出口")
                button(edit, "选择入口节点（已选 2 个）")
                val spinners = views(edit).filterIsInstance<Spinner>()
                assertEquals(1, spinners[0].selectedItemPosition)
                assertEquals(3, spinners[1].selectedItemPosition)
                button(edit, "取消").performClick()
            }
        }
    }
}
