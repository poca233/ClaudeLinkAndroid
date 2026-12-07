# Claude Link Android

手机本地的网络与环境助手。打开 Claude App、登录和使用均由用户自行操作。本工程不启动 Claude Code，不安装 Termux。

## 当前范围

- 节点：手动表单添加和编辑，以及分享链接、Base64 订阅内容、Clash `proxies` YAML、sing-box outbound JSON 本地导入。
- 协议：VLESS、VMess、Trojan、Shadowsocks、Hysteria2、TUIC、SOCKS、HTTP/HTTPS、AnyTLS。不同协议的扩展参数需要真机逐项验证；不支持的节点会报告错误。
- 订阅：手动更新、流量与到期信息；下载失败、内容为空或存在无法解析的条目时保留旧节点。
- 双跳：手机 → 单个或多个候选入口 → 固定最终出口；多入口支持按顺序自动切换及最低延迟，引用失效时拒绝连接。
- 安卓 VPN：前台通知、后台维护、停止连接；无需 Root。启动其他 VPN 会由系统替换当前 VPN。
- IPv6：同时接管两种地址族；关闭选项时在隧道内拒绝 IPv6，不修改物理网卡。
- 检测：系统 VPN 的真实 DNS/HTTPS 访问，以及本地代理的出口 IP/参考地区与时区、IPv6 出口能力、Claude API、登录页、OAuth 入口及 TLS 响应。
- 管理：Android Keystore AES-GCM 加密节点与订阅地址、手动时区设置入口、空闲缓存清理。

不包含桌面指纹浏览器或第三方 App 内部环境修改。检测结果不代表账户授权、套餐、额度或账号安全保证。

## 安装与使用

安装 ARM64 APK（多数现代安卓手机），Android 7.0 或以上。允许安装来自文件管理器的 APK。

1. 打开「订阅」，添加地址后点「更新订阅」；也可到「节点」手动添加、粘贴链接或从文件导入。
2. 点击节点选中，长按可编辑或删除。需要双跳时先准备两个节点。
3. 返回「连接」，点「连接」，按系统提示授予通知和 VPN 权限。
4. 打开「检测」执行检查，随后手动打开 Claude App。
5. 用完点「断开连接」。系统时区如有调整，请在系统设置中手动恢复。

### 手动添加节点（0.1.1 新增）

进入「节点 → 手动添加节点」，选择协议，填写名称、服务器和端口。HTTP/HTTPS 与 SOCKS5 可选填用户名、密码；其他协议按表单填写 UUID、密码、TLS/Reality、传输方式等参数。密码中的空格和特殊字符按原样保留。

点击「保存」会先检查字段和内核配置，成功后自动选中新节点。长按手动添加的节点，再点「编辑节点」，即可用同一表单修改。被双跳链路引用的节点在编辑后保留原标识。

0.1.1 使用与 0.1.0 相同的应用 ID 和开发签名，可直接覆盖安装，保留已有订阅、节点和链路。

### 网页访问修复（0.1.2）

0.1.0/0.1.1 的远程 DNS 使用 UDP。部分 SOCKS5 出口不支持 UDP，HTTP 出口也没有 UDP 能力，可能出现应用内 IP 检测正常、浏览器却无法解析域名的问题。0.1.2 改为通过完整节点/双跳链路访问 HTTPS DNS，保持证书验证；明确接管系统 DNS。HTTP/SOCKS 出口还会快速拒绝 UDP/443，以便浏览器回退到 TCP HTTPS。

安装 0.1.2 后先断开、再重新连接，以生成新配置。在「检测」查看新增的「系统 VPN 网页访问」，它使用 Android 默认网络和系统 DNS，不经过应用内显式 HTTP 代理。旧版的本地代理检测结果不能单独证明浏览器可用。

0.1.2 延续同一签名，可覆盖安装并保留配置。检测结果如仍提示系统 DNS 失败，需进一步核对手机的私人 DNS、应用分流和省电设置。

### 全节点一键测速与检测超时（0.1.3）

