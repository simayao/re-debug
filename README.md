# ReDebug

ReDebug 是一个面向 Spring Boot 应用的 IntelliJ IDEA 插件。它通过 Java Agent
录制某一次 Spring MVC 请求的 HTTP 信息、Java 方法调用轨迹、异常堆栈和耗时，
并支持在 IDEA 中重新发送该请求。

如果 Spring Boot 进程由 IDEA 的 Debug 模式启动，使用“录制并回放”可以让回放
请求正常命中断点，从而使用 IDEA 原生的单步调试、变量查看和表达式求值能力。

> ReDebug 提供的是“请求回放 + 方法轨迹录制”，不是 JVM 时间旅行调试。
> 它不会恢复历史堆内存、数据库、缓存、消息队列或外部服务状态。

## 当前能力

- 插件兼容范围从 IntelliJ IDEA 2023.1 开始，`since-build=231`。
- 以 IntelliJ IDEA 2023.1.5 作为最老编译基线。
- 自动向 IDEA 的 Java Run/Debug Configuration 注入 `-javaagent`。
- 支持 Spring Boot 2 的 `javax.servlet`。
- 支持 Spring Boot 3/4 的 `jakarta.servlet`。
- 点击一次后仅录制下一次进入 Spring MVC 的请求。
- 记录应用方法的 `CALL_START`、`CALL_END`、`CALL_THROW` 事件和稳定调用 ID。
- 按源码行记录当时可见的参数、局部变量和受限对象快照。
- 在 IDEA 中以原生调用图、历史调用栈、帧时间轴和变量树浏览离线记录。
- 记录方法调用深度、线程、方法描述符、耗时和异常信息。
- 可选记录每次方法进入时的完整 JVM 调用栈。
- 记录请求方法、URL、请求头和请求体。
- 支持回放到原始地址或指定的新 Base URL。
- 支持“录制并回放”，用于在 IDEA Debug 模式下命中断点。
- 录制文件采用临时目录写入后原子重命名，避免 IDEA 读取到半成品。

## 支持范围

| 项目 | 当前状态 |
| --- | --- |
| IntelliJ IDEA | 2023.1 及以上，发布前应逐版本运行 Plugin Verifier |
| 构建 JDK | JDK 17 |
| Agent 字节码 | Java 8 |
| Spring Boot 2 | 支持 Spring MVC |
| Spring Boot 3/4 | 支持 Spring MVC |
| Spring WebFlux | 暂不支持 |
| 同步 Servlet 请求 | 支持 |
| 异步线程和线程池上下文 | 暂不自动传播 |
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
   idea-plugin/build/distributions/idea-plugin-0.1.0-SNAPSHOT.zip
   ```

4. 重启 IDEA。

5. 打开：

   ```text
   View -> Tool Windows -> ReDebug
   ```

6. 在 `App packages` 中填写业务代码包名前缀，例如：

   ```text
   com.acme.order,com.acme.shared
   ```

7. 点击 `Save`，然后重新 Run 或 Debug Spring Boot 应用。

8. 点击 `Record next request`，再向应用发送需要录制的 HTTP 请求。

9. 请求完成后点击 `Refresh`，选择录制记录查看方法轨迹。

10. 点击 `Replay` 重新发送请求；如果应用正由 IDEA Debug 启动，可以点击
    `Record + replay`，让回放请求命中断点并同时生成新轨迹。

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
agent/build/libs/redebug-agent-0.1.0-SNAPSHOT-all.jar
idea-plugin/build/distributions/idea-plugin-0.1.0-SNAPSHOT.zip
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
| `Control port` | IDEA 插件与目标 JVM Agent 通信的本地端口，不是 Spring Boot 的 `server.port` |
| `trace` | 记录方法进入/退出轨迹，开销较低 |
| `full` | 在方法进入事件中额外记录完整 JVM 栈，开销和文件体积明显增加 |

修改 Agent 相关配置后，必须重新启动目标 Spring Boot 进程。

例如 Spring Boot 监听 `8082` 时，业务请求发送到 `8082`，而默认控制端口仍为
`63343`。目标应用启动日志必须出现：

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
  trace.jsonl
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
| `trace.jsonl` | 每行一个方法轨迹事件 |
| `failure.txt` | 请求存在未处理异常时的完整异常堆栈 |

`Authorization`、`Proxy-Authorization`、`Cookie` 和 `Set-Cookie` 默认会被
替换为 `<redacted>`，回放时不会发送这些值。

`metadata.properties`、`request-headers.properties` 和 `trace.jsonl` 当前作为
回放及旧版插件兼容文件保留；新查看器以 schema v2 文件为准。历史帧是只读记录，
不会伪造 JVM 挂起状态，也不支持表达式求值、修改变量或继续执行。

## 回放调试的含义

`Record + replay` 的执行顺序是：

1. 通知目标 JVM 录制下一次请求。
2. 读取选中录制的 HTTP 方法、URL、请求头和请求体。
3. 将请求发送到原地址或 `Replay base URL`。
4. 目标进程处理请求并生成一份新的轨迹。
5. 如果目标进程由 IDEA Debug 启动，已有断点会正常生效。

回放不会自动恢复以下内容：

- 数据库记录和事务历史。
- Redis、本地缓存或 Session。
- 文件系统状态。
- 消息队列中的消息。
- 当前时间、随机数、UUID。
- 下游 HTTP/RPC 服务响应。
- JVM 历史堆对象和线程状态。

因此，POST、PUT、PATCH、DELETE 等请求可能重复产生业务副作用。插件在发送
回放请求前会要求确认。

## 已知限制

- 当前只拦截 Spring MVC `DispatcherServlet`，不支持 WebFlux。
- 默认只跟踪处理请求的 Servlet 线程。
- `@Async`、线程池、CompletableFuture 和 Reactor 切换线程后不会自动继承录制上下文。
- 请求体只有在应用或框架实际读取时才能被捕获。
- 请求体默认最多保存 1 MiB。
- 单次请求默认最多记录 200,000 个方法事件。
- 不配置 `App packages` 时可能扫描较多第三方类，建议始终填写业务包名前缀。
- `full` 模式会显著增加 CPU、内存和磁盘开销，不建议长期开启。
- 多个目标 JVM 使用同一个 `Control port` 时，后启动的 Agent 无法创建控制服务。

## 文档

- [中文使用指南](docs/usage-guide.zh-CN.md)
- [架构说明](docs/architecture.md)

## 安全说明

录制结果可能包含请求参数、业务数据和异常信息。不要把生产环境录制文件直接
提交到 Git、发送到公开 Issue 或上传到不受信任的平台。建议只在本地开发和
受控测试环境使用，并根据业务要求继续增加 JSON 字段、查询参数和自定义请求头
脱敏能力。
