---
section: "2.7"
title: "用适配器把 MCP 工具接回 Agent（M2 验收）"
stage: 2
status: done
depth: L2
difficulty: 4
minutes: 100
milestone: M2
depends_on: ["2.6"]
produces:
  - "src/main/java/com/example/servicedesk/tools/McpToolBridge.java"
verifies: "一次回答里串起「查资产 → 查权限 → 给结论」三个 MCP 工具"
part: null
updated: "2026-12-06"
---

# 2.7 用适配器把 MCP 工具接回 Agent（M2 验收）

## 0. 本节导航

**位置**：阶段二的最后一节，也是收口：2.4 有了 Server、2.5 有了 HTTP、2.6 有了权限与往返——但**Agent 还不认识它们**。本节写一层适配器，让 2.1 的 Agent 通过 `tools/list` 动态拿到工具、通过 `tools/call` 转发执行。做完这节，M2 达成。

**本节你将获得**

1. 一个 60 行的适配器：**把远端 MCP 工具变成本地 `ToolSpec`**，Agent 侧零业务实现。
2. M2 验收的实测证据：**一次回答、2 轮、3 个工具**（资产 → 权限 → 步骤），全链路走 MCP。
3. 三条必须做的"翻译"：`content[]` → 一句话、`input_required` → "还缺什么"、JSON-RPC `error` → 可纠错的字符串。
4. 一份 M2 验收清单（§10），逐条对应本阶段的实测证据。

**前置检查**

| 检查 | 命令 | 通过标准 |
|---|---|---|
| 2.6 已完成 | `mvn test` | 100 个用例全绿（含本节 5 个） |
| 2.1 的 `ToolRegistry` | —— | 知道 `ToolSpec(name, description, parameters, executor)` |

**难度** ★★★★☆　**时长** 100 分钟　**费用** 0 元

---

## 1. 为什么需要它（痛点先行）

**场景一：每接一个系统，改一次 Agent。**

2.1 里工具是硬编码的。现在工具有 4 个、以后 40 个，难道每次都在 Agent 代码里加一段 `registry.register(...)`？**工具清单应该从服务端来，不该由 Agent 维护。**

**场景二：远端报错，Agent 整轮崩。**

MCP 返回 `error: -32003`（权限不足）。适配器如果直接 `throw`，整轮工具调用链就断了——模型连"我这步失败了"都不知道。**协议错误必须翻译成"给模型看的失败信息"**（2.1 的原则）。

**场景三：`input_required` 被当成"没结果"。**

2.6 的 MRTR 返回 `resultType: input_required`。适配器若只取 `content[0].text`，模型会读到"还缺信息才能继续…"却不知道要补什么，于是重复调用。**适配器要把它翻译成"需要补充：审批人（requestState=…）"，模型才知道下一步找谁要。**

---

## 2. 核心概念与架构设计

### 2.1 类比：转接头

出国要插电器：墙上是英标，设备是国标。你不改设备、也不改墙，**加一个转接头**。

| 转接头 | 本节 |
|---|---|
| 一端认国标插脚 | 本地 `ToolSpec` 接口 |
| 另一端认英标插座 | MCP 的 `tools/list` / `tools/call` |
| 不改设备、不改墙 | Agent 与 Server 互不感知 |

> **这个类比在哪儿失效**：转接头只转物理形状；适配器还要**翻译语义**——错误码、`input_required`、多段 content，都得转成模型能用的话。形状对了、语义没转，等于插上了但没通电。

### 2.2 链路图

```
模型（2.1 的 ToolCallingClient）
   │  tools: [query_asset, query_permission, reset_vpn_password, search_knowledge]
   ▼
本地 ToolRegistry（由适配器构建）
   │  execute(name, args)  ← 没有任何业务实现，直接转发
   ▼
McpToolBridge
   │  POST /mcp  tools/call {name, arguments, _meta}
   ▼
MCP Server（2.4 的 core + 2.5 的 HTTP + 2.6 的鉴权）
   │  resultType=complete | input_required | error
   ▼
适配器翻译成一句话 → 回给模型
```

**关键点**：Agent 完全不知道"工具在远端"。它看到的只是又一个 `ToolRegistry`。

### 2.3 三条翻译规则

| MCP 返回 | 翻译成 | 为什么 |
|---|---|---|
| `content[0].text` | 结果文本 | 模型只读文本；结构化数据要自己压缩（1.3b 的预算） |
| `resultType: input_required` | "需要补充信息：<prompt>（requestState=…）" | 让模型知道缺什么、下一步找用户要 |
| `error: {code, message}` | "错误：MCP 返回 (<code>) <message>" | 可纠错（2.1 §5③），不能抛异常断链 |

