---
section: "2.3"
title: "2026-07-28 无状态改造：握手与 Session 去了哪"
stage: 2
status: done
depth: L2
difficulty: 4
minutes: 90
milestone: M2
depends_on: ["2.2"]
produces:
  - "docs/mcp-stateless.md"
  - "src/main/java/com/example/servicedesk/mcp/JsonRpc.java"
  - "src/main/java/com/example/servicedesk/mcp/LegacySessionServer.java"
  - "src/main/java/com/example/servicedesk/mcp/StatelessMcpServer.java"
verifies: "能对着时序图讲出「为什么这版能在 Serverless 上冷启动」"
part: null
updated: "2026-12-06"
---

# 2.3 2026-07-28 无状态改造：握手与 Session 去了哪

## 0. 本节导航

**位置**：2.2 说清了"为什么要统一协议"，本节说清"这版协议为什么能跑在 Serverless 上"。这是整个阶段二的分水岭：**不理解无状态，2.4 的 Server 你会写成有状态的，然后在灰度时被打回。**

**本节你将获得**

1. 一次可运行的**冷启动对照实验**：旧版 Server 换个实例就报 `session not found`（实测 -32000），新版两个全新实例都能正常作答。
2. 一张**状态三分表**：传输状态 / 协议状态 / 业务状态——分别该放哪，这是本节最有用的产出。
3. 看清 `server/discover` 与 **server-minted handle** 各解决什么：前者替掉握手，后者替掉 Session。
4. 一份迁移对照清单（`docs/mcp-stateless.md`）：握手、Session、订阅、MRTR、`resultType`、断线续传、tasks、trace 传播，逐条给"旧版 → 新版"。

**前置检查**

| 检查 | 命令 | 通过标准 |
|---|---|---|
| 2.2 已完成 | `mvn test` | 72 个用例全绿（含本节 6 个） |
| 知道 JSON-RPC 的 `id` 与 `error.code` | —— | 不知道的话本节 §2 有最小说明 |

**难度** ★★★★☆　**时长** 90 分钟　**费用** 0 元

> ⚠️ 本节用**自写的模拟 Server**演示协议形状，不是官方 SDK。真实 SDK 的行为（错误码字符串、`_meta` 字段细节）在 2.4 用 MCP Java SDK 复核；`docs/mcp-stateless.md` 里无法在本机验证的条目已标 ⚠️。

---

## 1. 为什么需要它（痛点先行）

**场景一：滚动发布把用户的对话弄丢了。**

旧版 Server 把 Session 存在实例内存里。K8s 滚动发布，老实例下线、新实例接手——客户端手里还攥着 `Mcp-Session-Id`，新实例查不到它：

```
错误(-32000): session not found: sess-3346bda4
```

用户看到的是"操作失败，请重试"，重试还是失败（因为客户端不会重建 Session）。**这就是本节第一个实测输出。**

**场景二：Serverless 根本没法用。**

冷启动的实例内存是空的，而 `initialize` 握手要求"先建会话，再调工具"。要么给每个函数实例配粘性会话（Serverless 平台基本不支持），要么放弃 Serverless。

**场景三：跨调用状态无处安放。**

工单 Agent 先 `start_job` 再 `get_job`。旧版把 job 状态挂在 Session 上；新版没有 Session 了——**状态去哪？** 这是本节要回答的核心问题，答案不是"塞回实例内存"，而是"外置存储 + 服务端签发的 handle"。

---

## 2. 核心概念与架构设计

### 2.1 类比：无状态 Web 与有状态 Telnet

| 有状态 Telnet | 无状态 HTTP |
|---|---|
| 连上后服务器记住你是谁 | 每个请求自带身份（Cookie/Token） |
| 换一台服务器，会话就断 | 任何一台服务器都能处理 |
| 扩容要粘性路由 | 扩容随便加机器 |

MCP 2026-07-28 做的就是这件事：**每个请求自带"你是谁、你要什么版本、你支持什么能力"**，服务器不再替你记。

