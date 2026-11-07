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
| `idea_debug_control` | pause、resume、step_over、step_into、step_out |
| `idea_agent_targets` / `idea_agent_status` | 当前项目发现的 ReDebug Agent 及其状态 |
| `idea_agent_arm` | 按 HTTP method/path 录制下一次请求 |
| `idea_agent_install_probe` / `idea_agent_clear_probe` | 安装或移除有次数、寿命限制的动态快照探针 |

示例任务：

> 列出 IDEA 调试会话，在 src/main/java/example/OrderService.java 第 42 行加断点。命中后读取第 0 帧局部变量，执行一步 step_over，再查看暂停位置。

控制命令异步返回 `accepted`；应再次查询会话状态，等待暂停后读取帧。读取最多 100 帧、100 个局部变量，字符串最多 4096 字符。对象返回类型、对象 ID 和最多两层字段；每个对象最多 20 个实例字段，每个数组最多 20 个元素，每次读取共享 200 个值的预算。不会调用业务对象的 getter 或 toString。变量修改和任意表达式执行暂未暴露。历史回放会话不作为在线 Java 会话列出。

Agent 探针要求目标程序已携带 ReDebug Agent，并在项目录制目录下发布发现信息。工具使用项目保存的 Agent 令牌和明确的 instance ID，过期实例会被拒绝。探针 `line=-1` 表示方法事件，其他值为正行号；`hits` 为 1–10000，`seconds` 为 1–3600。快照保存在项目配置的本地录制目录，可在 ReDebug 历史界面查看。

## 验证记录

本次在 IDEA 2023.1.5 平台测试环境、JDK 17 下完成：插件全部 108 项测试通过，插件 ZIP 构建成功；Agent 快照探针相关 10 项测试通过。

`IdeaLiveDebugTest` 通过真实 MCP HTTP 请求连接 IDEA 的原生 Java 调试会话，启动独立 JVM，验证添加断点、命中后读取局部变量和对象字段、step_into / step_over / step_out、删除断点、继续和暂停。测试对象的 toString 会抛出异常，字段读取不会触发它。

`IdeaAgentProbeTest` 在目标类已加载后，经 MCP 安装动态探针、按请求录制，检查本地快照已生成，再清除探针并检查状态。本机 Codex CLI 已验证该 URL 与 Authorization 配置可被解析。当前 Codex 会话的工具列表需要在配置后重启会话才能更新；未声称已在用户正在运行的 IDEA 窗口中安装或启用服务。
