# MCP 2026-07-28 迁移对照（2.3 产物）

> 用途：把"无状态改造"落到具体动作上。左列是 2025-11-25 的做法，右列是新版要求。
> 标 ⚠️ 的条目本节**未用真实 SDK 验证**，2.4 起用 MCP Java SDK 复核。

## 1. 连接与状态

| 旧版（2025-11-25） | 新版（2026-07-28） | 影响 |
|---|---|---|
| `initialize` 握手 + `notifications/initialized` | **删除握手**；每个请求在 `_meta` 带 `io.modelcontextprotocol/protocolVersion` 与 `clientCapabilities` | 首次调用不再需要预热；版本不匹配返回 `UnsupportedProtocolVersionError` |
| 协议级 Session：`Mcp-Session-Id` 头 | **删除 Session**；`tools/list` 等列表结果不随连接变化 | 可水平扩容、可 Serverless 冷启动；但"会话级状态"必须自己外置 |
| 跨调用状态挂在 Session 上 | **server-minted handle**：服务端签发一个不透明字符串，作为**普通工具参数**传入 | 状态存储与协议解耦；handle 必须能跨实例查询 |
| — | **新增 `server/discover`（必须实现）** | 广播 protocolVersions / capabilities / serverInfo，供客户端协商或探测 |

## 2. 结果与错误

| 旧版 | 新版 | 影响 |
|---|---|---|
| 结果无类型标记 | **所有结果必须带 `resultType`**：`"complete"` 或 `"input_required"` | 老 Server 缺该字段时，Client 必须按 `complete` 处理 |
| Server 主动发起 `roots/list` / `sampling/createMessage` / `elicitation/create` | **MRTR**：Server 返回 `InputRequiredResult`（`resultType: "input_required"`），Client 带 `inputResponses` **重试原请求** | 变成"请求-响应"模型，不再需要反向通道（2.6 详解） |

## 3. 订阅、通知与流

| 旧版 | 新版 | 影响 |
|---|---|---|
| HTTP GET 端点 + `resources/subscribe` / `unsubscribe` | **`subscriptions/listen`**：一条长连接 POST 响应流，按类型 opt-in | 订阅语义集中到一个方法 |
| SSE 支持 `Last-Event-ID` 断线续传 | **删除续传**；流断了就是请求丢了，Client 用**新 request id 重发** | 客户端必须自己保证重发幂等 |
| `ping`、`logging/setLevel`、`notifications/roots/list_changed` | **移除**；日志级别改为每请求 `_meta.logLevel` | 每个请求自带日志级别，不再有全局状态 |

## 4. 任务与可观测性

| 旧版 | 新版 | 影响 |
|---|---|---|
| `tasks/*` 在核心协议里，`tasks/result` 阻塞等待 | **移到官方扩展** `io.modelcontextprotocol/tasks`；改为 `tasks/get` 轮询 + `tasks/update` 回传 | 长任务不再占住连接 |
| 无约定 trace 传播 | `_meta` 里约定传播 OpenTelemetry `traceparent` / `tracestate` / `baggage` | **这是把 MCP 链路接进 W3C Trace Context 的钩子**（5.5 会用） |

## 5. 鉴权

| 旧版 | 新版 | 影响 |
|---|---|---|
| OAuth 2.0；Dynamic Client Registration（RFC 7591） | **DCR 标为 Deprecated**，推荐 **Client ID Metadata Documents** | 客户端注册方式要迁移；⚠️ 具体实现细节 2.6 复核 |

## 6. 本次改造后的三类状态

| 状态类型 | 放哪 | 例子 |
|---|---|---|
| 传输状态（连接、流） | 传输层自己管，**协议不再暴露** | HTTP 连接、SSE 流 |
| 协议状态（版本、能力） | **每个请求自带**（`_meta`） | protocolVersion、clientCapabilities |
| 业务状态（任务进度、草稿） | **外部存储**，用 handle 访问 | `job-1000` 的状态、用户未提交的工单草稿 |