> **这个类比在哪儿失效**：HTTP 无状态但**不代表应用无状态**——你的购物车仍然要存数据库。MCP 同理：**协议无状态 ≠ 业务无状态**，业务状态必须外置（§3 会实测"只在内存里"的反例）。

### 2.2 三张图：状态去哪了

```
旧版（2025-11-25）：两次调用共享一个 Session
  client ──initialize──────────────▶ server
         ◀──── sessionId=sess-A ────          ← 状态落在 server 实例内存
  client ──tools/call + Session头──▶ server（必须是同一个实例）
         ◀──── result ─────────────

  冷启动后：
  client ──tools/call + sess-A ────▶ 全新实例
         ◀──── 错误 -32000 ────────          ← 它不认识 sess-A
```

```
新版（2026-07-28）：每个请求自包含
  client ──server/discover─────────▶ 任意实例
         ◀── versions/capabilities ──

  client ──tools/call + _meta{version}──▶ 任意实例
         ◀──────── result ─────────────

  client ──start_job────────────────▶ 实例 A
         ◀──── handle="job-1000" ────          ← handle 是返回值，不是协议头
  client ──get_job{handle}──────────▶ 实例 B（全新）
         ◀──── 需要查外部存储 ───────
```

### 2.3 状态三分表（本节的真正产出）

| 状态类型 | 旧版放哪 | 新版放哪 | 例子 |
|---|---|---|---|
| **传输状态** | 连接对象 | 传输层自己管，协议不再暴露 | TCP 连接、SSE 流 |
| **协议状态** | Session（服务端内存） | **每个请求自带**（`_meta`） | protocolVersion、clientCapabilities |
| **业务状态** | 常被顺手放进 Session | **外部存储**，用 handle 取 | job 进度、未提交的草稿 |

**这张表是判断"这段代码能不能上 Serverless"的唯一依据**：只要有任何一处业务状态藏在实例字段里，你就还是"有状态部署"。

### 2.4 边界：无状态之后仍然要处理的事

- **幂等**：客户端断线会用新 `request id` 重发（旧版有 `Last-Event-ID` 续传，新版没有）。服务端必须能识别重复请求。
- **handle 的安全**：handle 是能力凭证，必须不可猜（UUID/签名），且**权限要再校验**——不能"有 handle 就能看"。
- **协商成本**：每个请求都带版本，不代表可以省略 `server/discover`。客户端应缓存 discover 结果，但要有过期策略（Server 升级后能力会变）。
- **兼容期**：一个 Server 同时支持两代协议时，必须能从请求形状判断走哪条路（2.4 会给具体实现）。

---

## 3. 环境与版本

**无新依赖**。本节是纯协议形状模拟，用 Jackson 3 拼 JSON-RPC。

```powershell
$env:JAVA_HOME='C:\Users\meteor\.jdks\ms-21.0.8'
[Console]::OutputEncoding=[System.Text.Encoding]::UTF8
cd servicedesk-agent-java
mvn -q clean test
```

**本节验证过的版本组合**：JDK 21.0.8 / Jackson 3.1.8 / 72 个测试。

---

## 4. 代码实战

### 4.1 `JsonRpc.java`

