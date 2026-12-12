# Chrome 与 IDEA 场景联调实现计划

## 用户如何使用

以“打开订单页，再点击查询”为第一条验收流程。开发者在 IDEA 的 ReDebug 中选择服务、开启场景录制，在 Chrome DevTools 的 ReDebug 面板配对当前标签页，然后点“录制并刷新”。IDEA 中出现一个可命名的场景，依次展示页面加载、查询点击以及各自时间段内的网络请求。选中失败的订单接口，可以先看浏览器请求和发起位置，再打开这一次后端执行的 History，定位抛出异常的 Java 调用和最后一份变量快照。停止应用、关闭 Chrome 后仍可阅读。

首版目标为 Chrome 100（含）以上、桌面 Chrome DevTools 已打开、一个标签页对应一个场景、一个 IDEA 项目可选多个服务。场景跨刷新持续，后续点击追加步骤，也支持只录制一次点击。已有 Spring MVC、OSF Servlet 及应用包插桩范围继续决定哪些请求有 Java 历史。页面静态资源、第三方请求和缓存命中也应能以浏览器记录出现。

## 采集、归组与关联

| 问题 | 首版实现 | 缺少证据时的呈现 |
| --- | --- | --- |
| 页面发出了哪些请求 | 新增 Manifest V3 扩展，在独立的 DevTools page 订阅 `chrome.devtools.network.onRequestFinished`。先确认监听与 Agent 就绪，再刷新或提示点击。逐条保存方法、脱敏 URL、类型、状态、起始时间、耗时、大小和可用的分段计时。 | 中途打开 DevTools 标记“从此处开始”。记录失败、取消、长连接和跨文档导航在目标版本上的可见性；关闭时标出未覆盖的时段或事件类型。 |
| 用户做了什么 | 在已授权页面的内容脚本捕获可信 click，记录时间、文档、frame、元素角色及允许的稳定标识；支持业务配置的按钮名称。顶层导航另起加载步骤，SPA 路由变更单列边界。 | 没有授权的 frame 仍可出现网络行，动作来源标为未知。按钮标识缺失时使用元素角色，跳过输入值和整段 DOM 文本。 |
| 哪些请求属于某次点击 | 以请求**开始时间**和文档身份排列，以动作和导航划出观察区间。可用发起栈提供代码位置；应用愿意传递动作上下文时才标为明确触发。重叠步骤允许保留多个候选。 | 时间相邻显示“同一时段”。轮询、延迟任务和双击期间无法判定的请求可在“未确定归属”中查看；场景总表保留每条请求。 |
| 浏览器请求对应哪次 Java 执行 | 优先读取已有的 `X-ReDebug-Request-ID`，与当前工作树中 Agent 写入的 `debugRequestId` 及 IDEA 摘要索引对齐。对于普通页面，新增可选能力：已选开发服务在接纳录制、响应尚未提交时回传本次录制 ID。扩展从实际网络响应中读取，IDEA 按所选服务实例及录制 ID 查找。 | 代理丢头、缓存复用、Service Worker 合成、重复 ID 或匹配多份记录时不自动跳转。分别显示历史缓存、等待写盘、多个候选或无匹配。URL、时间和单一 traceId 仅用于查找候选。 |
| 哪里可以看到堆栈 | 请求详情分前端发起栈和后端调用栈。前端保存实际取得的脚本 URL、函数、行列及异步父帧；Java 端复用 History 的调用树、异常、源码和变量。当已有 W3C 传播时，按 trace/span 的父子关系展开下游服务。 | Chrome 的标准 HAR 接口没有承诺提供 JS 栈。先验证版本附加字段；缺失则标为“未提供发起栈”。解析器启动的图片、样式等显示资源来源。 |

