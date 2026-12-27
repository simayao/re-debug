当前多服务版本为 `0.4.0-SNAPSHOT`，新增服务状态表、多选与批量控制。详见 [多服务监听说明](multi-service-monitoring.zh-CN.md)。

# ReDebug 中文使用指南

## 0.3.0 更新说明

默认启用自动控制端口。目标应用启动后，在 `Online operations` 点击 `Discover processes`，按运行配置名称和 PID 选择目标，再点击 `Check Agent`。关闭 `Automatic control port` 后可沿用本文后续固定端口示例。选择过的实例失效时需重新发现。

录制筛选支持 `Record method`、`Record path` 和 `Match header`；均为空时仍录下一次 MVC 请求。`Record + resend HTTP request` 自动使用独立关联 ID，不受普通录制筛选影响。查询或正文被脱敏的记录不能直接重发。

历史浏览新增 `Step over`、`Step out`、`Next exception`、变量 `Next change` 和 `Captured differences`。所有位置都指向已采集快照；变量变化比较限定同一次调用。

`Historical source root` 可指定另一份源码检出目录。指纹以启动时源码为参照，源码不同会提示并停止将历史行标为精确位置；编译版本始终未验证。

具体能力和边界见 [增强交付说明](enhancements-0.3.0.zh-CN.md)。


本文说明如何安装、配置和使用 ReDebug，在 IntelliJ IDEA 中录制一次
Spring Boot 请求，在请求完成后离线只读调试，或选择在线重新发送请求。

## 1. 使用前确认

当前版本适合以下场景：

- 应用是 Spring Boot。
- Web 层使用 Spring MVC。
- 请求最终进入 `DispatcherServlet`。
- 应用通过 IDEA 的 Java Run 或 Debug Configuration 启动。
- 希望离线查看一次请求的调用栈、源码行、冻结变量、异常和耗时。
- 希望重新发送同一 HTTP 请求，并用 IDEA 原生断点继续调试。

以下场景当前不适用：

- Spring WebFlux 或纯 Reactor HTTP 服务。
- 希望恢复历史 JVM 堆状态并从历史指令位置继续执行。
- 希望自动恢复数据库、缓存、消息队列或外部服务的历史状态。
- 需要完整追踪所有异步线程、线程池和 Reactor 调度器。

## 2. 构建插件

在项目根目录执行：

```bash
./gradlew clean test buildPlugin
```

成功后生成：

```text
idea-plugin/build/distributions/idea-plugin-0.5.1-SNAPSHOT.zip
```

插件 ZIP 内已经打包 Java Agent，不需要单独安装：

```text
idea-plugin/lib/redebug-agent.jar
```

如果只修改了文档或已经拿到插件 ZIP，可以跳过构建步骤。

## 3. 安装插件

1. 打开 IntelliJ IDEA。
2. 进入 `Settings`；macOS 上也可能显示为 `Preferences`。
3. 进入 `Plugins`。
4. 点击插件页面顶部的齿轮按钮。
5. 选择 `Install Plugin from Disk...`。
6. 选择以下文件：

   ```text
   idea-plugin/build/distributions/idea-plugin-0.5.1-SNAPSHOT.zip
   ```

7. 根据 IDEA 提示重启。

安装完成后，通过以下菜单打开工具窗口：

```text
View -> Tool Windows -> ReDebug
```

## 4. 配置工具窗口

进入 `Settings` 页签配置录制。设置分为 `Capture`、`Connection & filters` 和 `Privacy`，与 `Recordings` 历史浏览分开；窄窗口中的操作栏自动换行，录制列表与历史区域上下排列。

### 4.1 Inject recorder into Java run/debug configurations

保持勾选后，插件会向 IDEA 启动的 Java 进程增加：

```text
-javaagent:/.../redebug-agent.jar=...
```

如果取消勾选，后续启动的 Java 进程不会加载录制 Agent。

该设置不会动态修改已经运行的进程。修改后需要停止并重新启动 Spring Boot 应用。

### 4.2 Recordings directory

录制文件的保存目录。默认位于当前项目：

```text
<项目目录>/redebug-recordings
```

