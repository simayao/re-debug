# 多 Spring Boot 服务监听与录制

版本：0.4.0-SNAPSHOT。开发运行和窗口验收使用 IDEA 2026.2.1；编译 SDK 2023.1.5、since-build 231 保持不变。

## 使用

1. 安装新 ZIP，重启 IDEA，并重新启动需要录制的全部 Spring Boot 应用，使其加载更新后的 Agent。
2. 在 `Settings → Capture` 启用录制注入，Application packages 填写覆盖各模块的包前缀；同一个 IDEA 项目中的应用共用录制目录和 token。
3. 在 `Connection & filters` 启用 `Automatic control port`，各 JVM 自动分配独立控制端口。这里的控制端口与业务 `server.port` 分开。
4. 进入 `Recordings → Online operations`，服务表展示运行配置名、模块、PID、控制端口、录制状态、启动类和最近错误。首次进入会发现并检查服务，也可手动点击 `Discover processes`。
5. 使用 Ctrl/Cmd-click 或 Shift-click 多选服务，然后点击 `Record next request` 或 `Stop recording`。`Record all services` / `Disarm all services` 面向当前表中的全部实例。每个服务分别报告结果，部分失败不会中止其他服务的命令。
6. 在线页可见时默认每 5 秒查询服务状态；可以关闭自动刷新。切换到历史或设置、隐藏工具窗口时停止状态轮询。服务退出后会从发现结果移除，重启后的实例必须重新选择，避免命令误发。
7. 请求采集完成后点击 `Refresh local recordings` 浏览记录。列表显示来源服务，搜索支持服务名、模块、启动类、PID，以及原有方法、URL、时间和录制 ID；Request details 提供完整进程身份。旧记录显示 Unknown service。

关闭自动端口时，服务检查会额外连接手工配置的控制端口；必须先成功验证实例身份才能控制。不同运行配置应取易识别的名称，例如 orders / payments，而不都使用 Application。

`Stop recording` / `Disarm all services` 只撤销尚未开始的录制等待；已经进入采集的请求仍完成当前录制，不会停止业务 JVM。

## 隔离与边界

- 命令在点击时冻结目标实例、端口、token 和筛选条件。后续切换选择或修改设置不会改变已提交命令的目标。
- 使用实例 ID 防止端口复用或重启造成误操作；刷新按实例恢复选择，不按同名服务或行号恢复。
- 单个进程仍一次录制下一次匹配请求，不是自动持续录制全部流量。批量操作使用同一组项目筛选条件，不是每个启动配置独立策略。
- 状态查询使用最多 4 个并行任务，发现批次有 8 秒等待上限；错误逐行显示。取消或关闭面板会丢弃过期结果并释放查询任务。
- Record + resend 要求只选择一个服务，确认框会显示其身份。跨服务重发需显式配置 Replay base URL；不会根据控制端口推测业务地址。
- 多个 JVM 的记录保持独立，尚不合并 A → B 跨服务调用链。Maven spring-boot:run 等派生 JVM 场景，仍需保证 Agent 加载到真正的业务 JVM；本批未增加 Maven fork 参数传播。
- 启动类和模块来自 IDEA Java 启动参数及可获取的模块配置；没有对应元数据的启动方式保留空字段。运行配置名和 PID 仍可区分实例。

## 验证

`JAVA_HOME=<JDK17> ./gradlew --offline test buildPlugin`：Agent 52 项、插件 48 项，共 100 项，失败、错误和跳过均为 0。

新增回归覆盖多服务独立状态、认证失败、批量部分失败、点击后修改设置、旧实例命令拒绝、手工端口验证、来源元数据兼容，以及排序、多选、同名进程重启后选择恢复、隐藏面板禁止命令和关闭清理。

真实 JVM 验证：

```sh
JAVA_HOME=<JDK17> python3 scripts/test-multi-process.py
JAVA_HOME=<JDK17> python3 scripts/test-multi-process.py --multi-module
```

