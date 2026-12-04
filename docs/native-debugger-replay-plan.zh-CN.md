# IDEA 原生 Debug 工具窗口历史帧浏览：开发计划与技术依据

日期：2026-10-20。状态：P0–P3 已实现，P4 验收进行中；最新结果见 [实现与验证](native-debugger-verification.zh-CN.md)。以下保留实施方案及交付标准。

## 1. 目标与交付边界

在 ReDebug 中选中录制和快照，点击 `Open in IDEA Debugger`，打开 IDEA 自己的 Debug 工具窗口。用户通过原生 Frames 选择历史栈层，通过原生 Variables 展开冻结变量，点击栈层定位源码，并通过历史导航操作直接跳到任意已录制的快照。

历史浏览无需启动应用、连接 Agent 或附加 JVM。请求、数据库和下游服务的调用只发生在原始录制阶段。这里的“恢复某一帧”是向调试器展示该帧的已采集状态，不是恢复 JVM 内存和执行现场。

首版交付范围：

- 原生 Debug 会话、Frames、Variables、源码导航。
- 快照 ID 跳转、前后快照、首尾快照、返回上次位置，复用请求/线程/调用范围和筛选。
- 父栈层来源快照、异步因果关系、采集缺失和截断提示。
- Stop 关闭历史会话；多录制会话之间、历史会话与真实 Java Debug 之间互不影响。
- 在现有 2023.1.5 沙箱及本机 2026.2.1 本地模式验证。

首版不提供表达式求值、Set Value、方法执行、Drop Frame、热替换、真实断点执行或全 JVM 线程快照。原生 F7/F8 等单步语义另列增强阶段；首版用明确命名的历史导航动作完成浏览。Remote Development 不属于本轮承诺。

## 2. 技术结论与依据

推荐实现独立的 `XDebugProcess` 历史数据适配器，由 XDebugger 创建原生调试界面。无需实现 JDI/JDWP 服务，也无需把历史数据注入真实 Java 调试会话。

### 2.1 已核实的 SDK 扩展点

已使用 `javap` 核对本地 IDEA 2023.1.5 SDK 的 `lib/app.jar`。下表方法在当前编译基线中存在；表中的历史数据实现属于本项目设计，仍须平台原型验证。

| 平台 API | 计划用途 | 对应历史数据 |
| --- | --- | --- |
| `XDebuggerManager.startSessionAndShowTab(...)`、`XDebugProcessStarter` | 创建独立 Debug 会话 | 录制路径、请求摘要、初始快照 ID |
| `XDebugProcess.sessionInitialized()` | 会话初始化后发布初始历史位置 | 当前时间游标 |
| `XDebugSession.positionReached(XSuspendContext)` | 向平台发布新的历史挂起上下文 | 每次跳转生成的不可变视图 |
| `XSuspendContext` | 提供当前历史执行上下文 | 游标对应线程与栈 |
| `XExecutionStack.getTopFrame/computeStackFrames` | 填充原生 Frames，支持分批枚举 | `HistoryIndex.stack(cursor)` 经语义分类后的栈层 |
| `XStackFrame.computeChildren` | 填充选中栈层的 Variables | 该调用不晚于游标的最近快照 |
| `XStackFrame.getSourcePosition` | 让平台定位源码 | 类、方法描述符、历史行号解析结果 |
| `XStackFrame.getEqualityObject` | 同一调用跨快照保留变量展开状态 | 录制会话 ID + `callId`，不复用旧变量值 |
| `XValue.computePresentation/computeChildren` | 原生变量摘要与按需展开 | 已冻结的 JSON 对象树 |
| `XValue.getModifier()`、`XStackFrame.getEvaluator()` | 不提供修改和执行能力 | 返回 `null` |
| `XDebugProcess.registerAdditionalActions(...)` | 添加历史跳转、前后浏览动作 | `HistorySession` 操作 |
| `XDebugProcess.createTabLayouter()` | 如需要，提供历史导航/诊断附加页 | 时间轴、来源和录制完整性信息 |

