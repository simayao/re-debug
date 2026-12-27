# ReDebug

[安装指南与 Codex 操作说明](docs/INSTALL-CODEX.md) · 执行 `python3 scripts/package-install-kit.py` 生成本地安装目录和整包 ZIP。

ReDebug 是一个面向 Spring Boot 应用的 IntelliJ IDEA 插件。它通过 Java Agent
录制某一次 Spring MVC 请求的 HTTP 信息、Java 方法调用轨迹、异常堆栈和耗时，
并支持在 IDEA 中离线只读调试历史快照，或通过独立的在线入口重新发送该请求。

如果 Spring Boot 进程由 IDEA 的 Debug 模式启动，使用“录制并回放”可以让回放
请求正常命中断点，从而使用 IDEA 原生的单步调试、变量查看和表达式求值能力。

> ReDebug 提供的是“请求回放 + 方法轨迹录制”，不是 JVM 时间旅行调试。
> 它不会恢复历史堆内存、数据库、缓存、消息队列或外部服务状态。

[WebStorm 场景调试](docs/webstorm-scenario-plugin.zh-CN.md)

[录制性能实机对照与复测命令](docs/recording-runtime-ab.zh-CN.md)

## 当前能力

- Claude Code 和 Codex 可通过本地 MCP 启停 IDEA 的 Spring Boot / Java Application 运行配置，并使用原生 Java 调试器设置条件断点、等待暂停、读取和修改变量、单步或安装动态快照探针。见 [AI 调试接入说明](docs/codex-idea-debug.zh-CN.md)。

- WebStorm 插件可在前端项目查看浏览器场景的页面与请求列表，并从任一请求一键跳回 IDEA 中对应的后端接口实现代码行；同时内置 MCP，让 AI Agent 以 WebStorm 运行配置启动/停止 npm 脚本（如 `npm run dev:main`），进程显示在 Run 工具窗口。见 [WebStorm 插件说明](docs/webstorm-scenario-plugin.zh-CN.md)。

- Controller 方法左侧提供 HTTP 调用按钮，可编辑请求直接发送，或通过已运行服务的 Agent 调用并记录；无需 IDEA 启动目标服务。详见[接口直接调用](docs/controller-http-invocation.zh-CN.md)。

- 界面默认中文，可在 ReDebug 顶部切换为 English；切换立即生效并记住选择，详见[界面语言说明](docs/ui-language.zh-CN.md)。
- 插件兼容范围从 IntelliJ IDEA 2023.1 开始，`since-build=231`。
- 以 IntelliJ IDEA 2023.1.5 作为最老编译基线。
- 开发运行与真实窗口验收统一使用 IntelliJ IDEA 2026；当前验收版本为 2026.2.1。编译基线与安装兼容范围保持不变。
- Java `Application` 配置支持用 R 图标选择 **ReDebug 增强**。该模式用 ReDebug Agent 启动应用，适合按次启用录制。普通 Run 和 Debug 的自动注入仍可在采集设置中配置。
- 支持 Spring Boot 2 的 `javax.servlet`。
- 支持 Spring Boot 3/4 的 `jakarta.servlet`。
- 支持单次录制，以及“开始连续录制 / 停止录制”；连续模式为并发 Spring MVC 请求独立生成录制、调用栈和变量快照。
- 记录应用方法的 `CALL_START`、`CALL_END`、`CALL_THROW` 事件和稳定调用 ID。
- 按源码行记录当时可见的参数、局部变量和受限对象快照；对象值在采集时冻结，后续修改不会改变历史帧。
- 在 `History` 中以调用图、历史调用栈、请求级帧时间轴和变量树浏览离线记录。
- 通过 `Open in IDEA Debugger
- ` 将当前快照打开到 IDEA 原生 Debug 工具窗口，使用原生 Frames、Variables 和源码定位。
- 原生会话的 `History navigation` 页支持快照 ID 跳转、前后浏览、范围与筛选；父栈层显示其最近采集值的来源。
- 按快照 ID 直接跳转，按整个请求、当前线程或当前调用前后浏览，并按类/方法、源码行筛选。
- 点击父栈层查看它最近一次已采集的变量，显示来源快照及时间差；跨线程祖先标为异步来源。
- 异常结束的调用栈帧显示红色错误图标和“异常退出”标记；时间线突出显示异常退出前的最后快照，并提供异常详情。已有异常事件的旧录制重新打开即可生效。
- 打开、刷新和阅读历史记录不访问 Agent 或业务服务，应用停止后仍可使用。
- 记录方法调用深度、线程、方法描述符、耗时和异常信息。
- 可选记录每次方法进入时的完整 JVM 调用栈。
- 记录请求方法、URL、请求头和请求体。
- 支持回放到原始地址或指定的新 Base URL。
- 支持“录制并回放”，用于在 IDEA Debug 模式下命中断点。
- 录制文件采用临时目录写入后原子重命名，避免 IDEA 读取到半成品。
- 工具窗口提供首次使用引导，可直接跳到采集设置、在线操作或本地录制列表。
- 可选传播 W3C `traceparent` 并将下游 HTTP 调用关联到上游录制；默认关闭，支持范围和限制见[交付说明](docs/recording-optimization-delivery.zh-CN.md)。

