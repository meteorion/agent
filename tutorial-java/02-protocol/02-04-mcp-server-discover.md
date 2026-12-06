---
section: "2.4"
title: "用 server/discover + 三原语写第一个无状态 MCP Server"
stage: 2
status: done
depth: L2
difficulty: 4
minutes: 120
milestone: M2
depends_on: ["2.3"]
produces:
  - "src/main/java/com/example/servicedesk/mcp/McpServer.java"
  - "src/main/java/com/example/servicedesk/mcp/McpStdioServer.java"
verifies: "两次独立请求调通同一工具，无 Session 也能工作"
part: null
updated: "2026-12-06"
---

# 2.4 用 server/discover + 三原语写第一个无状态 MCP Server

## 0. 本节导航

**位置**：2.3 用模拟对象讲清了协议形状，本节把它落成**一个能通过 stdio 真正跑起来的 Server**——有 `server/discover`、有 tools / resources / prompts 三原语、有错误码。2.5 会把它搬上 HTTP，2.7 用适配器接回 Agent。

**本节你将获得**

1. 一个能被任何 MCP Host 启动的 Server：`java -cp ... com.example.servicedesk.mcp.McpStdioServer`，一行请求进、一行响应出。
2. 三原语各司其职的完整实现：**tools**（可执行）、**resources**（只读数据）、**prompts**（模板）。
3. 硬证据：**两个全新进程各发一条 `tools/call`、没有握手没有 Session，都返回同样结果**。
4. 三个绕不过去的工程细节：`stdout` 只能写协议、版本缺失必须拒、工具错误要列可用项。

**前置检查**

| 检查 | 命令 | 通过标准 |
|---|---|---|
| 2.3 已完成 | `mvn test` | 82 个用例全绿（含本节 10 个） |
| 知道 JSON-RPC 一行一条 | 2.3 | 知道 `id` / `error.code` 即可 |

**难度** ★★★★☆　**时长** 120 分钟　**费用** 0 元

> 本节仍是**手写实现**（为了让你看清线格式）。真实的 MCP Java SDK 2.2.0 同时支持 Modern(2026-07-28) 与 Legacy 两代；
> 2.7 用 Spring AI 的 MCP 客户端接回来时，你会看到框架帮你省掉的正是本节这些样板。

---

## 1. 为什么需要它（痛点先行）

**场景一：你写的 Server 能调通，但 Host 一启动就说"无法解析"**。

因为你在 `stdout` 里打了一行 `System.out.println("server started")`。**MCP 的 stdio 传输约定：stdout 只放协议消息，日志必须走 stderr。** 你把一句寒暄混进了协议流，客户端解析第一条就崩。

**场景二：工具报错时，模型只能干瞪眼。**

调用不存在的工具，你返回 `-32602` 加一句"工具不存在"。模型不知道有哪些工具可用，只能反复猜。**错误信息里带上可用列表，它才能自我纠正**（2.1 已经验证过这条原则）。

**场景三：你把"资源"和"工具"混成一件事。**

知识库文档明明是只读的，你偏偏做成 `read_doc(path)` 工具——于是模型可以"调用"它、可以伪造参数、你还得为它写权限。**只读数据应该是 resources，不是 tools。** 三原语的边界不是学术分类，是权限与语义的分界。

---

## 2. 核心概念与架构设计

### 2.1 类比：餐厅的三个窗口

| 窗口 | MCP 原语 | 特点 |
|---|---|---|
| 点菜窗口（能做菜） | **tools** | 模型可以调用，可能有副作用，要权限 |
| 取阅架（只能看） | **resources** | 只读数据，按 URI 取，不能改 |
| 套餐模板（按配方出餐） | **prompts** | 预置提示词模板，参数由用户/宿主填，不由模型自动执行 |

> **这个类比在哪儿失效**：餐厅窗口是物理隔离；MCP 三原语只是**语义约定**——Server 完全可以把文档也做成工具。所以"该用哪个"要靠**权限与副作用**判断，而不是能力判断。

### 2.2 一个请求的生命周期

