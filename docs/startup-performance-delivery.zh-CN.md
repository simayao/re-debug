# 0.5.0 启动性能优化交付

本次实施了启动性能计划的 P0、P1、P2，并提供可选的 P3 轻量启动模式。安装包为 `idea-plugin/build/distributions/idea-plugin-0.5.0-SNAPSHOT.zip`。开发及界面验收使用 IDEA 2026；安装兼容范围继续从 231 开始。

## 实现

| 阶段 | 交付内容 |
| --- | --- |
| P0 | premain、源码采集与注入准备计时；访问/增强类数、字节数、转换累计耗时、失败/降级/重试计数；受限的错误堆栈与诊断 Top 20 慢类；record 回归修复 |
| P1 | 按启动模块及源码依赖采集；文件指纹缓存、VFS 失效及目录/文件元数据复核；2 秒扫描预算和截断标记；一次性汇总编码；按启动配置/模块覆盖与排除包；JDBC 空闲事件快速返回，保留 SQL/参数生命周期关联 |
| P2 | 业务调用替换合并进 ASM 管线，移除业务类的 9 组 MemberSubstitution；框架候选类头过滤；不主动加载目标 Class 的继承解析、按 ClassLoader 弱引用隔离缓存；方法/局部变量作用域预索引与大方法预检；空 scope 跳过返回值装箱 |
| P3 | lazy 模式、后台准备与已加载类重新转换；准备完成后才允许 arm；显式 Prepare selected；逐服务准备状态、耗时与失败；首次准备期间新加载框架类型的再次发现；保留 eager 模式 |

业务调用替换只改写匹配到的时间、Executor 和 CompletableFuture 调用，保留无关调用及 invokedynamic 的引导句柄。这同时消除了原有 record 字段 MethodHandle 的增强异常，并减少转换工作。

对于没有可用类头资源的框架候选，保留原有 Byte Buddy 语义匹配作为回退。帧计算无法安全解析时保留原始类并报告增强失败，避免凭空生成不合法的继承帧。类头缓存值不持有 Class 或 ClassLoader。

lazy 模式保留轻量 JDBC 生命周期钩子，因此准备前创建的 PreparedStatement 及绑定参数在首次录制中仍可关联。准备失败或遇到不可修改的目标业务类会明确失败，不将部分准备伪装为可录制。准备可重复请求，不重复增强。

## 十轮性能结果

固定 Java 17.0.15、`-Xms256m -Xmx512m`，每个组合 10 次，固定随机种子交错运行。覆盖无 Agent、原 0.4 Agent、优化后的完整业务包、空业务包、收窄包和 lazy，共 240 个新 JVM 样本。脚本开始时冻结 Agent 副本并记录 SHA256。

以下为创建 JVM 到就绪日志的墙钟中位数（秒）：

| 场景 | 无 Agent | 原版本 | 0.5 eager | 0.5 lazy |
| --- | ---: | ---: | ---: | ---: |
| 100 个类，每类 20 个方法 | 0.063 | 1.212 | 0.364 | 0.146 |
| 500 个类，每类 20 个方法 | 0.090 | 4.145 | 0.582 | 0.166 |
| 2000 个类，每类 20 个方法 | 0.165 | 14.990 | 1.116 | 0.225 |
| Spring Boot 样例 | 0.847 | 1.873 | 1.377 | 1.028 |

500 类 eager 总启动中位数降低约 86%；main 内部类加载中位数从 3.899 秒降为 0.344 秒，降低约 91%，超过计划中 50% 的优化目标。2000 类 eager 总启动降低约 93%。Spring Boot eager 降低约 26%，lazy 降低约 45%。

P95（秒）：500 类原版本 4.328、eager 0.706、lazy 0.201；2000 类原版本 15.453、eager 1.203、lazy 0.259；Spring Boot 原版本 2.143、eager 1.713、lazy 1.096。

所有新版本样本均无增强失败。原版本 Spring Boot 对照仍会出现已知的 7 条 record 增强异常，保留其日志用于对照。

这些是新 JVM、未主动清空操作系统文件缓存的本机测量，不代表受控的冷磁盘数据；IDEA 运行在后台，未隔离系统其他负载。样例和生成类的倍率也不能直接外推到用户的大型业务程序。真实业务项目的最终启动预算仍需用同一脚本及实际应用校准。

lazy 将增强转移到首次准备，不应把启动收益解释为增强成本消失。真实双模块验收中，两个服务分别准备 17 个已加载业务类，界面记录耗时约 600ms 与 481ms；这两次不是统计性能基准。

完整结果、中位数/P95、Agent 摘要和日志：`idea-plugin/build/reports/startup-analysis/final-050/`。早期 `randomized-10/` 为实现过程中的探索数据；交付数字只引用冻结产物后的 `final-050/`。

## 源码缓存和诊断验证

IDEA 2026 中实际启动同一 Java 配置两次：

