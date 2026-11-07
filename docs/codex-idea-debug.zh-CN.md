# Codex 调用 IDEA 调试器

源码位于本地 `~/Developer/re-debug`。插件通过本机 MCP HTTP 服务向 Codex 提供当前 IDEA 项目的调试能力，数据在本机 IDEA 和 MCP 客户端之间传输。Codex 模型服务的数据处理取决于所使用的 Codex 配置；本功能不会把源码目录转为云端文件。

## 接入

1. 安装重新构建的 `idea-plugin/build/distributions/idea-plugin-0.6.0-SNAPSHOT.zip`，重启 IDEA。
2. 打开项目，在 ReDebug 工具窗口的 **Codex** 页点击 **启动本地 MCP**。
3. 复制生成的配置，加入 Codex 的 `config.toml`。也可使用受信任项目中的 `.codex/config.toml`。配置含本次服务的访问令牌，请勿提交到 Git。
4. 重启 Codex 会话，使其发现 `redebug_idea` 的工具。
5. 在 IDEA 中以 Debug 启动 Java 程序。让 Codex 调用 `idea_debug_sessions` 获取会话 ID，再管理断点、读取暂停状态或单步。

服务只监听随机的 `127.0.0.1` 端口。停止服务或关闭项目即断开；重启服务后端口和令牌会变化，需要更新配置。多个项目应使用不同的 MCP 配置名称。

Codex 配置格式见 [官方 MCP 文档](https://learn.chatgpt.com/docs/extend/mcp?surface=cli)。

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
| `idea_debug_control` | pause、resume、step_over、step_into、step_out |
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