第二条命令生成临时 Maven reactor，离线编译 orders / payments 两个模块，再通过各自不同的 OrdersApplication / PaymentsApplication 启动真实 Spring Boot 应用。两者复用现有示例业务以验证监听隔离，不模拟跨服务链路。验证独立控制端口、实例校验、同时等待录制、取消一个不影响另一个、并发请求分别落盘，以及服务/模块/启动类/PID/实例身份保留。

本次证据：`/var/folders/z3/ytl64yr55cg7bgtz6pv1l7b80000gn/T/redebug-multi-process-ywox2_h2` 和 `redebug-multi-process-wp6auvik`，后者包含 Maven reactor 及 maven.log。

最终包通过 Plugin Verifier 1.411 对 IC-231.9392.1 和 IU-262.9437.185 的检查，均为 Compatible；既有弃用、计划移除、实验性和内部 API 提示仍存在。报告：`idea-plugin/build/reports/verifier-multi-services`。

## IDEA 2026 实际窗口验收

安装最终 ZIP 的 2026.2.1 沙箱连接上述两个真实 JVM，表中同时显示 orders / payments、不同 PID、独立控制端口及 OrdersApplication / PaymentsApplication。

实际点击 `Record all services` 后两行均显示 armed；选中 Service 0 并点击 `Stop recording` 后，Service 0 为 idle、Service 1 仍为 armed；再点击 `Disarm all services`，两行均恢复 idle。

截图和辅助功能树保存在 `idea-plugin/build/reports/multi-services`：`262-services-idle`、`262-services-armed`、`262-one-service-disarmed`、`262-services-disarmed`（各含 png/txt）。平台测试另有 `idea-plugin/build/reports/multi-service-ui.png`，后者不代替真实窗口验收。

当前沙箱内所有插件 JAR 已与最终 ZIP 逐字节比对一致。用于验收的两个 JVM 在验收后清理。

## 制品

`idea-plugin/build/distributions/idea-plugin-0.4.0-SNAPSHOT.zip`

SHA-256：`56d97551a9bedb17994de921b2fec37cf1cd929f0d36f2f6a28dc493555d1c39`。


## 0.6 连续录制

支持选择多个服务后点击“开始连续录制”；每个服务按请求独立采集并发调用。“停止录制”关闭新录制接收并保留已有请求排空。单次按钮仍保留原有语义。详见[连续录制说明](continuous-recording.zh-CN.md)。

### 从请求详情跳转到关联服务

启用 HTTP 跨服务关联后，打开一条录制的「请求详情」，点击「关联服务」。菜单按同一 trace ID 查找本地录制，通过 span 与 parent span 区分直接上下游，并显示接口和 HTTP 状态。选择一项即可打开该服务的历史录制。如果已知父 span 但本地缺少对应录制，菜单会显示父 span ID。仅有普通关联 ID 的旧录制仍可使用录制列表菜单中的「关联服务录制」搜索。

双 JVM 回归 `python3 scripts/test-multi-process.py` 在同一服务、同一接口并发发送三条请求，共享 W3C trace ID，但各用独立请求 ID。验收要求单次录制只保存预先指定的 UUID，录制清单同时保留 `debugRequestId` 和 W3C `correlationId`。该脚本还验证两个服务的 Agent 实例隔离。`python3 scripts/test-http-trace.py` 验证真实双服务的 HTTP 传播和录制关联。

桌面验收使用本机 IntelliJ IDEA 的隔离配置加载插件 ZIP，并导入真实双 JVM HTTP 验收产生的 10 条录制。通过「请求详情 → 关联服务」从服务 0 的 `TraceDiagnosticsController.hop` 跳到服务 1 的 `TraceDiagnosticsController.echo`，确认历史页切换并显示下游方法入口与第 53、54 行的采集帧。

关联录制含有失败调用时，历史页会直接定位首个失败调用的最后一帧。若当前录制没有本地直接下游，可选择打开本地最后一帧。工具窗口测试覆盖两条路径。包含该更新的 ZIP 已通过 Plugin Verifier 1.411 对 IC-231.9392.1 和 IU-262.9437.185 的检查，SHA-256 为 `2ae845ae56e1968c65c336fdff591de08a905ee871f3be778963bb444f085747`。
