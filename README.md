# Claude Link Android

在安卓手机本地管理代理节点、固定出口双跳和网络环境。支持多入口自动切换、一键测速与系统 VPN 连通性诊断。

**当前版本：0.1.7 · Android 7.0+ · ARM64 · 个人侧载测试版**

[下载安装包](https://github.com/poca233/ClaudeLinkAndroid/releases/download/v0.1.7/ClaudeLink-Android-0.1.7-arm64.apk) · [查看发布说明与完整源码包](https://github.com/poca233/ClaudeLinkAndroid/releases/tag/v0.1.7) · [详细使用指南](README-Android-zh.md) · [反馈问题](https://github.com/poca233/ClaudeLinkAndroid/issues/new/choose)

## 能做什么

- **订阅与手动节点**：更新订阅、查看流量和到期时间；支持表单添加、分享链接、Clash YAML、Base64 和 sing-box JSON。
- **多入口双跳**：手机 → 候选入口 → 固定最终出口。入口可搜索、多选、全选当前结果、调整顺序。
- **断线顺延**：使用排序最靠前的可用入口，故障时顺延，前面的入口恢复后自动切回。
- **最低延迟**：定期探测入口，选择延迟最低的可用入口，最终出口保持固定。
- **全节点一键测速**：覆盖全部节点及链路，显示进度、毫秒或失败结果，支持取消和按延迟排序。
- **系统 VPN 与诊断**：第一项验证系统 DNS/HTTPS，第二项检测 DNS 解析器；随后对照三个 IPv4 出口、Claude 服务、TLS、地区和时区，整轮最多 35 秒。
- **DNS 泄露检测**：通过系统 VPN 查询 50 个随机域名，展示实际解析器 IP、服务商和地区；未获取有效结果时红色显示「未通过」，覆盖不足显示「部分验证」，不按地区不同直接判断泄露。
- **本机保存**：节点与订阅使用 Android Keystore 加密保存，无需 Root。

支持 HTTP/HTTPS、SOCKS5、VLESS、VMess、Trojan、Shadowsocks、Hysteria2、TUIC、AnyTLS。扩展参数和不同厂商系统仍需逐项验证。

## 快速开始

1. 从上方链接下载 ARM64 APK 并安装。同一签名的旧版本可直接覆盖升级，保留已有配置。
2. 在「订阅」添加并更新订阅，或到「节点」手动添加、粘贴或导入节点。
3. 如需双跳，创建链路，选择一个或多个第一跳入口，再选择一个固定最终出口。
4. 选择「断线顺延」或「最低延迟」，保存后返回「连接」启动 VPN，并授予系统要求的权限。
5. 在「检测」查看 **系统 VPN 网页访问**，随后自行打开浏览器或 Claude App。

新建链路的入口和出口默认留空，选齐才能保存；编辑已有链路会回填原设置。测速前先断开本应用连接，测速衡量 HTTPS 连接延迟，并非下载带宽。

## 0.1.7 更新

检测结果中原来的「未验证」统一改为亮红色加粗「未通过」，并以淡红色背景突出显示；保留具体原因，复制摘要同步使用相同状态。系统 VPN 网页访问和 DNS 泄露检测仍固定为前两项。

[完整更新记录](CHANGELOG.md) · [验证记录](VALIDATION-Android.md)

## 已验证的范围

- 39 项 JVM 测试；内核选择规则的 2 项测试保留在 CI 中。
- 小米 15 Pro / Android 17 的 9 项配置/网络回归检查及真实 VPN、DNS、诊断顺序和取消操作验证；0.1.7 另外验证红色「未通过」的实际文字、颜色和加粗显示，保留此前的多入口界面记录。
- 当前手机链路的随机域名 DNS 测试观察到 Cloudflare 解析器；完整结果与部分查询未返回的情况均按实际覆盖范围展示。
- 使用可控 HTTP 入口和固定 SOCKS5 出口，验证故障切换、恢复回切、最低延迟选择及出口保持固定。

测速成功不能单独证明浏览器可用；入口探测也不等于整条双跳可用。HTTP 401/403 等响应不代表账户已授权或登录成功。打开 Claude App、登录和使用均由用户自行完成。

## 从源码构建

仓库包含完整安卓工程、修改后的内核源码及对应补丁。预编译内核 AAR 放在 Release 中，由准备脚本校验 SHA-256 后获取，避免把大型二进制反复写入 Git 历史。

需要 JDK 21、Python 3.11+、Android SDK 37.1 / Build Tools 36.0.0。完整工具版本和自行编译内核的方法见 [使用与构建指南](README-Android-zh.md)。

```bash
git clone https://github.com/poca233/ClaudeLinkAndroid.git
cd ClaudeLinkAndroid
python scripts/prepare-libbox.py
# 设置 ANDROID_HOME，或在未提交的 local.properties 中填写 sdk.dir。
./gradlew :app:testOtherDebugUnitTest :app:lintOtherDebug :app:assembleOtherDebug
```

Windows 使用 `gradlew.bat`。APK 位于 `app/build/outputs/apk/other/debug/`。Release 中的完整源码 ZIP 已附带匹配的 AAR，也可直接使用。

**自行构建的调试 APK 使用本机签名，通常不能覆盖安装本项目已发布的 APK。** 发布版的签名指纹、升级约束和维护步骤见 [维护指南](docs/MAINTAINING.md)。

## 工程与维护

| 位置 | 内容 |
| --- | --- |
| `app/src/main/java/io/nekohasekai/sfa/claudelink/` | 安卓管理界面、配置、导入与诊断 |
| `vendor/sing-box/` | 本版使用的完整内核源码 |
| `patches/` | 基于原版内核的有序故障切换补丁 |
| `scripts/` | 内核准备、公开内容检查与构建辅助 |
| `.github/workflows/` | Android 构建检查和内核规则测试 |
| [维护指南](docs/MAINTAINING.md) | 版本、签名、内核和发布流程 |

欢迎通过 Issue 提交复现步骤，或参考 [贡献指南](CONTRIBUTING.md) 发起修改。提交日志前请移除订阅地址、节点密码、令牌和真实出口 IP；安全问题见 [安全说明](SECURITY.md)。

## 来源与许可

本项目基于 [SagerNet/sing-box-for-android](https://github.com/SagerNet/sing-box-for-android) 和 [sing-box](https://github.com/SagerNet/sing-box)，参考 [slobys/ClaudeLink](https://github.com/slobys/ClaudeLink) 的使用体验，独立维护安卓本地管理功能。它不是 Anthropic、ClaudeLink 或 SagerNet 官方客户端。

保留原有版权和许可证；安卓工程与内核按各自 GPL-3.0-or-later 等原有许可分发。详见 [LICENSE](LICENSE)、[上游来源说明](docs/UPSTREAM.md)、[上游原始 README](docs/UPSTREAM-README.md) 及各组件的许可证。
