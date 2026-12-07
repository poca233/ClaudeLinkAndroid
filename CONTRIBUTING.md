# 参与维护

提交问题请说明应用版本、设备及 Android 版本、协议类型、复现步骤、预期结果和实际结果。对网页访问问题，请分别描述节点测速与「系统 VPN 网页访问」的结果。

不要在公开 Issue、代码、截图或日志中包含订阅链接、节点账号密码、令牌、真实出口 IP 或签名私钥。可使用 `example.com`、`127.0.0.1` 和临时测试凭据描述配置。

提交代码前阅读 [维护指南](docs/MAINTAINING.md)。安卓管理功能集中在 `app/src/main/java/io/nekohasekai/sfa/claudelink/`。请保持当前应用 ID、加密数据兼容性和固定最终出口的约束。

运行 `python scripts/prepare-libbox.py` 后执行 JVM 测试、Lint 和 Debug 构建；涉及多入口切换时同时运行内核规则测试。请在 Pull Request 中说明行为变化、验证方法和剩余限制。