### 2.4 边界：适配器不解决什么

- **工具权限 ≠ 工具可见性**：本节 `tools/list` 对匿名也返回 `reset_vpn_password`，模型会看见却调不动（403）。生产里应该**按作用域过滤 list**（作业 ①）。
- **多段 content**：适配器只取第一段。真实返回可能含文本 + 图片 + 资源引用，要按需拼接。
- **延迟**：每次调用都跨一次 HTTP。热点工具要加缓存或改成进程内；跨机部署时网络开销真实存在。
- **工具清单变化**：Server 升级新增工具后，Agent 要重新 `tools/list`。本节在启动时拉一次；生产里要 TTL + 收到"未知工具"时重拉（2.3 坑 2）。

---

## 3. 环境与版本

**无新依赖**。复用 `McpHttpClient`（2.5）、`ToolSpec`/`ToolRegistry`（2.1）、`ToolCallingClient`（2.1）。

```powershell
$env:JAVA_HOME='C:\Users\meteor\.jdks\ms-21.0.8'
[Console]::OutputEncoding=[System.Text.Encoding]::UTF8
cd servicedesk-agent-java
mvn -q clean test
```

**本节验证过的版本组合**：JDK 21.0.8 / Jackson 3.1.8 / 100 个测试。

---

## 4. 代码实战

### 4.1 `McpToolBridge.java`

```java
// file: src/main/java/com/example/servicedesk/tools/McpToolBridge.java
package com.example.servicedesk.tools;

import com.example.servicedesk.mcp.JsonRpc;
import com.example.servicedesk.mcp.McpHttpClient;
import com.example.servicedesk.mcp.McpServer;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

public final class McpToolBridge {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private McpToolBridge() {
    }

    /** 从远端拉取工具清单，构建本地注册表。 */
    public static ToolRegistry fromHttp(String endpoint, String token) {
        McpHttpClient client = new McpHttpClient();
        String body = request(client, endpoint, token, toolsListRequest());
        JsonNode root = MAPPER.readTree(body);
        if (JsonRpc.isError(root)) {
            throw new IllegalStateException("拉取工具清单失败: " + JsonRpc.errorMessage(root));
        }

        ToolRegistry registry = new ToolRegistry();
        for (JsonNode tool : root.path("result").path("tools")) {
            String name = tool.path("name").asString("");
            String description = tool.path("description").asString("");
            Map<String, Object> schema = MAPPER.convertValue(
                    tool.path("inputSchema"), new tools.jackson.core.type.TypeReference<Map<String, Object>>() {});
            registry.register(new ToolSpec(name, description, schema == null ? Map.of() : schema,
                    args -> invoke(client, endpoint, token, name, args)));
        }
        return registry;
    }

    /** 把一次工具调用转发给 MCP Server，并把结果压成一句给模型的话。 */
    private static String invoke(McpHttpClient client, String endpoint, String token,
                                 String name, JsonNode args) {
        ObjectNode call = JsonNodeFactory.instance.objectNode();
        call.put("jsonrpc", "2.0");
        call.put("id", "bridge-" + System.nanoTime());
        call.put("method", "tools/call");
        ObjectNode params = call.putObject("params");
        params.putObject("_meta").put(JsonRpc.META_VERSION_KEY, McpServer.VERSION);
        params.put("name", name);
        params.set("arguments", args == null ? JsonNodeFactory.instance.objectNode() : args);

        String body = request(client, endpoint, token, call);
        JsonNode root = MAPPER.readTree(body);

        if (JsonRpc.isError(root)) {
            return "错误：MCP 返回 (" + JsonRpc.errorCode(root) + ") " + JsonRpc.errorMessage(root);
        }

        JsonNode result = root.path("result");
        String resultType = result.path("resultType").asString("complete");
        if ("input_required".equals(resultType)) {
            String prompt = result.path("inputRequired").path("inputRequests").path(0).path("prompt").asString("");
            return "需要补充信息：" + prompt + "（requestState=" + result.path("requestState").asString("") + "）";
        }

        JsonNode content = result.path("content");
        if (content.isArray() && !content.isEmpty()) {
            return content.path(0).path("text").asString("");
        }
        return "（MCP 返回了空结果）";
    }

    private static String request(McpHttpClient client, String endpoint, String token, ObjectNode payload) {
        McpHttpClient.Reply reply = token == null || token.isBlank()
                ? client.post(endpoint, payload.toString())
                : client.postWithToken(endpoint, payload.toString(), token);
        if (reply.status() != 200) {
            throw new IllegalStateException("MCP HTTP " + reply.status() + ": " + reply.body());
        }
        return reply.body();
    }

    private static ObjectNode toolsListRequest() {
        ObjectNode request = JsonNodeFactory.instance.objectNode();
        request.put("jsonrpc", "2.0");
        request.put("id", "bridge-list");
        request.put("method", "tools/list");
        request.putObject("params").putObject("_meta")
                .put(JsonRpc.META_VERSION_KEY, McpServer.VERSION);
        return request;
    }

    /** 便于日志：远端工具名 → 本地注册表名（当前同名，保留映射以表达"允许改名"）。 */
    public static Map<String, String> nameMapping(ToolRegistry remote) {
        Map<String, String> mapping = new LinkedHashMap<>();
        for (ToolSpec spec : remote.all()) {
            mapping.put(spec.name(), spec.name());
        }
        return mapping;
    }

    public static List<String> names(ToolRegistry registry) {
        return registry.names();
    }
}
```