## 支持范围

| 项目 | 当前状态 |
| --- | --- |
| IntelliJ IDEA | 2023.1 及以上，发布前应逐版本运行 Plugin Verifier |
| 开发运行与窗口验收 | IntelliJ IDEA 2026，当前使用 2026.2.1 |
| 构建 JDK | JDK 17 |
| Agent 字节码 | Java 8 |
| Spring Boot 2 | 支持 Spring MVC |
| Spring Boot 3/4 | 支持 Spring MVC |
| Spring WebFlux | 暂不支持 |
| 同步 Servlet 请求 | 支持 |
| 异步线程和线程池上下文 | 支持已插桩的 Executor 提交、CompletableFuture 工厂和 Spring 执行器路径，见下方限制 |
| JVM 堆状态倒放 | 不支持 |

`until-build` 当前保持开放，以便安装到后续 IDEA 版本。但“可以安装”不等于
“已经在所有未来版本完成验证”，每次发布仍应使用 JetBrains Plugin Verifier
验证对应的 IDEA 分支。

## 快速开始

1. 构建或获取插件 ZIP：

   ```bash
   ./gradlew clean test buildPlugin
   ```

2. 在 IDEA 中打开：

   ```text
   Settings / Preferences
     -> Plugins
     -> 齿轮菜单
     -> Install Plugin from Disk...
   ```

3. 选择：

   ```text
   idea-plugin/build/distributions/idea-plugin-0.6.0-SNAPSHOT.zip
   ```

   请安装 `build/distributions` 下的完整 ZIP。`build/libs` 下的单独 JAR 缺少运行依赖，可能导致 ReDebug 窗口显示 `Nothing to show`，IDE 日志记录 `NoClassDefFoundError`。

4. 重启 IDEA。

5. 打开：

   ```text
   View -> Tool Windows -> ReDebug
   ```

6. 进入 `Settings → Capture`，在 `Application packages` 中填写业务代码包名前缀，例如：

   ```text
   com.acme.order,com.acme.shared
   ```

7. 点击 `Save settings`。选中 Spring Boot 应用对应的 Java `Application` 配置，在 IDEA 的运行工具栏或 `main` 方法旁的运行菜单中选择带 R 图标的 **ReDebug 增强**。如果需要 Java 断点，启用采集设置中的 Run/Debug 自动注入并使用 Debug 启动。

8. 切换到 `Online operations`，点击 `Discover processes` 并选择目标进程，再点击 `Check Agent` 验证连接。默认自动分配控制端口。

9. 点击 `Record next request`，再向应用发送需要录制的 HTTP 请求。可在配置中按方法、精确路径及请求头匹配。