```
① Host 启动进程：java -cp ... McpStdioServer
② Host ── server/discover ─────────────▶  拿到协议版本、能力、身份
③ Host ── tools/list ──────────────────▶  拿到工具名 + inputSchema
④ Host ── tools/call{name,arguments} ──▶  执行并返回 content[]
⑤ Host ── resources/read{uri} ─────────▶  拿到文档正文
⑥ Host ── prompts/get{name,args} ──────▶  拿到渲染好的提示词
```

**注意 ②–⑥ 之间没有任何"握手"**：没有 `initialize`、没有 Session 头。②是可选的——**客户端可以跳过 discover 直接 tools/call**，只要请求自带版本（本节实测就是这么做的）。

### 2.3 三原语的形状对照

| 方法 | 入参 | 出参关键字段 |
|---|---|---|
| `tools/list` | `_meta` | `tools[].name/description/inputSchema` |
| `tools/call` | `name` + `arguments` + `_meta` | `content[].type/text`、`isError` |
| `resources/list` | `_meta` | `resources[].uri/name/mimeType` |
| `resources/read` | `uri` + `_meta` | `contents[].uri/mimeType/text` |
| `prompts/list` | `_meta` | `prompts[].name/description/arguments` |
| `prompts/get` | `name` + `arguments` + `_meta` | `messages[].role/content` |

**每条结果都带 `resultType: "complete"`**（2.3 的约定），2.6 的 MRTR 会用到 `"input_required"`。

### 2.4 边界：手写版的局限

- **没有分页**：`tools/list` 一次全返回。工具上百时要有 `nextCursor`（SDK 支持）。
- **没有订阅**：`subscriptions/listen` 是 2.5 的内容。
- **没有 MRTR**：2.6 才有 `input_required`。
- **没有鉴权**：stdio 模式下靠"谁能启动这个进程"来隔离；网络模式必须加 OAuth（2.6）。
- **没有并发**：stdio 是串行读行、串行处理，够用但吞吐有限。

---

## 3. 环境与版本

**无新依赖**。复用 2.1 的 `ToolRegistry`（工具定义与执行）与 2.3 的 `JsonRpc`。

```powershell
$env:JAVA_HOME='C:\Users\meteor\.jdks\ms-21.0.8'
$OutputEncoding=New-Object System.Text.UTF8Encoding $false   # 关键：管道别带 BOM
cd servicedesk-agent-java
mvn -q clean test
```

**本节验证过的版本组合**：JDK 21.0.8 / Jackson 3.1.8 / 82 个测试。

---

## 4. 代码实战

### 4.1 `McpServer.java`（协议核心）

