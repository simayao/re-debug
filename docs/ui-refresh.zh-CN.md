# 插件 UI 优化记录

日期：2026-10-22。制品：`0.3.0-SNAPSHOT`。开发运行和真实窗口验收使用 IDEA 2026.2.1；编译基线及安装兼容范围不变。

## 界面变化

- 主窗口分为 `Recordings` 和 `Settings`，避免设置表单挤压历史数据。
- 录制列表支持按方法、URL、日期及录制 ID 搜索；两行显示请求、时间和耗时，右侧显示响应状态。无结果时显示明确空态，并禁用原生调试入口。
- 面板宽度小于 900 时，录制列表与历史上下排列；更宽时左右排列。导航栏随宽度换行。
- `History`、`Call graph`、`Request details` 和 `Online operations` 分页展示；调用图不再长期占位。
- 历史导航保留首尾、前后、返回、范围及快照跳转；筛选、历史单步、异常和变量变化查询收在 `Filters and debug navigation` 中。
- 变量差异在 `Changes` 页签后台加载；切换快照会刷新或丢弃过期结果，变量树加载独立运行。空白诊断区不再持续占位。
- 设置按 `Capture`、`Connection & filters`、`Privacy` 分组，字段上下排列，支持滚动，并保留独立保存入口。
- 在线操作将目标进程、录制控制及重发分组。隐藏在线页或进入设置页时，在线按钮仍不能触发请求。
- 沿用 IDE 字体、焦点反馈和主题色，增加字段可访问名称、提示与列表焦点边框。调用图适配深浅背景，并按文字实际宽度省略超长标签。

## 验证

`./gradlew --offline test buildPlugin` 通过：Agent 52 项、插件 42 项，失败、错误、跳过均为 0。扩展现有工具窗口回归，验证搜索无结果时清空历史、禁用原生入口，恢复匹配后可重新打开记录，整个过程不触发网络请求。

最终包通过 Plugin Verifier 1.411 对 IC-231.9392.1 和 IU-262.9437.185 的检查，均为 Compatible；保留既有弃用、计划移除、实验性和内部 API 提示。报告在 `idea-plugin/build/reports/verifier-ui-refresh`。

在安装最终包的 IDEA 2026 独立沙箱中，实际验证搜索空态、清除搜索恢复记录、跳转 #235，并在 Changes 中看到 runningTotal 从 41700 变为 67500；检查深色调用图、三组设置和原生 Debug 入口。浅色布局通过平台测试绘制预览核对，未将其作为真实 2026 浅色主题窗口验收。

实际截图和可访问性状态：`idea-plugin/build/reports/ui-refresh/262-*.png` 与同名 `.txt`。浅色平台测试预览：`idea-plugin/build/reports/history-ui.png`。

## 安装

从磁盘安装 `idea-plugin/build/distributions/idea-plugin-0.3.0-SNAPSHOT.zip`，然后重启 IDEA。

SHA-256：`afa47d98a611a2a0a158c08896dabbcf896091b00f0888db20a507ea4715c49e`。