10. 请求完成后点击 `Refresh local recordings`，选择记录并进入 `History`。刷新保留原选择，首次加载自动选择最新记录。
   在 `Snapshot ID` 输入 ID 后点击 `Jump`，或使用 `First / Previous / Next / Last` 浏览。
   展开变量树查看冻结值；选父栈层时保留时间游标，显示该层最近一次采集的状态。

11. 需要真实重新执行请求时，进入 `Online operations`，点击 `Resend HTTP request`；
    `Record + resend HTTP request` 会重新录制，IDEA Debug 启动的应用也会命中真实断点。

也可以在选中快照后点击 `Open in IDEA Debugger`。原生 Debug 窗口中的 Frames 和 Variables
展示录制数据；`History navigation` 页控制历史位置。该会话无需运行目标 JVM，不提供 Java
表达式求值、变量修改或真实继续执行。原生单步按钮暂不映射历史导航，请使用历史 Previous/Next。
同一入口也可通过 Tools 菜单或 Find Action 中的 `Open ReDebug History in IDEA Debugger` 调用。

需要更复杂的测试数据时，使用 [复杂订单调试场景](docs/complex-debug-scenario.zh-CN.md)：
包含循环、递归、异步、异常恢复、真实本地 SQL 与可计数 HTTP，并提供六场景自动录制脚本。

完整操作说明见
[中文使用指南](docs/usage-guide.zh-CN.md)。

## 构建

### 环境要求

- JDK 17 或更高版本。
- 可访问 JetBrains IntelliJ Platform 依赖仓库。
- 首次构建需要下载 IntelliJ IDEA 2023.1.5 SDK。

### 构建命令

```bash
./gradlew clean test buildPlugin
```

### 构建产物

```text
agent/build/libs/redebug-agent-0.6.0-SNAPSHOT-all.jar
idea-plugin/build/distributions/idea-plugin-0.6.0-SNAPSHOT.zip
```

通常只需要安装插件 ZIP。插件包中已经包含 `redebug-agent.jar`，不需要单独
安装 Agent。

## Spring Boot 验证程序

仓库内包含一个最小 Spring Boot 3 MVC 示例：

```text
sample-app/
```

执行以下脚本可以独立验证 Agent、控制端口、请求体捕获和方法轨迹：

```bash
scripts/test-springboot-agent.sh
```

成功时输出：

```text
PASS: Spring Boot request was recorded successfully.
```

该脚本使用业务端口 `18082` 和控制端口 `63343`。它直接加载 Agent，因此可以
用于区分“Agent 自身故障”和“IDEA 没有注入 Agent”。

在 IDEA 中启动示例后，可以执行：

```http
GET http://localhost:18082/diagnostics
```

自动注入成功时返回：

```json
{
  "redebugAgentInjected": true
}
```

可直接使用 [sample-app/requests.http](sample-app/requests.http) 完成诊断和录制请求。

## 工具窗口配置

| 配置项 | 作用 |
| --- | --- |
| `Inject recorder into Java run/debug configurations` | 是否向 Java 启动配置注入 Agent |
| `Recordings` | 录制文件保存目录 |
| `App packages` | 需要采集方法轨迹的业务包名前缀，多个值用英文逗号分隔 |
| `Replay base URL` | 回放时替换原请求的协议、主机和端口 |
| `Control port` | 手动连接时使用的控制端口；自动模式下选择进程后显示实际端口 |
| `Automatic control port` | 默认开启；每个目标 JVM 独立分配端口，通过 `Discover processes` 选择 |
| `Record method / Record path / Match header` | 仅消费匹配请求的录制资格；路径精确匹配且不含查询串 |
| `Historical source root` | 可选历史源码检出目录；与录制时启动源码指纹比较后定位 |
| `Additional sensitive names` | 附加逗号分隔名称规则，覆盖请求头、查询、JSON/表单及命名变量和对象字段 |
| `Redact JDBC parameter values` | 默认开启；SQL 文本和读取结果仍保留 |
| `Async wait (ms)` | 请求结束后等待异步任务的上限，默认 30,000 ms；超时保存部分记录，不取消业务任务 |
| `trace` | 记录方法进入/退出轨迹，开销较低 |
| `full` | 在方法进入事件中额外记录完整 JVM 栈，开销和文件体积明显增加 |

