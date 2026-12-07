package io.nekohasekai.sfa.claudelink

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Rect
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.WindowManager
import android.widget.*
import java.util.UUID

/** Ordered entry selection stays local to the dialog until Save. */
object LinkChainDialog {
    fun show(activity: Activity, state: LinkState, existing: LinkChain?, save: (LinkChain) -> Unit) {
        fun dp(n: Int) = (activity.resources.displayMetrics.density * n).toInt()
        fun label(value: String) = TextView(activity).apply { text = value; textSize = 14f; setPadding(0, dp(9), 0, dp(5)) }
        fun column() = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val entries = existing?.entries.orEmpty().toMutableList()
        val name = EditText(activity).apply { hint = "链路名称"; setSingleLine(); setText(existing?.name ?: "双跳链路") }
        val policy = Spinner(activity).apply {
            adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, listOf("断线顺延", "最低延迟"))
            setSelection(if (existing?.strategy == "latency") 1 else 0)
        }
        val exit = Spinner(activity).apply {
            adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, listOf("请选择最终出口") + state.nodes.map { it.name })
            setSelection((state.nodes.indexOfFirst { it.id == existing?.exit } + 1).coerceAtLeast(0))
        }
        val selectedRows = column()
        val select = Button(activity)
        fun renderEntries() {
            select.text = "选择入口节点（已选 ${entries.size} 个）"
            selectedRows.removeAllViews()
            entries.forEachIndexed { index, id ->
                val row = LinearLayout(activity)
                row.addView(label("${index + 1}. ${state.nodes.find { it.id == id }?.name ?: "已失效，请移除"}"), LinearLayout.LayoutParams(0, -2, 1f))
                fun control(value: String, enabled: Boolean = true, action: () -> Unit) {
                    row.addView(Button(activity).apply {
                        text = value; textSize = 12f; minWidth = 0; minimumWidth = 0; isEnabled = enabled
                        setPadding(0, 0, 0, 0); setOnClickListener { action(); renderEntries() }
                    }, LinearLayout.LayoutParams(dp(if (value == "移除") 48 else 38), dp(48)))
                }
                control("↑", index > 0) { val idAt = entries.removeAt(index); entries.add(index - 1, idAt) }
                control("↓", index < entries.lastIndex) { val idAt = entries.removeAt(index); entries.add(index + 1, idAt) }
                control("移除") { entries.removeAt(index) }
                selectedRows.addView(row)
            }
            if (entries.isEmpty()) selectedRows.addView(label("尚未选择入口"))
        }
        select.setOnClickListener {
            val staged = LinkedHashSet(entries)
            val search = EditText(activity).apply { hint = "搜索入口名称或协议"; setSingleLine() }
            val count = label("已选 ${staged.size} 个")
            val list = ListView(activity).apply { choiceMode = ListView.CHOICE_MODE_MULTIPLE }
            var visible = emptyList<LinkNode>()
            fun refresh() {
                val query = search.text.toString().trim()
                val exitId = state.nodes.getOrNull(exit.selectedItemPosition - 1)?.id
                visible = state.nodes.filter { it.id != exitId && (query.isBlank() || (it.name + " " + it.outbound.optString("type")).contains(query, true)) }
                list.adapter = ArrayAdapter(activity, android.R.layout.simple_list_item_multiple_choice, visible.map { it.name })
                visible.forEachIndexed { index, node -> list.setItemChecked(index, node.id in staged) }
                count.text = "已选 ${staged.size} 个 · 当前 ${visible.size} 个（不含最终出口）"
            }
            list.setOnItemClickListener { _, _, position, _ ->
                val id = visible[position].id
                if (list.isItemChecked(position)) staged.add(id) else staged.remove(id)
                count.text = "已选 ${staged.size} 个 · 当前 ${visible.size} 个（不含最终出口）"
            }
            search.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { refresh() }
                override fun afterTextChanged(s: Editable?) {}
            })
            val tools = LinearLayout(activity)
            listOf("全选当前结果", "取消当前结果").forEachIndexed { index, title ->
                tools.addView(Button(activity).apply {
                    text = title; textSize = 12f
                    setOnClickListener { if (index == 0) visible.forEach { staged.add(it.id) } else visible.forEach { staged.remove(it.id) }; refresh() }
                }, LinearLayout.LayoutParams(0, dp(48), 1f))
            }
            val content = object : LinearLayout(activity) {
                override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                    val frame = Rect(); getWindowVisibleDisplayFrame(frame)
                    val available = ((frame.height().takeIf { it > 0 } ?: resources.displayMetrics.heightPixels) - dp(160)).coerceAtLeast(dp(180))
                    val requested = View.MeasureSpec.getSize(heightMeasureSpec).takeIf { it > 0 } ?: available
                    super.onMeasure(widthMeasureSpec, View.MeasureSpec.makeMeasureSpec(minOf(dp(430), available, requested), View.MeasureSpec.EXACTLY))
                }
            }.apply {
                orientation = LinearLayout.VERTICAL; setPadding(dp(16), 0, dp(16), 0)
                addView(search); addView(count); addView(tools); addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
            }
            refresh()
            val chooser = AlertDialog.Builder(activity).setTitle("选择多个第一跳入口").setView(content).setNegativeButton("取消", null)
                .setPositiveButton("确定") { _, _ -> entries.clear(); entries.addAll(staged); renderEntries() }.create()
            chooser.show(); chooser.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        val content = column().apply {
            setPadding(dp(16), dp(6), dp(16), dp(6))
            addView(name); addView(label("第一跳：入口节点（可多选、上下调整优先级）")); addView(select); addView(selectedRows)
            addView(label("入口切换规则")); addView(policy)
            addView(label("断线顺延：优先使用排在前面的可用入口，恢复后自动切回。\n最低延迟：定期检测，选择延迟最低的可用入口。\n最终出口保持固定。"))
            addView(label("第二跳：最终出口")); addView(exit)
        }
        val scroll = object : ScrollView(activity) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val frame = Rect(); getWindowVisibleDisplayFrame(frame)
                val available = ((frame.height().takeIf { it > 0 } ?: resources.displayMetrics.heightPixels) - dp(180)).coerceAtLeast(dp(100))
                val requested = View.MeasureSpec.getSize(heightMeasureSpec).takeIf { it > 0 } ?: available
                super.onMeasure(widthMeasureSpec, View.MeasureSpec.makeMeasureSpec(minOf(dp(470), available, requested), View.MeasureSpec.AT_MOST))
            }
        }.apply { addView(content) }
        val dialog = AlertDialog.Builder(activity).setTitle("多入口 → 固定出口").setView(scroll).setNegativeButton("取消", null).setPositiveButton("保存", null).create()
        dialog.setOnShowListener { dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val exitNode = state.nodes.getOrNull(exit.selectedItemPosition - 1)
            val error = when {
                entries.isEmpty() -> "请至少选择一个入口节点"
                exitNode == null -> "请选择最终出口"
                entries.any { id -> state.nodes.none { it.id == id } } -> "入口已失效，请移除后重新选择"
                exitNode.id in entries -> "最终出口不能同时作为入口，请调整选择"
                exitNode.outbound.optString("type") in setOf("hysteria2", "tuic") -> "出口请选择基于 TCP 的节点"
                else -> null
            }
            if (error != null || exitNode == null) { Toast.makeText(activity, error ?: "请选择最终出口", Toast.LENGTH_LONG).show(); return@setOnClickListener }
            val chain = LinkChain(existing?.id ?: UUID.randomUUID().toString(), name.text.toString().ifBlank { "双跳链路" }, entries.toList(), exitNode.id,
                if (policy.selectedItemPosition == 1) "latency" else "fallback")
            dialog.dismiss(); save(chain)
        } }
        renderEntries(); dialog.show()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }
}