可以点击 `Browse` 选择其他目录。

录制内容可能包含敏感业务数据，建议使用本地、不自动同步、不提交 Git 的目录。

### 4.3 Application packages

填写需要记录方法轨迹的业务包名前缀。多个包使用英文逗号分隔：

```text
com.example.order,com.example.payment,com.example.shared
```

建议至少填写应用的根包：

```text
com.example
```

留空时仍可录制 HTTP 请求，但不会对业务方法和源码行插桩。填写后需要重启目标应用。
包名按完整边界匹配：`com.example` 包含它的子包，但不会包含 `com.exampleother`。
JDK、Agent 和插桩依赖始终被排除，即使手动填写其包名也不会启用。

不要填写：

```text
java
org.springframework
org.apache
```

范围过大会明显增加启动时间、请求耗时、内存使用和轨迹文件体积。

### 4.4 Replay base URL

默认留空。留空时，回放请求发送到录制时的原始 URL。

如果录制地址是：

```text
http://localhost:8080/api/orders?id=100
```

并设置：

```text
http://localhost:9090
```

回放地址会变成：

```text
http://localhost:9090/api/orders?id=100
```

它适合将录制请求回放到另一个本地端口或测试环境。

### 异步等待与记录状态

`Async wait (ms)` 控制 HTTP 请求结束后等待异步任务的时间，默认 `30000`，可配置范围为 `100` 到 `3600000` 毫秒。保存后需要重启目标应用。调试异步线程时，可提高该值，避免长时间停在断点导致记录提前截断。

任务正常结束、提交被拒绝或执行前被取消后，Agent 会结算等待计数。任务已经开始执行时，Future 的取消结果并不代表业务代码已经结束，因此仍等待任务退出或超时。超时后保存带 `asyncTimeout` 的部分记录；业务任务继续按原来的应用逻辑运行，迟到事件不再写入该记录。

控制状态中，`recording` 表示请求正在录制，`waiting` 表示请求已结束但还有异步任务，`writing` 表示正在保存，`idle` 表示可以再次录制。等待或写入期间不能开始另一份录制。发布后点击 `Refresh local recordings` 查看，`Details` 显示截断原因以及被拒绝、取消、超时和未跟踪的任务数量。

若状态为 `failed`，`lastError` 会说明写入错误，最近成功记录保持不变。处理目录权限或磁盘问题后点击 `Stop recording` 确认错误，再重新录制；更改输出目录配置需要重启目标应用。`Stop recording` 不会终止正在执行的业务任务。

支持已插桩调用点的 Executor 提交、CompletableFuture `runAsync/supplyAsync` 工厂，以及 Spring 执行器的 `execute/submit`。已经验证 Spring 6.1.6 的 `@Async` 返回 `Future` 路径。原始 Thread、定时任务、CompletableFuture 后续阶段及 Reactor 尚未自动传播上下文；未实际执行的任务、手工取消的原始 FutureTask 或第三方丢弃队列，会通过超时策略发布部分记录。

### 录制限额与后台保存

`maxEvents` 是方法事件、快照和交互事件的合计上限。`maxRecordingBytes` 限制发布目录中文件内容的总字节数；调用事件只写入 `calls.jsonl` 并计费一次。事件按实际 UTF-8 字节计费，超限后停止采集，记录中保留 `maxEvents` 或 `maxRecordingBytes` 原因，已开始调用可能缺少结束事件。

请求体的有效上限为 `min(maxBodyBytes, maxRecordingBytes / 4)`，另外保留 256 KiB 用于元数据和异常摘要。URL 最多 4096 字符，方法最多 64 字符，请求头使用 8192 的字符及编码开销预算，并限制头名称/值数量。异常文件保存有界摘要和最多 64 个堆栈帧，交互最多 100 个字段、每项最多 4096 字符。截断请求 URL、请求头或请求体后，插件会拒绝回放，避免发送不完整请求。