JetBrains 的 [`XDebugProcess` 源码说明](https://raw.githubusercontent.com/JetBrains/intellij-community/idea/231.9392.1/platform/xdebugger-api/src/com/intellij/xdebugger/XDebugProcess.java)明确支持插件实现调试过程，并通过 `startSessionAndShowTab` 创建会话。它有默认进程处理器，因此“调试会话”这个抽象本身并不要求插件启动操作系统进程。

[`XDebugSession` 契约](https://raw.githubusercontent.com/JetBrains/intellij-community/idea/231.9392.1/platform/xdebugger-api/src/com/intellij/xdebugger/XDebugSession.java)提供位置发布和当前栈帧选择入口；会话由平台创建，插件不自行实现该接口。[`XStackFrame` 契约](https://raw.githubusercontent.com/JetBrains/intellij-community/idea/231.9392.1/platform/xdebugger-api/src/com/intellij/xdebugger/frame/XStackFrame.java)将选中栈层与 Variables 联系起来，并允许不提供 evaluator。[`XValue` 契约](https://raw.githubusercontent.com/JetBrains/intellij-community/idea/231.9392.1/platform/xdebugger-api/src/com/intellij/xdebugger/frame/XValue.java)提供值呈现、子节点和可选 modifier。

### 2.2 已有代码如何复用

| 当前代码 | 已有能力 | 计划变更 |
| --- | --- | --- |
| `RecordingRepository`、`TraceModels` | v1/v2 解析、冻结变量、完整性诊断 | 原则上复用，首版不升级采集协议 |
| `HistoryIndex` | ID、调用、线程索引；父调用前驱快照；逻辑栈 | 增加供适配层消费的结构化关系类型，避免依赖英文标签判断 |
| `HistorySession` | 时间游标、观察调用、范围、筛选、回退 | 用统一控制器串行操作，输出不可变视图 |
| `HistoryDebugPanel` | Swing 时间轴、栈、变量和异步加载 | 抽出加载/会话控制；保留现有入口，并提供原生 Debug 打开动作 |
| `SourceResolver` | 内部类、构造器、重载、record 源码定位 | 拆分“解析位置”与“打开编辑器/绘制标记”，原生模式返回 `XSourcePosition` |
| `VariableTree` | JSON 按需展开与缺失/引用/截断显示 | 提取与 Swing 无关的值描述逻辑，供 `HistoryXValue` 复用 |
| `ReDebugToolWindowFactory` | 录制选择、只读与在线入口 | 加入原生历史会话入口；不引入在线控制依赖 |

数据方向：

```mermaid
flowchart LR
    A[本地录制文件] --> B[RecordingRepository / HistoryIndex]
    B --> C[HistorySessionController]
    C --> D[不可变 HistoryView]
    D --> E[HistoryDebugProcess / XSuspendContext]
    E --> F[IDEA 原生 Frames]
    E --> G[IDEA 原生 Variables]
    D --> H[SourceResolver]
    H --> I[XSourcePosition / IDEA 编辑器]
    J[历史导航动作] --> C
```

## 3. 数据与交互约定

### 3.1 时间游标与栈层选择

`snapshotId` 决定观察时间，`callId` 决定观察的调用实例。原生 Frames 中点击父栈层只改变观察调用，不移动时间游标；跳转快照才创建新的历史上下文。

一个 `HistoryView` 至少包含：会话 ID、游标快照 ID、视图版本号、活动线程、栈层列表、各层来源快照、诊断。`HistoryStackFrame` 在构造时绑定该视图，异步回调不得重新读取可变的“当前游标”，防止快速跳转时旧变量串入新帧。

平台选择事件同步到控制器时增加重入保护。231 的 `XDebugSessionListener.stackFrameChanged()` 可作为验证起点；新版平台须通过会话适配层获取选择，不从前端树节点强制转换插件对象。`getSourcePosition()` 和 `computeChildren()` 保持查询语义，不通过这些可能被重复调用的方法修改游标。

### 3.2 父栈层和异步来源

现有采集并未同步保存所有活动栈层的局部变量。父层使用 `atOrBefore(callId, cursor.snapshotId)`，在原生帧标签及 Variables 的独立元数据分组中显示来源 ID、采集时间差和“最近采集值”。找不到前驱快照时显示“未采集”，禁止借用未来值。

Frames 的主要列表展示当前游标线程的已采集活动栈。跨线程祖先或已结束祖先在单独的“异步来源（历史因果链）”执行栈中展示；未知线程关系和损坏引用有明确标签。这个辅助执行栈不代表同时挂起的真实线程。首版不列出请求中所有线程并宣称它们处于同一时刻。

父层源码位置同样来自其最近采集快照；不能将其行号宣称为当前游标时刻的精确返回地址。仍保留“按当前工程源码定位，版本未验证”的提示。

### 3.3 变量和源码

- 变量只展开 JSON；不实例化业务类、不反射取业务属性、不调用 `toString()` 或 getter。
- 区分 `null`、未采集、引用、不可访问字段、采集截断与查看深度限制；引用无法解析时保留引用 ID。
- 原生子节点分批添加，并检查节点是否过期；大集合不得一次创建全部 UI 节点。
- `SourceResolver` 通过读操作解析 PSI，返回位置与降级诊断；缺源码时帧位置可为 `null`，变量仍可阅读。
- 原生会话使用平台源码位置标记，避免旧 Swing 查看器的历史高亮重复叠加。标题持续显示 `ReDebug History · Read-only`，说明高亮属于历史快照。

### 3.4 原生动作的只读边界

| 操作 | 首版行为 |
| --- | --- |
| Frames 选择、Variables 展开、复制值、源码导航 | 允许，只读本地数据 |
| Jump to snapshot、Previous/Next、First/Last、Back | 允许，更新历史上下文 |
| Stop / 关闭标签页 | 取消任务、清理会话和数据引用 |
| Evaluate、Watches 求值、Set Value、Drop Frame | 不提供对应能力 |
| Resume、Step Into/Over/Out、Run to Cursor、Pause | 首版禁止执行；由会话能力与过程入口双重拦截 |
| Java 断点 | 本历史会话不注册断点处理器，不修改其他会话断点 |

不能只隐藏按钮。原生快捷键或菜单仍可能调用过程入口，应覆盖相关方法，拒绝执行并保持可阅读状态，避免落入默认实现的 `AbstractMethodError`。需在原型验证 `checkCanPerformCommands()` 对快捷键和会话状态的实际影响；即使平台仍显示某些动作，也必须无副作用。

历史动作直接调用历史控制器，不调用平台 `resume()` 模拟跳转。重复 `positionReached()`、边界跳转和 Stop 生命周期的准确时序作为第一阶段的验证重点；不在未验证前假定暂停状态可任意重复刷新。

## 4. 版本兼容策略

项目当前配置为 `platformVersion=2023.1.5`、Java 17、`sinceBuild=231`。本机安装的 IDEA 是 2026.2.1，build `262.9437.185`。当前 `untilBuild` 为空不等于已通过新版验证。

JetBrains 已说明，2026.1 的调试器 UI 创建改为异步，`getUI()`、`getRunContentDescriptor()` 等旧式直接访问存在兼容风险；数据提供接口仍可用于本地模式。新增内容优先通过 `createTabLayouter()` 接入，不依赖 `XDebugSessionImpl` 和 UI 树内部实现。依据：[官方调试器架构迁移说明](https://blog.jetbrains.com/platform/2026/01/platform-debugger-architecture-redesign-for-remote-development-in-2026-1/)。

实施时把版本相关启动、动作和选择同步收口到小型适配层。阶段一在 231 和 262 上同时验证：若公共 API 子集足够，则维持单一制品；若出现二进制或行为不兼容，则先确定分版本制品或提高最低版本的方案，再推进界面开发，不用广泛反射绕过平台契约。

在 `plugin.xml` 显式声明实际使用的 XDebugger 模块依赖，并通过 Plugin Verifier 验证。模块名称依据：[JetBrains 平台模块表](https://plugins.jetbrains.com/docs/intellij/plugin-compatibility.html)。

## 5. 分阶段实施计划

| 阶段 | 开发任务 | 完成标准 | 依赖 |
| --- | --- | --- | --- |
| P0：原生接入与兼容原型 | 最小 `HistoryDebugProcess`、单栈双快照、变量、来源位置、打开/停止；确认原生动作禁用和重复位置发布 | 231、262 本地模式均能在原生窗口切帧；无需 JVM；关闭后无残留任务或错误 | 无 |
| P1：共享历史控制层 | 提取控制器和不可变视图；加载取消、版本检查、结构化栈关系；拆分源码与变量呈现逻辑 | 现有浏览行为回归通过；新旧查看器可共享模型实现，各会话状态独立 | P0 技术路线确认 |
| P2：原生栈与变量 | 实现 `HistorySuspendContext`、`HistoryExecutionStack`、`HistoryStackFrame`、`HistoryXValue`；支持缺失/异步/父层来源 | 递归调用不混淆，父层不取未来值；对象树按需展开；源码降级可见 | P1 |
| P3：入口与历史导航 | 录制列表和已有快照处新增打开动作；原生工具栏提供跳转/前后/范围；诊断附加页；会话复用和清理 | 从选中快照直接打开；切父层保持游标；连续跳转无旧回调污染；Stop 不影响业务进程 | P2 |
| P4：只读验收与发布 | 平台集成、真实录制离线验收、性能、两版本 UI 联调与 Plugin Verifier；更新说明和制品版本 | 下述验收矩阵全部通过；交付 ZIP、操作说明和验证报告 | P3 |

建议每阶段形成一个可审查提交。P0 通过才表示接入方式经过运行验证；P3 完成形成用户可操作版本；P4 完成才视为交付。当前计划不把接口存在当作联调已通过。

会话所有权：一个原生会话拥有一个控制器和一套取消令牌；同一录制重复打开默认定位已有历史会话，提供显式新会话入口时才复制状态。原查看器与原生窗口可以复用不可变录制索引，但不隐式共享可变游标。关闭录制列表不得终止仍在使用的原生会话。

## 6. 验收矩阵

| 层次 | 场景与证据 |
| --- | --- |
| 模型测试 | 任意有效/无效 ID、同一行多次执行、递归 `callId`、父层前驱、未知线程、异步祖先、v1 无快照、损坏/截断 |
| 适配器测试 | 原生栈层顺序、变量摘要与分批子节点、来源元数据、过期回调取消、同一调用展开状态保持且值刷新 |
| 平台集成 | 真正创建 `XDebugSession`；`positionReached` 后读取当前上下文；选择父层、跳转、Stop、重开、多会话；验证拒绝动作后仍能浏览 |
| 副作用验收 | 复用现有真实 Agent + 文件 H2 + HTTP 计数服务录制夹具；应用退出后，用原生会话执行全套操作，确认数据库计数/校验值不变、业务 HTTP 与 Agent 请求计数不增加 |
| UI 联调 | 在 2023.1.5 与 2026.2.1 的 Debug 窗口操作原生 Frames/Variables；验证快捷键、源码高亮、父层提示、窄窗口、关闭与重开；保留截图与日志 |
| 性能 | 复用 20 万事件样本；测量加载、首次原生帧呈现、随机跳转、变量展开和关闭后引用释放；后台加载可取消，EDT 不承担全量解析与索引 |
| 构建兼容 | 执行项目测试与 `buildPlugin`；对声明支持的目标版本运行 Plugin Verifier；记录实际覆盖版本和未验证范围 |

交付门槛：应用和 Agent 停止后，在原生 Debug 窗口从末尾直接跳到中间快照，选择父栈层并展开变量，再前后导航和关闭会话，全程没有新增业务 HTTP/SQL/Agent 调用。与真实 Java Debug 会话同时打开时，不得改变其执行状态或断点配置。

性能以现有样本作为比较基线，必须报告机器环境和实际测量结果；不能由模型索引测试推断原生调试窗口性能。

## 7. 后续增强：将原生单步映射为历史导航

在首版验收后独立实现：

- Step Into：当前线程内下一个已采集快照。
- Step Over：以时间游标所属调用为基准，跳过子调用，定位本调用下一快照；本调用结束时寻找同线程活动祖先的后续快照。
- Step Out：定位同线程活动父调用在当前调用结束后的首个已采集快照。
- Run to Cursor：在选定历史范围中查找相同源文件与行的下一个快照；不执行代码。
- Previous：历史反向导航，保留明确的自定义动作名称。

这些操作是“在已采集位置之间移动”，可能跳过未采集代码。循环必须保留相同行号的不同快照；异步因果父调用不能充当同步 Step Out 的返回目标。目标缺失时保留当前位置并提示原因。Resume 是否提供“历史连续播放”另行定义，避免与真实恢复执行混淆。

只读路径表达式（例如 `order.items[0].name`）如后续需要，可用独立 JSON 路径解释器支持；不接入 Java evaluator，也不支持方法调用或赋值。
