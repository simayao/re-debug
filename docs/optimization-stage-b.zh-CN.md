# 阶段 B 首批：异步录制生命周期

实施日期：2026-10-06。本批完成优化计划 O4，并补充 O7 的真实异步路径验证。保留此前的快照、插桩和插件改动。

## 实现结果

- 任务令牌只能结算一次。拒绝提交、执行前取消、正常结束和异常结束都能释放等待计数；重复包装不重复登记。
- 内联执行保存并恢复提交线程的调用栈和最近帧，线程池执行结束后清理上下文。取消正在运行的 Future 会记录取消事件，但不会提前认定业务代码已经停止。
- 请求结束后显示 `waiting`，发布中显示 `writing`。未发布前不能开始另一份录制，避免多份未结束录制累积。
- 异步等待默认 30 秒，范围 100–3,600,000 毫秒。超时以 `asyncTimeout` 发布部分记录，不中断业务任务；迟到事件不改写旧文件，也不会混入新录制。
- 单份记录默认最多登记 1024 个未结算任务，超过后正常执行业务、标记 `maxAsyncTasks`。完成后清理录制负载，超时或取消后解除令牌对录制的引用。
- 写入失败显示 `failed` 和 `lastError`，保留最近成功路径；点击 `Stop` 确认错误后可重新录制。列表排除隐藏临时目录，避免把未完成写入当成成功记录。
- 插件增加 `Async wait (ms)` 配置；Details 显示截断原因及异步计数；控制状态增加未结算任务数和写入错误。
- 普通 ExecutorService 的三种 submit 重载、CompletableFuture 工厂和 Spring 的 execute/submit 路径贯通。提交上下文防止内部 FutureTask 重复登记；仅替换普通虚调用，保留执行器的 `super` 调用，避免递归分派。

超时从请求结束时开始计时，不是业务执行超时。`durationNanos` 仍表示 HTTP 请求录制区间的耗时，异步帧可能位于该区间之后。取消与超时计数可以重叠：已取消但仍未退出的任务可能最终超时。

## 验证

先运行新增的 7 个核心回归测试，全部在旧实现上失败；修复后通过。随后补充运行中取消、运行中超时、工作线程复用、任务上限、异常结束、取消与执行竞态、写入失败恢复，以及真实 JVM 路径。

```bash
./gradlew --offline :agent:test :idea-plugin:test buildPlugin
scripts/test-springboot-agent.sh
```

- Agent：35 项测试通过；插件：7 项测试通过；共 42 项，0 失败、0 错误。
- 真实 `-javaagent` JVM 使用 `-Xverify:all`，验证 JDK ExecutorService、三种 submit 形式、CompletableFuture 工厂、嵌套提交执行器、Spring 6.1.6 ThreadPoolTaskExecutor，以及 Spring `@Async` 代理返回 Future 时的上下文传播。
- 真实 JVM 场景明确检查未结算计数，累计 3 次拒绝、4 次取消、0 次超时；业务返回值和执行次数保持正确。
- 运行中取消测试确认仍处于等待状态，业务退出后才发布；运行中超时测试确认业务继续执行，已发布文件保持不变。取消与执行的竞态循环确认计数不为负且最终为 0。
- Spring Boot 3.2.5 集成脚本输出 `PASS`，请求体、响应与源码行变量录制正常。
- Spring 6.1.6 仅为测试依赖，与 sample-app 一致；Agent JAR 不包含 Spring 测试依赖。
- `git diff --check` 通过，插件 ZIP 已构建。

插件产物：`idea-plugin/build/distributions/idea-plugin-0.1.0-SNAPSHOT.zip`。

## 后续范围

下一批优先实施 O5：统一方法事件、快照和交互的预算，按真实编码量限制资源，并引入有界后台写盘。本批同步写入仍可能阻塞请求结束、任务完成、取消回调或截止时间线程；全局内存/磁盘预算尚未修复。

O6 仅补充了隐藏临时目录过滤，尚未完成清单版本、坏行、缺文件和调用关系诊断。原始 Thread、ScheduledExecutorService、CompletableFuture 后续阶段、Reactor、自定义丢弃队列和手工取消的原始 FutureTask 不保证自动传播或即时结算；未执行或未结算任务由等待超时兜底。

尚未执行其他 Spring/JDK 组合、IDEA Plugin Verifier、IDEA 界面人工验收或性能压测。写入失败目前支持诊断和确认，不提供对失败负载的自动重试。

后续 O5 交付见 [预算与后台写盘验证记录](optimization-stage-b-budget.zh-CN.md)，本文测试数量与限制保留 O4 完成时的历史结果。