保存由单个后台线程执行，连续模式下排队写入的记录也占用并发名额。满额默认跳过录制，可选等待。队列满或磁盘写入失败会进入 `failed`，不会把半成品作为成功记录。正常退出时最多等待后台保存 5 秒；强制终止 JVM 或文件系统长时间无响应时，仍可能留下隐藏临时目录。字节限额不是 JVM 堆占用的精确上限，性能基线尚待测量。

### 4.5 Control port

插件通过本地回环地址与目标 JVM 通信：

```text
http://127.0.0.1:<Control port>
```

默认端口：

```text
63343
```

它不是 Spring Boot 的 `server.port`。例如业务服务运行在 `8082`，控制端口仍然
可以使用 `63343`：

```text
业务请求: http://localhost:8082/...
控制请求: http://127.0.0.1:63343/...
```

正确配置需要同时满足：

1. 端口是 `1` 到 `65535` 之间的有效端口。
2. 该端口没有被其他进程占用。
3. 在启动 Spring Boot 之前先点击 `Save settings`。
4. 保存后必须重新 Run 或 Debug 目标应用。
5. 目标应用启动日志显示相同端口：

   ```text
   [ReDebug] Agent ready on 127.0.0.1:63343
   ```

可以在 macOS/Linux 终端检查端口：

```bash
lsof -nP -iTCP:63343 -sTCP:LISTEN
```

正常情况下应看到监听该端口的 Java 进程。如果没有任何输出，说明 Agent 没有
运行，修改为其他端口通常也不能解决问题，应先检查 Agent 是否成功注入。

如果同时启动多个被录制的 Spring Boot 进程，每个进程必须使用不同端口，否则
只有第一个 Agent 能成功启动控制服务。

### 4.6 trace 与 full

`trace` 模式：

- 记录方法进入、正常退出和异常退出。
- 记录调用深度、线程、方法描述符和耗时。
- 可以根据 `ENTER` 和 `EXIT` 事件重建调用树。
- 性能和磁盘开销相对较低。
- 推荐作为默认模式。

`full` 模式：

- 包含 `trace` 的全部内容。
- 每次方法进入时额外调用 `Thread.getStackTrace()`。
- 可以看到当时完整的 JVM 调用栈。
- CPU 和文件体积会显著增加。
- 仅建议短时间诊断复杂问题。

完成配置后点击 `Save settings`。

## 5. 启动 Spring Boot 应用

保存设置后，停止旧进程，并通过 IDEA 重新 Run 或 Debug 应用。

启动日志中应出现类似信息：

```text
[ReDebug] Agent ready on 127.0.0.1:63343
```

如果需要使用断点调试，请使用 IDEA 的 `Debug` 按钮启动，而不是普通 `Run`。

### 使用仓库内示例验证 Agent

仓库中的 `sample-app` 是一个最小 Spring Boot 3 MVC 程序。执行：

```bash
scripts/test-springboot-agent.sh
```

脚本会自动：

1. 构建 fat Agent JAR。
2. 构建并启动 Spring Boot 示例。
3. 检查 `63343` 控制端口。
4. 武装下一次请求。
5. 请求 `POST /filelist`。
6. 检查录制目录和 `FileListService` 方法轨迹。

成功时显示：

```text
PASS: Spring Boot request was recorded successfully.
```

如果该脚本成功，但通过 IDEA 启动时没有 `[ReDebug] Agent ready`，说明 Agent
本身正常，问题集中在 IDEA Run Configuration 的自动注入环节。

在 IDEA 中测试自动注入：

1. 将 `sample-app/pom.xml` 作为 Maven 项目导入。
2. 在 ReDebug 中设置：

   ```text
   App packages: com.github.redebug.sample
   Control port: 63343
   ```

3. 点击 `Save settings`。
4. 通过 `ReDebugSampleApplication.main()` 左侧的运行图标创建并启动
   `Application` 配置，不要使用 Maven `spring-boot:run`。
5. 打开并执行 `sample-app/requests.http` 中的 `/diagnostics` 请求。

成功注入时响应包含：

```json
{
  "redebugAgentInjected": true
}
```

如果返回 `false`，说明当前启动方式没有经过插件的 Java 启动参数补丁。

## 6. 录制一次请求

