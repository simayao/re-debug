# 只读历史调试交付验证

验证日期：2026-10-18。基于当前工作区（保留原有 Agent、快照与异步相关改动），构建 JDK 17，IntelliJ 平台基线 2023.1.5。

## 构建与测试

执行：

```bash
JAVA_HOME=$(/usr/libexec/java_home -v 17) ./gradlew test buildPlugin --offline
```

结果：`BUILD SUCCESSFUL`。Agent 43 项、插件 27 项，共 70 项测试，失败和错误均为 0。Agent 测试任务在最后一次构建中复用已有通过结果，插件新增测试在本次执行。编译存在 IntelliJ API 废弃提示，未出现编译或测试错误。

产物：`idea-plugin/build/distributions/idea-plugin-0.1.0-SNAPSHOT.zip`。

报告：`agent/build/reports/tests/test/index.html`、`idea-plugin/build/reports/tests/test/index.html`。

## 与实现计划的对应证据

| 验收项 | 实现与验证 |
| --- | --- |
| 任意快照直接跳转、全局顺序与不同浏览范围 | `HistoryIndex` / `HistorySession`；`HistorySessionTest` 覆盖不连续 ID、同一行多次执行、递归调用隔离、首末边界、请求/线程/调用范围和筛选外跳转 |
| 时间游标与观察栈层分离 | 父层选择不移动游标；前驱查询只选不晚于游标的快照，显示来源与时间差；单元测试包含父层后续快照，验证不会误用未来值 |
| 异步因果来源与线程身份 | 按线程 ID 建索引；同名不同 ID 不合并，未知 ID 不合并；跨线程祖先标注为因果来源，保留缺失引用提示 |
| 独立只读操作路径 | `HistoryDebugPanel` 只接收本地源码导航能力；本地刷新移除 Agent 探测，在线操作处于独立标签且处理器检查当前标签 |
| 工具窗口打开、刷新、隐藏在线动作、快捷键 | `ToolWindowOfflineTest` 在 IDEA 测试沙箱内创建真实工具窗口面板，连接可计数的控制/业务 HTTP 桩；刷新后等待新的浏览会话，直接触发隐藏在线按钮和历史快捷键，计数保持 0 |
| 目标应用退出后的变量浏览无副作用 | `OfflineHistoryIntegrationTest` 启动带真实 Agent 的独立 JVM，执行 Controller → Service → Repository、循环、递归异常、Executor 异步任务；H2 写入 1 条、HTTP 调用 1 次；进程退出后打开、跳转、切栈层、展开树并重新打开记录，数据库仍为 1 条且合计值为 3，HTTP 仍为 1 次，控制端调用为 0 |
| 冻结对象与变量树 | 复用 Agent 采集时冻结对象的实现及现有 `CapturedValueSnapshotTest`；`VariableTreeTest` 验证嵌套字段、引用、截断和长字符串；查看器按需构建树节点，仅展开 JSON |
| 取消、替换与关闭 | `HistoryPanelLifecycleTest` 验证取消后旧加载不能回写、替换后只发布新记录、关闭后不恢复会话；工具窗口销毁也会关闭浏览面板并移除标记 |
| 录制版本、损坏与缺失 | `RecordingIntegrityTest` 验证 v1 只保留调用、v2 读取、不支持的版本、损坏行、重复 ID、缺失调用、截断以及循环父链。诊断最多保留 200 条明细并汇总其余，避免异常文件撑满界面 |
| 源码定位与历史标记 | `SourceResolverTest` 在 IDEA 测试沙箱创建真实 Java 源码，验证行定位、独立高亮标记、清理标记、缺类和越界行降级；导航不强制抢走历史面板焦点 |
| 布局检查 | `ToolWindowOfflineTest` 输出真实 Swing 面板的离屏渲染 `idea-plugin/build/reports/history-ui.png`；已检查只读标题、时间轴、栈层、来源信息与在线标签分区可见 |

## 性能样本

`HistoryPerformanceTest` 写入 5,000 次调用的开始/结束事件及 190,000 个快照，合计 200,000 个事件，输入文件约 19.0 MiB。最后一次全量测试输出：

```text
HISTORY_PERF: events=200000 snapshots=190000 loadMs=462.7 inputMiB=19.0 heapUsedMiB=155.8 heapMaxMiB=752.0
```

加载期间事件线程能在测试的 2 秒期限内处理事件；加载、任意跳转、首末帧操作及有界调用图布局均通过。解析、索引和筛选在后台运行，可取消。调用图最多绘制 2,000 个调用，完整快照仍可通过时间轴和 ID 访问。