### 4.2 演示入口

`devtools/McpBridgeDemo.java`：起一个 MCP Server + 一个 mock LLM，用适配器把工具接过去，问一句话串起三个工具，并打印验收判定。

### 4.3 测试

`tools/McpToolBridgeTest` 共 5 个用例：

| 用例 | 断言 |
|---|---|
| `bridgePullsRemoteTools` | 4 个工具名全部进本地注册表 |
| `bridgeExecutesThroughMcp` | 本地 `execute` 拿到远端结果（含 ThinkPad） |
| `bridgeSurfacesProtocolError` | 匿名调 reset → 返回"错误…-32003…ticket:write"，不抛异常 |
| `inputRequiredIsSurfacedToModel` | dev token 下返回"需要补充信息…审批人…requestState" |
| `endToEndUsesThreeTools` | 一次回答 3 个工具、2 轮，最终答复含三段结果 |

---

## 5. 逐块拆解

**① 为什么工具清单要动态拉，而不是编译期写死**

因为工具归属**服务端**。Agent 升级与新工具上线是两条独立的发布节奏——写死意味着"加工具必须发 Agent 版本"，而 Agent 往往分布在多个地方（多团队、多环境）。**动态拉取让"加工具"变成一个 Server 侧动作。**

**② 为什么 `input_required` 要翻译成一句话，而不是原样返回 JSON**

因为**模型的输入端是自然语言**（工具结果以 `content` 文本回喂）。给它一段 JSON，它也能读，但更容易误判成"结果就是这样"。翻译成"需要补充信息：审批人（requestState=…）"，模型才知道「该问用户要参数」，而不是「任务完成了」。

**③ 为什么协议错误不能 `throw`**

一抛，整轮工具调用链就断（2.1 的循环捕获不到，用户只看到 500）。而返回"错误：…"，模型能在下一轮改参数或换工具——**这正是 2.1 §5③ 的原则在适配器层的延续**。

**④ 为什么适配器保留 `nameMapping`**

因为两端命名可能不同（远端 `sys01_op01` → 本地 `query_asset`）。本节同名，是简化；真实接入会把"业务名 ↔ 协议名"的映射显式化，否则模型看到的名字和日志里的名字对不上。

**⑤ 为什么 Agent 与 MCP Server 用两个端口**

**关注点分离**：LLM 是"会说话的模型"，MCP 是"能干活的工具"。混在一个进程里跑 demo 看不出问题，一旦要换模型供应商或水平扩容，耦合就会咬人。本节 demo 特意起两个服务。

**⑥ 为什么 `execute` 里没有业务代码**

因为这层是**转发层**。一旦在里面写业务分支（"如果是资产就…"），它就变成了第二份实现，两边的行为会漂移。**适配器的职责是翻译，不是决策。**

---

## 6. 「故意改坏它」对照实验

### 实验 A：把协议错误改成抛异常

```java
if (JsonRpc.isError(root)) {
    throw new IllegalStateException(JsonRpc.errorMessage(root));   // 错误做法
}
```

匿名调用 `reset_vpn_password` 时，整轮工具调用直接失败，用户看到"调用失败"而不是"你没有权限重置"。

### 实验 B：缓存 `tools/list` 且永不刷新