修改 Agent 相关配置后，必须重新启动目标 Spring Boot 进程。

例如 Spring Boot 监听 `8082` 时，业务请求发送到 `8082`，默认使用自动控制端口时应通过进程发现选择实际端口；关闭自动模式后，可手动设置
`63343`。目标应用启动日志应显示实际控制地址，例如：

```text
[ReDebug] Agent ready on 127.0.0.1:63343
```

## 录制文件

每次完成录制后，会生成独立目录：

```text
redebug-recordings/<时间戳-id>/
  recording.json
  calls.jsonl
  snapshots.jsonl
  interactions.jsonl
  metadata.properties
  request-headers.properties
  request-body.bin
  failure.txt
```

文件说明：

| 文件 | 内容 |
| --- | --- |
| `recording.json` | v2 清单、请求响应摘要、事件计数和截断状态 |
| `calls.jsonl` | 带 `callId`/`parentCallId` 的动态调用事件 |
| `snapshots.jsonl` | 逐行历史帧、活动调用栈和变量对象图 |
| `interactions.jsonl` | JDBC、时间等外部交互及回放值 |
| `metadata.properties` | 请求、响应、耗时、事件数量和截断状态 |
| `request-headers.properties` | Base64 编码后的请求头键值 |
| `request-body.bin` | 原始请求体字节 |
| `failure.txt` | 请求存在未处理异常时的完整异常堆栈 |

`Authorization`、`Proxy-Authorization`、`Cookie` 和 `Set-Cookie` 默认会被
替换为 `<redacted>`，回放时不会发送这些值。

保留 `metadata.properties` 和 `request-headers.properties` 用于回放。新录制只写
`calls.jsonl`，旧版 v1 录制仍可通过 `trace.jsonl` 阅读。只识别旧文件名的工具需升级。历史帧是只读记录，
不会伪造 JVM 挂起状态，也不支持表达式求值、修改变量或继续执行。

## 回放调试的含义

`Record + resend HTTP request` 的执行顺序是：

1. 通知目标 JVM 录制下一次请求。
2. 读取选中录制的 HTTP 方法、URL、请求头和请求体。
3. 将请求发送到原地址或 `Replay base URL`。
4. 目标进程处理请求并生成一份新的轨迹。
5. 如果目标进程由 IDEA Debug 启动，已有断点会正常生效。

回放结果显示在独立的 `Online operations` 标签中，刷新录制列表不会清除结果。响应预览最多读取 64 KiB 加一个检测字节，超出部分标记为截断。若录制时请求体已被截断，插件拒绝发送不完整请求，需要提高 Agent 的请求体上限后重新录制。

`Replay base URL` 支持 HTTP/HTTPS 地址及可选路径前缀，例如 `http://localhost:8080/api`；不接受查询参数、片段或内嵌凭据。回放到 `localhost`、`127.0.0.1`、`::1` 时直接连接，避免系统代理干扰本地调试。

回放不会自动恢复以下内容：

- 数据库记录和事务历史。
- Redis、本地缓存或 Session。
- 文件系统状态。
- 消息队列中的消息。
- 当前时间、随机数、UUID。
- 下游 HTTP/RPC 服务响应。
- JVM 历史堆对象和线程状态。

因此，在线重新发送 POST、PUT、PATCH、DELETE 等请求可能重复产生业务副作用。插件在发送
请求前会要求确认。`History` 只展示本地已采集数据，不执行这些操作。

### 只读调试的边界

