# Claude Code 和 Codex 调用 IDEA 调试器

## 接入

1. 构建并安装插件 ZIP，重启 IDEA。打开要调试的项目，在 ReDebug → 设置 → **AI 调试** 页面选择客户端，点击 **启动本地 MCP**。
2. **Claude Code** 点击 **复制**，在该项目的本机终端执行生成的 `claude --mcp-config …` 命令（Windows 使用 PowerShell）。打开 Claude Code 的 `/mcp` 检查 `redebug_idea`。启动命令通过临时配置文件传递凭据，适用于当前 Claude Code 会话。参见 [Claude Code CLI 参数](https://code.claude.com/docs/en/cli-reference#flags)。
3. **Codex** 点击 **复制**，将生成的配置添加到 Codex 的 `config.toml`，再启动 Codex 会话。配置含访问令牌，请勿提交到 Git。

MCP 仅监听本机随机端口。停止 MCP 或关闭项目会断开客户端，并删除 Claude Code 临时配置。重新启动 MCP 后，需要复制新命令或更新 Codex 配置。停止 MCP 和停止 IDEA 应用是两个独立操作。

## 启动 Spring Boot 并接续调试

先在 IDEA 创建 Spring Boot 或 Java Application 运行配置。插件使用其主类、参数、环境和启动前任务。已有 IDEA 手动启动的这两类进程也能列出并停止。

| 工具 | 用途 |
| --- | --- |
| `idea_application_list` | 列出当前项目可启动的配置、支持的模式和 IDEA 管理中的应用进程 |
| `idea_application_start` | 传入配置 ID 和 `modes` 中的一个值。Java `Application` 配置可用 `mode="redebug"` 启动 ReDebug 增强 |
| `idea_application_stop` | 传入列表中的进程 ID，在 IDEA 请求停止对应实例 |
| `idea_debug_wait_for_pause` | 等待指定调试会话暂停，返回位置和暂停标识；单步后传入上一次的 `afterPause`，只接受新的暂停 |

启动和停止都异步返回。通过 `idea_application_list` 检查进程是否出现或退出，通过 `idea_debug_sessions` 查找 Debug 会话。进程出现只表示 IDEA 已启动 JVM，Spring Boot 的 HTTP 就绪状态可用应用实际提供的本地接口确认。以 Run 模式启动的应用需要先停止，再以 Debug 模式启动以使用断点。等待暂停默认 5 秒，最长 10 秒。已有活动进程时，启动工具会拒绝再次启动该配置。

可以在任一客户端中输入：

> 在 IDEA 中以 Debug 模式启动我的 Spring Boot 配置，在 OrderController 对应方法设置断点。等我发出本地请求，读取命中时的调用栈和参数，单步一次并报告变化。完成后停止这次启动的应用。

## 工具

| 工具 | 用途 |
| --- | --- |
| `idea_debug_sessions` | 当前项目的原生 Java 调试会话和暂停位置 |
| `idea_debug_breakpoints` | 当前项目内 Java 行断点 |
| `idea_debug_add_breakpoint` / `idea_debug_remove_breakpoint` | 项目文件中的行断点；行号从 1 开始 |
| `idea_debug_frames` | 当前选中暂停线程的调用帧、指定帧的局部变量和 this；帧索引从 0 开始 |
| `idea_debug_set_condition` | 设置或清除已有 Java 行断点的条件 |
| `idea_debug_set_variable` | 修改暂停帧中的局部变量、参数、实例字段或数组元素 |
| `idea_debug_add_rule` / `idea_debug_rules` / `idea_debug_remove_rule` | 安装、查询、取消按条件赋值的自动规则 |
| `idea_debug_reset_frame` | 重置指定在线 Java 栈帧及其上方调用，返回调用者暂停位置 |
| `idea_debug_control` | pause、resume、step_over、step_into、force_step_into、step_out |
| `idea_agent_targets` / `idea_agent_status` | 当前项目发现的 ReDebug Agent 及其状态 |
| `idea_agent_arm` | 按 HTTP method/path 录制下一次请求 |
| `idea_agent_install_probe` / `idea_agent_clear_probe` | 安装或移除有次数、寿命限制的动态快照探针 |

示例任务：

> 列出 IDEA 调试会话，在 src/main/java/example/OrderService.java 第 42 行加断点。命中后读取第 0 帧局部变量，执行一步 step_over，再查看暂停位置。

控制命令异步返回 `accepted`；应再次查询会话状态，等待暂停后读取帧。读取最多 100 帧、100 个局部变量，字符串最多 4096 字符。对象返回类型、对象 ID 和最多两层字段；每个对象最多 20 个实例字段，每个数组最多 20 个元素，每次读取共享 200 个值的预算。不会调用业务对象的 getter 或 toString。暂停时可通过 `idea_debug_set_variable` 修改变量；自动规则通过 `idea_debug_add_rule` 安装，详见下文。赋值工具不执行任意 Java 语句。历史回放会话不作为在线 Java 会话列出。

Agent 探针要求目标程序已携带 ReDebug Agent，并在项目录制目录下发布发现信息。工具使用项目保存的 Agent 令牌和明确的 instance ID，过期实例会被拒绝。探针 `line=-1` 表示方法事件，其他值为正行号；`hits` 为 1–10000，`seconds` 为 1–3600。快照保存在项目配置的本地录制目录，可在 ReDebug 历史界面查看。

## 条件断点和变量修改

让 Codex 完成以下任务即可：

> 在 OrderService.calculate 方法第 42 行设置断点，只在 amount > 1000 时暂停。命中后把第 0 帧的 discount 改为 0.8，读取修改后的变量，再继续执行。

工具顺序是 `idea_debug_add_breakpoint` → `idea_debug_set_condition` → 命中后 `idea_debug_frames` → `idea_debug_set_variable` → `idea_debug_control`。设置条件时使用该文件和同一行号；`condition` 为空字符串时清除条件。普通断点和条件由 IDEA 保存。

暂停赋值示例：

```json
{"session":"会话 ID","frame":0,"target":"discount","value":"0.8"}
```

`target` 支持 `amount`、方法参数、`this.amount`、`order.amount`、`orders[0].amount` 等路径。`value` 是字符串形式的十进制数值、布尔值、字符、字符串、null，或同一帧可见的变量路径。字符串赋值需保留引号，例如 `"value":"\"hello\""`；对象引用赋值可以使用 `"value":"anotherOrder"`。数值按目标基本类型检查范围；整数不接受丢失小数部分的值。对象必须类型兼容；final 实例字段和静态字段不开放修改。返回结果包含 `type`、`before`、`after`，并刷新 IDEA 调试缓存和变量视图。

## 满足条件后自动赋值并继续

例如让 Codex 执行：

> 对指定调试会话，在 com.example.OrderService.calculate 第 42 行，当 amount > 1000 时把 discount 改为 0.8，只成功修改一次，然后继续。给出规则 ID 和执行结果。

`idea_debug_add_rule` 参数示例：

```json
{
  "session": "会话 ID",
  "class": "com.example.OrderService",
  "method": "calculate",
  "line": 42,
  "condition": "amount > 1000",
  "target": "discount",
  "value": "0.8",
  "once": true,
  "seconds": 300
}
```

- `class` 是精确的 Java 二进制类名，内部类使用 `$`；`line` 是从 1 开始的源码行号。目标类必须携带行号及局部变量调试信息。
- 规则只安装到指定 Java 调试进程，使用命中线程的第 0 帧，不会修改其他调试会话，也不会替换或删除用户的普通断点。
- 条件由 IDEA 的 Java 表达式求值器处理，支持 `order.getAmount() > 1000`。**条件中的方法调用会在目标 JVM 中执行**；赋值值本身只允许前述字面量或变量路径。
- `once` 默认 true，只成功赋值一次；设为 false 可反复执行。`seconds` 默认 300，允许 1–3600 秒；到期停止后续修改；不会强制中断已经开始的 Java 方法求值。
- 条件为 false 时自动继续；修改成功后也自动继续。如果同一事件还命中用户的普通断点，该断点仍可保留暂停。
- 条件求值或赋值失败时，规则进入 `failed`，停止后续修改，并保留暂停，供 AI 或用户检查。
- `idea_debug_rules` 返回 `waiting_class`、`armed`、`evaluating`、`completed`、`failed`、`expired`、`session_stopped` 等状态，以及 `hits`、`applications`、`lastChange` 和错误。类尚未加载时规则等待类加载。
- `idea_debug_remove_rule` 的参数为 `{"rule":"规则 ID"}`。取消仅停止以后的命中，不回滚已完成的赋值。关闭目标调试会话、停止 MCP 或关闭项目会清理自动规则的调试请求；规则不会写入源码或持久化到下次启动。

## Reset Frame → 修改输入 → 重新执行

可以让 Codex 执行：

> 读取当前调用栈，重置 calculate 对应的帧，重新进入 calculate，把参数 input 改为 7，再继续执行并确认结果。报告重置前后位置和已发生的对象字段变化。

正确顺序为：

1. 调用 `idea_debug_frames`，取得最新帧列表、`pause` 和 `threadId`。帧索引从 0 开始；每帧的 `canReset` 和 `resetUnavailable` 表示是否可重置及原因。
2. 调用 `idea_debug_reset_frame`。参数示例：

   ```json
   {"session":"会话 ID","frame":1,"pause":"最新暂停标识","threadId":"最新线程 ID"}
   ```

   工具丢弃指定帧及其上方调用，等待 IDEA 更新暂停上下文后，返回 `droppedFrames`、被重置的 `method` 和保留的 `caller`。重置后停在调用者的调用位置。
3. 再次读取帧列表，丢弃旧的帧索引和暂停标识。调用 `idea_debug_control`，使用 `action="force_step_into"` 重新进入目标方法，等待会话暂停并确认目标方法和位置。
4. 在重新进入的方法第 0 帧，通过 `idea_debug_set_variable` 修改参数，再读取确认。
5. 通过 `resume` 或单步重新执行，验证返回值或后续断点上的状态。

**必须在重新进入后修改被调用方法的参数。** JVM 出栈后会恢复该次调用保存的操作数；只修改调用者的局部变量，不一定能改变再次调用使用的参数。

仅支持仍在当前选中暂停线程栈中的在线 Java 帧。过期的 `pause`、线程切换、最底层帧、越界帧、跨 native 帧以及不支持 popFrames 的 JVM 会被拒绝。重置会使旧栈帧失效；历史快照仍然只读。

此操作采用 JVM popFrames 语义：**不会回滚堆对象、静态字段、数据库或 HTTP 等副作用，出栈路径中的 finally 块不会执行**。它也不会重置自动规则的执行次数；已完成的一次性规则不会因此重新启用。使用前应确认目标方法适合再次执行。参见 [IDEA Reset Frame 说明](https://www.jetbrains.com/help/idea/altering-the-program-s-execution-flow.html#drop_frame) 和 [JDI popFrames 契约](https://docs.oracle.com/en/java/javase/17/docs/api/jdk.jdi/com/sun/jdi/ThreadReference.html#popFrames(com.sun.jdi.StackFrame))。

## 验证记录

基础接入版本在 IDEA 2023.1.5 平台测试环境、JDK 17 下完成：插件全部 108 项测试通过，插件 ZIP 构建成功；Agent 快照探针相关 10 项测试通过。

`IdeaLiveDebugTest` 通过真实 MCP HTTP 请求连接 IDEA 的原生 Java 调试会话，启动独立 JVM，验证添加断点、命中后读取局部变量和对象字段、step_into / step_over / step_out、删除断点、继续和暂停。测试对象的 toString 会抛出异常，字段读取不会触发它。

`IdeaAgentProbeTest` 在目标类已加载后，经 MCP 安装动态探针、按请求录制，检查本地快照已生成，再清除探针并检查状态。本机 Codex CLI 已验证该 URL 与 Authorization 配置可被解析。当前 Codex 会话的工具列表需要在配置后重启会话才能更新；未声称已在用户正在运行的 IDEA 窗口中安装或启用服务。

### 本机 IDEA 窗口验收（2026-11-07）

已使用本机 `/Applications/IntelliJ IDEA.app`，版本 **2026.2.1 / IU-262.9437.185**，在独立配置目录 `/tmp/redebug-codex-idea-20261107` 加载提交 `2d1c907` 对应的插件 ZIP。通过实际 ReDebug → Codex 界面启动 MCP，再通过 IDEA 的 Debug 按钮启动 JDK 17 Java 测试程序。

验收脚本经真实 HTTP MCP 完成 27 次成功工具调用，结果如下：

- 初始化握手成功，发现全部 11 个工具。
- 发现 IDEA 原生 Java 调试会话，在 `demo.DebugTarget` 第 6 行添加断点并命中。
- 第 0 帧读取到局部变量 `marker=42`。
- `step_into` 到第 11 行、`step_over` 到第 12 行、`step_out` 回到调用所在的第 6 行。
- 删除断点后列表为空；继续、再次暂停、读取暂停帧均成功。
- 日志未出现 ReDebug / Codex 相关 ERROR。
- 通过界面停止 MCP 后，HTTP 连接被拒绝；测试 JVM 已结束。用户原有 IDEA 配置未被替换。

原始调用证据保存在 `/tmp/redebug-codex-idea-20261107/mcp-evidence.json`。本次桌面验收覆盖原生调试链路；Agent 动态探针的录制证据来自上方 `IdeaAgentProbeTest`，没有将其误记为本次桌面测试结果。

测试过程中 IDEA 的试用反馈模态窗口曾阻塞调试操作，MCP 返回 `TimeoutException`；关闭该对话框后重新执行，完整链路通过。使用时应先关闭阻塞主窗口的模态对话框。


### 条件修改拓展验收（2026-11-07）

拓展后共提供 **16 个 MCP 工具**。IDEA 2023.1.5 平台下全部 **113 项插件测试通过**，无失败、错误或跳过；插件 ZIP 构建通过。

新增 `IdeaDebugMutationTest` 的 5 个真实 JVM / HTTP MCP 集成测试覆盖：条件不满足时跳过、局部变量及方法参数修改、基本类型边界、字符串/null、对象引用替换后的缓存刷新、实例字段和数组元素、非法类型/越界/final 字段拒绝、含 getter 的 Java 条件、一次性与重复规则、两个 JVM 会话隔离、普通断点保留、失败保留暂停、非布尔条件错误、规则取消与过期、类加载后激活、会话停止与 MCP 停止清理。

最终 ZIP 已再次安装到本机 **IDEA 2026.2.1 / IU-262.9437.185** 的独立测试配置，目标应用使用本机 **OpenJDK 24.0.1**。经实际界面启动服务和 Java Debug 配置，完成 **31 次成功 MCP 调用**：

1. 在第 6 行设置 `amount > 1000` 条件断点并命中。
2. 将 `discount` 从 1.0 改为 0.9，将 `order.amount` 改为 1500，随后读取确认。
3. 安装 `amount > 1000 && order.getAmount() > 1000` 的一次性规则，将 `discount` 从 0.9 改为 0.8 并继续；状态为 completed，applications=1。
4. 再次命中断点确认 discount=0.8，进入 keep 方法，将参数 input 改为 1.2，读取确认后恢复为 0.8；IDEA 原生 Variables 面板同步显示 input=0.8。
5. 删除规则和断点，通过界面停止 MCP 和测试 JVM，并检查监听端口已关闭。

本机原始调用记录位于 `/tmp/redebug-codex-mutation-20261107/mutation-evidence.json`。最终插件 ZIP 的 SHA-256 为 `6cf1821cad8619ee9cba6e49a4d44e92b452c02a3a347f6a593497339fa4f0df`。


### Reset Frame 流程验收（2026-11-07）

本版本提供 **17 个 MCP 工具**。全部 **115 项插件测试通过**，无失败、错误或跳过，插件 ZIP 构建通过。

`IdeaFrameResetTest` 经真实 HTTP MCP 启动 Java 子进程，分别重置第 0 帧和第 1 帧，验证返回调用者、暂停标识更新、重新进入后的参数修改、结果从 6 变为 14，以及上层方法重执行造成的对象计数保留并增加。测试同时覆盖旧暂停标识、错误线程、最底层和负索引的拒绝，旧暂停标识不能重复执行重置。

最终插件 ZIP 已安装到本机 **IDEA 2026.2.1 / IU-262.9437.185** 的独立测试配置，目标 JVM 为 **OpenJDK 24.0.1**。桌面验收完成：

- 在 inner 方法暂停，input=3，result=6，state.executions=1。
- 重置 calculate 所在的第 1 帧，丢弃 2 个帧，停回 main 的调用行；state.executions 仍为 1。
- 拒绝复用旧 pause 标识的请求。
- force_step_into 重新进入 calculate，将 input 改为 7，再继续到 inner，读到 result=14、state.executions=2。
- 返回 main 后，读到 result=14、state.observed=7；IDEA 原生 Variables 面板也显示 result=14。
- 通过界面停止 MCP 和测试进程，并确认端口关闭、测试 JVM 结束。

桌面原始调用证据位于 `/tmp/redebug-codex-mutation-20261107/reset-evidence.json`，包含 20 次成功工具调用。最终 ZIP 的 SHA-256 为 `1a081377c3a1cce79b7dec0d68049e381063a85b2e18af38dc1163acab331c70`。

## 查询本地录制

| 工具 | 用法 |
| --- | --- |
| `idea_recording_list` | 可按 `service`、`method`、`path`、`status` 或 `requestId` 精确筛选，最多返回 50 条。 |
| `idea_recording_summary` | 传入列表中的 `recording`，查看异常、慢调用和末次采集快照。 |
| `idea_recording_snapshot` | 传入 `recording` 和字符串形式的 `snapshot`，查看采集位置与变量预览。 |

应用结束后仍可以查询已写入磁盘的录制。Controller 的“发送并录制”和历史请求的“录制并回放”会显示本次 `X-ReDebug-Request-ID`。异步任务及写盘完成后，可将该值传给 `idea_recording_list` 的 `requestId` 查询。使用新版 Agent 创建的录制才会保存此字段。

通过 MCP 手动录制时，可以给 `idea_agent_arm` 传入小写 UUID 格式的 `requestId`，然后在发出的请求中带上同值的 `X-ReDebug-Request-ID`。匹配同时使用该请求头和原有的 HTTP 方法、路径条件。

启动应用后，可以从 `idea_application_list` 取运行进程的 `process`，再用 `idea_application_wait_for_listener` 等待同一 PID 的 ReDebug Agent 和指定的本地 HTTP(S) 监听端口。传入 `process`、业务 `url`，以及可选的 `timeoutMs`（默认 5000 毫秒）。成功返回 `instance` 和 `pid`，其中 `instance` 可用于 `idea_agent_arm`。监听端口可连接表示 TCP 已可用，Spring Boot 业务健康和端口归属仍需通过应用自己的状态确认。

### Spring Boot 请求断点验收

给 `idea_debug_add_breakpoint` 传入 `threadOnly: true` 可让新断点只暂停命中线程，Agent 控制线程仍可报告本次请求的状态。异常帧回放创建的临时断点也采用此设置。已存在的断点继续使用原设置。

本机 IDEA 平台集成测试启动携带 Agent 的真实 Spring Boot JVM，经 MCP 验证请求在 HTTP 响应前命中断点。暂停期间可按 UUID 确认 Agent 已收到该请求，并读取局部变量 `delay=17`。继续后返回 HTTP 500，可用同一 UUID 查询唯一录制。

```bash
mvn -q -f sample-app/pom.xml -DskipTests package
./gradlew :idea-plugin:test --tests '*IdeaSpringRequestDebugTest' \
  "-PredebugSpringSample=$PWD/sample-app/target/redebug-sample-app-0.2.0-SNAPSHOT.jar"
```

上述集成测试也复用了「在异常帧重新调试」的断点安装逻辑。测试先确认已有普通断点时会拒绝覆盖，再移除普通断点，安装临时断点并发送真实请求。命中并继续后，验证临时断点已从 IDEA 断点列表中自动移除。

回放从首次录制的 MCP 摘要读取失败行，重新发送同一请求。测试验证请求在响应前命中该行，继续后收到 HTTP 500。用新的请求 UUID 找到独立录制后，确认该录制的失败摘要指向同一行，IDEA 临时断点已自动移除。

### CLI 接入检查

用当前插件的 MCP 服务端生成临时连接配置后，已用本机 Claude Code 执行 `claude mcp list` 并确认实际连接成功。也已用本机 Codex 执行 `codex mcp get redebug_idea --json`，确认生成的传输配置可解析。两项检查都使用临时项目范围的配置或命令行覆盖。这次 CLI 检查覆盖连接和配置解析，Spring Boot 的断点、继续和录制查询由上面的真实 JVM 集成测试覆盖。

另用 `codex exec` 和 `claude -p` 在临时项目执行实际 MCP 调用。两款 CLI 均从当前 ReDebug MCP 服务端的合成健康工具取得 `redebug-synthetic-health-ok`。这项验证覆盖模型发起 MCP 调用并返回结果，真实 Spring Boot 断点调用仍由 IDEA 平台集成测试单独验证。

运行上述 Spring Boot 测试时追加 `-PredebugSpringClients=codex,claude`，即可验证两款 CLI 的真实断点操作。Codex 处理首次请求，Claude Code 处理异常回放。两款客户端分别读取暂停帧中的 `delay=17`，执行 `resume`，按本次请求 UUID 查询录制。测试确认两次请求均返回 HTTP 500，各客户端报告的录制 ID 均与实际落盘记录一致。

### 交付包验收

2026-12-04 的完整验收通过 127 项 IDEA 插件测试与 102 项 Agent 测试，无失败和跳过。覆盖 IDEA Java Debug 启动与 Agent 注入、工具窗口异常菜单回放，以及两款 CLI 在真实 Spring Boot 上读取暂停帧、继续和查询录制。

JetBrains Plugin Verifier 1.411 离线检查 IC-231.9392.1 与 IU-262.9437.185，结果均为 Compatible。报告保留弃用、计划移除、实验性和内部 API 提示。验收所用 ZIP 的 SHA-256 为 `ec644a6264a48fe6adea2702a039afba7c376440023ba10ac71575cc297d3ca7`。

独立 IDEA 窗口已经验证普通回放取消、基线差异跳转和跨服务历史导航。异常菜单回放的证据来自真实 IDEA 平台组件集成测试，采用 IDEA 对话框测试接口。
