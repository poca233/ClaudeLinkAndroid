# 上游与对应源码

本仓库从以下公开源码构建，保留原有版权、许可证和来源声明：

| 组件 | 来源与版本 |
| --- | --- |
| SFA 安卓工程 | https://github.com/SagerNet/sing-box-for-android ，基线 `80b0d5b043727c0047324438ced33e55f352b46e`（1.14.8） |
| sing-box 内核 | https://github.com/SagerNet/sing-box ，基线 `b5576563db0e9cd475f2140d40c269e99dab0085`（v1.14.8） |
| 有序入口扩展 | 本项目修改提交 `9af5a50`，完整源码位于 `vendor/sing-box`，独立补丁位于 `patches/` |
| libxposed API | `third_party/libxposed-api`，保留其 Apache-2.0 许可证 |
| 使用体验参考 | https://github.com/slobys/ClaudeLink ，安卓管理功能为本工程编写，未反编译 Windows 安装文件 |

公开仓库的初始快照来自本地安卓实现提交 `ada80888f75bfcb07eb56d3336c6e755c9e93ede`。公开发布单独建立 Git 历史，避免携带本机配置和不需要的上游签名文件；功能变化见 CHANGELOG 和验证记录。

本项目使用独立应用 ID `io.github.claudelink.android`，不是上游官方客户端。重新分发时应同时提供本工程和所使用的修改版内核对应源码，并遵守每个组件的许可证。
