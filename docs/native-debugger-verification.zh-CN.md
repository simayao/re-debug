# 原生历史调试器实现与验证

日期：2026-10-20。版本：0.2.0-SNAPSHOT。

## 已实现的功能

选中本地录制及快照后，通过 `Open in IDEA Debugger` 创建独立的历史 `XDebugSession`。原生 Frames、Variables 和编辑器位置由平台提供；`History navigation` 附加页负责快照 ID、首尾、前后、回退、范围和筛选。

| 计划项 | 实现位置与行为 |
| --- | --- |
| P0 原生会话 | `NativeHistoryDebugger`、`HistoryDebugProcess`；平台创建会话，不附加目标 JVM |
| P1 历史状态 | `HistorySession.load` 统一解析/索引入口；`HistorySessionController` 管理独立游标；`HistoryView` 固定发布时的快照及变量来源 |
| P1 共享呈现逻辑 | `FrozenValue` 为原查看器和原生变量树提供统一 JSON 子节点解释；`SourceResolver.resolve` 独立返回位置和诊断 |
| P2 栈与变量 | `HistorySuspendContext`、`HistoryExecutionStack`（内部类）、`HistoryStackFrame`（内部类）、`HistoryXValue`；按调用 ID 区分递归与重复调用 |
| P2 数据可信性 | 父层使用不晚于时间游标的前驱快照；异步来源及不确定引用分别展示；Variables 元数据包含来源、时间差和源码解析结果 |
| P3 操作入口 | ReDebug 底部打开按钮；原生工具栏导航动作；History navigation 页；同一录制复用已有活动会话 |
| P3 并发与生命周期 | 后台读任务预解析源码，位置查询仅返回缓存；后台筛选可取消并检查版本；Stop 释放控制器中的索引引用并取消任务 |
| 只读约束 | 不提供 evaluator、value modifier、Drop Frame 或 breakpoint handler；真实执行命令在能力检查和过程入口均被拒绝 |

原 Swing 查看器和原生会话复用历史模型、解析、索引及值解释；各自拥有独立游标，不隐式联动可变浏览状态。现有采集协议保持 v2，无需重新录制即可打开已有快照。

## 自动测试

执行：

```bash
JAVA_HOME=$(/usr/libexec/java_home -v 17) ./gradlew test buildPlugin --offline
```

已完成一轮 76 项测试：Agent 43 项、插件 33 项，失败、错误及跳过均为 0。后续修改必须重新运行该命令，以最新测试 XML 和构建输出为准。

新增覆盖：

- `NativeHistoryDebuggerTest`：真实平台会话、原生栈层、父层前驱值、选层保持游标、禁止执行命令、异步来源、旧视图过期、两会话独立导航和停止；重开已有录制复用会话且不改变另一会话。
- `NativeHistoryOfflineTest`：独立 JVM 中加载真实 Agent，执行文件 H2 写入与可计数 HTTP 请求；JVM 退出后，逐快照发布原生上下文、选择栈层、展开原生变量并执行历史导航。浏览前后数据库 `COUNT(*)=1`、`SUM(id)=3`，业务 HTTP 次数为 1，其他接口次数为 0。
- `NativeHistoryPerformanceTest`：复用 20 万事件（19 万快照）文件；后台加载期间 EDT 能响应；随机跳转发布原生上下文；筛选、取消与跳转之间无迟到结果覆盖；停止后控制器不再持有会话。
- 既有仓库完整性、旧格式、源码解析、原查看器生命周期、冻结变量及离线测试继续运行。

一轮完整测试中的性能样本为：加载 389.5 ms、首个原生上下文就绪 27.3 ms、30 次跳转平均 13.2 ms；测试进程当时已使用堆约 235.6 MiB。环境为本机 macOS ARM64、231 测试 SDK、JBR 17；这些数值不是完整窗口绘制延迟、峰值内存或最坏情况保证。

测试报告：`idea-plugin/build/reports/tests/test/index.html`；性能原始输出在 `build/test-results/test/TEST-com.github.redebug.plugin.NativeHistoryPerformanceTest.xml`。

## 二进制兼容验证

工具：IntelliJ Plugin Verifier 1.411。目标：IC-231.9392.1（2023.1.5）与 IU-262.9437.185（2026.2.1）。