```java
// file: src/main/java/com/example/servicedesk/mcp/JsonRpc.java
package com.example.servicedesk.mcp;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

public final class JsonRpc {

    public static final int PARSE_ERROR = -32700;
    public static final int INVALID_REQUEST = -32600;
    public static final int METHOD_NOT_FOUND = -32601;
    public static final int INVALID_PARAMS = -32602;

    /** 旧版（有状态）专用：请求没带 Session，或 Session 已失效。 */
    public static final int SESSION_REQUIRED = -32000;
    /** 新版专用：`_meta` 里的协议版本不被支持。 */
    public static final int UNSUPPORTED_PROTOCOL_VERSION = -32001;

    /** 协议版本在 `_meta` 里的键名——这是 2026-07-28 的硬约定。 */
    public static final String META_VERSION_KEY = "io.modelcontextprotocol/protocolVersion";
    public static final String META_CAPABILITIES_KEY = "io.modelcontextprotocol/clientCapabilities";

    private JsonRpc() {
    }

    public static ObjectNode request(String id, String method) {
        ObjectNode node = JsonNodeFactory.instance.objectNode();
        node.put("jsonrpc", "2.0");
        node.put("id", id);
        node.put("method", method);
        node.set("params", JsonNodeFactory.instance.objectNode());
        return node;
    }

    public static ObjectNode result(String id, ObjectNode result) {
        ObjectNode node = JsonNodeFactory.instance.objectNode();
        node.put("jsonrpc", "2.0");
        node.put("id", id);
        node.set("result", result);
        return node;
    }

    public static ObjectNode error(String id, int code, String message) {
        ObjectNode node = JsonNodeFactory.instance.objectNode();
        node.put("jsonrpc", "2.0");
        node.put("id", id);
        ObjectNode error = node.putObject("error");
        error.put("code", code);
        error.put("message", message);
        return node;
    }

    public static String method(JsonNode request) {
        return request.path("method").asString("");
    }

    public static String id(JsonNode request) {
        return request.path("id").asString("");
    }

    public static JsonNode params(JsonNode request) {
        return request.path("params");
    }

    /** 从 `_meta` 里取协议版本；旧版请求没有这个字段（它靠 initialize 握手）。 */
    public static String protocolVersion(JsonNode request) {
        return params(request).path("_meta").path(META_VERSION_KEY).asString("");
    }

    public static boolean isError(JsonNode response) {
        return response.has("error");
    }

    public static int errorCode(JsonNode response) {
        return response.path("error").path("code").asInt(0);
    }

    public static String errorMessage(JsonNode response) {
        return response.path("error").path("message").asString("");
    }
}
```

### 4.2 `LegacySessionServer.java`（有状态的反面教材）

```java
// file: src/main/java/com/example/servicedesk/mcp/LegacySessionServer.java
package com.example.servicedesk.mcp;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

public final class LegacySessionServer {

    public static final String VERSION = "2025-11-25";

    private final Map<String, Boolean> sessions = new HashMap<>();

    public ObjectNode handle(JsonNode request) {
        String id = JsonRpc.id(request);
        String method = JsonRpc.method(request);

        return switch (method) {
            case "initialize" -> {
                String sessionId = "sess-" + UUID.randomUUID().toString().substring(0, 8);
                sessions.put(sessionId, true);
                ObjectNode result = JsonNodeFactory.instance.objectNode();
                result.put("protocolVersion", VERSION);
                result.put("sessionId", sessionId);
                ObjectNode capabilities = result.putObject("capabilities");
                capabilities.putObject("tools");
                yield JsonRpc.result(id, result);
            }
            case "tools/call" -> callTool(id, JsonRpc.params(request));
            case "tools/list" -> {
                ObjectNode result = JsonNodeFactory.instance.objectNode();
                result.putArray("tools").addObject()
                        .put("name", "query_asset").put("description", "查询资产");
                yield JsonRpc.result(id, result);
            }
            default -> JsonRpc.error(id, JsonRpc.METHOD_NOT_FOUND, "未知方法: " + method);
        };
    }

    private ObjectNode callTool(String id, JsonNode params) {
        // 旧版把 Session 放在 HTTP 头里；这里为演示方便，放进 params 的 _sessionId
        String sessionId = params.path("_sessionId").asString("");
        if (sessionId.isBlank() || !sessions.containsKey(sessionId)) {
            return JsonRpc.error(id, JsonRpc.SESSION_REQUIRED,
                    "session not found: " + (sessionId.isBlank() ? "（请求未带 Session）" : sessionId));
        }
        ObjectNode result = JsonNodeFactory.instance.objectNode();
        ObjectNode content = result.putArray("content").addObject();
        content.put("type", "text");
        content.put("text", "资产 NB-2041：归属 zhang.san");
        return JsonRpc.result(id, result);
    }

    public int sessionCount() {
        return sessions.size();
    }
}
```