先断开本应用连接，在「节点」点击「一键测速（全部节点）」。所有已保存节点和双跳链路均会测试，不受搜索条件影响，没有 12 条限制。一次启动临时内核，最多 6 项并行，单项最多等待 8 秒；显示已完成/总数、毫秒或失败，节点可按延迟排序。这里测量的是 HTTPS 连接延迟，不是下载带宽。测速结束或取消后停止临时内核、清除临时配置，保留当前节点和已完成结果，不启用 VPN。

环境检测逐项显示结果，每项设独立截止时间，整轮最多 20 秒。HTTP 状态检查不再等待完整网页正文；无响应的 DNS、TLS 和持续慢速返回的正文也不能无限延长任务。可随时取消，已完成的检测保留。

0.1.3 延续同一应用 ID 和签名，可直接覆盖安装并保留节点、订阅和链路。安装后断开、再重新连接。

### 小米真机 VPN 网页访问修复（0.1.4）

在小米 15 Pro / Android 17 真机发现：节点和双跳通过本地代理可访问网页，但系统 VPN 访问连直接 IP 都超时。将 TUN 的混合协议栈改为完整用户态 `gvisor` 后，手机系统 DNS/HTTPS 恢复，用户确认浏览器网页恢复。0.1.4 默认使用此方式，保留原有 DNS、链路和节点设置。

可覆盖安装保留订阅与节点，安装后重新连接一次，使新配置生效。测速成功仍不等于系统 VPN 路径正常，网页故障应查看「检测 → 系统 VPN 网页访问」。

### 多入口双跳（0.1.5）

在「创建双跳链路」中分别选择第一跳入口和最终出口。新建时两者默认留空，编辑时回填原配置；原来的单入口链路可以直接使用或编辑为多入口。

入口支持搜索、多选和全选当前搜索结果；选中后用上下箭头调整顺序。最终出口只能选一个，不能同时包含在入口中。保存后再连接即可生效。

- 断线顺延：优先使用排在最前面的可用入口；失败时切到后面的入口，前面的入口恢复后自动切回。
- 最低延迟：根据入口的 HTTPS 探测结果选择延迟最低的可用入口。每 30 秒定期检查，失败判定还需等待探测超时。后台 VPN 继续处理切换，不依赖配置页面保持打开。

两种规则都保持最终出口固定；切换主要影响新连接，正在传输的连接可能需要重试。两跳入口的探测结果与整条链路的可用性分别看待，仍可在「检测」验证系统 VPN 网页访问。

订阅更新在未连接状态执行，通过手机当前网络访问服务商。若当前网络无法访问订阅，可使用已有可用网络后重试。没有任何订阅转换服务器。

### 环境诊断与 DNS 泄露检测（0.1.6）

检测顺序固定为：系统 VPN 网页访问 → DNS 泄露检测 → 普通/Cloudflare/Claude 出口与 IPv4 一致性 → Claude 核心服务 → TLS → 账户状态 → 出口地区/系统时区 → IPv6 出口能力。网络请求仍并发进行，DNS 较慢时其他结果照常显示。