- 快照 ID 按记录器采集顺序排列；多线程记录不表示所有线程被同时暂停。
- 行快照表示执行到该行时的值，不保证是整行执行完后的值。同一行可有多份快照。
- 父栈层展示不晚于游标的最近已采集状态；它与当前子调用不是同步快照。
- 线程 ID 缺失时显示未知，不把同名线程合并；跨线程祖先显示为异步来源。
- 只读浏览不求值、不调用 getter 或业务方法；变量展开只解析录制 JSON。
- 源码使用当前项目版本定位，历史位置以独立标记显示，无法证明与录制版本一致。
- v1 记录只能查看调用轨迹；截断、损坏和缺失数据会在浏览区提示。
- 调用图在后台布局全部调用，按可见区域绘制；历史时间轴和 ID 跳转仍可使用。
- 时间轴快捷键：`Alt+Left/Right` 前后帧、`Alt+Home/End` 首末帧、`Alt+Backspace` 返回、`Alt+G` 定位 ID 输入框。

## 已知限制

- 当前只拦截 Spring MVC `DispatcherServlet`，不支持 WebFlux。
- 上下文传播覆盖已插桩业务调用点的 `Executor.execute`、`ExecutorService.submit`、`CompletableFuture.runAsync/supplyAsync`，以及 Spring 执行器的 `execute/submit`；已验证 Spring 6.1.6 的 `@Async` 返回 `Future` 路径。
- 原始 Thread、定时任务、CompletableFuture 后续阶段和 Reactor 上下文传播尚未覆盖，不能由上述支持范围推断任意异步路径都可录制。
- 请求结束后默认最多等待异步任务 30 秒；未完成任务会使记录以 `asyncTimeout` 原因截断发布。录制超时不会中断业务任务，迟到事件不再进入历史记录。
- 单个录制默认最多跟踪 1024 个未结算异步任务，超出部分正常执行，但不追加跟踪令牌，并标记 `maxAsyncTasks`。手工加载 Agent 可用 `asyncWaitMillis` 和 `maxAsyncTasks` 调整。
- 单次模式等待异步任务或写盘时不能再次启动录制；连续模式允许其他请求独立录制。执行前取消可立即结算；正在执行的任务即使 Future 已取消，仍须实际结束或达到等待期限。
- 请求体只有在应用或框架实际读取时才能被捕获。
- 请求体默认最多保存 1 MiB。
- 单次请求默认最多记录 200,000 个方法事件。
- 不配置 `App packages` 时只录制 HTTP 信息，不进行业务方法和逐行插桩；填写业务包并重启目标应用后启用。包名按完整边界匹配，例如 `com.acme` 不会匹配 `com.acmeevil`。
- 对象快照限制深度、节点数和编码大小；只有白名单中的 JDK 容器会展开元素，自定义集合通过字段采集，不调用业务 getter、迭代器或 `toString()`。
- `full` 模式会显著增加 CPU、内存和磁盘开销，不建议长期开启。
- 关闭自动端口后，多个目标 JVM 使用同一个 `Control port` 时，后启动的控制服务无法创建；启动日志会明确报告不可用。

## 文档

- [中文使用指南](docs/usage-guide.zh-CN.md)
- [架构说明](docs/architecture.md)

## 安全说明

录制结果可能包含请求参数、业务数据和异常信息。不要把生产环境录制文件直接
提交到 Git、发送到公开 Issue 或上传到不受信任的平台。建议只在本地开发和
受控测试环境使用。默认规则匹配 password、secret、token、authorization、cookie、credential；
可补充业务名称。脱敏覆盖查询参数、UTF-8 JSON/表单、请求头、命名变量及对象字段；
没有字段名的字符串、方法入口 argN、返回值、异常文本、原始 SQL、结果集和其他类型请求体仍可能包含敏感内容。
查询或正文被脱敏后会标记，在线重发会拒绝发送占位符。

## 0.3.0 调试增强