### 4.3 `StatelessMcpServer.java`

```java
// file: src/main/java/com/example/servicedesk/mcp/StatelessMcpServer.java
package com.example.servicedesk.mcp;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

public final class StatelessMcpServer {

    public static final String VERSION = "2026-07-28";

    /** 外置状态：可以是 Redis / 数据库；这里用注入的共享 Map 模拟。 */
    private final Map<String, String> jobStore;

    public StatelessMcpServer() {
        this(new ConcurrentHashMap<>());
    }

    public StatelessMcpServer(Map<String, String> jobStore) {
        this.jobStore = jobStore;
    }

    public ObjectNode handle(JsonNode request) {
        String id = JsonRpc.id(request);
        String method = JsonRpc.method(request);

        // server/discover 不需要版本协商，它本身就是用来协商的
        if ("server/discover".equals(method)) {
            ObjectNode result = JsonNodeFactory.instance.objectNode();
            result.putArray("protocolVersions").add(VERSION).add("2025-11-25");
            ObjectNode capabilities = result.putObject("capabilities");
            capabilities.putObject("tools");
            capabilities.putObject("resources");
            capabilities.putObject("prompts");
            ObjectNode serverInfo = result.putObject("serverInfo");
            serverInfo.put("name", "servicedesk-assets");
            serverInfo.put("version", "0.1.0");
            return JsonRpc.result(id, result);
        }

        String version = JsonRpc.protocolVersion(request);
        if (!VERSION.equals(version)) {
            return JsonRpc.error(id, JsonRpc.UNSUPPORTED_PROTOCOL_VERSION,
                    "UnsupportedProtocolVersionError: 支持 " + VERSION + "，收到 "
                            + (version.isBlank() ? "（缺失）" : version) + "。请先调用 server/discover 协商。");
        }

        return switch (method) {
            case "tools/list" -> listTools(id);
            case "tools/call" -> callTool(id, JsonRpc.params(request));
            default -> JsonRpc.error(id, JsonRpc.METHOD_NOT_FOUND, "未知方法: " + method);
        };
    }

    private ObjectNode listTools(String id) {
        ObjectNode result = JsonNodeFactory.instance.objectNode();
        var tools = result.putArray("tools");
        tools.addObject().put("name", "query_asset").put("description", "查询资产台账（只读、无状态）");
        tools.addObject().put("name", "start_job").put("description", "发起一次批量任务，返回 handle");
        tools.addObject().put("name", "get_job").put("description", "用 handle 查询任务进度");
        return JsonRpc.result(id, result);
    }

    private ObjectNode callTool(String id, JsonNode params) {
        String name = params.path("name").asString("");
        JsonNode arguments = params.path("arguments");

        ObjectNode result = JsonNodeFactory.instance.objectNode();
        var content = result.putArray("content");

        switch (name) {
            case "query_asset" -> content.addObject()
                    .put("type", "text")
                    .put("text", "资产 NB-2041：归属 zhang.san（无 Session，直接可调）");
            case "start_job" -> {
                String handle = "job-" + (1_000 + jobStore.size());
                jobStore.put(handle, "running");
                content.addObject().put("type", "text").put("text", "已受理，handle=" + handle);
                // 注意：handle 是返回值的一部分，不是协议头里的 Session
                result.put("handle", handle);
            }
            case "get_job" -> {
                String handle = arguments.path("handle").asString("");
                String state = jobStore.get(handle);
                content.addObject().put("type", "text").put("text",
                        state == null ? "handle " + handle + " 已失效或不存在" : "任务 " + handle + " 状态: " + state);
            }
            default -> {
                return JsonRpc.error(id, JsonRpc.INVALID_PARAMS, "未知工具: " + name);
            }
        }

        result.put("resultType", "complete");
        return JsonRpc.result(id, result);
    }

    public int jobCount() {
        return jobStore.size();
    }

    /** 便于演示：新建一个"共享存储"的实例池。 */
    public static Map<String, String> newSharedStore() {
        return new HashMap<>();
    }
}
```