DNS 检测参考 [BrowserLeaks DNS Test](https://browserleaks.com/dns)，由安卓原生请求向其 DNS 检测服务访问 50 个随机域名（IPv4-only、IPv6-only 各 25 个），读取服务端观察到的实际解析器 IP、服务商与地区。随机名称避开旧的 DNS 缓存；每个连接和解析都绑定当前系统 VPN，检测期间 VPN 改变则结果作废。DNS 最多 30 秒，整轮最多 35 秒，可以随时取消。

当前代理配置使用经最终出口访问的 Cloudflare HTTPS DNS。检测显示非预期解析器时提示核对私人 DNS、浏览器安全 DNS和分流；**解析器 IP 不要求与出口 IP 相同，国家不同也不自动判定泄露**。服务不可达、接口变化、部分域名查询失败均不能报告“无泄露”。隧道关闭 IPv6 时，IPv6-only 请求可能无法返回；结果明确说明没有验证 IPv6 通路。

这是本应用的系统 VPN 解析路径检测，不会读取其他浏览器的 DNS 设置。Chrome 等浏览器可能使用自己的安全 DNS，可点「用浏览器核对 DNS 泄露」打开原站再测。检测会向 BrowserLeaks 暴露测试出口 IP 和参与解析的 DNS 服务器，不发送订阅、节点密码、浏览器 Cookie 或账户信息。第三方服务没有稳定的公开 API 承诺，若响应格式改变会显示未验证；原网页保留为手动核对入口。

HTTP 401 代表网络可达、尚未认证；403 需用浏览器或官方 App 确认，不等于证书失败或账号封禁。TLS 项仅检查当前进程的核心域名 HTTPS 握手及系统证书验证。账户、套餐和额度保持“未验证”，地区及时区仅供参考。

## 构建

基线：SFA `80b0d5b043727c0047324438ced33e55f352b46e`（1.14.8），sing-box `v1.14.8`（`b5576563db0e9cd475f2140d40c269e99dab0085`）。

0.1.5 的内核在此基线上加入 `selection_strategy: fallback` 有序健康检查扩展，对应修改提交 `9af5a50`。源码 ZIP 中的 `vendor/sing-box` 和附带的 AAR 已包含此扩展。若从原版 sing-box 源码构建，先执行 `git apply <本工程路径>/patches/sing-box-claudelink-fallback.patch`，再按下面步骤构建；不能用未修改的原版 AAR 替换。

工具要求：JDK 17 用于 libbox；JDK 21 用于 Gradle；Go 1.26.11；Android 平台 21/24/37.1、Build Tools 36.0.0（可同时安装 37.0.0）、NDK 28.0.13004108。Gradle 可能自动获取额外 SDK 包。

先在 sing-box 源码目录执行：

```powershell
go install github.com/sagernet/gomobile/cmd/gomobile@v0.1.13
go install github.com/sagernet/gomobile/cmd/gobind@v0.1.13
# 设置 JAVA_HOME（17）、ANDROID_HOME、ANDROID_NDK_HOME，将 GOPATH/bin 加入 PATH。
go run ./cmd/internal/build_libbox -target android -platform android/arm64,android/amd64
```

将生成的 `libbox.aar` 复制到本工程 `app/libs/libbox.aar`。生成的 legacy AAR 本版本不使用。交付的源码 ZIP 已包含编译好的 AAR，可直接从下一步构建应用；ZIP 中的 `vendor/sing-box` 提供对应内核源码。

切换 JAVA_HOME 为 JDK 21，设置 `local.properties` 中的 `sdk.dir`，运行：

```powershell
.\gradlew.bat :app:testOtherDebugUnitTest :app:assembleOtherDebug --console plain
```

APK 在 `app/build/outputs/apk/other/debug/`。此处使用开发签名作为侧载测试版；设备验证与正式分发前应建立专用发布签名，后续升级保持同一签名。

`app/lint-claudelink-baseline.xml` 仅记录原上游代码已有的 51 项静态检查问题（主要在未使用的 Compose 页面与 Xposed 模块），没有将新增管理代码的错误加入基线。详细验证结果见 `VALIDATION-Android.md`。

运行内核时使用的配置文件位于应用私有目录，含连接必需的明文参数；Android 应用隔离保护此目录，本应用关闭系统备份。节点与订阅管理数据库另外使用 Keystore 加密。

## 许可与来源

这是对 [SagerNet/sing-box-for-android](https://github.com/SagerNet/sing-box-for-android) 的修改，原有源码、版权与 LICENSE 均保留；修改入口在 `app/src/main/java/io/nekohasekai/sfa/claudelink`。使用独立应用 ID `io.github.claudelink.android` 和名称，不冒充上游官方客户端。

行为参考 [slobys/ClaudeLink](https://github.com/slobys/ClaudeLink)，安卓专用管理代码在本工程编写，没有反编译 Windows 安装文件。sing-box、SFA 和 SnakeYAML 等组件按各自许可证分发。需要重新分发时同时提供本工程及所用 sing-box 版本的对应源码。
