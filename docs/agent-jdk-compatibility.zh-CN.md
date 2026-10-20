# Agent JDK 兼容性

IDEA 插件使用 Java 17 字节码，Agent 自身代码使用 Java 8 字节码。开发或启动 Gradle 时使用的 JDK 与目标 Spring Boot 进程的 JDK 是两个独立配置；目标进程由 IDEA Run Configuration 的 JRE 决定。

Agent 使用 Byte Buddy 1.17.8 和 ASM 9.9，以识别 Java 26 class 文件（major version 70），同时保留 Java 17 class 文件（major version 61）的处理能力。所有 ASM 模块保持同一版本。

发布的 `fatAgentJar` 将 ASM 和 Byte Buddy 重定位至 `com.github.redebug.agent.internal`，避免目标应用或其他 Agent 的旧版依赖覆盖增强所用的类。请使用插件内置的 `redebug-agent.jar` 或 `redebug-agent-*-all.jar`，普通模块 JAR 不包含完整运行依赖。

## 验证

```sh
./gradlew :agent:test :idea-plugin:test :idea-plugin:buildPlugin
```

- `AgentCompatibilityTest` 从最终 Agent JAR 的独立类加载器测试 Java 17/26 class 文件解析与行级增强，并检查没有暴露原始依赖包名。Java 26 样本由 ASM 生成，这一测试不等于在真实 JDK 26 上运行 Spring Boot。
- `InstrumentationTest` 在 JDK 17 子进程中使用真实 `-javaagent`，包括在宿主 classpath 优先放置 ASM 7.3.1 的场景，检查无增强错误且生成行快照。

## 更新安装

从 `idea-plugin/build/distributions` 安装新 ZIP，重启 IDEA，再停止并重新启动 Spring Boot 进程。已经运行的进程不会自动切换 Agent，也不会修复旧录制中缺失的变量，需要重新录制。

启动日志输出目标进程的 Java 版本、Agent 路径、ASM 和 Byte Buddy 类来源。若仍有增强异常，请保留对应的完整异常栈；不要仅依据错误消息中的业务类名判断是哪一份 class 字节码触发版本检查。

## 0.2.1：方法解析兼容

时间调用替换使用 `MemberSubstitution.relaxed()`。严格模式会尝试解析方法内所有成员调用，因此无关的泛型桥接方法或 `MethodHandle.invokeExact` 也可能导致整类增强失败，报出 `Could not resolve ... using TypePool`。宽松模式保留无法解析的原始调用，继续替换可解析的 `System.currentTimeMillis()`。

回归测试 `unresolvedUnrelatedCallsDoNotPreventTimeCaptureOrLineTracing` 通过真实 Agent 子进程覆盖 `Json.put(Object,Object):Object` 桥接调用和签名多态调用，检查业务返回值、行快照及时间事件。该测试使用本地模拟 Json 类，不包含 ALS 私有依赖。

## 0.2.2：大方法的逐方法降级

JVM 单个方法的 Code 字节码长度必须小于 65536 字节。插入逐行采集代码可能让原本合法的大方法超过该限制，ASM 会抛出 `MethodTooLargeException`。

行级增强器遇到此异常时，从原始 class 重新构建，仅对超限的具体方法（名称及描述符）关闭行快照，保留调用入口、返回值和异常事件。如果仅调用采集仍超限，则保留该方法原始指令。类中其他方法继续正常增强；多个超限方法分别处理。日志明确输出方法、超限大小和降级方式。

降级方法可能缺少行快照和局部变量；保留原码的方法不由行级增强器生成调用事件。此限制无法通过提高堆内存或切换 JDK 消除，需要重新录制后观察实际采集范围。

`LargeMethodInstrumentationTest` 使用 ASM 构造密集行号方法和接近 64 KiB 的合法方法，验证两级降级、同类普通方法的行采集代码，以及生成 class 的实际加载与返回值。
