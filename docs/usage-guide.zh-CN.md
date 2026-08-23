# ReDebug 中文使用指南

本文说明如何安装、配置和使用 ReDebug，在 IntelliJ IDEA 中录制一次
Spring Boot 请求并进行回放调试。

## 1. 使用前确认

当前版本适合以下场景：

- 应用是 Spring Boot。
- Web 层使用 Spring MVC。
- 请求最终进入 `DispatcherServlet`。
- 应用通过 IDEA 的 Java Run 或 Debug Configuration 启动。
- 希望查看一次请求经过的业务方法、异常和耗时。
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
idea-plugin/build/distributions/idea-plugin-0.1.0-SNAPSHOT.zip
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
   idea-plugin/build/distributions/idea-plugin-0.1.0-SNAPSHOT.zip
   ```

7. 根据 IDEA 提示重启。

安装完成后，通过以下菜单打开工具窗口：

```text
View -> Tool Windows -> ReDebug
```

## 4. 配置工具窗口

### 4.1 Inject recorder into Java run/debug configurations

保持勾选后，插件会向 IDEA 启动的 Java 进程增加：

```text
-javaagent:/.../redebug-agent.jar=...
```

如果取消勾选，后续启动的 Java 进程不会加载录制 Agent。

该设置不会动态修改已经运行的进程。修改后需要停止并重新启动 Spring Boot 应用。

### 4.2 Recordings

录制文件的保存目录。默认位于当前项目：

```text
<项目目录>/redebug-recordings
```

可以点击 `Browse` 选择其他目录。

录制内容可能包含敏感业务数据，建议使用本地、不自动同步、不提交 Git 的目录。

### 4.3 App packages

填写需要记录方法轨迹的业务包名前缀。多个包使用英文逗号分隔：

```text
com.example.order,com.example.payment,com.example.shared
```

建议至少填写应用的根包：

```text
com.example
```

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
3. 在启动 Spring Boot 之前先点击 `Save`。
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

完成配置后点击 `Save`。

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

3. 点击 `Save`。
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
2. 在 ReDebug 工具窗口点击 `Record next request`。
3. 状态区域应显示 Agent 已进入 `armed` 状态。
4. 立即发送需要录制的目标请求。
5. 请求完成后，Agent 自动退出录制状态。
6. 点击 `Refresh`。
7. 在录制列表中选择最新记录。

“下一次请求”是字面含义。点击按钮后，任何先到达 Spring MVC 的请求都可能被
录制，包括：

- 浏览器自动刷新。
- 前端轮询请求。
- 健康检查。
- Actuator 请求。
- IDE HTTP Client 中其他并发请求。

为避免录错，建议暂停轮询和健康检查后再点击 `Record next request`。

## 7. 查看录制结果

录制列表中的每一行包含：

- 开始时间。
- HTTP 方法。
- HTTP 响应状态码。
- 原始请求 URL。

选择记录后，下方区域显示元数据和 `trace.jsonl` 的前 5,000 个事件。

事件示例：

```json
{"sequence":1,"kind":"ENTER","offsetNanos":1200,"durationNanos":-1,"threadId":42,"threadName":"http-nio-8080-exec-1","depth":0,"className":"com.example.OrderService","methodName":"create","descriptor":"(Lcom/example/CreateOrder;)V"}
{"sequence":2,"kind":"EXIT","offsetNanos":4200000,"durationNanos":4198800,"threadId":42,"threadName":"http-nio-8080-exec-1","depth":0,"className":"com.example.OrderService","methodName":"create","descriptor":"(Lcom/example/CreateOrder;)V"}
```

主要字段：

| 字段 | 含义 |
| --- | --- |
| `sequence` | 请求内事件顺序 |
| `kind` | `ENTER`、`EXIT` 或 `THROW` |
| `offsetNanos` | 相对请求开始的纳秒偏移 |
| `durationNanos` | 方法执行耗时；进入事件为 `-1` |
| `threadId` | JVM 线程 ID |
| `threadName` | JVM 线程名 |
| `depth` | 当前方法在调用树中的深度 |
| `className` | Java 类全名 |
| `methodName` | 方法名 |
| `descriptor` | JVM 方法描述符 |
| `failureType` | 抛出异常时的异常类型 |
| `failureMessage` | 抛出异常时的异常消息 |
| `stack` | 仅 `full` 模式下记录的完整 JVM 栈 |

## 8. 普通回放

1. 在录制列表中选择一条记录。
2. 根据需要填写 `Replay base URL`。
3. 点击 `Replay`。
4. 阅读副作用警告。
5. 确认后，插件重新发送 HTTP 请求。
6. 响应状态码和前 64 KiB 响应体显示在详情区域。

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

这是当前版本的主要调试流程。

1. 在业务代码中设置 IDEA 断点。
2. 使用 IDEA `Debug` 启动 Spring Boot 应用。
3. 等待应用启动完成。
4. 在 ReDebug 中选择一条已有录制。
5. 点击 `Record + replay`。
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
    metadata.properties
    request-headers.properties
    request-body.bin
    trace.jsonl
    failure.txt
```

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

### trace.jsonl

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

`Refresh` 会先读取本地录制目录，再尝试连接 Agent 查询状态。没有运行目标应用时，
已有录制仍然可以查看，但状态栏会显示 `Agent offline`。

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

回放不是只读操作。以下请求尤其危险：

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
2. 点击 `Save`。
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
