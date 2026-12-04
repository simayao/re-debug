# 0.3.0 增强实现与验收

交付日期：2026-10-21。版本：`0.3.0-SNAPSHOT`。本批对应插件提升评估中的七个方向及仓库整理。

## 已实现

| 方向 | 交付行为 | 主要实现 |
| --- | --- | --- |
| 精准录制 | 方法、精确 URI 路径、指定请求头共同匹配；无关请求不消费录制资格。录制并重发使用独立关联 ID，失败时撤销尚未开始的录制 | `RequestFilter`、`Recorder`、`AgentControlClient`、`RequestReplayer` |
| 多进程连接 | 自动分配控制端口；以运行配置名称和 PID 发现、选择实例。状态包含协议、Agent 版本、PID、实例 ID 和能力。Agent 在变更状态前校验实例 ID；端口冲突不会再误报 ready | `ControlServer`、`AgentEndpoint`、`AgentInjectionSupport` |
| 可配置脱敏 | 共用名称规则覆盖请求头、查询参数、UTF-8 JSON/表单、命名变量及对象字段；JDBC 参数默认不保存原值。查询或正文被脱敏后标记，在线重发拒绝发送占位符。注入日志不打印含 token 的 VM 参数 | `RedactionPolicy`、`RequestCapture`、`CapturedValueSnapshot`、`JdbcCapture` |
| 源码版本对应 | 启动时保存受限源码 SHA-256、相对路径及可获取的 Git HEAD；记录 Agent 版本。当前源码不同则打开声明并提示差异；可选择历史源码检出目录，验证指纹后定位 | `LaunchSources`、`SourceResolver`、`source-files.properties` |
| 历史排错导航 | 跳过子调用、跳出到同线程父调用的下一份快照、定位下一次失败调用；按变量名查找同一次调用内的下一次已采集变化；对比同次调用的前后快照 | `HistorySession`、两个历史查看器 |
| 大记录读取 | 启动时索引快照元数据及 UTF-8 文件偏移，变量按需后台读取。每份记录缓存最多 64 行及 8 MiB 编码数据；加载时校验行摘要，文件变化和丢失明确显示不可用 | `SnapshotVariables`、`RecordingRepository` |
| JDBC 链路 | 接入 clearParameters、setNull 及常见多参数 setter；记录应用实际调用的单参数标量 ResultSet getter，不主动推进游标或读取额外行 | JDBC Advice 与真实 H2 子进程测试 |

原只读工具窗口的筛选与扩展导航位于 `Filters and debug navigation` 中，默认折叠，并限制展开区域高度；原生 Debug 窗口的 `History navigation` 页提供相同的历史查询能力。变量、差异和筛选的文件读取在后台执行，迟到结果按游标版本丢弃。

## 使用变化

1. 更新插件 ZIP，重启 IDEA，再重启需要采集的 Java 进程。
2. 默认启用 `Automatic control port`。在 `Online operations` 点击 `Discover processes`，选择目标后通过 `Check Agent` 核对 PID、版本及连接状态。手动端口模式仍可用。
3. 普通录制可填写方法、精确路径及请求头筛选。路径不含查询和片段；空值表示任意。录制并重发自动关联，不继承普通筛选。
4. 可在 `Additional sensitive names` 补充业务字段名。默认包含 password、secret、token、authorization、cookie、credential，按名称包含关系匹配。
5. 指定 `Historical source root` 时，填写与录制相对应的项目检出根目录；源码路径需留在该目录内。
6. 历史浏览依赖原始本地录制文件。打开后移动、覆盖或删除快照文件会使尚未载入的变量不可用。

手工加载 Agent 时应显式提供控制 token；未提供时使用随机值。进程发现文件不保存 token。自动注入的 token 由项目本地配置传递，日志仅显示配置摘要。

## 自动验证

```sh
JAVA_HOME=$(/usr/libexec/java_home -v 17) ./gradlew --offline :agent:test :idea-plugin:test buildPlugin
JAVA_HOME=$(/usr/libexec/java_home -v 17) scripts/test-springboot-agent.sh
JAVA_HOME=$(/usr/libexec/java_home -v 17) python3 scripts/test-complex-scenario.py --skip-build
JAVA_HOME=$(/usr/libexec/java_home -v 17) python3 scripts/test-multi-process.py
```

Gradle 测试结果为 Agent 52 项、插件 42 项，共 94 项，失败、错误和跳过均为 0。对应报告在各模块 `build/test-results/test` 与 `build/reports/tests/test`。

新增与扩展验证包括：

- 控制服务绑定失败、身份不匹配时不改变录制状态、协议与进程元数据、精确方法/路径/关联 ID 筛选。
- 两个真实 Spring Boot JVM 同时运行，以不同自动端口发现；将旧实例 ID 发往另一实例时返回 409，目标保持 idle。无关 GET 和无关联 POST 保持 armed，匹配请求恰好生成一份有快照的记录。
- 逐文件检查查询、命名局部变量、自定义头及 SQL 参数测试值不泄漏；嵌套 JSON、表单、编码参数名及损坏 JSON 的脱敏；脱敏记录在发送前被拒绝。
- 同调用变量变化与差异、历史跨调用导航、异步因果来源边界、源码指纹不匹配时的降级。
- UTF-8 偏移、CRLF、无末尾换行、缓存淘汰、快照内容变化与文件缺失；真实原生变量树异步加载，并验证发布版本。
- 真实 H2 插桩确认参数清理和 SQL NULL 行为；原生及 Swing 历史浏览在目标 JVM 退出后不增加数据库或 HTTP 副作用。

