# ReDebug 安装指南 · Codex 入口

若已拿到完整安装目录，直接从下方第 1 步开始。若只有源码，在仓库根目录配置 JDK 17 和 Python 3.9+，在 macOS 或 Linux 执行 `python3 scripts/package-install-kit.py`。首次构建需能下载 Gradle 依赖。最后两行分别给出安装目录和整包 ZIP。每次打包使用独立目录。

可直接交给 Codex 的任务指令

> 读取安装目录里的 AGENTS.md 和 install.json，校验 SHA256SUMS。按本机已有的 IDEA、WebStorm 和 Chrome 安装对应组件。保留用户配置、现有项目及未保存编辑。按本文验收并报告实际版本、安装位置、通过项和需要手动完成的步骤。除非另有授权，不启动业务服务、不录制业务请求、不修改 MCP 配置。

## 1. 确认安装范围和文件

解压最外层 ReDebug ZIP，进入含 `install.json` 的目录。以 `components` 中的文件名为准。不要把整包 ZIP 直接安装到 IDE。

- macOS 在该目录执行 `shasum -a 256 -c SHA256SUMS`，Linux 使用 `sha256sum -c SHA256SUMS`。若校验不通过，停止安装并重新取得完整包。
- Windows 在安装目录执行以下 PowerShell。

```powershell
Get-Content .\SHA256SUMS | ForEach-Object {
    $digest, $file = $_ -split '  ', 2
    if ((Get-FileHash -Algorithm SHA256 -LiteralPath $file).Hash -ne $digest) {
        throw "Checksum mismatch: $file"
    }
}
```

安装前记录 IDE 版本和已有 ReDebug 版本。保留旧插件 ZIP 或备份原插件目录。同为 SNAPSHOT 也可能是不同构建，按校验值区分。重启前先处理未保存工作。以下步骤不需要把凭据发给 Codex。

## 2. 安装 IDE 插件

| 目标 | install.json 的键 | 验收入口 |
|---|---|---|
| IntelliJ IDEA，Java 项目 | `idea-plugin` | View → Tool Windows → ReDebug |
| WebStorm，前端项目 | `webstorm-plugin` | View → Tool Windows → ReDebug Scenarios |

分别在对应 IDE 打开 Settings → Plugins → 齿轮 → Install Plugin from Disk，选择对应的完整 ZIP，按提示重启。插件 ZIP 保持压缩。已用 IDEA 2026.2.1 和 WebStorm 2025.3.1 进行窗口验收。

IDEA 中打开 Java 项目，确认源码目录已标为 Sources Root。在 ReDebug 设置的采集页填入实际应用包名前缀并保存。插件已内置 Agent，无需再添加第二个 -javaagent。已运行的目标 JVM 在下次重启后加载更新。若只阅读已有记录，选择包含各条录制子目录的根目录，不需要启动服务。

## 3. 连接前端和浏览器

1. 在 IDEA → ReDebug → 浏览器场景点击 WebStorm。将本机连接串输入 WebStorm 的 ReDebug Scenarios，点击 Connect。重启网关后重新配对。
2. 将 `chrome` ZIP 解压到长期保留的位置。在 `chrome://extensions` 打开开发者模式，点击“加载已解压的扩展程序”，选择直接包含 manifest.json 的 chrome-extension 文件夹。扩展要求 Chrome 100 或更新版本。
3. IDEA → 浏览器场景点击“开启配对”。将这条浏览器专用连接串输入 Chrome DevTools 的 ReDebug 面板。它与 WebStorm 网关连接串分开使用。若面板未显示，关闭 DevTools 后重开。
4. 在授权的测试页面按需启用 Enable page clicks、Fetch / XHR stacks。经授权后使用 Start、Stop、Sync to IDEA 验证采集。仅查看历史场景可以跳过此步。配对码不要写入共享文件或验收截图。

## 4. 独立组件与 Codex 接入（可选）

- `standalone` 需要 JDK 17。解压后进入其中的 standalone-* 目录，macOS/Linux 运行 `sh bin/standalone`，Windows 运行 `bin\standalone.bat`。离线阅读无需安装 IDE。对应的 stdio MCP 启动脚本为 `bin/redebug-mcp` 和 `bin/redebug-mcp.bat`。可通过环境变量 `REDEBUG_RECORDINGS` 指向已有录制根目录。
- `agent` 是从本包 IDEA 插件提取的独立 Java Agent，仅在手动配置目标 JVM 时使用。它不是双击运行的应用。不要把其他版本的薄 JAR 当作 Agent。
- 如需授权 Codex 使用 IDE 的 MCP，打开 IDEA → ReDebug → 设置 → AI 调试 → 启动本地 MCP，或 WebStorm → ReDebug Scenarios → AI MCP → Start MCP。选择 Codex，按插件生成的 TOML 合并到本机 Codex 配置，保留其他配置，重开 Codex 会话验证工具可见。端口和令牌仅在本机使用，不得提交或写入报告。

## 5. 验收与回退

- 核对插件名称、版本和工具窗口。只完成安装时，报告“已安装，未验证业务联调”。
- 有本地场景时检查首次打开能自动加载，选中请求可看到完整 URL。WebStorm 选择请求，使用 Open frontend 核对源码行，使用 Open backend in IDEA 核对唯一录制和 Java 行号。出现多条匹配时应拒绝跳转。
- 如需回退，先停止此次启动的网关和 MCP。在 Plugins 中卸载或禁用新版，按原步骤安装备份 ZIP 并重启。Chrome 仅移除本次加载的扩展。保留用户录制目录和其他项目设置。
