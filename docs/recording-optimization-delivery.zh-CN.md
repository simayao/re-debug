# 连续录制与历史分析优化交付

日期：2026-10-26。基于当前 0.6.0-SNAPSHOT 工作区增量实现，保留已有连续录制和 Controller 调用改动。

2026-10-30 更新：行抽样优化、窄窗口布局、性能实验及当前兼容性结果见 [性能评估](recording-performance-evaluation.zh-CN.md) 和下方最终验收。真实 OSF A→B 业务联调由使用者自行执行。

2026-10-29 更新：补充 OSF 3.3 HTTP 客户端追踪传播与独立 Servlet 录制入口。原因、使用方式和验证边界见 [OSF 跨服务录制](osf-cross-service.zh-CN.md)。下方测试数量与安装包校验值已更新为此次构建结果。

2026-10-30 更新：历史调用栈与原生历史 Frames 增加红色异常图标和加粗“异常退出”标记；时间线将异常调用最后一份已采集状态标为“异常退出前的最后快照”，未选中时使用浅红底色。顶部提示异常类型/消息，悬停及原生变量元数据提供异常说明。选中行保留原有高亮对比，普通行不会继承异常样式。此标记依据异常退出事件；最后快照不等同于准确抛出行，也不代表捕获了方法内部自行捕获的所有异常。旧格式缺少事件序号时，使用异常调用的最后一份快照。已有异常事件的旧录制无需重录。

本次验证：`./gradlew --offline :idea-plugin:test :idea-plugin:buildPlugin` 成功，插件全量 87 项测试通过，包含 5 项异常显示专门测试及原生 Frames 标记断言；离屏截图为 `idea-plugin/build/reports/exception-frames-ui.png`，已检查提示与标记可见。未以离屏渲染代替真实 IDEA 窗口验收。Agent 未修改，沿用上次 84 项通过结果。

## 按优先级执行的计划与结果

| 顺序 | 优先级 | 本轮代码交付 | 边界与后续工作 |
| --- | --- | --- | --- |
| 1 | P0 | 容量满额跳过、限时/无限等待；跳过、超时、等待数统计 | 默认等待从无限改为 5000 ms；超时放行业务但不录制 |
| 2 | P0 | 进程级录制缓冲预算、写盘队列深度、低磁盘空间保护、资源停止诊断 | 约束保留的数据和预留请求缓冲，不是整个 JVM 堆或瞬时编码分配的硬上限 |
| 3 | P1 | 按天数/数量/容量自动清理，收藏保护、多选删除及容量预览 | 自动清理默认关闭，按输出目录作用于其中所有服务；收藏及未知文件可能使容量无法降到目标值 |
| 4 | P1 | 持久化快照元数据索引、分块磁盘分页及双重 SHA-256 校验、后台调用图布局、视口绘制与选中定位 | 索引启动仍需顺序校验源文件；分页按需读取快照元数据，变量正文仍在导航或展开时读取 |
| 5 | P1 | 方法包含/排除通配符、方法调用/逐行采集档位、行访问抽样 | 行抽样仍有注入点开销；抽样后的相邻快照不表示相邻源码行 |
| 6 | P1 | 最慢调用、异常路径、两份录制的方法统计及冻结变量对比 | 变量取各方法首次调用的首份已采集帧，不保证并发调用的业务对应关系；已有逐帧差异与 Next change 保留 |
| 7 | P2 | 已有 traceparent / X-Correlation-ID / X-Request-ID 关联；可选 W3C traceparent 下游传播 | 默认关闭；目前覆盖 URLConnection、JDK HttpClient 和 Spring ClientHttpRequest，不提供跨 JVM 同步时间线 |
| 8 | P2 | 录制压力状态展示、白名单诊断 JSON 导出、中英文界面、工具窗口首次使用引导 | 导出不包含 token、URL、目录路径、请求内容或原始异常文本 |

快照差量压缩和完整运行时 CPU/分配/GC 性能矩阵仍未实现；索引与导航分页解决的是读取和内存占用，不代表录制负载成本已经量化。HTTP 自动传播为显式 opt-in，须按下方联调覆盖范围理解。

## 使用