```java
// file: src/main/java/com/example/servicedesk/mcp/McpServer.java
package com.example.servicedesk.mcp;

import com.example.servicedesk.tools.ToolRegistry;
import com.example.servicedesk.tools.ToolSpec;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

public final class McpServer {

    public static final String VERSION = "2026-07-28";

    private final JsonMapper mapper = JsonMapper.builder().build();
    private final ToolRegistry tools;
    private final Map<String, String> resources;
    private final Map<String, PromptTemplate> prompts;

    public record PromptTemplate(String name, String description, List<String> arguments,
                                 java.util.function.Function<Map<String, String>, String> renderer) {
    }

    public McpServer(ToolRegistry tools, Map<String, String> resources, List<PromptTemplate> prompts) {
        this.tools = tools;
        this.resources = new LinkedHashMap<>(resources);
        Map<String, PromptTemplate> byName = new LinkedHashMap<>();
        for (PromptTemplate prompt : prompts) {
            byName.put(prompt.name(), prompt);
        }
        this.prompts = byName;
    }

    /** 一行 JSON-RPC 进，一行 JSON-RPC 出。stdout 只写这个，别混日志。 */
    public ObjectNode handle(JsonNode request) {
        String id = JsonRpc.id(request);
        String method = JsonRpc.method(request);
        try {
            return dispatch(id, method, JsonRpc.params(request));
        } catch (RuntimeException e) {
            return JsonRpc.error(id, JsonRpc.INVALID_REQUEST, "处理失败: " + e.getMessage());
        }
    }

    private ObjectNode dispatch(String id, String method, JsonNode params) {
        if ("server/discover".equals(method)) {
            return JsonRpc.result(id, discover());
        }

        String version = params.path("_meta").path(JsonRpc.META_VERSION_KEY).asString("");
        if (!VERSION.equals(version)) {
            return JsonRpc.error(id, JsonRpc.UNSUPPORTED_PROTOCOL_VERSION,
                    "UnsupportedProtocolVersionError: 需要 " + VERSION + "，收到 "
                            + (version.isBlank() ? "（缺失）" : version));
        }

        return switch (method) {
            case "tools/list" -> JsonRpc.result(id, listTools());
            case "tools/call" -> callTool(id, params);
            case "resources/list" -> JsonRpc.result(id, listResources());
            case "resources/read" -> readResource(id, params);
            case "prompts/list" -> JsonRpc.result(id, listPrompts());
            case "prompts/get" -> getPrompt(id, params);
            default -> JsonRpc.error(id, JsonRpc.METHOD_NOT_FOUND, "未知方法: " + method);
        };
    }

    private ObjectNode discover() {
        ObjectNode result = JsonNodeFactory.instance.objectNode();
        result.putArray("protocolVersions").add(VERSION);
        ObjectNode capabilities = result.putObject("capabilities");
        capabilities.putObject("tools");
        capabilities.putObject("resources");
        capabilities.putObject("prompts");
        ObjectNode info = result.putObject("serverInfo");
        info.put("name", "servicedesk-mcp");
        info.put("version", "0.2.0");
        result.put("resultType", "complete");
        return result;
    }

    private ObjectNode listTools() {
        ObjectNode result = JsonNodeFactory.instance.objectNode();
        var array = result.putArray("tools");
        for (ToolSpec spec : tools.all()) {
            ObjectNode node = array.addObject();
            node.put("name", spec.name());
            node.put("description", spec.description());
            node.set("inputSchema", mapper.valueToTree(spec.parameters()));
        }
        result.put("resultType", "complete");
        return result;
    }

    private ObjectNode callTool(String id, JsonNode params) {
        String name = params.path("name").asString("");
        if (!tools.names().contains(name)) {
            return JsonRpc.error(id, JsonRpc.INVALID_PARAMS,
                    "未知工具: " + name + "，可用: " + tools.names());
        }
        String arguments = params.path("arguments").isMissingNode()
                ? "{}"
                : params.path("arguments").toString();
        String output = tools.execute(name, arguments);

        ObjectNode result = JsonNodeFactory.instance.objectNode();
        ObjectNode content = result.putArray("content").addObject();
        content.put("type", "text");
        content.put("text", output);
        result.put("isError", false);
        result.put("resultType", "complete");
        return JsonRpc.result(id, result);
    }

    private ObjectNode listResources() {
        ObjectNode result = JsonNodeFactory.instance.objectNode();
        var array = result.putArray("resources");
        for (Map.Entry<String, String> entry : resources.entrySet()) {
            ObjectNode node = array.addObject();
            node.put("uri", "knowledge://" + entry.getKey());
            node.put("name", entry.getKey());
            node.put("mimeType", "text/markdown");
        }
        result.put("resultType", "complete");
        return result;
    }

    private ObjectNode readResource(String id, JsonNode params) {
        String uri = params.path("uri").asString("");
        String key = uri.startsWith("knowledge://") ? uri.substring("knowledge://".length()) : uri;
        String text = resources.get(key);
        if (text == null) {
            return JsonRpc.error(id, JsonRpc.INVALID_PARAMS,
                    "资源不存在: " + uri + "，可用: " + resources.keySet());
        }
        ObjectNode result = JsonNodeFactory.instance.objectNode();
        ObjectNode content = result.putArray("contents").addObject();
        content.put("uri", uri);
        content.put("mimeType", "text/markdown");
        content.put("text", text);
        result.put("resultType", "complete");
        return JsonRpc.result(id, result);
    }

    private ObjectNode listPrompts() {
        ObjectNode result = JsonNodeFactory.instance.objectNode();
        var array = result.putArray("prompts");
        for (PromptTemplate prompt : prompts.values()) {
            ObjectNode node = array.addObject();
            node.put("name", prompt.name());
            node.put("description", prompt.description());
            var args = node.putArray("arguments");
            for (String argument : prompt.arguments()) {
                args.addObject().put("name", argument).put("required", true);
            }
        }
        result.put("resultType", "complete");
        return result;
    }

    private ObjectNode getPrompt(String id, JsonNode params) {
        String name = params.path("name").asString("");
        PromptTemplate prompt = prompts.get(name);
        if (prompt == null) {
            return JsonRpc.error(id, JsonRpc.INVALID_PARAMS,
                    "提示词不存在: " + name + "，可用: " + prompts.keySet());
        }
        Map<String, String> arguments = new LinkedHashMap<>();
        JsonNode given = params.path("arguments");
        for (String argument : prompt.arguments()) {
            String value = given.path(argument).asString("");
            if (value.isBlank()) {
                return JsonRpc.error(id, JsonRpc.INVALID_PARAMS, "缺少提示词参数: " + argument);
            }
            arguments.put(argument, value);
        }

        ObjectNode result = JsonNodeFactory.instance.objectNode();
        ObjectNode message = result.putArray("messages").addObject();
        message.put("role", "user");
        ObjectNode content = message.putObject("content");
        content.put("type", "text");
        content.put("text", prompt.renderer().apply(arguments));
        result.put("resultType", "complete");
        return JsonRpc.result(id, result);
    }

    public int toolCount() {
        return tools.all().size();
    }
}
```

