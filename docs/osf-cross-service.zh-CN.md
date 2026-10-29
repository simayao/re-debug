# OSF HTTP 跨服务录制

日期：2026-10-29。适配依据为本地 Maven 仓库中的 `com.amarsoft.a3.osf:osf-client:3.3` 与 `osf-server:3.3`，无需把 OSF 依赖打进 Agent。

## 为什么 B 没有调用栈

OSF 的 HTTP 服务入口可以是 `com.amarsoft.osf.server.MicroServiceServlet`，并不经过 Spring MVC 的 `DispatcherServlet`。旧 Agent 只在后者进入时开始请求采集，因此即使 B 已加载 Agent 并处于等待录制状态，OSF 请求也可能无法触发采集。

OSF 的 `com.amarsoft.osf.client.HttpClient` 在依赖内部调用 JDK HttpClient。旧的 JDK HTTP 调用点改写只覆盖配置的业务包，通常不会覆盖 OSF 依赖内部，因此 A 的追踪 ID 也可能没有传给 B。

## 本次修复

- 对 `MicroServiceServlet`、`WebserviceServlet` 的 `doGet` / `doPost` 接入请求录制边界，复用请求体捕获、业务异常收尾和上下文释放。嵌套入口不会重复开始录制。
- 在 OSF `HttpClient.requestBuilder(String)` 返回时补充 W3C `traceparent`，无需把 OSF 库加入业务采集包。已有追踪头保留，原 builder 的 URI、方法、超时及 OSF 上下文请求头保留；请求体仍由原 OSF 流程构建。
- 沿用 **自动传播 HTTP 追踪上下文** 设置，默认关闭。关闭后 OSF Servlet 仍可独立采集，只是不自动向下游注入追踪头。
- eager 和 lazy 两种插桩模式均接入；lazy 会在准备阶段增强已经加载的 OSF 类型。

## 使用步骤

1. 安装重新构建的 `idea-plugin-0.6.0-SNAPSHOT.zip`，重启 IDEA，并重启 A、B，使两边加载更新后的 Agent。
2. 分别配置 A、B 的业务包前缀，例如 `com.acme.orders`、`com.acme.payments`。无需为了 HTTP 关联而采集整个 `com.amarsoft` 依赖库。
3. 在 **设置 → 录制限制** 开启 **自动传播 HTTP 追踪上下文**。保存后重启两个目标 JVM。
4. 在 **录制记录 → 在线操作** 同时选择 A、B，点击 **开始连续录制**，确认两者均成功进入录制状态。
5. 清除不适用于 B 的请求方法、路径及请求头过滤条件，再向 A 发送请求。项目级筛选可能同时应用于两个服务；A、B 的接口路径通常不同。
6. 刷新录制记录，应分别看到 A 和 B。选择 A 的记录，使用 **相关服务录制** 定位相同追踪 ID 的 B 记录，然后打开 B 的历史调用栈和变量。

如果 B 位于另一台主机，B 本机同样需要加载、启用和控制 Agent；当前本地进程发现不会自动找到远程主机上的 B。查看时需把 B 的录制目录完整复制到插件读取的录制目录，或使用两端可访问的录制目录。

## 边界

- 追踪头负责关联，不会自动把未开启录制的 B 切换到录制状态。
- 当前适配 OSF 3.3 的 HTTP 客户端和 Servlet 入口。`SocketClient` / OSF Socket 服务不使用 HTTP 请求头与 Servlet 入口，需要单独适配。
- `OsfRestTemplateClient` 的下游 HTTP 传播沿用已有 Spring `ClientHttpRequest` 支持；本次真实依赖探针主要覆盖 OSF JDK HTTP 客户端。
- 两个 JVM 的录制分别保存、分别查看，尚未合并为一棵跨服务调用树。
- OSF 自有异步线程的上下文传播不属于本次验证范围。

## 验证

```sh
./gradlew --offline :agent:test --tests '*OsfInstrumentationTest'
./gradlew --offline :agent:test :idea-plugin:test :idea-plugin:buildPlugin
```

`OsfInstrumentationTest` 使用与本地 JAR 入口签名匹配的独立契约夹具，在真实带 Agent 的子 JVM 中验证 eager、lazy、关闭传播、已有追踪头保留、请求配置保留、嵌套入口不重复采集、业务调用/变量采集、异常继续抛出以及上下文释放。契约夹具不代表完整 OSF 业务运行环境。

另使用本地真实 OSF 3.3 client/server JAR、ARE 3.3、Servlet 6.1 和 SLF4J API 运行隔离探针：eager/lazy 下均验证真实 `requestBuilder` 的追踪头、原 Content-Type 与请求配置保留，以及真实 `MicroServiceServlet.doPost` 异常路径的采集收尾；每组生成两份相同 trace ID、具有父子 span 关联的录制。探针未初始化完整 OSF 服务模型，未实际发起 A→B 网络业务请求，因此不视为用户业务系统联调通过。

本机真实依赖证据：`/var/folders/z3/ytl64yr55cg7bgtz6pv1l7b80000gn/T/redebug-real-osf-3gvoo13d`，其中 `eager-server.log`、`lazy-server.log` 为最后成功日志。

2026-10-29 全量验证：Agent 84 项、插件 82 项，共 166 项测试通过，失败/错误/跳过均为 0，插件 ZIP 构建成功，包内 Agent 与本次构建字节一致。