- `Step over / Step out` 跳过子调用或定位父调用下一份已采集状态，不恢复目标 JVM；跨线程因果来源不能当作物理父栈返回。
- `Next exception` 定位下一次失败调用的最后一份已采集快照；异常事件本身没有行快照时保留这一边界。
- 在原只读面板展开 `Filters and debug navigation` 后，可使用新增导航和筛选；该区域可滚动，避免窄工具窗口挤占历史数据。
- 输入变量名后 `Next change` 在同一次调用内查找该变量的下一次已采集变化；`Captured differences` 对比前一份快照，缺失值显示未采集。
- 变量按快照文件偏移后台读取，每份录制缓存最多 64 行、8 MiB 编码数据；旧视图结果不会覆盖新游标。打开后需保留本地录制文件。
- 启动时保存最多 64 KiB 源码指纹；旧记录、缺失或部分指纹保持未经验证提示。源码匹配仅证明与启动时检出内容一致，不能证明编译输入一致。
- JDBC 补齐 clearParameters 与常用单参数标量 getter 采集，不主动调用 getter，不读取额外行；批处理与完整结果集模拟尚未提供。

实现与验收记录见 [0.3.0 增强交付](docs/enhancements-0.3.0.zh-CN.md)。

界面布局与最新验收见 [UI 优化记录](docs/ui-refresh.zh-CN.md)。

## 多 Spring Boot 服务

在 `Settings → Connection & filters` 保持 `Automatic control port` 启用，重新从 IDEA 启动各个 Spring Boot 配置。
在 `Online operations` 中同时查看服务名、模块、PID、控制端口、启动类和录制状态；支持多选后录制或取消等待，也可使用 `Record all services` / `Disarm all services`。
在线页可见时每 5 秒刷新，离开在线页即停止轮询。“录制下一个请求”和“录制所有服务”仍是单次模式；选择一个或多个服务后点击“开始连续录制”可持续采集匹配请求，点击“停止录制”停止接收新请求并等待已有录制完成。
录制列表、搜索及请求详情展示来源服务，旧记录显示 `Unknown service`。完整使用和验收见 [多服务监听说明](docs/multi-service-monitoring.zh-CN.md)。


### 启动性能（0.5）

业务增强合并为单次 ASM 管线，并新增源码指纹缓存、启动配置/模块覆盖与可选轻量启动。大型项目可在 Settings → Capture 将 Startup instrumentation 设为 `lazy`，在首次录制前自动完成增强准备。默认 `eager` 保留立即增强行为。

性能数据、使用方式与验收边界见 [启动性能优化交付](docs/startup-performance-delivery.zh-CN.md)。


## 连续录制与并发请求（0.6）

在 `Online operations` 选择一个或多个服务，点击“开始连续录制”；停止时点击“停止录制”。停止后正在执行、等待异步任务或排队写盘的录制继续完成。每个匹配请求保存一份独立历史，可在“刷新本地录制”后查看。

`Settings → Capture → 并发录制上限` 默认 64（1–1024），包括采集、异步等待及待写盘的录制；满额时默认跳过录制并计数，业务请求继续执行。在“录制限制”中选择等待可提高覆盖率，默认等 5000 ms，0 表示无限等待。等待可能增加业务延迟；等待线程被中断会计入状态中的“等待中断”。写盘失败会显示错误并停止接收新录制。新版本需重启目标 JVM 加载更新后的 Agent。

使用、容量边界和验证证据见[连续录制说明](docs/continuous-recording.zh-CN.md)。


## 录制资源与历史分析优化

设置中的“录制限制”支持容量策略、512 MiB 默认总缓冲预算、256 MiB 最小剩余磁盘空间，以及默认关闭的自动保留策略。支持收藏保护、批量删除预览、快照索引、后台调用图布局、方法筛选与行抽样。分析页提供最慢调用、异常路径及两份录制对比；已有追踪 ID 可用于筛选跨服务录制，诊断导出仅包含白名单状态指标。

使用、配置默认值与验收边界见[优化执行与交付](docs/recording-optimization-delivery.zh-CN.md)。