1. 确认 Spring Boot 应用已经启动。
2. 在 ReDebug 工具窗口进入 `Online operations`，点击 `Record next request`。
3. 状态区域应显示 Agent 已进入 `armed` 状态。
4. 立即发送需要录制的目标请求。
5. 请求完成后，Agent 自动退出录制状态。
6. 点击 `Refresh local recordings`。
7. 在录制列表中选择最新记录。

“下一次请求”是字面含义。点击按钮后，任何先到达 Spring MVC 的请求都可能被
录制，包括：

- 浏览器自动刷新。
- 前端轮询请求。
- 健康检查。
- Actuator 请求。
- IDE HTTP Client 中其他并发请求。

有轮询或健康检查时，建议填写方法和精确路径筛选，再点击 `Record next request`。

## 7. 查看录制结果

录制列表中的每一行包含：

- 开始时间。
- HTTP 方法。
- HTTP 响应状态码。
- 原始请求 URL。

选择记录后默认使用 `History`，无需启动目标应用或连接 Agent。本地刷新也不访问网络。

`Recordings` 页顶部搜索框按方法、URL、日期或录制 ID 筛选。宽面板中列表与历史左右排列，窄面板中上下排列；`Call graph` 独立显示调用图。`Changes` 页签在后台加载当前调用的前后快照差异，避免弹窗遮挡变量。

### 7.1 时间轴与直接跳转

- 时间轴显示快照 ID、相对时间、线程身份、方法和源码行。
- 在 `Snapshot ID` 输入 ID 后点击 `Jump`，立即定位该快照，无需执行前序代码。
- 用 `First / Previous / Next / Last` 浏览，在 `REQUEST / THREAD / CALL` 中切换范围。
- `Class / method` 支持按名称片段筛选，`Line` 按行号筛选；同一行的多次执行分别保留。
- ID 不存在时保留原位置；有效 ID 被筛选隐藏时，跳转会清除筛选并切换整个请求范围。
- `Back` 返回上一个游标位置。快捷键为 `Alt+Left/Right`、`Alt+Home/End`、`Alt+Backspace`，`Alt+G` 聚焦 ID 输入框。
- `Cancel loading` 可取消解析或筛选；切换记录后旧任务结果不会覆盖新记录。

### 7.2 选择栈层并阅读变量

点击时间轴改变时间游标。点击调用栈层只改变观察层，时间游标保持不动。变量区显示来源快照 ID、采集时间、行号和与游标的时间差。

父调用的变量使用不晚于游标的最近一次快照，标为 `Latest previously captured state`。它不是父调用在子调用当前时刻的同步状态；子调用可能修改了父调用持有的对象。未采集时明确显示缺失，不使用未来快照补全。

行快照是在执行到该行时采集，不保证是整行执行完后的状态。循环与递归使用不同的快照 ID、调用 ID 区分。多线程的全局顺序仅代表采集顺序，不表示同时挂起。

跨线程父调用及其祖先显示为 `async origin (causal)`，表示任务来源，不代表当前线程的物理调用栈。旧记录缺少线程 ID 时显示未知，不根据相同线程名合并。

变量树只展开录制 JSON，不加载业务对象或调用 getter、`toString()`。`null`、未采集、对象引用、字段不可访问和采集截断分别显示。只读模式不支持求值、修改目标变量或继续执行。

### 使用 IDEA 原生 Debug 窗口

1. 在 ReDebug 中打开录制，选择需要查看的快照，点击 `Open in IDEA Debugger`。
   也可使用 Tools 菜单或 Find Action 中的 `Open ReDebug History in IDEA Debugger`。
2. 在 Debug 工具窗口选择 `Debugger`，通过原生 `Frames` 选择栈层，通过 `Variables` 展开冻结变量。
3. 在 `History navigation` 页输入快照 ID 后点击 `Jump`，或使用 `First / Previous / Next / Last / Back`；范围可选择请求、线程或调用，支持按方法与行号筛选。
4. 父栈层只切换观察调用，不改变时间游标。变量树中的 `ReDebug historical state · read-only` 分组显示游标、数据来源、采集时间差、源码解析情况和录制诊断。
5. 跨线程祖先单列为 `Async origins · historical causal chain`，表示历史因果来源。它不代表当前时刻真实挂起的另一条线程。
6. `Stop` 或关闭历史标签结束该历史会话。再次打开同一录制默认定位已有历史会话；不同录制的游标独立。