把 `fromHttp` 的结果存成静态变量。Server 新增工具后，Agent 永远看不到——直到重启。**这就是 2.3 坑 2 在客户端侧的版本**。

### 实验 C：只取 `content[0]`

把"遍历 content 拼接"改成"取第一条"。真实 Server 可能返回"文本 + 资源引用 + 结构化片段"三段，你只给模型第一段——**它以为这就是全部**。

---

## 7. 验证与预期输出

```powershell
mvn -q clean compile
mvn -q dependency:build-classpath "-Dmdep.outputFile=target/cp.txt"
java -cp "target/classes;$(Get-Content target/cp.txt -Raw)" com.example.servicedesk.devtools.McpBridgeDemo
```

实测输出（原文，完整）：

```
MCP Server: http://127.0.0.1:64298/mcp
从远端拉到的工具: [query_asset, query_permission, reset_vpn_password, search_knowledge]

问题: 帮我看看 zhang.san 的资产 NB-2041 和 vpn-reset 权限，然后给出重置步骤
----------------------------------------
工具调用链:
  [1] query_asset({"assetId":"NB-2041"})
      -> 资产 NB-2041：ThinkPad X1 Carbon，归属 zhang.san，状态 在用，保修至 2027-03。
  [1] query_permission({"userId":"zhang.san","role":"vpn-reset"})
      -> zhang.san 拥有 vpn-reset（授予 2026-11-02，来源 服务台组）。
  [1] search_knowledge({"query":"重置 VPN 密码"})
      -> 知识库命中（vpn.md > 密码重置流程）：重置 VPN 密码分三步，第一步登录门户，第二步选择重置凭据，第三步手机验证码确认。
轮次: 2，工具数: 3

最终回答: 查询完成：资产 NB-2041：ThinkPad X1 Carbon，归属 zhang.san，状态 在用，保修至 2027-03；zhang.san 拥有 vpn-reset（授予 2026-11-02，来源 服务台组）；知识库命中（vpn.md > 密码重置流程）：重置 VPN 密码分三步，第一步登录门户，第二步选择重置凭据，第三步手机验证码确认。据此可以直接进入重置流程。

=== 验收判定 ===
三个工具是否都被串起: true
（工具执行全部经由 MCP Server 的 tools/call，Agent 侧没有任何业务实现）
```

**四个读数**

| 读数 | 含义 |
|---|---|
| 工具清单来自远端 | 适配器动态构建，Agent 没写死任何工具 |
| 3 个工具都在第 1 轮 | 模型一次规划好三件事（2.1 的并列调用） |
| 轮次 2 | 一轮要工具、一轮合成答复 |
| `验收判定: true` + 无业务实现 | **M2 达成的直接证据** |

跑测试：