### 4.2 `McpStdioServer.java`（传输层）

```java
// file: src/main/java/com/example/servicedesk/mcp/McpStdioServer.java
package com.example.servicedesk.mcp;

import com.example.servicedesk.tools.ToolRegistry;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

public final class McpStdioServer {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private McpStdioServer() {
    }

    public static void main(String[] args) throws IOException {
        McpServer server = new McpServer(ToolRegistry.demoRegistry(), knowledge(), prompts());

        try (BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
             PrintWriter out = new PrintWriter(System.out, true, StandardCharsets.UTF_8)) {
            String line;
            while ((line = in.readLine()) != null) {
                if (line.isBlank()) {
                    continue;
                }
                out.println(handleLine(server, line));
            }
        }
    }

    /** 抽出来便于测试：一行输入 → 一行输出。 */
    public static String handleLine(McpServer server, String line) {
        // 防御：某些管道/编辑器会给第一行带上 BOM（U+FEFF），JSON 解析器会因此整行失败
        String cleaned = line.startsWith("\uFEFF") ? line.substring(1) : line;
        JsonNode request;
        try {
            request = MAPPER.readTree(cleaned);
        } catch (RuntimeException e) {
            return JsonRpc.error("", JsonRpc.PARSE_ERROR, "不是合法 JSON: " + e.getMessage()).toString();
        }
        ObjectNode response = server.handle(request);
        return response.toString();
    }

    static Map<String, String> knowledge() {
        return Map.of(
                "vpn.md", """
                        # VPN 接入规范

                        ## 常见错误码

                        错误码 691 表示用户名或密码错误。同一账号连续 3 次失败会被锁定 15 分钟。
                        """,
                "iam.md", """
                        # IAM 权限规范

                        ## 常见角色

                        vpn-reset 允许重置他人 VPN 凭据，仅限 IT 服务台成员持有。
                        """);
    }

    static List<McpServer.PromptTemplate> prompts() {
        return List.of(new McpServer.PromptTemplate(
                "ticket-triage",
                "把一段用户描述整理成待核对的工单草稿",
                List.of("description"),
                args -> """
                        请把下面的问题整理成工单草稿，字段为 ticket_id / title / priority / requester。
                        如果信息不足，只列出缺哪些字段，不要编造。
                        问题描述：%s
                        """.formatted(args.getOrDefault("description", ""))));
    }
}
```

### 4.3 测试

`mcp/McpServerTest` 共 10 个用例，覆盖：discover / tools-list-schema / 两次独立调用 / resources-read / prompt 缺参数 / 未知工具 / 版本不匹配 / stdio BOM / stdio 垃圾输入 / 三原语数量。

---

## 5. 逐块拆解

**① 为什么 `server/discover` 不检查版本**

它**本身就是用来协商版本的**。如果 discover 也要求版本匹配，版本不对的客户端连"我能支持什么"都问不到——那就退回握手时代了。

**② 为什么 `tools/list` 要带 `inputSchema`**