已对 0.2.0 制品完成一轮检查，两目标均为 `Compatible`，没有二进制兼容问题。报告保留弃用、计划移除及已有内部 API 用法提示；这并不保证未来版本兼容。

本机 262 的 product layout 包含一些实际不存在的拆分 JAR 路径。默认 `skip-warn` 会跳过整个对应组件，并尝试联网补齐依赖，首次检查因依赖下载失败终止。使用 Verifier 官方参数 `-missing-layout-classpath-file ignore` 继续处理组件的其余本地 classpath，配合 offline 模式完成检查；未配置兼容问题忽略规则。

可复现命令（把路径替换为本机安装目录）：

```bash
JAVA_HOME=$(/usr/libexec/java_home -v 17) ./gradlew :idea-plugin:runPluginVerifier --offline \
  '-PverifierIdePaths=/path/to/ideaIC-2023.1.5|/Applications/IntelliJ IDEA.app/Contents' \
  '-PverifierRuntime=/Applications/IntelliJ IDEA.app/Contents/jbr/Contents/Home' \
  -PverifierLayoutClasspath=ignore
```

Gradle 任务报告目录为 `idea-plugin/build/reports/pluginVerifier`。独立 CLI 首次成功报告在 `idea-plugin/build/reports/native-pluginVerifier`，控制台日志为 `idea-plugin/build/reports/native-verifier-run.log`。

## 真实窗口联调状态

已在 2023.1.5 沙箱中实际打开原生 Frames 和 Variables，看到历史构造器帧与冻结参数。联调发现原生框架会在 EDT 的数据上下文/工具栏更新中调用 `getSourcePosition()`；最初直接解析 PSI 会触发 SlowOperations 错误。实现已改为后台非阻塞读操作生成上下文，缓存源码位置，合并连续请求并丢弃过期结果。

沙箱构建时自动热卸载插件会留下历史帧/值类引用，导致插件不可安全卸载并移除工具窗口；开发运行任务已禁用自动热重载，改为重启沙箱加载新代码。

2026.2.1 使用独立配置及复制的示例工程，已完成以下实际窗口操作：

- 正常订单录制在原生 Frames / Variables 中打开；直接跳转 #183 / #235，同一计价源码行的累计值从 11800 变为 67500。
- 原生选父帧快捷键保持游标 #183，观察调用变为 #22；来源为 #162，时间差 1092125 ns。原生对象字段可展开。
- 游标 #325 的线程选择器列出活动 worker 及独立 `Async origins · historical causal chain`；选择因果来源后，父层来源为 #315，游标仍为 #325。
- 最新共享源码定位修复已装入重启的 262 沙箱；切录制、跳转及选父帧后，该次启动日志中未再出现 SlowOperations 错误。
- 同时启动真实 Java Debug（独立示例进程 PID 45784，HTTP 18183，JDWP 已连接），暂停真实会话后，在历史会话跳转 #235 并 Stop；真实会话仍显示 Resume，进程仍存活。该证据覆盖暂停状态和进程隔离；断点配置比对及最终修复后的复测仍待补齐。

共存联调发现：已有历史会话重新打开时，仅激活 Debug 工具窗口可能保留其他会话标签。现已改用公开 `RunContentManager.toFrontRunContent(executor, processHandler)` 定位历史标签，避免访问异步调试 UI 内部对象。新增会话复用与隔离回归测试；headless 平台不附加真实工具窗口标签，因此标签激活必须另做真实窗口复测。

上述早期截图位于 `idea-plugin/build/reports/native-ide/262-*.png`；其中异步来源截图为 262 沙箱重启前的构建。当前不把自动测试或 SDK 接口存在当作两版本 UI 已全部验收。

待补齐的交付证据：

1. 最新构建在两版本真实窗口中的快照跳转、父层选择、变量展开、来源提示、停止及重开截图和日志。
2. 与真实 Java Debug 同时打开时的会话隔离联调。
3. 最终 ZIP、测试及 Verifier 报告与验收代码一致的复核。

## 使用边界

原生窗口展示已采集状态，不恢复 JVM 内存。父层变量可能早于游标时刻；未知、未采集、截断、引用和源码版本不一致必须保留提示。原生 F7/F8/Resume 等真实执行动作不执行目标代码；本版本使用明确的历史导航动作。Java 表达式、方法调用和赋值不受支持。Remote Development 和历史单步映射仍属于后续增强。
