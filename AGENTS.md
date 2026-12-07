# Claude Link Android 维护约定

- 公开维护仓库为 `poca233/ClaudeLinkAndroid`，主分支 `main`。本项目是基于 SFA / sing-box 的独立安卓管理工具，不冒充上游官方客户端。
- 重点保持本地节点/订阅、固定出口双跳和诊断可用。不要加入 Claude Code、Termux 或修改第三方 App 内部环境的流程。
- 发布 APK 必须兼容既有签名和应用 ID；私钥、订阅、节点密码、真实配置及日志不得提交或上传。发布前运行公开内容检查和签名核验。
- 多入口断线顺延按优先级选择，首选恢复后自动回切；最低延迟定期探测。最终出口始终固定，引用失效时拒绝连接。
- 数据结构变更必须兼容旧单入口链路、已有节点 ID 和 Keystore 加密存储。
- 使用匹配的修改版 AAR；内核改动同步维护 `vendor/sing-box`、`patches` 和 `native-core.json`。
- 标准检查：`python scripts/check-publication.py`、JVM 测试、Lint、Debug 构建。切换策略改动另运行内核两项规则测试。真实设备上的测试不能覆盖用户配置；夹具仅允许显式启用的可丢弃模拟器。
- 更新 CHANGELOG 和验证记录，说明实际验证范围。不要声称未验证的机场、协议扩展或手机系统已经可用。