Chrome 官方说明，打开 DevTools 前的请求可能缺失；DevTools page 可在整个 DevTools 窗口生命周期内采集，即使用户切换到 Network 或 Console。最低版本统一使用 `chrome.*` 和该版本已支持的回调签名。[Network API](https://developer.chrome.com/docs/extensions/reference/api/devtools/network) · [DevTools 扩展生命周期](https://developer.chrome.com/docs/extensions/how-to/devtools/extend-devtools)

## 模块与数据

- **Chrome 扩展**新增 `chrome-extension/`。DevTools page 负责当前标签页的网络流和配对，内容脚本负责动作，按导航重建文档身份。面板显示项目、录制范围、连接状态与丢失计数。扩展在上传和暂存前过滤查询参数、请求头、URL 中的凭据及脚本 URL；正文默认关闭。
- **IDEA 插件**在 ReDebug 工具窗口新增“场景”。项目级本地 HTTP 接收器绑定回环地址和动态端口。一次性配对码交换短期凭据并绑定项目和扩展来源，仅接受场景协议。批次包含协议版本、场景 ID 和单调递增序号，确认持久化后再应答；扩展保存有上限的待确认批次，重连补传，IDEA 幂等去重。项目关闭后终止接收。浏览器页面无法取得配对凭据。[Chrome 扩展跨源请求权限](https://developer.chrome.com/docs/extensions/develop/concepts/network-requests)
- **Java Agent**复用 `Recorder`、`DispatcherAdvice` 和连续录制。新增响应关联选项限开发服务显式开启，在入口取得 response，对已接纳请求写入不含业务数据的 ID。覆盖 javax/jakarta、已提交响应及代理路径。浏览器无需统一改写业务请求头。IDEA 记录本场景启动的录制范围，停止时保留用户此前已启动的连续录制。
- **离线存储**在录制库旁增加独立场景目录。场景清单保存版本、服务、能力、开始结束状态和缺口；事件文件保存步骤、网络行和栈；后端引用保存服务实例及录制 ID。IDEA 在后台索引，异步写盘的录制到达后补链。录制已清理时保留网络行并显示“历史已清理”。旧录制可以照常独立打开。

## 建议交付顺序

| 阶段 | 交付物 | 通过条件 |
| --- | --- | --- |
| 0 · 验证 Chrome 100 能力 | 在 `sample-app` 加一页固定请求清单，制作最小扩展原型。用 Chrome 100 和实施时的稳定版逐项记录 Network 行、发起栈、失败、重定向、缓存和刷新边界。 | 有逐版本能力表和差异样例。若 HAR 无法提供必需的 fetch/XHR 发起栈，在同源授权页面验证小范围的调用点采集，保留原返回值、异常和请求语义；通过后才纳入首版。 |
| 1 · 页面到 IDEA | 交付配对、录制并刷新、动作标记、网络批次传输，以及离线场景列表和时间线。 | 无 Agent 时可完成浏览器录制。样例页中每个已完成的预期 HTTP 请求出现一次；刷新不丢首个文档，IDEA 断开重连后无重复。 |
| 2 · 请求到 Java History | 接入所选服务连续录制、关联响应头、摘要索引和 History 跳转；后端晚于浏览器写盘时更新链接。 | 同路径并发请求返回顺序颠倒，仍分别打开正确的 Java 记录；缓存命中和代理丢头不产生错误跳转；停止服务后仍能查看栈和变量。 |
| 3 · 场景归因与交付 | 完成瀑布图、点击步骤与后台请求筛选、可用前端栈、错误和截断提示、容量上限、中英文资源以及安装包和使用说明。 | 双击、轮询、跨域、重定向、异常及断线用例通过；敏感字段不进入扩展待发队列和场景文件；已有单次、连续录制及 History 回归通过。 |
| 4 · 独立评估增强采集 | 若需要关闭 DevTools 也能录制，增加显式启用的 `chrome.debugger` 模式，通过 CDP 采集请求生命周期、initiator、WebSocket 握手等。按需增加前端 source map 定位。 | 单独验证 DevTools 争用、调试器脱离、后台休眠、跨进程 iframe 和 worker 覆盖。Chrome 118 才提供活跃调试会话保活，125 才支持扁平子会话；100 的兼容路径以实测结果发布。 |

增强模式的版本边界来自 Chrome 的扩展接口和生命周期文档。[Debugger API](https://developer.chrome.com/docs/extensions/reference/api/debugger) · [Service Worker 生命周期](https://developer.chrome.com/docs/extensions/develop/concepts/service-workers/lifecycle)

## 端到端验收样例

1. **页面加载**。先录制再刷新。样例包含 HTML、JS、CSS、图片和两个并发接口。对照样例请求清单和 Chrome Network，核对请求数、状态、导航归组及耗时顺序。
2. **点击与并发**。点击“查询”发送两个相同路径的请求，故意让后发请求先完成，另起一条定时轮询。用样例业务参数核对两份 Java 快照，要求零错链；轮询仅凭时间不能获得“明确触发”标记。
3. **异常与异步**。按钮触发一个成功接口、一个抛出异常的接口和一个延迟请求。选中失败行应能查看已采集的前端发起位置、后端异常和最后一份 Java 快照；关闭 Chrome 和 JVM 后重复打开。
4. **边界与恢复**。逐一验证 302、304、内存缓存、跨域调用、跨域 iframe、Service Worker、长连接、取消、代理移除关联头、Agent 跳过录制、写盘滞后和 IDEA 重启。每项记录实际覆盖、部分覆盖或无法观测的原因。
5. **兼容与负载**。扩展在 Chrome 100 及当前稳定版实机验收。插件按项目的 IDEA 2023.1 编译基线构建，在项目既有验收版运行真实工具窗口；再以含 1,000 条网络记录的场景验证排序、分页、保存和重新打开，报告落盘体积、界面耗时及丢失数。

## 当前联调入口

1. 在 Chrome 的扩展管理页以开发者模式加载仓库中的 `chrome-extension/`。打开样例应用的 `/redebug-scenario/index.html` 和 DevTools 的 ReDebug 面板。
2. 在 IDEA 的 ReDebug → 浏览器场景点击“开启配对”，把连接值粘贴到 Chrome 面板。对样例站点点击 “Enable page clicks”，然后点击 “Start and reload”。
3. 需要 Java History 时，向样例服务的 JVM 增加 `-Dredebug.browser.recordingHeader=true`，用 Agent 启动服务，在 IDEA 的在线操作页开启连续录制。把 `com.github.redebug.sample` 配置为业务包，以采集方法和变量。
4. 在 Chrome 中点击“并发查询”或“触发异常”。停止录制后确认面板显示已同步，在 IDEA 刷新场景并选择采集文件。选中接口行再点“打开 Java 历史”。如果录制仍在写盘，等待完成后重试。

当前实现按修订号同步整个有界场景，Chrome 面板打开期间会自动重试。IDEA 支持时间排序和查看已取得的浏览器发起栈。Chrome 100 实机覆盖、DevTools 关闭后的续录、跨会话持久待发、按动作筛选和瀑布图属于后续验收范围。

### 从场景打开 Vue 源码

在 IDEA 的另一个项目窗口打开 Vue 前端项目，例如 `/Volumes/AnshuoData/安硕/als-web`，等待项目索引完成。重新加载扩展，在 Vue 开发页面点击 “Enable page clicks”，再录制一次按钮操作。在 IDEA 的浏览器场景中选中点击或请求，点击“打开 Vue 源码”。

候选菜单展示请求发起栈里的 Vue 文件，以及录制到的点击组件和它的 Vue 父组件。请求行中的“前一次点击的组件”按时间提供上下文。相同路径在多个打开的项目中命中时，菜单列出项目和完整路径供选择。首次跳转打开 Vue 文件，编译后的行列映射需要另外接入 source map。Vue 组件链依赖页面开发构建暴露的组件元数据。

如果前后端使用不同仓库和 IDE，在后端 IDEA 的「浏览器场景 → 前端设置」填写 WebStorm 打开的前端项目根目录，例如 `/Volumes/AnshuoData/安硕/als-web`。项目设置会记住该路径。`/Applications/WebStorm.app` 安装方式可留空启动器；其他位置可填写 WebStorm 的命令行启动器可执行文件。选中请求或点击、点击「打开 Vue 源码」，再选择要交给 WebStorm 的文件。解析优先匹配 Vite 提供的路径，再在前端仓库内查找路径后缀，同名候选可按完整路径区分。

### 记录前端方法调用栈

在 Chrome DevTools 的 ReDebug 面板先点 “Enable page clicks” 授权当前站点，再勾选 “Record fetch / XHR call stacks” 开始录制。IDEA 场景表会出现“前端调用”行，选中后可查看调用 `fetch` 或 `XMLHttpRequest.send` 时可见的 JavaScript 函数名、脚本路径、行列和 V8 提供的异步帧。对同一 URL 的每次调用各自生成一行。Chrome 提供的网络请求发起栈仍可在对应请求行查看。

例如点击“并发查询”，调用栈可显示业务函数、请求封装和组件事件处理器。栈帧中的 Vue 路径可通过“打开 Vue 源码”交给 IDEA 或 WebStorm。探针覆盖已授权的页面主框架，使用 “Start and reload” 可在页面脚本开始前启用。无网络调用的方法、其他 frame、worker 和浏览器无法还原的异步父链没有这一类调用记录。

WebStorm 模式也能解析带行列的打包脚本帧。插件在已配置的前端仓库内查找脚本旁的本地 v3 `.map`，将位置映射到源码，菜单显示源码行列并可打开对应文件。例如门户验证码的打包帧可映射回 `packages/base/src/views/login/index.vue` 和 `packages/base/src/mixin/loginMixin.js`。查找范围为仓库内与脚本同名的本地映射文件。选中有映射位置的候选时，插件通过 WebStorm 启动器传递源码行列。