堆占用是测试 JVM 的采样值，包含测试框架与此前运行的测试，不代表单份记录的精确增量或峰值。这份样本验证事件数量上限附近的行为，不代表包含深层对象、接近 256 MiB 字节上限的所有记录都拥有相同内存和延迟。首版保留内存索引，没有实施文件偏移懒加载。

## 验证范围与使用边界

IDEA 2023.1.5 沙箱启动日志确认加载了 ReDebug。补充联调已通过 `computer-use` 技能提供的 `orca computer --app pid:<进程号>` 连接真实可视窗口，绕过按应用名称无法识别 `Main` / Java 进程的问题。可视窗口的帧跳转、栈层切换、键盘操作、源码定位和变量树展开已实际执行，结果见下节。

只读约束覆盖历史浏览动作；原始请求和独立在线重新发送仍会真实执行业务。父层变量是最近一次已采集状态，源码按当前项目解析，多线程顺序是采集顺序；这些限制在 UI 和使用文档中明确说明。首版没有对 Agent 采集协议做新的升级。


## 真实 IDEA 窗口联调补充

本次通过进程 ID 和窗口 ID 连接，最终复测进程为 `75672`、窗口为 `9797`。这些 ID 只对当前进程有效，重启后应先重新枚举。沙箱原本不能完整热卸载 ReDebug，已正常退出并重新启动后进行最终复测。

使用 `scripts/test-springboot-agent.sh` 实际录制示例应用的 `POST /filelist`，请求参数为 `/tmp/demo`。录制成功后脚本停止应用，确认业务端口 `18082` 和控制端口 `63343` 均无监听。将录制保留在已忽略的 `sample-app/redebug-recordings/20261018-222528-409-3e8642bd/`，然后在可视 IDEA 中执行：

| 可视窗口操作 | 实际结果 |
| --- | --- |
| 本地刷新并打开 v2 记录 | 展示 21 个历史快照，应用停止后正常加载 |
| ID 跳转到 `#21` | 显示 `FileListService.normalize`、源码第 18 行，变量 `path`、`normalized` 均为 `/tmp/demo` |
| 在历史面板中按 `Alt+Right` / `Alt+Left` | 游标 `#21 → #22 → #21`；文本输入框保留自身文字编辑快捷键，因此历史导航在按钮、列表等历史控件获得焦点时验证 |
| 在栈列表选择父调用 `#15` | 游标仍为 `#21`，变量来自最近的 `#17`，源码第 11 行，显示时间差 `52167 ns` |
| 切换当前调用范围 | 只保留 `normalize` 的 4 个快照；恢复请求范围后重新显示全部 21 个快照 |
| 跳转到 record 访问器快照 `#9` | 正确打开 `FileListController.java` 第 31 行 |
| 用 Tab 进入变量树，Down 选中对象后 Right 展开 | 展示录制的 `this.path = "/tmp/demo"` |

联调发现并修复：

1. 固定高度的 FlowLayout 在窄工具窗口中裁切范围和筛选控件。改为根据宽度计算换行高度，设置默认折叠，录制列表保留最小可用宽度；增加 480 像素面板下的控件边界断言。
2. JVM 内部类名包含 `$`，原源码解析无法定位嵌套 record；构造方法和内部类参数描述符也需要单独处理。现已处理二进制类名、构造方法及导航元素，新增嵌套类和 record 测试。
3. `SwingWorker.done()` 虽然运行在 Swing EDT，但不属于 IDEA 的安全模型操作上下文，范围筛选后打开编辑器曾触发 `TransactionGuard` 异常。源码导航现在通过 `Application.invokeLater(..., ModalityState.NON_MODAL)` 调度，版本令牌会丢弃过期导航；增加真实源码与后台范围切换回归测试。

最终版本全量测试和插件打包通过。最终沙箱启动时间为 `2026-10-18 22:36:20`，完成上述交互后检查该次启动以来的日志，`SEVERE`、`ERROR`、`Write-unsafe context` 条目均为 0。前面旧进程产生的错误保留在历史日志中，不代表最终版本仍有同一错误。

真实窗口截图保存在：

- `idea-plugin/build/reports/ide-live/record-frame9.png`
- `idea-plugin/build/reports/ide-live/expanded-record-frame9.png`
- `idea-plugin/build/reports/ide-live/parent-frame21.png`
- `idea-plugin/build/reports/ide-live/call-scope-frame21.png`

目前保持测试 IDEA 打开，未运行示例业务应用；录制目录设置指向上述本地样本目录，便于继续只读查看。
