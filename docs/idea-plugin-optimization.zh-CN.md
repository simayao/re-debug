# IDEA 插件优化进度

以本轮代码审查提出的优化为范围；不覆盖工作区中其他 Agent、独立客户端或业务功能变更。

| 项目 | 当前状态 | 验证方式 |
| --- | --- | --- |
| 录制摘要增量缓存 | 已实现；文件修改时间、大小、文件标识和置顶标记参与失效判断 | RecordingSummaryCacheTest |
| 搜索防抖与列表批量更新 | 已实现；180ms 防抖、保留多选，未变的录制不重载历史 | ToolWindowOfflineTest |
| 后台任务取消 | 已实现；新刷新取消旧刷新、切换录制取消比较、关闭面板取消任务 | 缓存取消测试及工具窗口生命周期回归 |
| 多服务控制有限并行 | 已实现；最多 4 个并行、逐项结果、最终按原目标顺序汇总 | AgentServiceMonitorTest、ServiceMonitorPanelTest |
| 损坏录制诊断 | 已实现；显示数量，点击查看目录和原因，修复后刷新重试 | RecordingSummaryCacheTest、ToolWindowOfflineTest |
| 新录制快捷查看 | 已实现；在线监控通知后显示入口，点击刷新并选择新增录制 | ServiceMonitorPanelTest、ToolWindowOfflineTest |
| 国际化补漏 | 已修复 HTTP 行标及原生 Debug 固定提示；新增提示有中英文资源 | ReDebugBundleTest |
| 两套历史查看入口共享控制逻辑 | 已统一会话修改、后台副本变换、版本提交和取消；UI 各自呈现 | HistorySessionControllerTest、HistoryPanelLifecycleTest、NativeHistoryDebuggerTest、NativeHistoryOfflineTest、ToolWindowOfflineTest |
| 工具窗口职责拆分 | 已抽出设置页、录制列表、开始使用页、摘要缓存、校验和草稿监听；工厂约 390 行，保留跨页面协调 | RecordingLibraryPanelTest、ToolWindowOfflineTest、ServiceMonitorPanelTest |
| 设置即时校验与未保存提示 | 已实现；主表单错误标记、180ms 防抖、草稿与已保存状态隔离；历史目录存在性在保存时检查 | RecorderSettingsValidationTest、SettingsDraftMonitorTest、ToolWindowOfflineTest、ServiceMonitorPanelTest |

## 本地验证

系统文件目录中 Gradle 缓存和测试沙箱遇到 `Resource deadlock avoided`，可将它们放在临时目录执行测试，不修改项目构建配置。

本轮测试使用 Java 17。全量插件测试在设置页与录制列表拆分后通过 101 项，包含损坏录制、快捷查看、多服务控制和历史浏览回归。以当前运行产生的 `idea-plugin/build/test-results/test` 为准，后续按名称过滤运行会覆盖该目录，不能把旧的全量结果视为最新全量结果。

已通过 `:idea-plugin:buildPlugin` 生成本地安装包，并检查测试生成的历史浏览页面截图。尚未进行 IDEA 人工交互验收，也未量化大型录制目录下的性能改善。尚未提交或发布。