因为模型靠它填参数。`name + description` 只够"选工具"，填参数要靠 schema（2.1 已经证明：schema 里的 `required` 与 `description` 直接决定参数质量）。

**③ 为什么 `resources/read` 用 URI 而不是文件名**

URI 是**全局标识**：`knowledge://vpn.md` 能表达"来自知识库域"；换成文件名，多个域会撞名，也没法做权限（按前缀授权）。MCP 用 URI 设计是有意的。

**④ 为什么 `prompts/get` 缺参数时报错，而不是给默认值**

因为提示词模板的参数是**用户意图**。给默认值等于替用户决定（"description" 默认成空？那模型会编）。**宁可报错让宿主补，也不要静默替换**——这和 1.8 的"兜底话术必须确定性"是同一条原则。

**⑤ 为什么 `callTool` 里先查 `tools.names().contains(name)`**

因为要给出**可用列表**。`ToolRegistry.execute` 对未知工具也会返回错误字符串，但那是"给模型看的结果"；在协议层，未知工具应是 `-32602`（参数错误），并且消息里带可用项。**协议错误 vs 业务错误，要分开。**

**⑥ 为什么 stdio 里要剥 BOM**

因为真实管道会带。本节实测：PowerShell 5.1 的 `$OutputEncoding = [System.Text.Encoding]::UTF8` 会**写出 BOM**，于是第一行变成 `\uFEFF{...}`，解析直接失败（`Unexpected character ('﻿' ...)`）。这是 1.3 §8 那个 BOM 坑的**同类变体**：换了个位置，还是它。

---

## 6. 「故意改坏它」对照实验

### 实验 A：把 `_meta` 版本删掉

发 `{"jsonrpc":"2.0","id":"2","method":"tools/list","params":{}}`，实测：

```
{"jsonrpc":"2.0","id":"2","error":{"code":-32001,"message":"UnsupportedProtocolVersionError: 需要 2026-07-28，收到（缺失）"}}
```

**注意消息里写清了"需要什么、收到什么"**。版本错误是客户端最常撞的错，错误文案必须能自解释。

### 实验 B：给 stdout 加一行日志

在 `main` 里加 `System.out.println("mcp server started")`。跑一次你会看到：**第一行输出是这句话，而不是 JSON-RPC**。

任何按行解析的客户端（包括你手写的测试脚本）都会把它当成"非法消息"。**日志一律 `System.err.println`**——这是 stdio 传输的第一条纪律。

### 实验 C：把 resources 做成一个工具

把 `read_doc(path)` 加成第三个工具，然后对比：

| | resources | tools |
|---|---|---|
| 模型能主动调用吗 | 不能（宿主/用户取） | 能 |
| 需要权限吗 | 按 URI 前缀可批量授权 | 每个工具单独授权 |
| 会出现在 tools 列表里占 token 吗 | 不会（单独列表） | 会 |

**只读数据做成 tool，既占 token 又放大权限面**——这就是三原语存在的理由。

---

## 7. 验证与预期输出

### 7.1 用管道跑一次完整会话