### 4.4 测试

`mcp/StatelessProtocolTest` 共 6 个用例：

| 用例 | 断言 |
|---|---|
| `legacySessionDiesOnColdStart` | A 实例能调，换 B 实例后 `-32000 session not found` |
| `statelessHandlesOnAnyInstance` | 两个全新实例都能处理同一请求 |
| `missingVersionIsRejected` | 缺 `_meta` 版本 → `-32001`，提示先 `server/discover` |
| `discoverBroadcastsCapabilities` | 广播两代版本 + 能力 + serverInfo |
| `handleSurvivesWithSharedStore` | 共享存储下 handle 跨实例可用（running） |
| `handleLostWithoutSharedStore` | 无共享存储时 handle 失效 |

---

## 5. 逐块拆解

**① 为什么 `server/discover` 能替掉 `initialize`**

`initialize` 做三件事：协商版本、交换能力、建立会话。前两件本质是**查信息**，不需要"建立"，于是变成**无副作用的查询方法** `server/discover`；第三件被整个删掉。**把"有副作用的握手"改成"无副作用的查询"，是这次改造的核心手法。**

**② 为什么版本检查放在每个请求上，而不是"握手时检查一次"**

因为服务器不记会话，**没有任何地方可以存"这个客户端已经协商过了"**。每个请求自带版本，服务端每次校验——这就是无状态的代价：多处一点解析，换来任意实例可处理。

**③ 为什么 handle 不能伪装成 Session**

Session 是**协议层**概念：放 HTTP 头、由运行时管理、客户端不需要理解其内容。handle 是**业务层**概念：放在工具参数/返回值里、由业务代码解释、要能跨实例查询。**把 handle 塞进 HTTP 头，等于又把状态绑回连接**，无状态改造就白做了。

**④ `resultType` 为什么必须出现在每个结果里**

因为它区分"这次调用完成了"和"还需要客户端补输入"（MRTR）。老 Server 不带 `resultType`，所以客户端必须**默认按 `complete` 处理**——这是兼容性约定，2.6 会用到。

**⑤ 为什么"状态外置"这件事在第 ③ 组实验里必须失败一次**

新版的 `StatelessMcpServer` 默认构造用的是"自己的新 Map"——它**看起来**是无状态 Server，但 job 状态仍在实例内存。于是：A 实例 `start_job` 成功，B 实例 `get_job` 失败。**协议无状态 ≠ 业务无状态**，这个反例比任何解释都直观。

**⑥ 为什么用 Map 注入模拟外部存储**

因为真实实现（Redis/DB）会引入依赖与网络，掩盖掉"状态放哪"这个教学点。注入 `Map<String,String>` 后，两个实例共享同一个 Map 就等于"共用 Redis"。**面试/评审时判断一个服务能不能 Serverless，看的就是"有没有这样一个注入点"。**

---

## 6. 「故意改坏它」对照实验

### 实验 A：请求不带 `_meta` 版本

```
错误(-32001): UnsupportedProtocolVersionError: 支持 2026-07-28，收到（缺失）。请先调用 server/discover 协商。
```

注意错误信息里**给出了正确版本与下一步**（先 discover）——这是给客户端开发者看的可用错误。

### 实验 B：handle 只在实例内存里（已在本节 ③ 实测）

```
A 实例 start_job -> 已受理，handle=job-1000
B 实例 get_job(handle) -> handle job-1000 已失效或不存在
```

**这就是"无状态协议 + 有状态实现"的典型**：协议层看着全绿，业务层一冷启动就丢数据。

### 实验 C：让客户端继续发 `Mcp-Session-Id` 头

在你的 Server 里加一行日志，把收到的头打出来。你会发现**新版客户端根本不发它，老客户端发了也被忽略**——这正是"协议级 Session 已删除"的表现：不是禁止，而是**不再有任何语义**。

> 兼容提示：一个 Server 同时支持两代时，靠"请求里有没有 `initialize`"或"`_meta` 里有没有版本"来分流。这需要在 2.4 的 Server 里显式实现。