历史会话名称含 `ReDebug History · Read-only`。源码按当前工程版本定位；缺少源码时仍能阅读录制变量。父层展示的是不晚于游标的最近一次已采集数据，不能保证其对象与游标时刻完全同步。

本版本通过历史导航操作移动位置。原生 `Resume / Step Into / Step Over / Step Out / Run to Cursor` 不执行业务代码；表达式求值、Watches 求值、Set Value 和 Drop Frame 不提供对应能力。需要真实重发请求时使用独立的 `Online operations`。


### 7.3 源码与不完整记录

源码用当前项目解析，历史位置有独立标记。当前记录没有源码指纹，因此即使行号匹配，也不能证明与录制版本相同。缺类、缺方法或行号失效时仍可阅读快照，并显示导航降级说明。

浏览区列出录制截断、损坏行、重复 ID、缺失调用等诊断。v1 记录只有方法轨迹，没有逐行变量快照。调用图最多显示 2000 个调用，时间轴和 ID 跳转仍覆盖全部已加载快照。

## 8. 在线重新发送请求

1. 在录制列表中选择一条记录。
2. 根据需要填写 `Replay base URL`。
3. 进入 `Online operations`，点击 `Resend HTTP request`。
4. 阅读副作用警告。
5. 确认后，插件重新发送 HTTP 请求。
6. 响应状态码和前 64 KiB 响应体显示在 `Online operations`。

回放时不会发送以下已脱敏请求头：

```text
Authorization
Proxy-Authorization
Cookie
Set-Cookie
```

如果目标接口需要登录态或 Token，回放可能返回 `401` 或 `403`。当前版本需要在
目标环境使用不依赖这些请求头的测试入口，或后续实现可控的凭据替换功能。

## 9. 录制并回放调试

此流程会真实重新执行业务请求。离线阅读历史变量使用第 7 节的只读调试。

1. 在业务代码中设置 IDEA 断点。
2. 使用 IDEA `Debug` 启动 Spring Boot 应用。
3. 等待应用启动完成。
4. 在 ReDebug 中选择一条已有录制。
5. 进入 `Online operations`，点击 `Record + resend HTTP request`。
6. 确认副作用警告。
7. 插件先通知 Agent 录制下一次请求，再发送回放请求。
8. 回放请求进入目标业务代码后，IDEA 原生断点应正常命中。
9. 使用 IDEA 的 Step Over、Step Into、Variables、Watches 和 Evaluate Expression。
10. 请求完成后，ReDebug 会生成一条新的录制，可用于对比两次执行轨迹。

这不是从历史执行位置继续运行，而是把历史 HTTP 输入重新发送给一个当前正在
运行、可被 IDEA 调试器控制的 JVM。

## 10. 录制目录说明

目录结构：

```text
redebug-recordings/
  20260719-210000-123-a1b2c3d4/
    recording.json
    calls.jsonl
    snapshots.jsonl
    interactions.jsonl
    metadata.properties
    request-headers.properties
    request-body.bin
    calls.jsonl
    failure.txt
```

### recording.json / calls.jsonl / snapshots.jsonl

v2 清单保存格式版本、请求响应摘要和截断状态。调用事件包含 `callId`、`parentCallId`、线程 ID 和事件序号；快照包含 `snapshotId`、调用 ID、行号、活动调用引用和冻结变量。`interactions.jsonl` 保存已采集的外部交互；只读浏览不重新执行这些交互。

### metadata.properties

包含：

- 录制格式版本。
- 录制 ID。
- 请求开始时间。
- 请求总耗时。
- HTTP 方法和 URL。
- HTTP 响应状态码。
- 方法事件数量。
- 请求体或轨迹是否被截断。
- 是否存在未处理异常。

### request-headers.properties

请求头名称和值使用 URL-safe Base64 保存，避免特殊字符破坏 Properties 格式。