| 启动 | 源码读取 | 源码采集耗时 | 总注入准备耗时 |
| --- | ---: | ---: | ---: |
| 首次 | 8 个文件 | 24ms | 27ms |
| 再次 | 0 个文件 | 14ms | 14ms |

两个 JVM 均通过控制端口身份验证，确认使用 0.5.0、lazy 模式，源码索引有 8 个哈希且未截断；进程已停止。日志摘要保存在 `startup-analysis/ide-source-cache.txt`。

缓存失效回归覆盖同大小/同时间的 VFS 修改、新增、删除、共享模块、重复类型歧义以及超时后不复用不完整快照。模块源码范围外或无法确认版本的源文件仍按未知来源处理；不根据目录名盲目排除非标准 package 布局。

独立 JFR 剖析保存在 `startup-analysis/jfr-050/`，未混入十轮计时。此短样本只有 13 个主线程执行采样，主要见 ASM 字节码读取和帧处理，仅作为方向性证据，不作为精确阶段百分比分摊。

`/status` 的 `instrumentation` 为进程累计计数，ASM/framework 累计时间不能相加当作启动墙钟时间。`inputBytes/outputBytes` 统计业务 ASM 管线。`preparation` 返回模式、阶段、耗时、已处理类数和跳过数；录制 manifest 也保留 instrumentation 诊断快照。

手工启动 Agent 时可附加 `diagnostics=true`，退出时输出指标及 Top 20 慢类；默认不输出逐类日志。

## 使用方式

1. 更新插件，重启 IDEA 和各 Spring Boot JVM。
2. 在 ReDebug → Settings → Capture 中选择 Startup instrumentation：`eager` 为立即增强；`lazy` 为轻量启动。默认 eager，保留回退路径。
3. 在 Online operations 中选择服务，点击 Prepare selected 可提前准备；直接 Record next request / Record all services 会先等待准备完成，再进入 armed。
4. Preparation / last error 列显示逐服务准备状态与耗时。准备失败时先查看错误并重启修正后的应用，不能继续消费下一次请求。
5. Settings → Launch overrides 可按精确的启动配置名或模块名设置注入开关与包范围。配置名+模块规则优先，其次配置名，再次模块；包字段为空时继承项目默认。项目级注入开关为总开关。
6. Excluded packages 接受逗号分隔的包前缀。避免把仍需观察的业务域排除。

准备期间可继续查看服务状态。Stop recording / Disarm 可取消等待的录制操作；后台增强准备本身可能继续完成，应用 JVM 不会因此停止。已经执行完的启动代码不能追溯录制。

## 验收证据

- `./gradlew --offline test`：Agent 59 项、插件 56 项，共 115 项，失败/错误/跳过均为零。
- 真正打包 Agent 的 record 用例先在原实现失败，再在新实现通过；时间事件和行快照仍存在。
- eager/lazy 的方法、构造方法、异常与异步生命周期；预加载 Spring Executor、不同 ClassLoader、准备幂等、H2 启动前 SQL/参数及结果 getter 均有回归。
- 控制客户端验证准备完成前不 arm、失败后不 arm、准备期间保留进程身份；覆盖规则通过真实工作区 XML 序列化回归。
- `scripts/test-springboot-agent.sh`：真实 Spring Boot 请求与具名局部变量录制通过。
- `scripts/test-multi-process.py --multi-module` 及 `--lazy`：双模块发现、身份防串、过滤、独立 arm/disarm 与并发录制。
- IDEA 2026 原生界面：lazy 设置保存、覆盖表编辑保存、选中服务准备、全部准备后 armed、全部 disarm；截图与无障碍文本在 `startup-analysis/ui/`。
- Plugin Verifier：IC 231.9392.1 与 IU 262.9437.185 均 Compatible，保留现有弃用/计划移除/实验/内部 API 提示。报告在 `idea-plugin/build/reports/verifier-startup-050/`。

复现性能矩阵：

```bash
python3 scripts/benchmark-startup.py   --agent agent/build/libs/redebug-agent-0.5.0-SNAPSHOT-all.jar   --baseline-agent idea-plugin/build/reports/startup-analysis/baseline-agent.jar   --runs 10 --counts 100,500,2000   --springboot sample-app/target/redebug-sample-app-0.2.0-SNAPSHOT.jar   --output /tmp/redebug-startup-new-run
```

运行前设置 JAVA_HOME。输出目录必须不存在；基线 Agent 取自此前的 0.4 安装包。脚本使用临时端口，结束后停止自己的 JVM。`--profile` 会单独运行一个 JFR 样本，不用于同表计时比较。

安装包 SHA256：`8465e3ad889abf84f20337d32b97ccb31c7f107b76793c0df5fea580370d4e9c`。
性能矩阵中的新 Agent SHA256：`a5fad0dad592728cc1ec87cb161f67868e5a328abde365d95ee19cac1d5cc0d5`，与当前构建及安装包内 Agent 一致。