1. 安装 `idea-plugin/build/distributions/idea-plugin-0.6.0-SNAPSHOT.zip`，重启 IDEA。
2. 在 **设置 → 录制限制** 配置容量策略、总缓冲预算、最小磁盘空间、保留策略及采集精度。
3. 保存设置并重启目标 Spring Boot JVM，使 Agent 参数生效。
4. 录制列表支持多选。收藏录制显示 `★`，自动清理和手工删除都会保护收藏；需先取消收藏才能删除。
5. 删除操作先统计文件体积，再确认条数与预计释放空间。删除前重新检查收藏状态；删除目录先移到隐藏临时名称，避免列表读到删除到一半的记录。
6. **分析** 标签查看最慢调用、异常路径；选择条目跳到历史调用。列表选中两份录制后点击 **对比录制**。
7. 请求已携带有效关联 ID 时，点击 **相关服务录制** 筛选同一 ID 的本地记录。若需自动创建并向下游传播 W3C `traceparent`，在设置中启用 **Propagate HTTP trace context**；默认关闭。
8. **导出诊断**读取已发现 Agent 的状态并导出白名单字段。文件已存在时拒绝覆盖。

## 参数与默认值

| Agent 参数 | 默认值 | 说明 |
| --- | --- | --- |
| `admissionPolicy` | `wait` | `wait` 等待名额；`skip` 满额直接放行业务请求 |
| `admissionWaitMillis` | `5000` | 0 表示无限等待；最大 3600000；只影响等待录制名额的阶段 |
| `maxBufferedBytes` | 536870912 | 总缓冲预算，最小 1 MiB |
| `minFreeDiskBytes` | 268435456 | 写盘前检查的剩余空间下限；0 关闭阈值 |
| `retentionDays` | 0 | 0 关闭按天清理；按录制目录的开始时间判断 |
| `retentionCount` | 0 | 0 关闭按条数清理 |
| `retentionBytes` | 0 | 0 关闭按总字节清理 |
| `captureMode` | `lines` | `methods` 仅采集方法事件，不采集变量快照 |
| `lineSnapshotInterval` | 1 | 每次调用内每 N 次行访问采集一次，首个行访问保留；最大 1000000 |
| `includeMethods64` | 空 | Base64 URL 编码后的逗号分隔 `完整类名#方法名` 模式，支持 `*` |
| `excludeMethods64` | 空 | 同上；排除优先于包含，包级插桩范围仍须匹配 |

例如包含 `com.acme.order.*#*`、排除 `*#toString,*#hashCode`。方法名不区分重载描述符；同名重载遵循同一配置。

进程缓冲按请求预留 `2 × 请求体上限 + 512 KiB`，事件按保留字符串 `2 × 字符数 + 64` 计费。所有在途录制共享原子计数，成功或失败写盘后释放。不是实际堆测量；临时 JSON、脱敏、对象冻结以及应用本身的内存不包含在该估计内。预算过小可能在请求开始时就拒绝录制。

缓冲预算耗尽会停止接收新录制，已有记录保留截断原因并继续完成。低磁盘空间先尝试已启用的保留策略，仍不足则本次写盘失败并停止接收；已有在途记录仍尝试落盘。释放空间或调整配置后可停止并重新开始录制。停止、取消等待、等待超时都不取消业务任务。

`/status` 新增 `bufferedBytes`、`maxBufferedBytes`、`writerQueueDepth`、`waitingAdmissions`、`skippedAdmissions`、`timedOutAdmissions`、`admissionPolicy`、`admissionWaitMillis`。计数在 JVM 生命周期累计。

## 文件与索引

- 保留策略只处理完整命名格式 `yyyyMMdd-HHmmss-SSS-xxxxxxxx` 且具有 `recording.json` 的目录，不处理隐藏临时目录。
- `.pinned` 标记保护录制。含未知文件、子目录或符号链接的录制不自动删除。符号链接不会被跟随。
- Agent 清理和插件收藏/删除使用输出目录中的 `.retention.lock`，协调共享目录的多 JVM 操作。
- `.snapshot-index-v1` 是可重建的派生缓存，保存紧凑的帧 ID、调用 ID、行、栈、变量个数、文件偏移及行摘要，不缓存变量值；分页索引通过有界磁盘页按需解码。删除它后会重新解析 JSONL。
- 源文件 SHA-256 和缓存负载 SHA-256 均校验；同大小、同时间戳的修改也会使缓存失效。损坏或不支持的索引回退原解析；损坏源文件继续显示诊断。
- 只读目录可以正常浏览而不保存索引。首次生成索引增加一次源文件校验与磁盘写入；录制字节限额指 Agent 发布文件，不包含后生成的索引。
- 自动保留在写盘后执行，低磁盘时写盘前也会尝试；没有后台定时清理任务。
- 已打开但未收藏的历史仍可能被清理。需要长期阅读的录制应先收藏；缺失变量文件沿用原有不可用提示。

