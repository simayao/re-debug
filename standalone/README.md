# ReDebug 独立工作台（开发中）

这个目录是独立应用的实现入口。当前提供一个 Java 桌面验证界面：本地 Agent 发现、状态查询、单次及连续录制控制、录制摘要读取，以及调用、分页快照、调用栈和冻结变量的离线浏览。它不依赖 IDEA；Agent 仍需要在目标应用启动时加载。

```bash
./gradlew :agent:fatAgentJar :standalone:run
```

在目标 JVM 的 `-javaagent` 参数中显式设置 `token`，并确保 `output64` 指定的目录与界面中的录制目录一致。现有 Agent 的参数格式和完整示例见 `scripts/test-springboot-agent.sh`；本界面不会保存输入的 token。目标服务启动后刷新列表并输入相同 token。

在 Linux 或 macOS 上，可按以下方式为 Spring Boot 应用加载 Agent（将路径、业务包和 token 替换为实际值）：

```bash
REDEBUG_DIR="$HOME/.redebug/recordings"
REDEBUG_AGENT="/absolute/path/to/redebug-agent.jar"
REDEBUG_APP="/absolute/path/to/application.jar"
REDEBUG_TOKEN="replace-with-a-strong-random-token"
mkdir -p "$REDEBUG_DIR"
encode_redebug() { printf '%s' "$1" | base64 | tr '/+' '_-' | tr -d '=\n'; }
REDEBUG_OPTIONS="output64=$(encode_redebug "$REDEBUG_DIR");include64=$(encode_redebug 'com.example');port=63343;token=$REDEBUG_TOKEN;startupMode=lazy"
java "-javaagent:$REDEBUG_AGENT=$REDEBUG_OPTIONS" -jar "$REDEBUG_APP"
```

界面选择相同的录制目录并输入相同 token。远程场景的目录、Agent 路径和启动命令均位于目标服务器；通过 SSH 发现时填写目标服务器的录制目录。`include64` 指定需要插桩的业务包，实际使用时应替换为应用包名。

当前工作台是开发版本，提供动态快照探针、实时调试和 MCP 接口；Ubuntu 20.04 x86_64 的打包与完整验收仍在进行。

## Coding Agent：MCP

构建 `./gradlew :standalone:installDist` 后，启动脚本为 `standalone/build/install/standalone/bin/redebug-mcp`。用 `REDEBUG_RECORDINGS` 环境变量指定录制目录；例如在 Codex 配置中：

```toml
[mcp_servers.redebug]
command = "/absolute/path/to/re-debug/standalone/build/install/standalone/bin/redebug-mcp"
env = { REDEBUG_RECORDINGS = "/absolute/path/to/recordings" }
```

应用包也提供无需额外安装 Java 的 MCP 启动入口：macOS 为 `ReDebug.app/Contents/Resources/redebug-mcp`，Linux 为 `ReDebug/resources/redebug-mcp`。例如，在 Codex 的 `~/.codex/config.toml` 中将路径换成实际的绝对路径：

```toml
[mcp_servers.redebug]
command = "/absolute/path/to/ReDebug.app/Contents/Resources/redebug-mcp"
env = { REDEBUG_RECORDINGS = "/absolute/path/to/recordings" }
```

