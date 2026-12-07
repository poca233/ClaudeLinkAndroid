package io.nekohasekai.sfa.claudelink

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.provider.Settings as AndroidSettings
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.sfa.BuildConfig
import io.nekohasekai.sfa.bg.BoxService
import io.nekohasekai.sfa.bg.ServiceConnection
import io.nekohasekai.sfa.constant.Alert
import io.nekohasekai.sfa.constant.ServiceMode
import io.nekohasekai.sfa.constant.Status
import io.nekohasekai.sfa.database.Profile
import io.nekohasekai.sfa.database.ProfileManager
import io.nekohasekai.sfa.database.Settings
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONObject
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.UUID

/** A deliberately small native workbench. The upstream service owns VPN lifecycle. */
class ClaudeLinkActivity : AppCompatActivity(), ServiceConnection.Callback {
    private val ink = Color.rgb(42, 43, 46)
    private val muted = Color.rgb(112, 112, 112)
    private val accent = Color.rgb(190, 101, 66)
    private val paper = Color.rgb(247, 246, 242)
    private lateinit var store: LinkStore
    private var state = LinkState()
    private lateinit var connection: ServiceConnection
    private lateinit var body: LinearLayout
    private lateinit var nav: LinearLayout
    private var tab = 0
    private var ready = false
    private var busy = ""
    private var progressText = ""
    private var status = Status.Stopped
    private var work: Job? = null
    private var filter = ""
    private var result = emptyList<LinkCheck>()
    private var checkedAt: Date? = null
    private val latency = mutableMapOf<String, Long>()
    private var sortLatency = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = LinkStore(this)
        connection = ServiceConnection(this, this)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(paper) }
        root.setPadding(0, dp(10), 0, 0)
        val heading = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(20), dp(12), dp(20), dp(12)) }
        heading.addView(text("Claude Link", 25, true), LinearLayout.LayoutParams(0, -2, 1f))
        heading.addView(text("ANDROID · ${BuildConfig.VERSION_NAME}", 11).apply { setTextColor(accent) })
        root.addView(heading)
        val scroll = ScrollView(this).apply { isFillViewport = true }
        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(4), dp(18), dp(24)) }
        scroll.addView(body)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        nav = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(8), dp(6), dp(8), dp(10)); setBackgroundColor(Color.WHITE) }
        root.addView(nav)
        setContentView(root)
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            view.setPadding(bars.left, bars.top + dp(6), bars.right, bars.bottom)
            insets
        }
        body.addView(text("正在读取本机配置…", 16))
        lifecycleScope.launch {
            try {
                state = withContext(Dispatchers.IO) { store.load() }
                Settings.dataStore.initialize()
                ready = true
                connection.connect()
                render()
            } catch (e: Exception) {
                body.removeAllViews()
                body.addView(text("配置读取失败", 22, true))
                body.addView(text("为保护原有数据，已停止写入。请保留应用数据，并反馈错误类型：${e.javaClass.simpleName}", 15))
            }
        }
    }

    override fun onDestroy() {
        if (ready) connection.disconnect()
        super.onDestroy()
    }

    override fun onServiceStatusChanged(status: Status) { runOnUiThread { this.status = status; if (ready) render() } }
    override fun onServiceAlert(type: Alert, message: String?) {
        runOnUiThread {
            if (ready && busy != "测速中") alert("连接提示", "${type.name}\n${sanitize(message.orEmpty())}")
        }
    }

    private fun dp(value: Int) = (resources.displayMetrics.density * value).toInt()
    private fun text(value: String, size: Int = 14, bold: Boolean = false) = TextView(this).apply {
        text = value; textSize = size.toFloat(); setTextColor(ink); setLineSpacing(dp(3).toFloat(), 1f)
        if (bold) setTypeface(null, Typeface.BOLD)
    }
    private fun shape(color: Int, radius: Int = 14) = GradientDrawable().apply { setColor(color); cornerRadius = dp(radius).toFloat() }
    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(16), dp(16), dp(16)); background = shape(Color.WHITE)
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) }
        body.addView(this)
    }
    private fun LinearLayout.line(value: String, size: Int = 14, bold: Boolean = false): TextView = text(value, size, bold).also {
        it.setPadding(0, 0, 0, dp(8)); addView(it)
    }
    private fun LinearLayout.action(label: String, primary: Boolean = false, enabled: Boolean = true, run: () -> Unit): Button = Button(this@ClaudeLinkActivity).apply {
        text = label; isAllCaps = false; textSize = 14f; isEnabled = enabled
        setTextColor(if (primary) Color.WHITE else accent)
        background = shape(if (primary) accent else Color.rgb(248, 239, 234), 10)
        minHeight = dp(46)
        layoutParams = LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(7); bottomMargin = dp(2) }
        setOnClickListener { run() }
        this@action.addView(this)
    }
    private fun field(hint: String, initial: String = "", multi: Boolean = false) = EditText(this).apply {
        this.hint = hint; setText(initial); textSize = 14f; setTextColor(ink); setHintTextColor(muted)
        setSingleLine(!multi); if (multi) { minLines = 3; maxLines = 8; gravity = Gravity.TOP }
        setPadding(dp(10), dp(8), dp(10), dp(8))
        if (Build.VERSION.SDK_INT >= 26) importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or if (multi) android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0
    }
    private fun dialogForm(vararg fields: View): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), dp(8)); fields.forEach { addView(it) }
    }
    private fun alert(title: String, message: String) { if (!isFinishing && !isDestroyed) AlertDialog.Builder(this).setTitle(title).setMessage(message).setPositiveButton("知道了", null).show() }
    private fun toast(value: String) = Toast.makeText(this, value, Toast.LENGTH_SHORT).show()
    private fun sanitize(value: String) = value.replace(Regex("[a-zA-Z][a-zA-Z0-9+.-]*://[^\\s]+"), "[地址已隐藏]").take(500)
    private fun idle(): Boolean {
        if (!ready) return false
        if (busy.isNotEmpty() || status != Status.Stopped) { toast("请先停止任务并断开连接"); return false }
        return true
    }
    private suspend fun save() = withContext(Dispatchers.IO) { store.save(state) }
    private fun task(label: String, block: suspend () -> Unit) {
        if (busy.isNotEmpty()) { toast("请等待当前任务完成"); return }
        busy = label; progressText = ""; render()
        work = lifecycleScope.launch {
            try { block() } catch (_: CancellationException) { toast("任务已取消") }
            catch (e: Exception) {
                runCatching { state = withContext(Dispatchers.IO) { store.load() } }
                alert("操作未完成", if (e is IllegalArgumentException || e is IllegalStateException) sanitize(e.message.orEmpty()) else LinkNetwork.failure(e))
            }
            finally { busy = ""; progressText = ""; work = null; if (!isDestroyed) render() }
        }
    }

    private fun render() {
        body.removeAllViews(); nav.removeAllViews()
        listOf("连接", "节点", "订阅", "检测").forEachIndexed { index, name ->
            nav.addView(TextView(this).apply {
                text = name; gravity = Gravity.CENTER; textSize = 15f; setPadding(0, dp(13), 0, dp(13))
                setTextColor(if (index == tab) accent else muted); if (index == tab) setTypeface(null, Typeface.BOLD)
                setOnClickListener { tab = index; render() }
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        if (busy.isNotEmpty()) card().apply { line(busy, 16, true); if (progressText.isNotBlank()) line(progressText); action("取消任务") { work?.cancel() } }
        when (tab) { 0 -> dashboard(); 1 -> nodes(); 2 -> subscriptions(); else -> diagnostics() }
    }

    private fun dashboard() {
        card().apply {
            val label = when(status) { Status.Started -> "已连接"; Status.Starting -> "正在连接…"; Status.Stopping -> "正在断开…"; else -> "未连接" }
            line(if (busy == "测速中") "正在测试线路" else label, 27, true).setTextColor(if (status == Status.Started) Color.rgb(46, 121, 85) else ink)
            line(state.selectedName(), 17, true)
            line(if (status == Status.Started) "网络服务在后台运行，可以打开 Claude App。" else "选择节点，连接后再检测网络环境。")
            action(if (status == Status.Started) "断开连接" else "连接", true, busy.isEmpty() && status in setOf(Status.Stopped, Status.Started)) {
                if (status == Status.Started) BoxService.stop() else prepareVPN()
            }
            action("选择节点或双跳链路", enabled = busy.isEmpty()) { tab = 1; render() }
        }
        card().apply {
            line("环境偏好", 18, true)
            line("IPv6：${if (state.ipv6) "允许通过隧道" else "在隧道内限制"}\n局域网：${if (state.lanBypass) "直连" else "通过代理"}\n系统时区：${java.util.TimeZone.getDefault().id}")
            action("修改网络偏好") { preferences() }
            action("打开系统日期与时区设置") { runCatching { startActivity(Intent(AndroidSettings.ACTION_DATE_SETTINGS)) }.onFailure { toast("请手动进入系统设置") } }
        }
        card().apply {
            line("本机管理", 18, true)
            line("${state.nodes.size} 个节点 · ${state.subscriptions.size} 个订阅 · ${state.chains.size} 条双跳链路")
            line("节点与订阅地址使用 Android Keystore 加密保存。检测结果只说明网络响应，不代表账户授权或可用额度。", 12).setTextColor(muted)
            action("清理闲置缓存") {
                if (idle()) task("清理中") {
                    val bytes = withContext(Dispatchers.IO) {
                        var count = 0L
                        cacheDir.listFiles()?.filter { it.isFile && it.lastModified() < System.currentTimeMillis() - 3_600_000 }?.forEach { val size = it.length(); if (it.delete()) count += size }
                        count
                    }
                    toast("闲置缓存已清理（${bytes / 1024} KB）")
                }
            }
            action("开源组件与版本") { alert("关于 Claude Link Android", "测试版 ${BuildConfig.VERSION_NAME}\nsing-box / SFA 1.14.8\n\n基于 SagerNet/sing-box-for-android 修改，参考 slobys/ClaudeLink。保留各自许可证。\n\n本应用独立维护，不是 Anthropic 或 SagerNet 官方应用。") }
        }
    }

    private fun nodes() {
        card().apply {
            line("节点与链路", 23, true)
            action("手动添加节点", true) { if (idle()) manualNodeDialog() }
            action("粘贴 / 导入节点") { if (idle()) importDialog() }
            action("从文件导入") { if (idle()) startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE), 21) }
            action("创建双跳链路") { if (idle()) chainDialog() }
            action("一键测速（全部节点）", enabled = busy.isEmpty()) { if (idle()) testNodes() }
            line("测试全部 ${state.nodes.size} 个节点及 ${state.chains.size} 条双跳链路，不受搜索筛选影响。结果为 HTTPS 连接延迟。", 12).setTextColor(muted)
            action(if (sortLatency) "排序：按延迟（点击恢复）" else "排序：原始顺序") { sortLatency = !sortLatency; render() }
            val search = field("搜索名称、协议或分组", filter)
            addView(search)
            val list = LinearLayout(this@ClaudeLinkActivity).apply { orientation = LinearLayout.VERTICAL }
            addView(list)
            fun populate() {
                list.removeAllViews()
                var entries = state.nodes.filter { matches(it) }
                if (sortLatency) entries = entries.sortedBy { latency[it.id]?.takeIf { n -> n >= 0 } ?: Long.MAX_VALUE }
                entries.forEach { node ->
                    val source = state.subscriptions.find { it.optString("id") == node.subscription }?.optString("name") ?: if (node.manual) "手动添加" else "手动导入"
                    val ms = latency[node.id]?.let { if (it < 0) " · 测试失败" else " · $it ms" } ?: ""
                    list.action("${if (state.selected == node.id) "✓ " else ""}${node.name}\n${node.outbound.optString("type").uppercase()} · $source$ms") {
                        if (idle()) { state.selected = node.id; task("保存中") { save() } }
                    }.apply { layoutParams.height = dp(66); setOnLongClickListener { if (idle()) nodeMenu(node); true } }
                }
                state.chains.filter { it.name.contains(filter, true) || filter.isBlank() }.forEach { chain ->
                    val valid = chain.entries.isNotEmpty() && chain.entries.all { id -> state.nodes.any { it.id == id } } && state.nodes.any { it.id == chain.exit }
                    val ms = latency[chain.id]?.let { if (it < 0) " · 测试失败" else " · $it ms" } ?: ""
                    list.action("${if (state.selected == chain.id) "✓ " else ""}${chain.name}\n${chain.entries.size} 个入口 · ${chain.strategyName}${if (valid) "" else " · 已失效，请编辑"}$ms") {
                        if (idle()) { if (valid) { state.selected = chain.id; task("保存中") { save() } } else chainDialog(chain) }
                    }.apply { layoutParams.height = dp(66); setOnLongClickListener { if (idle()) chainMenu(chain); true } }
                }
                if (list.childCount == 0) list.addView(text("没有匹配的节点。可添加订阅或导入分享链接。", 14))
            }
            search.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { filter = s.toString(); populate() }
                override fun afterTextChanged(s: Editable?) {}
            })
            populate()
            line("点击选中，长按编辑或删除。链路顺序：手机 → 入口 → 出口 → 目标服务。", 12).setTextColor(muted)
        }
    }
    private fun matches(node: LinkNode): Boolean {
        val group = state.subscriptions.find { it.optString("id") == node.subscription }?.optString("name").orEmpty()
        return filter.isBlank() || (node.name + " " + node.outbound.optString("type") + " " + group).contains(filter, true)
    }
    private fun importDialog() {
        val input = field("粘贴分享链接、Base64 订阅、Clash YAML 或 sing-box JSON", multi = true)
        val dialog = AlertDialog.Builder(this).setTitle("导入节点").setView(dialogForm(input)).setNeutralButton("读取剪贴板", null).setNegativeButton("取消", null).setPositiveButton("导入", null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                val clip = (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).primaryClip
                input.setText(clip?.getItemAt(0)?.coerceToText(this) ?: "")
            }
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { val value = input.text.toString(); if (value.isNotBlank()) { dialog.dismiss(); importText(value) } else input.error = "请输入配置" }
        }
        dialog.show()
    }
    private fun importText(value: String) {
        task("解析节点中") {
            val imported = withContext(Dispatchers.IO) { LinkImporter.parse(value) }
            val existing = state.nodes.map { it.id }.toSet()
            state.nodes.addAll(imported.nodes.filter { it.id !in existing })
            if (state.selected.isBlank()) state.selected = state.nodes.first().id
            save()
            alert("导入完成", "新增 ${imported.nodes.count { it.id !in existing }} 个节点。" + if (imported.rejected.isEmpty()) "" else "\n未导入 ${imported.rejected.size} 项：\n${imported.rejected.take(8).joinToString("\n")}")
        }
    }
    private fun nodeMenu(node: LinkNode) {
        AlertDialog.Builder(this).setTitle(node.name).setItems(arrayOf(if (node.manual) "编辑节点" else "编辑名称与配置", "删除节点")) { _, choice ->
            if (choice == 0) {
                if (node.manual) { manualNodeDialog(node); return@setItems }
                val name = field("名称", node.name)
                val config = field("sing-box outbound JSON", node.outbound.toString(2), true)
                val dialog = AlertDialog.Builder(this).setTitle("编辑节点").setView(dialogForm(name, config)).setNegativeButton("取消", null).setPositiveButton("保存", null).create()
                dialog.setOnShowListener { dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    try {
                        val parsed = LinkImporter.parse(config.text.toString()).nodes.single()
                        val index = state.nodes.indexOf(node)
                        state.nodes[index] = LinkNode(node.id, name.text.toString().ifBlank { node.name }, parsed.outbound, node.subscription)
                        latency.remove(node.id); result = emptyList(); dialog.dismiss(); task("保存中") { save() }
                    } catch (_: Exception) { config.error = "配置无效，请检查协议和字段" }
                } }; dialog.show()
            } else if (state.referenced(node.id)) alert("无法删除", "此节点仍被双跳链路引用，请先编辑或删除链路。")
            else confirm("删除节点？", node.name) { state.nodes.remove(node); if (state.selected == node.id) state.selected = ""; task("保存中") { save() } }
        }.show()
    }
    private fun manualNodeDialog(existing: LinkNode? = null) {
        ManualNodeDialog(this, existing) { candidate ->
            if (status != Status.Stopped || busy.isNotEmpty()) throw ManualNodeError("connection", "请先停止任务并断开连接")
            if (state.nodes.any { it.id != existing?.id && it.subscription.isEmpty() && LinkNode.create(it.name, it.outbound).id == candidate.id }) throw ManualNodeError("duplicate", "该节点已存在，请长按已有节点编辑")
            val backup = state.serialize().toString()
            try {
                val saved = if (existing == null) candidate else candidate.copy(id = existing.id)
                if (existing == null) state.nodes.add(saved) else state.nodes[state.nodes.indexOf(existing)] = saved
                state.selected = saved.id
                save()
                latency.remove(saved.id); result = emptyList(); checkedAt = null; filter = ""
                render()
            } catch (e: Exception) { state = LinkState(JSONObject(backup)); throw e }
        }.show()
    }
    private fun confirm(title: String, detail: String, run: () -> Unit) { AlertDialog.Builder(this).setTitle(title).setMessage(detail).setNegativeButton("取消", null).setPositiveButton("确定") { _, _ -> run() }.show() }
    private fun chainMenu(chain: LinkChain) {
        AlertDialog.Builder(this).setTitle(chain.name).setItems(arrayOf("编辑链路", "删除链路")) { _, choice ->
            if (choice == 0) chainDialog(chain) else confirm("删除链路？", chain.name) { state.chains.remove(chain); if (state.selected == chain.id) state.selected = ""; task("保存中") { save() } }
        }.show()
    }
    private fun chainDialog(existing: LinkChain? = null) {
        if (state.nodes.size < 2) { alert("需要两个节点", "先导入入口节点和最终出口节点，再创建链路。"); return }
        LinkChainDialog.show(this, state, existing) { chain -> task("保存链路中") {
            val next = LinkState(JSONObject(state.serialize().toString()))
            if (existing == null) next.chains.add(chain) else next.chains[next.chains.indexOfFirst { it.id == existing.id }] = chain
            next.selected = chain.id
            LinkDeadline.run(5000) { Libbox.checkConfig(LinkConfig.build(next).toString()) }
            state = next; result = emptyList(); latency.remove(chain.id); save()
        } }
    }

    private fun subscriptions() {
        card().apply {
            line("订阅管理", 23, true)
            action("添加订阅", true) { if (idle()) subscriptionDialog() }
            line("支持分享链接订阅、Clash YAML 和 sing-box JSON。更新失败会保留旧节点。", 13)
        }
        state.subscriptions.forEach { sub -> card().apply {
            line(sub.optString("name"), 18, true)
            line("${state.nodes.count { it.subscription == sub.optString("id") }} 个节点 · ${sub.optLong("updated").let { if (it == 0L) "尚未更新" else DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(it)) }}")
            val t = sub.optJSONObject("traffic")
            if (t != null && t.has("total")) {
                val used = t.optLong("upload") + t.optLong("download")
                val total = t.optLong("total")
                fun gb(v: Long) = "%.2f GB".format(v / 1073741824.0)
                line("已用 ${gb(used)} / 总量 ${gb(total)}\n剩余 ${gb((total - used).coerceAtLeast(0))}")
                if (total > 0) addView(ProgressBar(this@ClaudeLinkActivity, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100; progress = (used.toDouble() / total * 100).toInt().coerceIn(0, 100) })
            } else line("流量：服务商未提供")
            line(t?.optLong("expire")?.takeIf { it > 0 }?.let { "到期：${DateFormat.getDateInstance().format(Date(it * 1000))}" } ?: "到期：未知")
            action("更新订阅") { if (idle()) updateSubscription(sub) }
            action("编辑") { if (idle()) subscriptionDialog(sub) }
            action("删除") {
                if (idle()) {
                    val ids = state.nodes.filter { it.subscription == sub.optString("id") }.map { it.id }.toSet()
                    if (state.chains.any { chain -> chain.entries.any { it in ids } || chain.exit in ids }) alert("无法删除", "订阅内节点被双跳链路引用，请先处理链路。")
                    else confirm("删除订阅和其节点？", sub.optString("name")) {
                        state.nodes.removeAll { it.id in ids }; state.subscriptions.remove(sub)
                        if (state.selected in ids) state.selected = ""
                        task("保存中") { save() }
                    }
                }
            }
        } }
    }
    private fun subscriptionDialog(existing: JSONObject? = null) {
        val name = field("订阅名称", existing?.optString("name").orEmpty())
        val url = field("订阅地址（不会上传到转换服务）", existing?.optString("url").orEmpty())
        val dialog = AlertDialog.Builder(this).setTitle(if (existing == null) "添加订阅" else "编辑订阅").setView(dialogForm(name, url)).setNegativeButton("取消", null).setPositiveButton("保存", null).create()
        dialog.setOnShowListener { dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val address = url.text.toString().trim()
            if (!runCatching { java.net.URI(address).let { it.scheme in setOf("https", "http") && !it.host.isNullOrBlank() && it.rawUserInfo == null } }.getOrDefault(false)) { url.error = "请输入有效 HTTP/HTTPS 地址"; return@setOnClickListener }
            val sub = existing ?: JSONObject().put("id", UUID.randomUUID().toString())
            sub.put("name", name.text.toString().ifBlank { "订阅 ${state.subscriptions.size + 1}" }).put("url", address)
            if (existing == null) state.subscriptions.add(sub)
            dialog.dismiss(); task("保存中") { save(); toast("已保存，请点击更新订阅") }
        } }; dialog.show()
    }
    private fun updateSubscription(sub: JSONObject) {
        task("更新订阅中") {
            val response = LinkNetwork.subscription(sub.getString("url"), false)
            val parsed = withContext(Dispatchers.IO) { LinkImporter.parse(response.body, sub.getString("id")) }
            // Do not replace a known-good set with a partial interpretation of a provider update.
            require(parsed.rejected.isEmpty()) { "发现 ${parsed.rejected.size} 个不支持或无效条目，已保留旧节点。可单独导入支持的配置。\n${parsed.rejected.take(4).joinToString("\n")}" }
            val oldIds = state.nodes.filter { it.subscription == sub.getString("id") }.map { it.id }.toSet()
            state.nodes.removeAll { it.id in oldIds }; state.nodes.addAll(parsed.nodes)
            if (state.selected.isBlank()) state.selected = parsed.nodes.first().id
            sub.put("updated", System.currentTimeMillis())
            sub.put("traffic", LinkNetwork.traffic(response.headers.entries.find { it.key.equals("subscription-userinfo", true) }?.value?.firstOrNull()))
            save(); result = emptyList(); toast("已更新 ${parsed.nodes.size} 个节点")
        }
    }

    private fun diagnostics() {
        card().apply {
            line("环境与连通性", 23, true)
            line("先看系统 VPN 网页访问和 DNS 泄露检测，再看代理出口与 Claude 服务。401 只说明 HTTPS 可达；403 需用浏览器核对。", 13)
            line("DNS 使用 BrowserLeaks 服务，查询 50 个随机域名，展示解析器 IP、服务商和地区；服务会看到本次测试的出口和 DNS 信息。浏览器自带安全 DNS 请到原网页核对。", 12)
            action("开始检测", true, status == Status.Started && busy.isEmpty()) {
                task("检测中") {
                    checkedAt = Date()
                    try {
                        result = LinkNetwork.checks(state.ipv6) { checks, done, total ->
                            result = checks; progressText = "已完成 $done / $total 个网络探测 · 本轮最多 ${LinkDiagnostics.TOTAL_TIMEOUT_MS / 1000} 秒"; render()
                        }
                    } catch (e: CancellationException) {
                        result = result.map { if (it.pending) it.copy(detail = "已取消，未验证", pending = false, label = "未验证") else it }
                        throw e
                    }
                }
            }
            if (status != Status.Started) line("请先连接节点。", 13).setTextColor(accent)
            checkedAt?.let { line("检测时间：${DateFormat.getTimeInstance().format(it)}", 12) }
        }
        result.forEach { check -> card().apply {
            val unverified = !check.pending && check.label == "未验证"
            if (unverified) background = shape(Color.rgb(255, 240, 240))
            line("${check.title} · ${check.displayLabel}", 17, true).setTextColor(when {
                check.pending || check.label == "参考" -> Color.rgb(58, 103, 160)
                unverified -> Color.rgb(211, 47, 47)
                check.kind > 0 -> Color.rgb(46, 121, 85)
                check.kind < 0 -> Color.rgb(176, 66, 58)
                else -> accent
            })
            line(check.detail)
            if (check.title == LinkDnsLeak.TITLE) action("用浏览器核对 DNS 泄露", enabled = status == Status.Started && busy.isEmpty()) {
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(LinkDnsLeak.PAGE))) }
                    .onFailure { toast("未找到浏览器，请手动打开 ${LinkDnsLeak.PAGE}") }
            }
            if (check.title == "Claude 登录页") action("用浏览器核对登录页", enabled = status == Status.Started && busy.isEmpty()) {
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://claude.ai/login"))) }
                    .onFailure { toast("未找到浏览器，请手动打开 Claude App 核对") }
            }
        } }
        if (result.isNotEmpty()) card().apply {
            action("复制诊断摘要") {
                val summary = "Claude Link Android ${BuildConfig.VERSION_NAME}\n${checkedAt ?: ""}\n" + result.joinToString("\n\n") { "${it.title} · ${it.displayLabel}\n${it.detail}" }
                (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("诊断摘要", summary))
                toast("已复制（包含出口和 DNS IP，请按需分享）")
            }
        }
    }

    private fun preferences() {
        if (!idle()) return
        val ipv6 = Switch(this).apply { text = "允许 IPv6 通过隧道"; isChecked = state.ipv6 }
        val lan = Switch(this).apply { text = "局域网直连"; isChecked = state.lanBypass }
        AlertDialog.Builder(this).setTitle("网络偏好").setView(dialogForm(ipv6, lan, text("关闭 IPv6 后，在隧道内限制 IPv6；不会修改手机物理网卡。", 13)))
            .setNegativeButton("取消", null).setPositiveButton("保存") { _, _ -> state.ipv6 = ipv6.isChecked; state.lanBypass = lan.isChecked; result = emptyList(); task("保存中") { save() } }.show()
    }
    private fun prepareVPN() {
        if (!idle()) return
        if (state.selected.isBlank()) { tab = 1; render(); toast("请先选择节点"); return }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 30)
            return
        }
        val permission = VpnService.prepare(this)
        if (permission != null) startActivityForResult(permission, 20) else connectVPN()
    }
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 30) { if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) prepareVPN() else alert("需要通知权限", "请允许通知，以便在后台连接时查看状态和断开网络。") }
    }
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != Activity.RESULT_OK) return
        if (requestCode == 20) connectVPN()
        if (requestCode == 21 && data?.data != null && idle()) task("读取文件中") {
            val value = withContext(Dispatchers.IO) {
                contentResolver.openInputStream(data.data!!)?.use { input ->
                    val bytes = java.io.ByteArrayOutputStream().also { output ->
                        val buffer = ByteArray(8192)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            require(output.size() + count <= 4 * 1024 * 1024) { "文件超过 4 MB" }
                            output.write(buffer, 0, count)
                        }
                    }.toByteArray()
                    require(bytes.size <= 4 * 1024 * 1024) { "文件超过 4 MB" }
                    String(bytes, Charsets.UTF_8)
                } ?: error("无法读取文件")
            }
            val parsed = withContext(Dispatchers.IO) { LinkImporter.parse(value) }
            val ids = state.nodes.map { it.id }.toSet(); state.nodes.addAll(parsed.nodes.filter { it.id !in ids })
            if (state.selected.isBlank()) state.selected = state.nodes.first().id
            save(); alert("文件导入完成", "新增 ${parsed.nodes.count { it.id !in ids }} 项，未导入 ${parsed.rejected.size} 项。\n${parsed.rejected.take(5).joinToString("\n")}")
        }
    }
    private suspend fun writeProfile(id: String, test: Boolean): Profile = withContext(Dispatchers.IO) {
        val config = LinkConfig.build(state, id, test).toString()
        Libbox.checkConfig(config)
        val profile = ProfileManager.get(state.profileId) ?: Profile(name = "Claude Link", userOrder = ProfileManager.nextOrder()).also {
            it.typed.path = File(filesDir, "claudelink-active.json").absolutePath
            ProfileManager.create(it)
            state.profileId = it.id
        }
        val target = File(profile.typed.path)
        android.util.AtomicFile(target).let { atomic ->
            val stream = atomic.startWrite()
            try { stream.write(config.toByteArray()); atomic.finishWrite(stream) } catch (e: Exception) { atomic.failWrite(stream); throw e }
        }
        profile.name = if (test) "Claude Link · 测速" else "Claude Link · ${state.selectedName()}"
        ProfileManager.update(profile)
        Settings.selectedProfile = profile.id
        Settings.serviceMode = if (test) ServiceMode.NORMAL else ServiceMode.VPN
        Settings.startedByUser = !test
        Settings.dataStore.flush()
        profile
    }
    private fun connectVPN() {
        if (!idle()) return
        task("准备连接中") {
            writeProfile(state.selected, false); save(); result = emptyList(); checkedAt = null
            BoxService.start()
        }
    }
    private suspend fun waitFor(target: Status) {
        withTimeout(20_000) { while (status != target) { delay(100) } }
    }
    private fun testNodes() {
        val snapshot = LinkState(JSONObject(state.serialize().toString()))
        val candidates = LinkSpeedPlan.ids(snapshot)
        if (candidates.isEmpty()) { toast("没有可测试节点"); return }
        filter = ""; sortLatency = true
        task("测速中") {
            val oldProfile = Settings.selectedProfile
            val oldMode = Settings.serviceMode
            val oldStartedByUser = Settings.startedByUser
            var temporaryProfile: Profile? = null
            val temporaryFile = File(filesDir, "claudelink-speed.json")
            var started = false
            var completed = 0
            fun publish() { progressText = "已完成 $completed / ${candidates.size} · 最多 6 个并行，每条最多 8 秒"; render() }
            candidates.forEach { latency.remove(it) }
            publish()
            try {
                val targets = mutableListOf<LinkSpeedTarget>()
                for ((index, id) in candidates.withIndex()) {
                    currentCoroutineContext().ensureActive()
                    try {
                        val target = LinkSpeedPlan.target(snapshot, id, index)
                        LinkDeadline.run(3000) { Libbox.checkConfig(LinkSpeedPlan.config(listOf(target), 19999, "validation").toString()) }
                        targets.add(target)
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { latency[id] = -1; completed++; publish() }
                }
                if (targets.isEmpty()) return@task
                val port = withContext(Dispatchers.IO) { java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { it.localPort } }
                val secret = UUID.randomUUID().toString()
                val config = LinkSpeedPlan.config(targets, port, secret).toString()
                LinkDeadline.run(5000) { Libbox.checkConfig(config) }
                withContext(Dispatchers.IO) {
                    temporaryFile.writeText(config)
                    temporaryProfile = Profile(name = "Claude Link · 全节点测速", userOrder = ProfileManager.nextOrder()).also {
                        it.typed.path = temporaryFile.absolutePath; ProfileManager.create(it)
                    }
                    Settings.selectedProfile = temporaryProfile!!.id; Settings.serviceMode = ServiceMode.NORMAL; Settings.startedByUser = false
                    Settings.dataStore.flush()
                }
                started = true; BoxService.start(); waitFor(Status.Started)
                val permits = Semaphore(6)
                coroutineScope {
                    targets.map { target -> launch {
                        permits.withPermit {
                            val ms = try {
                                val response = LinkNetwork.request("http://127.0.0.1:$port/proxies/${target.tag}/delay?timeout=5000&url=https%3A%2F%2Fwww.gstatic.com%2Fgenerate_204",
                                    false, systemRoute = true, timeoutMs = 8000, limit = 4096, headers = mapOf("Authorization" to "Bearer $secret"))
                                if (response.code == 200) JSONObject(response.body).getLong("delay").takeIf { it > 0 } ?: -1L else -1L
                            } catch (e: CancellationException) { throw e } catch (_: Exception) { -1L }
                            latency[target.id] = ms; completed++; publish()
                        }
                    } }.joinAll()
                }
            } finally {
                withContext(NonCancellable) {
                    if (started) { BoxService.stop(); withTimeoutOrNull(5000) { while (status != Status.Stopped) delay(100) } }
                    withContext(Dispatchers.IO) {
                        Settings.selectedProfile = oldProfile; Settings.serviceMode = oldMode; Settings.startedByUser = oldStartedByUser
                        Settings.dataStore.flush()
                        temporaryProfile?.let { ProfileManager.delete(it) }; temporaryFile.delete()
                    }
                }
            }
            toast("测速完成：$completed / ${candidates.size}")
        }
    }
}
