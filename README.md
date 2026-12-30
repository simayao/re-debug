# ReDebug · Did the order go through?

**[Full demo · MP4 · 1:23](https://github.com/simayao/re-debug/raw/refs/heads/marketplace-media/redebug-demo.mp4)** · [English subtitles](redebug-en.srt) · [中文字幕](redebug-zh.srt) · [JetBrains Marketplace](https://plugins.jetbrains.com/plugin/37951-redebug)

A ticket booking request returns HTTP 500. Before retrying, see what the server already did. This local Spring Boot example uses a simulated delivery timeout and test data. The video has Mandarin narration and Chinese captions. To use the English subtitles, open the MP4 in a player and load the English SRT file.

![ReDebug call graph, recorded variables and delivery timeout](04-redebug-trace.gif)

| Time | What to look for | 实录看点 |
| --- | --- | --- |
| 00:19 | One booking request fails with HTTP 500. | 点击一次确认，页面提示出票失败。 |
| 00:40 | The call graph shows that saveOrder returned before sendTicket failed. | 调用图显示保存订单正常返回，随后出票超时。 |
| 00:51 | Snapshot 30 shows one affected row and order RD-1001. | 快照 30 里，订单号为 RD-1001，写入行数为 1。 |
| 01:01 | A separate MySQL query confirms the order exists. | 单独查询数据库，核实订单已经写入。 |
| 01:11 | History is read-only. Online replay sends a new request. | 查看历史不会重发请求。在线回放可能重复写入。 |

[Source code · 0.6.0](https://github.com/simayao/re-debug/tree/v0.6.0) · [Report an issue](https://github.com/simayao/re-debug/issues)