真实 Spring Boot 集成脚本通过。六个复杂订单场景通过，共录制 6 次请求、1330 份快照、7 个线程 ID；最终保留 3 条已提交订单。脚本已修正旧 Agent 路径硬编码，Agent 版本读取自 Gradle，示例应用版本读取自 Maven。

本机 20 万事件、19 万快照样本的一轮结果：原查看器加载 640.9 ms；原生查看器加载 447.1 ms，首个上下文 30.1 ms，平均跳转 15.2 ms。原生测试采样的已使用堆约 181.2 MiB。该值不是峰值内存或完整窗口绘制时延，也不作为跨环境性能保证。

## 格式及边界

录制格式保持 schema v2，并保留 v1 兼容读取。v2 清单新增 Agent 版本、请求脱敏及截断状态；可选 `source-files.properties` 保存启动源码参照。缺少新字段的旧记录仍可浏览。

源码指纹只证明与启动时的检出内容一致，不能证明编译输入一致。指纹索引最多 64 KiB，扫描最多 10000 个 Java 文件；索引被截断、同名类型有歧义、外部源目录、生成代码和旧录制都可能没有可靠源码参照。未匹配时保持未经验证提示。

名称规则不能识别任意无名称字符串、方法入口 argN、返回值、异常文本、原始 SQL、位置型结果列及其他正文格式中的敏感信息。SQL 文本与实际读取的结果仍保留，JDBC 批处理和完整结果集模拟不在本批范围。截断/未采集值的差异只能表示可见部分，不代表对象完整状态变化。

控制发现与录制文件基于本地共享目录，不支持远程目标。历史命令只查询已采集数据；真实 F7/F8/Resume 仍不映射为历史执行。

## 参考资料整理

原来散落根目录的 1144 个 Spring Boot 插件解包文件（含 1046 个 class）已归档至
`reference/spring-boot-plugin-233.15619.7.zip`。归档前后逐文件比对字节，原路径和 SHA-256 清单单独保留。
构建未引用这些资料；根目录不再混入参考插件的类和资源。详见 [参考目录说明](../reference/README.md)。

## 兼容验证

最终历史 UI 构建使用 Plugin Verifier 1.411，离线检查 IC-231.9392.1（2023.1.5）与 IU-262.9437.185（2026.2.1），两者均为 Compatible，无二进制兼容问题。报告目录为 `idea-plugin/build/reports/verifier-0.3.0-final`。报告仍有基线平台的弃用、计划移除、实验性及内部 API 提示，不表示所有未来分支均已验证。

Verifier 使用本机 SDK 及 `-missing-layout-classpath-file ignore`；未配置兼容问题忽略规则。Gradle Verifier 任务曾因离线缓存缺少 ant-launcher 而无法配置，因此直接运行已缓存的官方 CLI 完成同一制品检查。

## IDEA 2026 真实窗口验收

按本次确认，开发运行和真实窗口验收统一使用 IDEA 2026，当前为 2026.2.1（IU-262.9437.185）。
安装兼容范围仍从 231 开始，编译 SDK 仍为 2023.1.5；231 保留自动测试及二进制兼容检查，不再要求其窗口验收。

通过 computer-use 在独立 262 沙箱中，对真实订单录制 `20261020-223934-764-7528ae63` 的 303 份快照完成：

- 原生 Debug 的 Threads & Variables 展示调用栈和冻结变量；快照 #170 的 runningTotal 为 0，Next change 定位到 #183 的 11800。
- 跳转 #235，runningTotal 为 67500，差异面板显示 #234 → #235 的 41700 → 67500；历史步出跳到同线程父调用后续快照。
- 在 #235 选择父调用 #22，游标保持 #235，变量切换为父调用最近已采集状态；展开 this，显示 repository、carrier 和 workers。
- 同时启动真实 Java Debug 配置 ReDebug Coexist，并暂停该 JVM。历史导航从 #235 前进到 #237，停止历史会话后重新打开到首份快照 #2；真实 Java 会话仍显示 Resume，调用栈仍停在 System.nanoTime。
- 手动恢复真实 Java 会话后显示 Pause，GET /ping 返回 pong。此项验证运行/暂停隔离；不代表所有断点类型、求值器或调试扩展均已逐项验证。

截图和可访问性状态在 `idea-plugin/build/reports/enhancements-ui`，主要证据为 `262-next-change183`、
`262-jump235`、`262-step-out`、`262-parent235`、`262-expanded-parent235`、`262-coexist-history-next`、
`262-coexist-history-stopped`、`262-coexist-history-reopened`、`262-coexist-real-frames-paused` 和 `262-coexist-real-resumed`。
其中父栈截图已确认观察 call #22；该次辅助功能树偶尔为空，以实际截图核对。

早期 231 焦点失败、262 停在 Console，以及误选旧性能样本的尝试均不计入通过结果。
最终 262 验收改用仅含目标录制的目录，并核对录制 ID、303 份快照和游标，避免混用不同会话。

本批代码实现、94 项自动测试、两真实 JVM 录制隔离、Spring Boot/复杂订单集成、双版本二进制检查及上述 2026 窗口检查已完成。

## 制品标识

插件：`idea-plugin/build/distributions/idea-plugin-0.3.0-SNAPSHOT.zip`。

SHA-256：`afa47d98a611a2a0a158c08896dabbcf896091b00f0888db20a507ea4715c49e`（2026-10-22 UI 优化后的当前包）。

2026-10-21 验收时两个沙箱中的历史 UI 类与当时制品一致。2026-10-22 UI 更新后重新打包、运行全部测试和双版本 Verifier；当前安装包和界面变化见 [UI 优化记录](ui-refresh.zh-CN.md)。
