# ReDebug Marketplace 首发材料

## 商店简介

**显示名称** ReDebug

ReDebug records Spring MVC requests so you can inspect what happened after a request finishes. Browse method calls, exceptions, and captured variables, then open a recorded line snapshot in the IDE's native Debug window. You can inspect saved recordings even after the application stops.

- Record the next request handled by a Spring Boot application running with the ReDebug Java agent.
- Inspect the recorded call sequence, captured variables, and exception path.
- Explicitly resend a request to its original address or a base URL you select.

**免费首发说明**

All current features, including continuous recording, are free. Future releases may offer additional paid features.

首发使用 Free、Apache 2.0、公开的对应版本源码链接。建议标签为 Debugger、Spring。上传前核实源码版本。

    ./gradlew :idea-plugin:test :idea-plugin:buildPlugin -PpluginVersion=0.6.0

## 给 JetBrains 审核员的说明

ReDebug uses a bundled Java agent for application-side recording. To try it, open the Spring Boot sample project from the source repository, start the application with ReDebug recording enabled, arm a single recording in the ReDebug tool window, and make a request to the sample service. Open the saved recording in History and select a captured line to inspect its variables. Stop the sample application and reopen the recording to verify offline viewing.

When recording is enabled, the Java agent can capture request headers and bodies, method calls, exceptions, and selected program values. Recordings are saved to a configurable directory, which defaults to `redebug-recordings` in the project. ReDebug offers redaction and user-controlled deletion. Explicit replay can send recorded request data to the selected HTTP destination. The optional MCP server listens on loopback and provides debugging data to the authenticated client the user connects. That client can process data under its own settings.

## 后续 Freemium 准备资料

- JetBrains Vendor 档案、Trader 状态与收款资料。
- 公开支持邮箱已配置为 `yaoshengjie431@gmail.com`。如按开源许可发布，还需填写公开源码地址。
- 商业发布权及适用于本次发布的 EULA，连同现有开源组件的许可证。
- JetBrains 确认的 Product Code、付费授权接入和试用测试结果。
- 正式版 ZIP、核实过的 IDEA 兼容范围、使用示例和以演示数据制作的截图。

## 当前验证结果

Plugin Verifier 1.411 对 IDEA 2023.1.5（IC-231.9392.1）和 IDEA 2026.2.1（IU-262.9437.185）均报告兼容，同时报告了弃用、即将移除及内部 API 用法。试打包已检查 ZIP 中的 Freemium 描述、许可证文本以及与产品描述一致的运行时 Product Code。正式版应对最终 ZIP 重跑验证，并用真实试用和购买许可证分别验证 Pro 功能。

## 后续 Freemium 打包

发布制品只使用 `:idea-plugin:buildPlugin` 生成的 ZIP。包内附带 IDEA 插件运行所需的 Java Agent 和共享运行库。浏览器扩展、独立工作台、示例应用及仓库源码无需作为插件文件上传。

确认商家产品资料后，用正式产品参数运行。Marketplace 主版本号应对应插件版本号的主、次版本，例如 `1.0.0` 对应 `10`。

```bash
./gradlew :idea-plugin:buildPlugin \
  "-PpluginVersion=${redebug_release_version:?填写正式版本号}" \
  "-PmarketplaceProductCode=${redebug_product_code:?填写 JetBrains 确认的 Product Code}" \
  "-PmarketplaceReleaseDate=${redebug_release_date:?填写主版本发布日期 YYYYMMDD}" \
  "-PmarketplaceReleaseVersion=${redebug_marketplace_version:?填写 Marketplace 主版本号}"
```

仅传稳定版 pluginVersion 即可构建免费版。保持插件 ID com.github.redebug 和所有现有功能免费。未来仅在新增付费功能的执行入口调用 MarketplaceLicense.requireProFeature()，并同步更新构建脚本中的商店描述。提前公告收费范围，测试无许可证、试用、购买、过期四种状态，确认连续录制和历史记录始终可用。

参考 [Freemium 发布流程](https://plugins.jetbrains.com/docs/marketplace/freemium.html) 和 [Marketplace 审核准则](https://plugins.jetbrains.com/docs/marketplace/jetbrains-marketplace-approval-guidelines.html)。