```powershell
$OutputEncoding=New-Object System.Text.UTF8Encoding $false
$META='"_meta":{"io.modelcontextprotocol/protocolVersion":"2026-07-28"}'
$lines = @(
  '{"jsonrpc":"2.0","id":"1","method":"server/discover"}',
  ('{"jsonrpc":"2.0","id":"2","method":"tools/list","params":{' + $META + '}}'),
  ('{"jsonrpc":"2.0","id":"3","method":"tools/call","params":{"name":"query_asset","arguments":{"assetId":"NB-2041"},' + $META + '}}'),
  ('{"jsonrpc":"2.0","id":"4","method":"resources/read","params":{"uri":"knowledge://vpn.md",' + $META + '}}'),
  ('{"jsonrpc":"2.0","id":"5","method":"prompts/get","params":{"name":"ticket-triage","arguments":{"description":"VPN 连不上"},' + $META + '}}')
)
($lines -join "`n") | java -cp "target/classes;$deps" com.example.servicedesk.mcp.McpStdioServer
```

实测输出（原文，完整）：

```
{"jsonrpc":"2.0","id":"1","result":{"protocolVersions":["2026-07-28"],"capabilities":{"tools":{},"resources":{},"prompts":{}},"serverInfo":{"name":"servicedesk-mcp","version":"0.2.0"},"resultType":"complete"}}
{"jsonrpc":"2.0","id":"2","result":{"tools":[{"name":"query_asset","description":"按资产编号查询资产台账：归属人、型号、状态、保修到期时间。当用户问到某台设备时使用。","inputSchema":{"type":"object","properties":{"assetId":{"type":"string","description":"资产编号，例如 NB-2041"}},"additionalProperties":false,"required":["assetId"]}},…
{"jsonrpc":"2.0","id":"3","result":{"content":[{"type":"text","text":"资产 NB-2041：ThinkPad X1 Carbon，归属 zhang.san，状态 在用，保修至 2027-03。"}],"isError":false,"resultType":"complete"}}
{"jsonrpc":"2.0","id":"4","result":{"contents":[{"uri":"knowledge://vpn.md","mimeType":"text/markdown","text":"# VPN 接入规范\n\n## 常见错误码\n\n错误码 691 表示用户名或密码错误。同一账号连续 3 次失败会被锁定 15 分钟。\n"}],"resultType":"complete"}}
{"jsonrpc":"2.0","id":"5","result":{"messages":[{"role":"user","content":{"type":"text","text":"请把下面的问题整理成工单草稿，字段为 ticket_id / title / priority / requester。\n如果信息不足，只列出缺哪些字段，不要编造。\n问题描述：VPN 连不上\n"}}],"resultType":"complete"}}
```

### 7.2 最关键的验收：两个全新进程、各一条调用、无握手

```powershell
$req='{"jsonrpc":"2.0","id":"x","method":"tools/call","params":{"name":"query_permission","arguments":{"userId":"zhang.san","role":"vpn-reset"},' + $META + '}}'
$req | java -cp "target/classes;$deps" com.example.servicedesk.mcp.McpStdioServer
$req | java -cp "target/classes;$deps" com.example.servicedesk.mcp.McpStdioServer
```

实测输出（两个进程，逐字节相同）：

```
{"jsonrpc":"2.0","id":"x","result":{"content":[{"type":"text","text":"zhang.san 拥有 vpn-reset（授予 2026-11-02，来源 服务台组）。"}],"isError":false,"resultType":"complete"}}
{"jsonrpc":"2.0","id":"x","result":{"content":[{"type":"text","text":"zhang.san 拥有 vpn-reset（授予 2026-11-02，来源 服务台组）。"}],"isError":false,"resultType":"complete"}}
```

**这就是 2.3 说的"无 Session"在代码里的样子**：没有 `initialize`，没有会话头，进程重启后同一个调用照样成立。

跑测试：

```
[INFO] Tests run: 10 ... McpServerTest
[INFO] Tests run: 82, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

---

## 8. 生产环境踩坑实录

### 坑 1：stdout 里混进日志，客户端解析第一条就崩

**现象**：Host 报"invalid JSON at line 1"，但你的 Server 日志看起来一切正常。

**定位**：把 Server 的 stdout 原样打到文件里看第一行——如果是 `server started` 而不是 `{"jsonrpc":...}`，就是它。

**根因**：stdio 传输把 stdout 当协议通道。任何非协议输出都是污染。

**修法**：① 所有日志走 `System.err`；② 启动画面/版本信息也不要 print；③ 在测试里断言"stdout 第一行能被 JSON 解析"。

### 坑 2：管道给的输入带 BOM，第一行整行报废（本节实测）

**现象**：

```
{"jsonrpc":"2.0","id":"","error":{"code":-32700,"message":"不是合法 JSON: Unexpected character ('﻿' (code 65279 / 0xfeff))..."}}
```

**定位**：把输入行首字节打成十六进制，若前三个是 `EF BB BF`，就是 BOM。

**根因**：Windows PowerShell 5.1 的 `$OutputEncoding = [System.Text.Encoding]::UTF8` 会**带 BOM** 写入子进程 stdin；而 JSON 规范不允许 BOM。

**修法**：客户端侧用 `New-Object System.Text.UTF8Encoding $false`；服务端侧**防御性剥离**首字符 `\uFEFF`（本节 `handleLine` 这么做）。两边都做，才不会在别人的管道上翻车。

### 坑 3：`resources/read` 返回整篇文档，上下文直接爆

**现象**：客户端读完一个 200KB 的规范文档，再调模型就 `context_length_exceeded`。

**根因**：resource 是**数据**，协议不替你截断。宿主如果把整篇塞进 prompt，就是自找的。

**修法**：① Server 侧提供**分页/分节**的 resource（如 `knowledge://vpn.md#常见错误码`）；② 宿主侧按 token 预算截断（1.3b 的 `Tokens.truncate`）；③ 大文档优先用 1.6 的切分 + 1.7 的检索，而不是整篇读取。

---

## 9. 自检与作业

**Q1：为什么 `server/discover` 不需要 `_meta` 版本？**

<details><summary>答案</summary>

因为它的职责就是"在你不知道自己该用哪个版本时，告诉你我支持哪些版本"。如果它也强制版本匹配，客户端就陷入了"要先知道版本才能问版本"的死循环。

</details>

**Q2：`tools/call` 返回 `isError: false`，但工具内部报错了，该怎么表达？**

<details><summary>答案</summary>

两种错误要分开：**协议错误**（未知工具、参数缺失）用 JSON-RPC `error`；**业务错误**（台账查无此物、下游超时）用 `result.content` 里的文本 + `isError: true`。前者是"你不会调"，后者是"调了但没成功"——后者要回喂给模型让它决策（2.1 的原则）。

</details>

**Q3：为什么 `prompts` 不像 `tools` 那样允许模型自动调用？**

<details><summary>答案</summary>

因为 prompt 模板决定**任务的形状**，属于用户/宿主的控制权。若模型能自动挑模板，它就能改变自己的指令——这是提示注入的入口。MCP 把 prompts 定为"由用户选择"，是安全设计而非功能缺失。

</details>

**动手任务（做到这步算通过）**

给 Server 加**第四个工具** `reset_vpn_password`（有副作用），并回答：① 它该不该出现在 `tools/list` 里？② 如果出现，`server/discover` 的 capabilities 要不要标注"需要审批"？

通过标准：

- 工具能调通，返回"已提交审批，单号 XXX"（**不真的重置**）；
- 在 `docs/mcp-notes.md` 里补一条："副作用工具在 MCP 里如何暴露"的结论；
- 用 `mvn test` 加一条断言：调用该工具返回的内容包含"审批"。

**拓展挑战**

给 `tools/list` 加**分页**（`cursor` + `nextCursor`，每页 1 条）。然后回答：**分页对"无状态"有什么额外要求？**（提示：cursor 必须自包含或可被外部存储解释，不能是实例内存里的下标。）

---

## 10. 本节小结与延伸

**三行回顾**

1. **一个 Server = discover + 三原语 + 错误码**：`server/discover` 广播能力，tools 可执行、resources 只读、prompts 由用户选。
2. **无状态是真的**：两个全新进程各发一条 `tools/call`、不带任何会话，返回逐字节相同的结果（本节实测）。
3. **stdio 有两条纪律**：stdout 只写协议、日志走 stderr；输入要容忍 BOM（本节被它咬过一次）。

**延伸阅读**

- MCP 三原语（tools / resources / prompts）的规范定义：<https://modelcontextprotocol.io/specification/2026-07-28/server/tools>
- stdio 传输约定：<https://modelcontextprotocol.io/specification/2026-07-28/basic/transports#stdio>
- MCP Java SDK（Modern/Legacy 双实现，Java 17+）：<https://java.sdk.modelcontextprotocol.io/latest-snapshot/overview/>

**下一节预告**：2.5 把这台 stdio Server **搬到 HTTP 上**：`subscriptions/listen` 怎么用一条长连接替代旧的 GET + subscribe，以及为什么这版才能上 Serverless（两个并发请求打到不同实例，工具调用都成功且互不影响）。

---

## 修订记录

- 2026-12-06 初稿（实测：5 条请求全通；两个独立进程同一条 tools/call 结果一致；版本不匹配 -32001；82 个测试）
- 2026-12-06 修：stdio 入口剥离行首 BOM（PowerShell 管道实测会带 BOM，导致首行 -32700）