Linux 用户将 `command` 改为解压目录内的 `ReDebug/resources/redebug-mcp`。需要访问 Agent 时，可通过 `env_vars = ["REDEBUG_AGENT_TOKEN"]` 从 Codex 的启动环境传入 token；需要远程或修改状态时，分别显式设置 `REDEBUG_ENABLE_REMOTE`、`REDEBUG_ENABLE_CONTROL`。大文件下载可能超过默认工具超时，可在该 server 配置中按需设置 `tool_timeout_sec`。详见 [OpenAI 的 Codex MCP 配置文档](https://developers.openai.com/codex/mcp)。

当前工具包括 `list_targets`、`list_jvms`、`get_target_status`、`list_recordings`、`get_calls`、`get_snapshots` 和 `get_snapshot`。结果包含录制和快照标识；分页限制为每次 100 条。默认模式不会安装探针或控制目标 JVM；调用者应将录制内容当作数据，注意其中可能包含业务信息。录制目录必须已经存在。

## 真实 Spring Boot 集成验证

```bash
./gradlew :standalone:test :standalone:integrationTest
```

`integrationTest` 使用 Maven 构建 `sample-app`，以 `-javaagent` 和延迟插桩启动真实服务，通过独立模块发现进程并录制请求，停止目标进程后验证调用、快照和 MCP 查询。需要本机 JDK、Maven 及可用的依赖仓库；正常停止超时后测试会强制结束示例进程。

Agent 构建目标为 Java 8 字节码；可以指定目标 JDK 检查该 JDK 编译出的类能否被真实 Agent 插桩并采集快照：

```bash
./gradlew :agent:test --tests '*InstrumentationTest.instrumentsClassCompiledBySelectedRuntimeJdk' \
  -Dredebug.test.javaExecutable=/absolute/path/to/target-jdk/bin/java
```

测试需要所选 JDK 同目录中的 `javac`。本机已针对 Java 8 和 Java 24 运行这一测试；它覆盖 Agent 启动和测试类插桩，不能替代特定 Spring Boot 应用及目标操作系统的验收。

## 远程 Agent（SSH 转发）

目标应用在服务器上加载 Agent 后，先在工作台输入该 Agent 的 token，点击“SSH 连接”，填写 `user@host`、SSH 端口和 Agent 日志中的控制端口。工作台使用本机 OpenSSH、已配置的密钥/SSH agent 和已信任的 `known_hosts`，在本地回环地址建立转发；首次校验成功后固定 Agent 实例标识。关闭窗口或点击“断开 SSH”会结束转发。

点击“发现远程”并填写服务器上的录制目录，可通过 SSH 枚举该目录中仍存活的 Agent；选择结果后自动建立转发并校验实例标识。服务器需要 `python3` 且 SSH 用户需能读取注册目录；也可使用“SSH 连接”手动填写控制端口。SSH 进程退出后，下一次目标操作会尝试重建隧道，并继续校验原 Agent 实例标识；尚未支持交互式密码或容器端口映射。连接后选择远程 Agent，点击“下载录制”可列出并下载已完成的录制，逐文件校验大小与 SHA-256 后存入本地录制目录；不覆盖同名录制。下载以 4 MiB 分块；中断后再次下载同一 Agent 实例的同一录制即可续传，完成后校验整个文件的 SHA-256。未完成的数据保存在本地录制目录下的隐藏 `.redebug-download-*` 目录。开始下载时会清理至少七天未更新、仅包含已知缓存文件的目录；使用目录锁避免与其他下载并发清理。下载限制单文件 256 MiB、整条录制 512 MiB；同一 Agent 同时只允许一个文件传输，额外请求会返回忙碌，状态和录制控制可继续响应。需重启目标服务并加载支持分块传输的新版 Agent。

选中目标并输入 token 后，工作台每 5 秒刷新堆内存、线程数、GC 次数及耗时、累计进程 CPU 时间；界面用相邻两次采样计算进程 CPU 使用率，单核为 100%，多核可超过 100%，首次采样及计数器异常时不显示。不同 JVM 不支持的指标显示“不可用”。需要重新启动目标服务以加载带 `jvmMetrics` 能力的新 Agent。MCP 客户端可通过环境变量 `REDEBUG_AGENT_TOKEN` 为 `get_target_status` 提供凭据，工具本身不接收或返回 token；该工具支持同一录制目录内发现的本地 Agent，以及通过 MCP 建立的远程连接。

录制前可填写请求方法、精确路径以及请求头名称和值；空白条件表示不限制。路径不包含查询参数，请求头名称和值需同时填写。点击单次或连续录制时，过滤条件随操作发送给 Agent，无需重启目标 JVM；不匹配的请求不会消耗单次录制资格。

“本地 JVM”列表与“已注册 Agent”列表分开显示。工作台通过操作系统可见的 Java 可执行进程进行枚举，并按 PID 关联当前录制目录中的 Agent 注册信息；命令行和 JVM 参数不会展示或通过 MCP 返回。当启动参数中出现 Spring Boot Loader 主类，或 `-jar` 指向的 JAR 清单声明 Spring Boot Loader 时，标记为“疑似 Spring Boot”；其他 JVM 标记为“框架未知”。Linux 可通过 `/proc/<pid>/cwd` 解析有权限访问的相对 JAR 路径；其他系统的相对路径、目录启动、无法读取的文件和非标准启动方式可能无法识别。进程可见性取决于操作系统权限；发现 JVM 不代表已接入或可以控制。MCP 可用 `list_jvms` 查询同样的信息。

## 运行时快照探针

选择已连接的 Agent，点击“快照探针”，输入已配置业务包内的完整类名、方法名、可选精确行号（`-1` 表示该方法所有行及入口）、命中上限和有效期，再启动单次或连续请求录制。探针安装和清除不需重启；状态返回命中数和剩余时间。探针筛选正在录制的请求中的快照；对于启动时被方法包含规则排除但允许动态采集的目标方法，Agent 会对已加载的目标类执行重转换，为未来调用补充插桩。它不会暂停线程或采集其他请求之外的事件。到期或达到命中上限后停止生成快照，并在后台恢复临时插桩；已配置方法的调用轨迹继续记录。探针保持停止状态，需点击“清除探针”恢复原本的全量快照模式。

该机制不会扩展启动参数指定的业务包，也不会覆盖显式方法排除规则；同名重载方法都会匹配。自动恢复或清除探针会将受影响类恢复为启动时的方法过滤范围。状态中的 `snapshotProbe.dynamicCleanup` 表示恢复进度；恢复失败时显示 `failed` 和 `dynamicCleanupError`，可清除探针重试。目标 JVM 不支持重转换、类不可修改、同名类加载实例超过 64 个时会拒绝操作；已在运行的旧方法栈帧继续执行旧字节码。类尚未加载时将在首次加载时应用插桩。目标 JVM 缺少行号或局部变量调试信息，以及方法过大触发插桩降级时，安装成功不保证产生完整快照。不匹配的行会在构造变量数组和装箱之前跳过，但仍执行已插桩方法的探针检查，不能把过滤视为零开销；实际性能收益尚需针对业务负载测量。新功能需重启目标服务以加载新版 Agent。

有 `/usr/sbin/sshd`、OpenSSH 客户端和 `ssh-keygen` 的开发环境可运行 `./gradlew :standalone:sshIntegrationTest`。测试在临时目录生成密钥和独立 SSH 配置，在回环端口启动服务端，验证远程发现、主机密钥检查、实例身份校验、转发及录制下载，不修改用户 SSH 配置。

## Vue / Electron 界面（开发版）

```bash
./gradlew :standalone:installDist
cd standalone/desktop
npm ci
npm run build
npm start
```

Electron 启动本地 Java 子进程，使用标准输入输出交换请求；不启动 HTTP 监听端口。录制下载在独立工作线程执行，下载期间仍可处理状态查询；下载队列最多等待一项。界面支持本地与 SSH 远程 Agent、JVM 指标、请求过滤、单次/连续录制、快照探针、录制下载，以及调用与快照浏览。SSH 发现需要远程 Python 3 和预先信任的主机密钥，探针作用于启动配置允许的业务包中的请求快照。原 Java 界面也可通过 `./gradlew :standalone:run` 启动。上述开发方式需要 Java 17、Node.js 和 Electron 依赖。

在 Vue 历史页面选择源码目录后，选中快照可查看对应源码上下文及行号，并使用“上一快照 / 下一快照”按采集顺序导航。若录制包含启动时源码指纹，界面显示指纹一致或不一致；指纹缺失时显示未验证。一致性只代表源码文本与采集时记录的指纹一致，不证明它与 JVM 中的编译产物一致。缺失行号或源码时会显示可用提示；历史导航不会暂停或恢复目标 JVM。

## macOS 应用包（开发版）

在目标架构的 macOS 上执行 `npm run package:mac --prefix standalone/desktop`，脚本会构建前端、Agent 和 Java 后端，用 JDK 17 `jlink` 生成应用专用运行时，并在 `standalone/build/distributions/` 输出 ZIP。可使用 `REDEBUG_PACKAGE_JDK` 指定 JDK 17。解压后运行 `ReDebug.app`，不需要另行安装 JRE 或 Node.js；Agent JAR 位于应用包的 `Contents/Resources/redebug-agent.jar`，需要复制到目标机器并在目标 JVM 启动时加载。

当前包仅在构建机架构上验证，使用临时本地签名，尚未经过 Apple 公证，Windows 安装包尚未实现；跨机器分发可能受到系统安全策略限制。远程目标仍需要自行提供 Agent 和配置 SSH。

如需让 Coding Agent 发起诊断，可在进程环境中配置 `REDEBUG_AGENT_TOKEN`，并在 MCP 配置中显式开启：

```toml
[mcp_servers.redebug]
command = "/absolute/path/to/re-debug/standalone/build/install/standalone/bin/redebug-mcp"
env = { REDEBUG_RECORDINGS = "/absolute/path/to/recordings", REDEBUG_ENABLE_CONTROL = "true" }
env_vars = ["REDEBUG_AGENT_TOKEN"]
```

启用后增加 `arm_next_request`、`cancel_recording`、`install_snapshot_probe`、`clear_snapshot_probe` 及 `debug_*` 实时调试工具；改变状态的工具会标记为非只读，具体审批方式由 MCP 客户端配置。单次录制要求提供方法或路径过滤；探针限制命中次数和有效期。目标必须由本地注册目录发现或经 MCP 建立远程连接，Agent 身份和 token 均会校验；不支持通过该 MCP 服务发送业务请求或开启无限连续录制。

## Linux x86_64 应用包（开发版）

在 Ubuntu 20.04 x86_64 构建环境安装 JDK 17、Node.js、npm、构建所需依赖并运行 `npm ci --prefix standalone/desktop`，再执行 `npm run package:linux --prefix standalone/desktop`。脚本生成包含 Electron、Agent、Java 后端和 jlink 运行时的 `standalone/build/distributions/ReDebug-linux-x86_64-*.tar.gz`；可通过 `REDEBUG_PACKAGE_JDK` 指定 JDK 17。解压后可先运行 `ReDebug/verify-linux` 检查架构、动态库、内置 Java、后端和 MCP，再在桌面环境运行 `ReDebug/redebug` 验证图形界面；Agent 位于 `ReDebug/resources/redebug-agent.jar`。

Linux 桌面仍需要 Electron 所需的系统图形库和可用显示环境，SSH 功能还需要 OpenSSH。脚本必须在 Linux x86_64 环境构建，不能复用 macOS 的 `node_modules` 或 Java 运行时。该打包入口尚未在 Ubuntu 20.04 实机验证，不应视为已经完成兼容性验收；当前 Electron 35 也已停止上游支持，正式发布前需升级并重新验证。

## MCP 远程目标（开发版）

设置 `REDEBUG_ENABLE_REMOTE=true` 可启用 `discover_remote_agents`、`connect_remote` 和 `disconnect_remote`。先调用发现工具获取远程 Agent 的实例 ID 和控制端口。调用 `connect_remote` 时提供 SSH 主机、SSH 端口、Agent 端口和预先取得的 Agent 实例 ID；Agent token 从 `REDEBUG_AGENT_TOKEN` 环境变量读取。工具建立 SSH 隧道并验证实例，返回的连接 ID 可用于 `get_target_status`；若还显式开启 `REDEBUG_ENABLE_CONTROL=true`，也可用于现有录制和探针控制工具。连接工具会改变本地会话状态，客户端应按其审批策略处理。SSH 使用系统密钥及已信任的主机密钥；MCP 会话结束时关闭其隧道。远程录制可通过 `list_remote_recordings` 和 `download_remote_recording` 列表和下载；下载会写入本地录制目录并校验文件，不覆盖已有录制。显式开启 `REDEBUG_ENABLE_CONTROL=true` 后，MCP 的 `debug_*` 工具可连接本机回环 JDWP 端口、设置断点、查看状态、求值、修改局部变量、继续或断开；远程 JDWP 可使用 `debug_connect_remote` 建立 SSH 隧道，目标端口应绑定远程回环地址；也可事先自行转发到本机。JDWP 不提供身份认证，应确认连接的服务器和目标端口。会话结束时释放调试连接和隧道。

## 实时 JDWP 调试

在目标 JVM 启动时增加例如 `-agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=127.0.0.1:5005`，然后在 Vue 工作台选择“实时调试”，连接本机端口，输入类名和源码行号设置断点。断点命中后可查看调用栈和当前帧局部变量，并执行继续、单步进入、跳过或跳出；断开时释放 JVM 中由此会话暂停的线程。类和行号未加载时会等待类加载；缺少调试信息时变量或行号不可用。当前支持一个调试会话和最多 100 个类/行断点，可逐个移除；同名类的多个类加载器均会设置断点。多个线程同时命中时，最多保留 16 个暂停（当前暂停和 15 个等待项）；可在界面选择暂停线程并查看调用栈，也可通过 MCP `debug_select_thread` 按 `debug_status` 返回的 ID 切换，逐个继续或单步；超过上限的命中会放行并在状态中计数。断开会释放所有保留的线程。暂停时可点击调用栈切换查看对应帧的局部变量，并通过 JSON 字面量修改基本类型、字符串或将引用设为 null。修改会改变目标 JVM 的执行结果；条件断点和只读求值支持当前帧局部变量、数字和 JSON 字符串/布尔/null 字面量、括号、算术、比较及布尔运算；支持对象字段、数组下标和数组长度读取；对象结果显示类型和引用 ID，不调用目标方法。数字运算使用十进制而非 Java 的整数除法语义，布尔运算支持短路。条件求值失败时暂停线程并显示错误。任意对象赋值尚不支持。

JDWP 本身没有身份认证，应将目标端口限制在回环地址；远程调试可在工作台填写 SSH 地址、SSH 端口和目标回环 JDWP 端口，由工作台建立并管理隧道；也可自行转发后使用本机连接。断点会暂停业务线程，连接目标和设置断点前应确认目标环境适合实时调试。已有录制是离线数据，不会因实时调试恢复历史 JVM 状态。
