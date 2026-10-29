# Controller 接口直接调用

## 方案与本轮交付

目标是从 Java Controller 发起新的 HTTP 请求，并复用现有 Agent 的方法轨迹、逐行快照和离线历史查看能力。无需 IDEA Run/Debug 会话；不创建临时 Spring 容器、不模拟 Controller 的执行。

本轮实现：

1. Java 方法左侧显示 ReDebug 执行图标。解析 Spring MVC 的 `Get/Post/Put/Patch/DeleteMapping` 和 `RequestMapping`，组合当前类和方法路径，支持常量、路径数组及方法数组。
2. 点击图标打开请求窗口，选择映射、编辑完整 URL、HTTP 方法、请求头及正文。默认使用设置中的 Replay base URL，否则为 `http://localhost:8080`。
3. “发送请求”直接调用服务，不依赖录制历史或 Agent。
4. “调用并记录”先准备 Agent 插桩，再使用方法、精确路径和随机 `X-ReDebug-Request-ID` 匹配本次请求，发送后清理尚未消费的等待资格。
5. HTTP 请求在后台执行，设置连接/请求超时、不自动跟随重定向；响应预览复用已有 64 KiB 限制。请求头及正文仅在当前窗口内存中保留。
6. 在 ReDebug 刷新本地录制，可查看实际调用图、方法栈、源码位置及冻结变量，也可打开原生历史调试器。

后续可独立迭代：参数注解驱动的表单/JSON 模板、组合及继承映射解析、环境集合、远程 Agent 安全通道与录制下载。当前不自动猜测复杂 DTO、认证信息或远程控制地址。

## 使用

打开 Java Controller，点击方法左侧 ReDebug 图标。选择正确的映射，替换 `{id}` 等路径变量，补充查询参数和应用 context-path。请求头每行使用 `Name: Value`，正文可填写 JSON 或其他文本。

“发送请求”和“调用并记录”都会真正执行 HTTP 请求，点击前检查目标地址和参数。服务必须已经运行；完全未启动的应用无法执行真实接口，也无法生成真实运行时调用栈。

录制时选择与 HTTP 目标对应的 Agent。列表发现录制目录下仍存活的本地 JVM；也可以使用 ReDebug 当前控制端口和选中实例配置。HTTP 端口与 Agent 控制端口是两个不同端口。目标无 Agent、令牌不符、正在录制或准备失败时，录制调用会在 HTTP 发送之前报错。

请求完成不等于已成功录制：URL、网关改写、Agent 选错或非 Spring MVC 请求都可能无法匹配。等待异步任务完成和录制落盘后，在 ReDebug 中刷新并核对方法、路径及来源服务。

## 从 IDEA 之外启动

以 `scripts/test-springboot-agent.sh` 的 Agent 参数构造为准。命令行形式为：

```text
java '-javaagent:/absolute/path/redebug-agent.jar=output64=<录制目录的Base64URL编码>;include64=<业务包的Base64URL编码>;port=63343;token=<ReDebug设置中的令牌>;stackMode=trace' -jar app.jar
```

将插件内的 `redebug-agent.jar` 或 `agent/build/libs/` 下的 fat Agent 放入目标可访问路径。`output64`、`include64` 使用 UTF-8 Base64URL（可去掉尾部 `=`）；业务包多个值使用逗号分隔。录制目录应与插件设置一致，业务包需覆盖 Controller/Service/Mapper 的实现类。也可从插件 ZIP 中解压 Agent。

本轮控制客户端连接本机 `127.0.0.1`。Docker 需显式映射业务端口；Agent 控制服务绑定容器 loopback，单纯发布控制端口不能使它可达，当前不直接支持容器外录制控制。可在容器内控制并将录制目录挂载后用插件离线查看。远程服务可普通 HTTP 调用，远程录制下载和远程 Agent 连接尚未实现。

## 识别边界

- 支持 Java 源码上直接声明的标准 Spring MVC 映射。
- 未指定 RequestMapping 方法时提供常用方法供用户选择。
- 不自动求解配置占位符、SpEL、组合注解、继承接口映射、类级 HTTP 方法约束或 params/headers/consumes 条件。用户需按实际服务约束调整请求；动态路径无法解析时不显示按钮。
- 不自动生成 PathVariable、RequestParam、RequestBody 或 multipart 文件参数；通过 URL、头和文本正文手动填写。
- 不支持完全未运行应用的真实执行；静态调用关系不能当作运行时堆栈。
- WebFlux、跨服务分布式调用链及逐行采集的覆盖范围沿用现有 Agent 限制。

## 验证

新增真实本地 HTTP 服务测试，核对方法、编码查询串、认证头、正文和请求关联 ID；验证非法 URL、未替换路径变量、错误头格式及关联 ID 覆盖被拒绝。复用回放测试验证响应大小限制和本地连接不走代理。IDE gutter 及窗口视觉交互需在 IDEA 安装插件后验收。

本轮已通过插件与 Agent 回归测试及插件打包；`scripts/test-springboot-agent.sh` 使用命令行独立启动 Spring Boot，验证 HTTP 响应和真实录制生成。源码 PSI 测试覆盖类/方法路径组合、常量、path 别名、多路径、方法数组、非接口方法和动态占位符。