---

## 7. 验证与预期输出

```powershell
mvn -q clean compile
mvn -q dependency:build-classpath "-Dmdep.outputFile=target/cp.txt"
java -cp "target/classes;$(Get-Content target/cp.txt -Raw)" com.example.servicedesk.devtools.StatelessDemo
```

实测输出（原文，完整）：

```
=== ① 旧版：initialize 建 Session，然后调工具 ===
initialize -> protocolVersion=2025-11-25, sessionId=sess-3346bda4
A 实例 tools/call -> 资产 NB-2041：归属 zhang.san

--- 现在模拟冷启动：请求落到一个全新实例 B ---
B 实例 tools/call -> 错误(-32000): session not found: sess-3346bda4
结论：Session 长在实例内存里，实例一换就认不出你了。

=== ② 新版：没有握手、没有 Session，直接带版本调 ===
server/discover -> protocolVersions=["2026-07-28","2025-11-25"], serverInfo.name=servicedesk-assets

--- 冷启动：两个全新实例，各自独立处理同一个请求 ---
B 实例 tools/call -> 资产 NB-2041：归属 zhang.san（无 Session，直接可调）
C 实例 tools/call -> 资产 NB-2041：归属 zhang.san（无 Session，直接可调）
结论：无状态 = 每个请求自带版本，任何实例都能处理。

=== ③ 跨调用状态：server-minted handle（必须外置）===
A 实例 start_job -> 已受理，handle=job-1000（handle=job-1000）
B 实例 get_job(handle) -> 任务 job-1000 状态: running

--- 反例：状态放在实例内存里（不共享存储）---
孤立实例 get_job(handle) -> handle job-1000 已失效或不存在
结论：无状态协议 ≠ 无状态业务。业务状态必须放外部存储，handle 只是它的钥匙。
```

**四个读数**

| 读数 | 含义 |
|---|---|
| 旧版 B 实例 `-32000` | Session 绑在实例上，冷启动必死 |
| 新版 B/C 都能答 | 每个请求自包含，实例无差别 |
| 共享存储下跨实例 `running` | handle + 外置存储 = 可用的跨调用状态 |
| 孤立实例"已失效" | 反例：协议无状态救不了有状态实现 |

跑测试：

