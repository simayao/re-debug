# 录制性能实机对照

在 macOS 上以 JDK 17、G1、256–512 MiB 堆启动本地 Spring Boot 示例。压测 POST /filelist，使用独立临时目录。基线来自改动前的工作区构建，含当时尚未提交的代码。

## 同等覆盖率下的结果

每种模式、每个版本各 4 轮，交替新旧版本的执行顺序，每轮独立启动 JVM，4 并发，预热 60 次，正式请求 300 次。两版都用 wait 策略。下表取各轮中位数，P95 先分轮计算。

| 模式 | 版本 | 每轮文件字节 | P95 毫秒 | 请求/秒 | 进程 CPU 毫秒 |
|---|---|---:|---:|---:|---:|
| 方法 | 旧 | 5,020,225 | 17.69 | 862 | 1,146 |
| 方法 | 新 | 2,860,919 | 13.83 | 900 | 1,233 |
| 行级 | 旧 | 6,900,462 | 19.73 | 750 | 1,457 |
| 行级 | 新 | 4,735,605 | 15.67 | 762 | 1,489 |

4,800 条录制均未截断。逐条核对，每条均有 20 个调用事件，方法模式 0 个快照，行级模式 21 个快照。旧版两份调用文件逐字节相同。新版只写 calls.jsonl。原本直接读取 trace.jsonl 的脚本需要适配。

文件体积的降幅取决于调用事件占比。两种模式各有一轮新版 P95 高于旧版，进程 CPU 中位数均上升。测量包括 JVM 预热波动、写盘收尾及指标采集，不宜推断线上延迟或 CPU 一定降低。此负载不覆盖数据库交互。

## 容量满额

24 个请求线程，容量 4，分两波共 40 次。默认跳过策略实测 4 条录制、36 次跳过。等待策略 40 条录制、0 次跳过。两组响应全部正确，录制快照未串请求。跳过数量随调度变化。需要连续完整链路时建议选等待并监控超时。

## 本地复测

设置 JAVA_HOME 指向 JDK 17，预先构建 sample-app。保存旧版 Agent 后，对新旧 JAR 分别执行基准命令。若需交错顺序，使用每次一轮并轮换两个 JAR。

```sh
./gradlew --offline test :idea-plugin:buildPlugin :webstorm-plugin:buildPlugin
python3 -B scripts/test-continuous-recording.py --default-policy
python3 -B scripts/test-continuous-recording.py
python3 -B scripts/benchmark-recording.py --agent "$AGENT_JAR" --workers 4 --warmup 60 --requests 300 --rounds 4 --modes methods,lines
```

实测 SHA-256 前 16 位为旧 Agent de2148c3c1383c17、新 Agent f8a9c066ba95bace、示例应用 20560ab652e73ce7。已核对 IDEA 插件包中的 Agent 与实测新版 JAR 完整摘要一致。
