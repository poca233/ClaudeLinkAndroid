package io.nekohasekai.sfa.claudelink

import android.app.AlertDialog
import android.graphics.Rect
import android.os.Build
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.view.WindowManager
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import io.nekohasekai.libbox.Libbox
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ManualNodeDialog(private val activity: AppCompatActivity, existing: LinkNode? = null, private val save: suspend (LinkNode) -> Unit) {
    private val initial: Pair<String, MutableMap<String, String>>? = existing?.let { ManualNode.values(it) }
    private var protocol: String = initial?.first ?: "socks5"
    private val values: MutableMap<String, String> = initial?.second ?: mutableMapOf("port" to "1080", "tls_mode" to "none", "network" to "tcp")
    private val inputs = mutableMapOf<String, EditText>()
    private val fields = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    private var rendering = false
    private var saving = false
    private val dialog = AlertDialog.Builder(activity).setTitle(if (existing == null) "手动添加节点" else "编辑节点")
        .setNegativeButton("取消", null).setPositiveButton("保存", null).create()

    private fun dp(value: Int) = (activity.resources.displayMetrics.density * value).toInt()
    private fun label(text: String) { fields.addView(TextView(activity).apply { this.text = text; textSize = 13f; setPadding(0, dp(12), 0, dp(3)) }) }
    private fun edit(key: String, title: String, hint: String = "", secret: Boolean = false, number: Boolean = false) {
        label(title)
        val input = EditText(activity).apply {
            this.hint = hint; textSize = 14f; setSingleLine(true)
            inputType = when { number -> InputType.TYPE_CLASS_NUMBER; secret -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD; else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS }
            if (Build.VERSION.SDK_INT >= 26) importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            setText(values[key].orEmpty())
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { values[key] = s.toString() }
                override fun afterTextChanged(s: Editable?) {}
            })
        }
        inputs[key] = input; fields.addView(input, LinearLayout.LayoutParams(-1, -2))
        if (secret) fields.addView(CheckBox(activity).apply {
            text = "显示$title"; textSize = 12f
            setOnCheckedChangeListener { _, checked ->
                input.transformationMethod = if (checked) null else android.text.method.PasswordTransformationMethod.getInstance()
                input.setSelection(input.text.length)
            }
        })
    }
    private fun choice(key: String, title: String, options: Map<String, String>, default: String, redraw: Boolean = false) {
        val keys = options.keys.toList()
        val selected = values[key]?.takeIf { it in keys } ?: default
        values[key] = selected
        label(title)
        fields.addView(Spinner(activity).apply {
            adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, options.values.toList())
            setSelection(keys.indexOf(selected).coerceAtLeast(0))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onNothingSelected(parent: AdapterView<*>?) {}
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    if (!rendering && values[key] != keys[position]) {
                        values[key] = keys[position]
                        if (redraw) render()
                    }
                }
            }
        }, LinearLayout.LayoutParams(-1, dp(48)))
    }
    private fun toggle(key: String, title: String) {
        fields.addView(CheckBox(activity).apply {
            text = title; isChecked = values[key] == "true"; textSize = 13f
            setOnCheckedChangeListener { _, checked -> values[key] = checked.toString() }
        })
    }
    private fun render() {
        rendering = true
        fields.removeAllViews(); inputs.clear()
        edit("name", "节点名称", "可选，便于识别")
        edit("server", "服务器 *", "只填写域名或 IP")
        edit("port", "端口 *", "1–65535", number = true)
        if (protocol in setOf("socks5", "http", "https")) {
            edit("username", "用户名", "没有认证可留空")
            edit("password", "密码", "没有认证可留空", secret = true)
        }
        if (protocol in setOf("vless", "vmess", "tuic")) edit("uuid", "UUID *", "xxxxxxxx-xxxx-xxxx-xxxx-xxxxxxxxxxxx")
        if (protocol in setOf("trojan", "shadowsocks", "hysteria2", "tuic", "anytls")) edit("password", "密码 *", secret = true)
        if (protocol == "shadowsocks") choice("method", "加密方式", ManualNode.ciphers.associateWith { it }, ManualNode.ciphers.first())
        if (protocol == "vmess") {
            choice("security", "VMess 加密方式", listOf("auto", "aes-128-gcm", "chacha20-poly1305", "none", "zero").associateWith { it }, "auto")
            edit("alter_id", "Alter ID", "通常为 0", number = true)
        }
        if (protocol == "vless") edit("flow", "Flow", "可选，例如 xtls-rprx-vision")
        if (protocol in setOf("socks5", "vless", "vmess")) {
            val modes = linkedMapOf("none" to "关闭", "tls" to "TLS")
            if (protocol == "vless") modes["reality"] = "Reality"
            choice("tls_mode", "TLS 模式", modes, "none", redraw = true)
        }
        val tls = protocol in ManualNode.tlsRequired || values["tls_mode"] != "none" && protocol in setOf("socks5", "vless", "vmess")
        if (tls) {
            edit("sni", "TLS 服务器名称（SNI）", "可选，默认使用服务器地址")
            edit("alpn", "ALPN", "可选，例如 h2,http/1.1")
            if (protocol !in setOf("hysteria2", "tuic")) edit("fingerprint", "TLS 指纹", if (values["tls_mode"] == "reality") "默认 chrome" else "可选，例如 chrome")
            if (values["tls_mode"] == "reality" && protocol == "vless") {
                edit("public_key", "Reality 公钥 *", "服务端提供的 Public Key")
                edit("short_id", "Reality Short ID", "可选，偶数位十六进制字符")
            } else toggle("insecure", "跳过证书校验")
        }
        if (protocol in ManualNode.transportProtocols) {
            choice("network", "传输方式", ManualNode.transports, "tcp", redraw = true)
            when(values["network"]) {
                "grpc" -> edit("service_name", "gRPC Service Name", "按服务端配置填写")
                "ws", "httpupgrade", "http" -> {
                    edit("path", "传输路径", "默认 /")
                    edit("host", "传输 Host", "可选，按服务端配置填写")
                }
            }
        }
        if (protocol == "hysteria2") {
            choice("obfs", "混淆", linkedMapOf("none" to "关闭", "salamander" to "Salamander"), "none", redraw = true)
            if (values["obfs"] == "salamander") edit("obfs_password", "混淆密码 *", secret = true)
        }
        if (protocol == "tuic") {
            choice("congestion_control", "拥塞控制", linkedMapOf("cubic" to "Cubic", "bbr" to "BBR", "new_reno" to "New Reno"), "cubic")
            choice("udp_relay_mode", "UDP 转发模式", linkedMapOf("native" to "Native", "quic" to "QUIC"), "native")
        }
        rendering = false
    }

    fun show() {
        val content = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(22), dp(6), dp(22), dp(12)) }
        content.addView(TextView(activity).apply { text = "协议"; textSize = 13f })
        val keys = ManualNode.protocols.keys.toList()
        content.addView(Spinner(activity).apply {
            adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, ManualNode.protocols.values.toList())
            setSelection(keys.indexOf(protocol).coerceAtLeast(0))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onNothingSelected(parent: AdapterView<*>?) {}
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    val next = keys[position]
                    if (next != protocol && !saving) {
                        if (values["port"] == ManualNode.defaultPort(protocol)) values["port"] = ManualNode.defaultPort(next)
                        protocol = next; render()
                    }
                }
            }
        }, LinearLayout.LayoutParams(-1, dp(48)))
        content.addView(fields)
        render()
        // Cap custom content so AlertDialog always has room for its fixed action row,
        // including after IME resize and validation returning focus to an input.
        val scroll = object : ScrollView(activity) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val visible = Rect()
                getWindowVisibleDisplayFrame(visible)
                val available = (visible.height().takeIf { it > 0 } ?: resources.displayMetrics.heightPixels) - dp(180)
                val maxHeight = minOf(dp(420), available.coerceAtLeast(dp(100)))
                val requested = View.MeasureSpec.getSize(heightMeasureSpec)
                val height = if (requested > 0) minOf(maxHeight, requested) else maxHeight
                super.onMeasure(widthMeasureSpec, View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.AT_MOST))
            }
        }.apply { addView(content) }
        dialog.setView(scroll)
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (saving) return@setOnClickListener
                val node = try { ManualNode.build(protocol, values.toMap()) } catch (e: ManualNodeError) {
                    inputs[e.field]?.let { it.error = e.message; it.requestFocus() }
                    if (inputs[e.field] == null) Toast.makeText(activity, e.message, Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                saving = true
                dialog.setCancelable(false)
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = false
                dialog.getButton(AlertDialog.BUTTON_NEGATIVE).isEnabled = false
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).text = "校验中…"
                activity.lifecycleScope.launch {
                    try {
                        withContext(Dispatchers.IO) {
                            val temporary = LinkState().apply { nodes.add(node); selected = node.id }
                            Libbox.checkConfig(LinkConfig.build(temporary, proxyOnly = true).toString())
                        }
                        save(node)
                        dialog.dismiss()
                    } catch (e: CancellationException) { dialog.dismiss(); throw e }
                    catch (e: ManualNodeError) { Toast.makeText(activity, e.message, Toast.LENGTH_LONG).show() }
                    catch (_: Exception) { Toast.makeText(activity, "保存失败，请检查协议参数及证书设置", Toast.LENGTH_LONG).show() }
                    finally {
                        saving = false
                        dialog.setCancelable(true)
                        dialog.getButton(AlertDialog.BUTTON_POSITIVE).apply { isEnabled = true; text = "保存" }
                        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).isEnabled = true
                    }
                }
            }
        }
        dialog.show()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }
}
