# 复杂接口历史调试测试

接口：`POST /debug-scenarios/orders`。完整请求可在 `sample-app/requests.http` 直接执行；执行前在 ReDebug 中点击 `Record next request`。

该接口串联 Controller → Service → Repository、真实本地 H2 INSERT，以及对进程内 loopback HTTP 桩服务的 POST。HTTP 桩使用随机本地端口，不访问真实物流服务。默认数据库为进程内存 H2；配置 `redebug.scenario.database` 后可以使用文件 H2，以便应用退出后核对数据。

## 测试调用链

1. 校验客户、地址、SKU、数量和递归层数。
2. 循环计算每个商品的价格：`index`、`item`、`unitPrice`、`lineTotal`、`runningTotal` 在同一行多次变化。
3. `recursiveDiscount` 递归调用同一方法，每层有独立调用 ID 与 `remaining/current/nested`。
4. 处理优惠券；未知优惠券抛异常后恢复，最终 HTTP 仍为 200。
5. 向两个 `scenario-worker-*` 线程提交风控和运费计算，返回主请求后合并结果。
6. 调用本地物流 HTTP 桩并插入订单；可以在提交前或提交后注入异常。

`state` 在 `PRICING → ASYNC_CHECKS → BOOKING → PERSISTING → PERSISTED → COMPLETED` 之间变化，包含嵌套客户、商品列表、警告、map、数组、累计金额历史和对象自引用。历史浏览应保持采集时值；更晚的列表添加不能改变较早的快照。

## 输入与分支

| 字段 | 取值 |
| --- | --- |
| `customer.id` | 1..64 字符 |
| `customer.tier` | `GOLD` 可降低风控分数，其余值使用普通规则 |
| `customer.address.region` | `EAST`、`WEST`、`REMOTE` |
| `items` | 1..10 项；SKU 为 `BOOK`、`KEYBOARD`、`MOUSE`，数量 1..100 |
| `coupon` | 空或 `SAVE10`；其他值进入异常恢复分支 |
| `recursionDepth` | 0..6 |
| `failureStage` | 空/`NONE`、`BEFORE_PERSIST`、`AFTER_PERSIST`、`ASYNC_RISK` |

正常示例为 BOOK×2、KEYBOARD×1、MOUSE×2，原价 67500 分。递归层数 3、优惠券 SAVE10 时折扣 8775 分，普通地区免运费，应付 58725 分。

| 场景 | HTTP | 新增订单行 | 新增物流 HTTP |
| --- | --- | --- | --- |
| 正常完成 | 200 | 1 | 1 |
| 未知优惠券，恢复继续 | 200 | 1 | 1 |
| `AFTER_PERSIST` | 500 | 1 | 1 |
| `ASYNC_RISK` | 500 | 0 | 0 |
| `BEFORE_PERSIST` | 500 | 0 | 1 |
| 数量为 0 | 400 | 0 | 0 |

这是专门用于观察副作用边界的测试流程。`AFTER_PERSIST` 故意在自动提交的 INSERT 后抛错，故 HTTP 500 仍有一行落库；不声称提供事务回滚或生产订单语义。

## 自动生成测试录制

```bash
JAVA_HOME=$(/usr/libexec/java_home -v 17) python3 scripts/test-complex-scenario.py
```

脚本构建 Agent 和 sample-app，在 18182/63353 启动独立测试进程，分别录制六个请求，验证响应、SQL/HTTP 计数、递归、异常、局部变量及线程身份，然后停止进程。最终应为 3 行订单和 4 次物流 POST。

可通过 `REDEBUG_COMPLEX_HTTP_PORT`、`REDEBUG_COMPLEX_CONTROL_PORT` 改端口；已构建时可加 `--skip-build`。证据目录位于输出中的 `Evidence` 路径，保留应用日志、文件 H2、原始录制、计数清单和 H2 驱动。录制另复制到 `sample-app/redebug-recordings`，方便 IDEA 的本地列表刷新。

2026-10-20 实测：六场景全部通过，生成 1330 个快照、7 个线程 ID；目标进程退出后再次以只读方式核对文件数据库，仍为 3 行订单。正常请求录制包含 238 次调用、303 个快照，未发生整份录制截断。

## 在原生调试器中检查

应用停止后，刷新本地录制，选中新的 `/debug-scenarios/orders` 记录，点击 `Open in IDEA Debugger`。在 `History navigation` 中选择 `priceItems` 的不同循环快照，观察 `runningTotal` 与列表长度；选择递归的不同 `callId`，观察各层数据来源；查看异步来源、错误分支与父层时间差。

先记录 `verification.json` 中的数据库行数、HTTP 次数。历史浏览过程中不能重新启动目标或执行 Online operations。浏览完成后可以再次用该证据目录的 H2 驱动只读查询订单行数，确认没有新增业务记录。原生窗口的 Variables 只应展开冻结 JSON，不应求值或发送网络请求。