```
[INFO] Tests run: 6 ... StatelessProtocolTest
[INFO] Tests run: 72, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

---

## 8. 生产环境踩坑实录

### 坑 1：把 handle 当 Session 用，塞回 HTTP 头

**现象**：改造后"看起来"无状态了，但灰度时仍然出现"换实例就失效"。

**定位**：看 handle 出现的位置——在 `Mcp-Session-Id` 头里，还是在工具参数/返回值里。

**根因**：开发把"删掉 Session"理解成"换个名字继续用"。头里的东西由运行时管、客户端不解释；而 handle 必须能被业务代码读取和传递。

**修法**：handle 一律走**工具参数与返回值**；服务端拿到后先校验权限，再查外部存储。

### 坑 2：discover 结果永久缓存，Server 升级后客户端还在用旧能力表

**现象**：Server 新增了工具，客户端永远看不到。

**根因**：客户端把 `server/discover` 的结果当成静态配置缓存了。

**修法**：给 discover 结果设**短 TTL + 版本失效**（Server 升级时递增 `serverInfo.version`），并在收到"未知工具/方法"错误时**主动重拉**一次。

### 坑 3：改造后幂等失效，重发导致重复任务

**现象**：网络抖动，客户端重发 `start_job`，创建了两个任务。旧版靠 Session 里的"请求去重表"，新版没地方放了。

**根因**：旧版顺手把幂等表放在 Session 里；Session 删了，去重表也没了。

**修法**：幂等键从客户端生成（`requestId`），服务端在**外部存储**里做去重（Redis SETNX + TTL）。**这正是"业务状态必须外置"的第二个例子**——第一个是 handle，第二个是幂等表。

---

## 9. 自检与作业

**Q1：无状态之后，怎么保证"同一个用户的多轮对话"不串？**

<details><summary>答案</summary>

把"会话"从协议层降到业务层：客户端每次带一个 `conversationId`（业务概念），服务端拿它去外部存储取历史。协议不提供会话，但**不妨碍你在工具参数里传一个会话标识**——区别是这个标识由你的业务定义、可跨实例查询，而不是运行时替你维护的 `Mcp-Session-Id`。

</details>

**Q2：`server/discover` 返回 `protocolVersions` 是数组，为什么不是一个值？**

<details><summary>答案</summary>

因为一个 Server 可能同时支持两代协议（迁移期）。客户端从数组里挑自己支持的最高版本，再去调具体方法。如果 Server 只支持客户端不认识的版本，客户端应降级或换 Server，而不是重试同一个请求。

</details>

**Q3：为什么"删掉 SSE 续传"会影响你的客户端设计？**

<details><summary>答案</summary>

旧版有 `Last-Event-ID`，断线能从上次事件继续；新版没有续传，**流断了就是请求丢了**。客户端必须用**新的 request id 重发**，这意味着：① 重发可能造成重复执行 → 业务必须幂等；② 长任务不能靠一条流撑着 → 用 tasks 扩展轮询（`tasks/get`）。

</details>

**动手任务（做到这步算通过）**

给 `StatelessMcpServer` 加一个 `conversationId` 机制：`ask` 工具接收 `conversationId` + `question`，服务端从**注入的外部 Map** 里取历史（最多 3 条），回答后追加。

通过标准：

- 两个不同实例交替调用，用同一个 `conversationId` 能接上上下文；
- 换一个不共享存储的实例，同一 `conversationId` 会退化成"首次对话"（要能观察到）；
- 用 `mvn test` 加一条断言：跨实例接续成功、跨存储失败。

**这就是"协议无状态、业务有状态"的最小实现**——4.4 的短期记忆会正式用到它。

**拓展挑战**

把 `StatelessMcpServer` 改成**同时支持两代协议**：收到 `initialize` 就走旧版路径（返回 sessionId），收到带 `_meta` 版本的就走新版路径。然后回答：**在同一个进程里同时维护两套语义，最容易错在哪？**（提示：`tools/list` 在两代里的结果是否允许不同？旧版允许随连接变化，新版不允许。）

---

## 10. 本节小结与延伸

**三行回顾**

1. **协议状态消失、请求自包含**：`initialize`/Session 被删，版本与能力放进每个请求的 `_meta`；因此任意实例可处理——这是 Serverless 冷启动的前提。
2. **`server/discover` 替握手、server-minted handle 替 Session**：handle 是工具参数/返回值，不是协议头；它背后的状态必须**外置**。
3. **协议无状态 ≠ 业务无状态**：job 状态、幂等表、对话历史都必须离开实例内存，否则一样死在冷启动上（本节实测反例）。

**延伸阅读**

- MCP 2026-07-28 变更日志（本次改造的权威来源）：<https://modelcontextprotocol.io/specification/2026-07-28/changelog>
- MCP 架构与生命周期（新旧两代对照）：<https://modelcontextprotocol.io/specification/2026-07-28/architecture>
- MCP Java SDK（同时实现 Modern 与 Legacy 两代，Java 17+）：<https://java.sdk.modelcontextprotocol.io/latest-snapshot/overview/>

**下一节预告**：2.4 会把这套形状落成**真正的 Server**——实现 `server/discover` + 三原语（tools / resources / prompts），并满足本节定的硬约束：**两次独立请求调通同一工具，无 Session 也能工作**。到那时你会看到"必须实现 discover"在代码里长什么样。

---

## 修订记录

- 2026-12-06 初稿（实测：旧版冷启动 -32000；新版两实例可用；handle + 共享存储跨实例 running，孤立实例失效；72 个测试）
- 2026-12-06 修：Demo 的 `toolCall` 之前忽略了 arguments（`get_job` 拿到空 handle），修正后才有"running/失效"的正确对照
