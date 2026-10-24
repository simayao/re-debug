# 界面语言

ReDebug 默认使用中文，不跟随操作系统或 IDEA 的语言。

打开 ReDebug 工具窗口，在顶部的“界面语言”中选择“中文”或“English”。切换立即生效，无需点击保存设置，选择会在下次打开 IDEA 时保留。语言偏好对该 IDEA 配置中的 ReDebug 窗口统一生效。

切换语言会保留当前记录、页签、筛选输入和设置草稿。服务名、配置名、类名、路径、请求正文、SQL 和已录制变量值保持原样。IDEA 自带的调试器控件使用 IDEA 自身语言；JVM 或外部服务返回的原始错误信息不作翻译。

安装包：`idea-plugin/build/distributions/idea-plugin-0.5.1-SNAPSHOT.zip`。通过 IDEA 的 Plugins → Install Plugin from Disk 安装后，重启 IDEA 加载新版本。

## 验证

- 全量测试 118 项通过，其中包含默认中文、运行中切换、偏好选择、界面状态与原始数据保留，以及中英文资源一致性检查。
- Plugin Verifier 检查 IDEA 2023.1.5 和 2026.2.1 均兼容；仍有现有的弃用、实验性及内部 API 提示。
- IDEA 2026 实际窗口验收受本机 macOS 辅助功能权限阻挡，本次未完成。