## 验证

执行命令：

```bash
./gradlew --offline :agent:test :idea-plugin:test :idea-plugin:buildPlugin
python3 scripts/test-continuous-recording.py
```

自动化覆盖容量跳过与超时、共享缓冲预算、超限截断、资源释放、低磁盘失败；保留策略覆盖年龄/条数/字节、收藏、未知文件、符号链接、当前发布目录；实际 ASM 增强验证方法筛选与方法模式保持原返回值；行抽样验证入口、抽样行与方法退出。HTTP 联调脚本覆盖 URLConnection、JDK 同步/异步客户端及 Spring HTTP 客户端的两服务传播与请求完整性。

插件验证覆盖索引热读、同大小同时间修改、索引损坏回退、源损坏诊断、收藏和删除前复查、变量对比、诊断敏感信息排除、设置到 Agent 参数、5000 调用绘图，以及原有离线/原生 Debugger/生命周期回归。

最终测试数量、性能样本和真实并发结果见本文末尾的验收结果。“开始使用”标签及配置采集、在线操作和录制列表导航已在真实 IDEA 沙箱窗口中交互验证。窄窗口布局调整另有离屏组件回归测试。本轮没有重跑完整 IDEA/JDK/Boot 兼容矩阵，不据此扩大原有支持范围。

## 最终验收结果

- 2026-10-30：Agent 90 项、插件 87 项测试通过，失败/错误/跳过均为 0；standalone 常规测试 15 项通过、1 项跳过，单独执行的 Spring Boot 集成测试通过。最新安装包打包成功。
- Agent 的真实 Spring Boot 并发测试：两轮 40/40 请求录制成功，在途峰值 4，验证请求/变量隔离及停止后不再录制。最新证据目录：`/var/folders/z3/ytl64yr55cg7bgtz6pv1l7b80000gn/T/redebug-continuous-cb7xic_2`。
- `python3 scripts/test-http-trace.py --lazy`：成功。URLConnection、JDK 同步/异步及 Spring HTTP 客户端共 8 个上下游关联请求；4 个显式 `traceparent` 均保留，校验请求体/方法/header 未改变，非录制请求不注入。证据目录：`/var/folders/z3/ytl64yr55cg7bgtz6pv1l7b80000gn/T/redebug-http-trace-66gftlta`。
- 20 万事件、19 万快照、19.0 MiB 输入的单次本机测试：首次界面加载 906.7 ms；命中索引后读取仓库并构建导航索引 307.7 ms。前者包含界面加载，后者不含界面渲染，不能直接换算同条件加速比例；不是重复统计的正式性能基准。
- 小规模 JVM 启动探针（JDK 17、每类 20 个方法，100/500 个合成类，每档 3 次；新 JVM，但 OS 缓存未控制）：500 类时无 Agent 的进程就绪中位数 107.6 ms，eager 全范围增强 580.2 ms，限定包 414.3 ms，lazy 139.4 ms；Agent 自报类加载阶段中位数分别为 42、329、161、33 ms。用于确认 lazy 确实把成本移出启动路径，不代表 Spring Boot 业务吞吐或录制期间 CPU/分配/GC 成本。完整样本：`/private/tmp/redebug-startup-check-20261026/summary.json`。
- 5000 调用离屏绘图测试通过，验证旧 2000 调用上限已移除以及远端调用选中可绘制。
- 安装包：`idea-plugin/build/distributions/idea-plugin-0.6.0-SNAPSHOT.zip`（17,863,669 字节）。
- Plugin Verifier 1.411 对当前安装包验证 IDEA IC-231.9392.1 与 IU-262.9437.185 均为 Compatible。前者报告 9 个计划移除、6 个 deprecated 和 1 个 experimental API；后者报告 13 个计划移除、7 个 deprecated、1 个 experimental 和 1 个 internal API。
- 安装包 SHA-256：`689d8df244b8e8777f092846d2736db57d587c29d8e9265798b694b2587e9b41`。
- Agent SHA-256：`f36f0663c3edc1e7c82c165956fbc6208efbae1d8daff1f87f31b48c57f1a19b`；已核对插件包内 `idea-plugin/lib/redebug-agent.jar` 与构建 Agent 字节一致。
- `git diff --check` 通过。未提交或覆盖已有工作区改动。
- 完整 IDEA/JDK/Boot 兼容矩阵、真实业务负载性能测试、生产快照压缩及实际 OSF A→B 业务联调仍未完成。已完成合成 Spring Boot 请求负载和离线压缩评估，见性能评估。
