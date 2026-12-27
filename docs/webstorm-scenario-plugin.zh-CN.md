# WebStorm 场景插件与 AI MCP

ReDebug 现在提供两个互补的插件：

- **IDEA 插件**（仓库主模块）：录制 Spring MVC 请求、浏览浏览器场景、打开 Java History。
- **WebStorm 插件**（`webstorm-plugin/`）：在前端项目里查看场景的页面与请求，并一键跳回 IDEA 的后端实现；同时内置一个 MCP 服务，让 AI Agent 运行本项目 npm 脚本并显示在 WebStorm 的 Run 工具窗口。

## 场景查看与后端跳转

### 配对

1. 在 IDEA 的 ReDebug → 浏览器场景中点击 **WebStorm** 按钮，启动本地网关，状态栏显示连接串 `port:token`。
2. 在 WebStorm 打开前端项目，安装 `webstorm-plugin-*.zip`，打开底部的 **ReDebug Scenarios** 工具窗口，粘贴连接串并点击 **Connect**。

网关只绑定 `127.0.0.1`，使用 Bearer token 鉴权，仅本机进程可访问。IDEA 重启后连接串会变化，需要重新粘贴。

### 页面列表与请求

选中一个场景后，工具窗口按页面（导航事件）分组列出：

- **Page** 行：页面 URL（导航事件），加粗显示。
- **Request** 行：该页面期间发出的 HTTP 请求（方法、URL、状态、耗时），带 ReDebug 录制链接的请求可直接跳转。
- **Frontend call / Click** 行：已采集的前端调用与点击（弱化显示）。

选中 Request 或 Frontend call 行时，下方显示捕获的 JavaScript 发起栈（函数名、脚本路径、行列）。

### 跳转到 IDEA 后端实现

选中一条带录制链接的请求，点击 **Open backend in IDEA**：

1. WebStorm 通过 IDEA 网关的 `POST /openBackend` 发送 `recordingId` / `debugRequestId`。
2. IDEA 在录制库中查找唯一匹配的录制，切到 Recordings 页并打开 History。
3. 解析入口调用的类、方法和录制行号，在 IDEA 编辑器中打开对应代码行。
4. WebStorm 状态栏显示 IDEA 打开的类、文件和行号。

找不到唯一录制时（录制尚未写盘、多个候选、或 Agent 未启用录制），IDEA 返回明确原因，WebStorm 显示在状态栏。

## AI MCP：运行 npm 脚本

WebStorm 插件内置一个本地 MCP 服务器，让 Claude Code / Codex 控制 **本 WebStorm 项目** 的 npm 脚本：

| 工具 | 作用 |
| --- | --- |
| `ws_scripts_list` | 读取项目根 `package.json` 的 `scripts` |
| `ws_script_run` | 以 WebStorm 运行配置启动一个脚本（如 `dev:main`）；同脚本已运行时先停止再启动 |
| `ws_script_stop` | 停止某脚本的运行进程 |
| `ws_run_status` | 列出脚本的运行状态和上次退出码 |

进程以标准运行配置启动，**直接出现在 WebStorm 的 Run 工具窗口**，可正常查看输出、手动停止。

### 接入 Claude Code

1. 在 WebStorm 的 ReDebug Scenarios 工具窗口点击 **AI MCP…** → **Start MCP**，选择 Claude Code，复制 `claude --mcp-config '<临时文件>'` 命令。
2. 在项目终端执行该命令启动 Agent。

### 接入 Codex

选择 Codex 客户端后复制 TOML 配置到 `config.toml`。

示例会话：

```text
> 用 ws_scripts_list 看看有哪些脚本，然后运行 dev:main
> （开发服务启动后）停止 dev:main
```

## 构建与安装

```bash
./gradlew :webstorm-plugin:buildPlugin
# 产物：webstorm-plugin/build/distributions/webstorm-plugin-*.zip
```

WebStorm → Settings → Plugins → 齿轮菜单 → Install Plugin from Disk…

## 限制

- 场景数据依赖 IDEA 在线（网关轮询本地场景目录）；IDEA 未开启 WebStorm 网关或场景未同步时列表为空。
- 跳转后端代码行要求该请求已被 Agent 录制并写盘（录制完成后再点跳转）；录制缺失时无法跳转。
- MCP 仅管理自定义的「ReDebug npm script」运行配置，不读取 WebStorm 既有的 npm/JavaScript 运行配置。
- 插件基于平台 API 构建（不依赖 JS 插件），兼容 WebStorm 2023.1 及以上。