```
[INFO] Tests run: 5 ... McpToolBridgeTest
[INFO] Tests run: 100, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

---

## 8. 生产环境踩坑实录

### 坑 1：工具清单不按权限过滤，模型白跑一轮

**现象**：匿名用户问"帮我重置密码"，模型看见 `reset_vpn_password` 就调，结果收到 403，然后它可能换个工具再试——**浪费一到两轮，还让用户以为系统坏了**。

**根因**：`tools/list` 返回了调用者无权使用的工具。

**修法**：`tools/list` 按作用域过滤（本节没做，作业 ① ）。**看不见比看得见但调不动更友好。**

### 坑 2：适配器把远端延迟变成了用户的等待

**现象**：单个工具调用 300ms（本地），接了 MCP 后变成 800ms。

**根因**：每个工具调用多了一次 HTTP 往返 + 序列化。三个工具并列时，如果适配器是串行转发，延迟叠加。

**修法**：① 并列调用**并发转发**（虚拟线程，1.2）；② 高频只读工具在本地缓存；③ 别把"多次小调用"设计成工具，改成一次批量查询。

### 坑 3：`content` 只取第一段，丢了后续信息

**现象**：远端返回"结论 + 证据引用"，模型只看到结论，无法引用来源。

**根因**：适配器 `content.path(0).text`。

**修法**：按类型拼接（text 直接连、resource 附加 URI），并把总长度压在 token 预算内（1.3b 的 `Tokens.truncate`）。

---

## 9. 自检与作业

**Q1：适配器应该由 Agent 实现，还是由 Server 提供？**

<details><summary>答案</summary>

由**客户端（Agent 侧）**实现。因为协议是标准，Server 不知道也不该知道"你用什么模型、你的工具接口长什么样"。适配器就是把标准协议映射到你自家框架的那层胶水——这也是为什么换模型（LangChain4j / Spring AI）时，只需要换适配器。

</details>

**Q2：为什么本节要起两个服务（MCP 与 LLM），而不是一个进程里 mock？**

<details><summary>答案</summary>

为了暴露真实的关注点：模型调用与工具调用是两条独立链路，有各自的超时、重试、鉴权与扩容策略。混在一个进程里，你会写出"工具失败导致模型调用失败"这种耦合代码，线上会一起挂。

</details>

**Q3：M2 验收为什么是"三个工具"，而不是"一个工具调通"？**

<details><summary>答案</summary>

因为"一个工具调通"只能证明链路上没有明显的断点；**三个工具串在一次回答里**才证明：动态发现（list）、并列调用（tool_calls 数组）、结果回喂（tool 消息）、以及适配器没有丢数据。**数量本身就是在测聚合能力。**

</details>

**动手任务（做到这步算通过）**

实现 **`tools/list` 按作用域过滤**：无 `ticket:write` 的调用者看不到 `reset_vpn_password`。

通过标准：

- 匿名 / 只读 token 的 `tools/list` 返回 3 个工具；dev token 返回 4 个；
- 适配器拉到的清单随之变化（Agent 侧无需改代码）；
- `mvn test` 加一条断言：只读清单不含 `reset_vpn_password`。

**拓展挑战**

给适配器加**本地缓存 + TTL**（如 60 秒），并在收到"未知工具"错误时立即失效重拉。然后回答：**缓存会让"新工具上线"延迟多久生效？这个延迟对哪些场景可接受？**

---

## 10. 本节小结与延伸

**三行回顾**

1. **适配器 = 动态发现 + 转发 + 三译**（content→文本、input_required→"还缺什么"、error→可纠错字符串）；Agent 侧零业务实现。
2. 工具归属服务端：**加工具是 Server 的发布，不该是 Agent 的发布**；这就是 MCP 对 Agent 工程的实际价值。
3. 转发层不做决策：适配器里一旦写业务分支，就会变成第二份实现，两端行为必然漂移。

### M2 验收清单

| 目标 | 节 | 证据（本机实测） |
|---|---|---|
| 无状态 Server，冷启动可用 | 2.3 / 2.4 | 两个独立进程各一条 `tools/call`，结果逐字节相同 |
| 三原语齐备 | 2.4 | `tools/list` 4 个（2.7 后）、`resources/list` 2 个、`prompts/list` 1 个 |
| HTTP + 并发 | 2.5 | 8 并发交替两实例 8/8 无串扰；SSE 3 帧 |
| 鉴权分层 + MRTR | 2.6 | 匿名 403、`input_required` 跨实例补齐成功、不共享则失效 |
| **适配器接回 Agent** | 2.7 | **一次回答 3 工具 / 2 轮，全链路经 MCP** |
| 测试规模 | — | **100 个用例全绿** |
| 成本 | — | 零 API key、零外网 |

**M2 的已知限制（照实说）**：

- Server 是**手写协议实现**，不是 MCP Java SDK；分页、`subscriptions` 的完整语义、`prompts` 的多消息形态都未覆盖。
- 鉴权是**形状**（token → scopes 表），不是真实 OAuth 2.0（没有签名、刷新、DCR/Client ID Metadata Documents 迁移）。
- 工具清单**未按权限过滤**（作业 ① 才是生产做法）。
- LLM 仍是**替身**，所以"模型选工具的准确率"这类指标无法测量。

**延伸阅读**

- MCP Java SDK（Modern/Legacy 双实现，Java 17+，可替换本节手写部分）：<https://java.sdk.modelcontextprotocol.io/latest-snapshot/overview/>
- Spring AI 的 MCP 客户端 starter（另一种适配器路径）：<https://docs.spring.io/spring-ai/reference/api/mcp/mcp-client-boot-starter-docs.html>
- 适配器模式的原始定义（GoF）：<https://en.wikipedia.org/wiki/Adapter_pattern>

**下一阶段预告**：M2 收官，进入阶段三（编排）。第一件事是 3.1——**把 2.1 那个"模型自己决定下一步"的循环，换成显式的状态图**：什么该由模型决定、什么必须由代码决定，这条线会划得很清楚。LangGraph4j 会在 3.1 之后登场。

---

## 修订记录

- 2026-12-06 初稿（实测：4 工具动态发现；一次回答 3 工具 / 2 轮；匿名 403 与 MRTR 均被翻译；100 个测试）