敏感请求头会保存为 `<redacted>`。

### request-body.bin

应用实际读取到的原始请求体字节。

默认上限为 1 MiB。超过上限后，文件只保留前 1 MiB，并在元数据中标记：

```text
request.body.truncated=true
```

### calls.jsonl（旧版 v1 为 trace.jsonl）

JSON Lines 格式，每一行是独立方法事件。它适合：

- 流式读取。
- 使用 `rg`、`jq` 或日志工具检索。
- 后续导入调用树或可视化工具。

### failure.txt

只有请求处理抛出未处理异常时才存在，内容是完整 Java 异常堆栈。

## 11. 常见问题

### 点击录制后提示无法连接 Agent

检查：

1. 修改配置后是否重新启动了 Spring Boot。
2. 启动日志是否包含 `[ReDebug] Agent ready`。
3. `Control port` 是否被其他进程占用。
4. 是否通过 IDEA 的 Java Run/Debug Configuration 启动。
5. `Inject recorder into Java run/debug configurations` 是否勾选。

`Refresh local recordings` 只读取本地目录，不查询 Agent。需要检查在线状态时，进入 `Online operations` 点击 `Check Agent`。目标应用停止后，已有录制仍可只读浏览。

### Agent 返回 403

工具窗口配置和目标 JVM 使用的控制 Token 不一致。常见原因是目标进程启动后
IDEA 工作区配置发生变化。

停止目标应用并重新启动即可让插件和 Agent 使用同一配置。

### 点击录制后没有生成记录

检查：

1. 请求是否进入 Spring MVC，而不是 WebFlux。
2. 请求是否在点击 `Record next request` 之前已经发送。
3. 是否有健康检查或轮询抢先成为“下一次请求”。
4. 目标应用是否仍然运行。

### 有请求记录，但没有业务方法轨迹

检查 `App packages` 是否与实际 Java 包名一致。

例如业务类是：

```text
com.example.order.application.OrderService
```

建议配置：

```text
com.example.order
```

### request-body.bin 为空

可能原因：

- GET 请求本来没有请求体。
- 控制器或框架没有读取请求体。
- 请求是 multipart/form-data，并由容器使用其他路径处理。
- 请求体读取发生在当前包装点之前。

### 回放返回 401 或 403

认证和 Cookie 请求头默认会脱敏并跳过回放。这样做是为了避免把凭据永久写入
录制文件。

### 回放没有命中断点

检查：

1. 应用是否通过 IDEA `Debug` 启动。
2. 断点是否启用。
3. 回放请求是否发送到当前 Debug 进程的地址和端口。
4. `Replay base URL` 是否配置错误。
5. 业务条件是否因为数据库或缓存状态变化而走了不同分支。

### 请求明显变慢

优先执行：

1. 设置准确的 `App packages`。
2. 使用 `trace`，不要使用 `full`。
3. 缩小复现请求范围。
4. 避免在压测或生产流量中使用。

## 12. 副作用与数据安全

`History` 的浏览操作只读本地录制数据。`Online operations` 中重新发送请求会真实执行，属于有副作用的操作。以下请求尤其危险：

```text
POST
PUT
PATCH
DELETE
```

它们可能重复：

- 创建订单。
- 扣减库存。
- 发送通知。
- 写入数据库。
- 调用支付或第三方接口。
- 发布消息。

建议：

1. 只在本地开发或隔离测试环境回放。
2. 为外部服务使用 Mock、Stub 或测试账号。
3. 回放前检查目标 URL。
4. 不要把录制目录提交到 Git。
5. 不要把生产录制文件发送到公开 Issue。
6. 根据业务要求补充 JSON 字段和查询参数脱敏。

## 13. 卸载或临时停用

临时停用：

1. 取消勾选 `Inject recorder into Java run/debug configurations`。
2. 点击 `Save settings`。
3. 重启目标 Spring Boot 应用。

完全卸载：

```text
Settings / Preferences
  -> Plugins
  -> Installed
  -> ReDebug
  -> Uninstall
```

卸载插件不会自动删除已有的 `redebug-recordings` 目录。
