---
section: "2.1"
title: "用 Function Calling 让模型自己选工具"
stage: 2
status: done
depth: L2
difficulty: 3
minutes: 90
milestone: M2
depends_on: ["1.5"]
produces:
  - "src/main/java/com/example/servicedesk/tools/ToolSpec.java"
  - "src/main/java/com/example/servicedesk/tools/ToolRegistry.java"
  - "src/main/java/com/example/servicedesk/llm/ToolCallingClient.java"
verifies: "模型能在一句话里正确挑出 2 个工具并列调用"
part: null
updated: "2026-12-06"
---

# 2.1 用 Function Calling 让模型自己选工具

## 0. 本节导航

**位置**：阶段二第一课。M1 的 Agent 只会"检索 + 回答"，所有能力写死在代码里。本节把"该调哪个能力"交给模型——这是 Agent 与问答机器人真正的分界。下一节 2.2 会解释为什么这些工具最终要搬到 MCP 协议上。

**本节你将获得**

1. Function Calling 的完整循环：**模型输出 `tool_calls` → 你的代码执行 → 结果回喂 → 模型合成答复**（实测一句话并列调两个工具，2 轮结束）。
2. 一个能用的工具注册表：描述 + JSON Schema + 执行函数放在一起，**工具描述即 prompt**。
3. 一条反直觉但重要的原则：**工具执行失败要返回字符串，不能抛异常**——否则模型连纠错的机会都没有。
4. 并行调用的语义、轮次上限、token 记账——三件上线前必须想清楚的事。

**前置检查**

| 检查 | 命令 | 通过标准 |
|---|---|---|
| 1.5 已完成 | `mvn test` | 62 个用例全绿（含本节 6 个） |
| 知道 JSON Schema | 1.4b | 能读懂 `properties` / `required` |

**难度** ★★★☆☆　**时长** 90 分钟　**费用** 0 元

---

## 1. 为什么需要它（痛点先行）

**场景一：意图靠 if-else 硬编码，三天就崩。**

```java
if (q.contains("资产")) return queryAsset(q);
else if (q.contains("权限")) return queryPermission(q);
```

用户说"我这个笔记本是谁的，顺便看看能不能重置 VPN"——两个 `if` 都命中，你返回哪个？硬编码的意图分类从第一周开始腐烂，而且**加一个工具就要改一次分发逻辑**。

**场景二：模型挑错工具，你的服务 500。**

模型把 `query_asset` 写成 `query_assets`（多了个 s），你的注册表 `get()` 返回 null，然后 `NullPointerException`。**一次"模型手滑"，整个请求挂掉**，重试也没用。

**场景三：参数拼坏了，你直接抛给用户。**

模型给的参数是 `"assetId": NB-2041`（少了引号），JSON 解析失败。你抛了 `JsonParseException`，用户看到 500。其实**只要把"参数不合法，请按 schema 重给"回喂给模型，它大概率能自己改对**。

三件事指向同一个设计：**模型负责"选"和"填"，你负责"校验"和"执行"**，且两者之间要有容错通道。

---

## 2. 核心概念与架构设计

### 2.1 类比：点菜与后厨

| 餐厅 | Function Calling |
|---|---|
| 客人说"我要牛肉面加个蛋" | 用户一句话里多个诉求 |
| 服务员拆成两张单子送后厨 | 模型输出两个 `tool_calls` |
| 厨房做菜（可能做不出来） | 你的代码执行工具 |
| 做不出来要回话，不能装死 | 返回错误字符串，模型据此调整 |
| 服务员把菜端上桌并说明 | 模型把结果合成成自然语言答复 |

> **这个类比在哪儿失效**：服务员知道"牛肉面卖完了，换炸酱面"；**模型不知道你的系统有什么限制**。所以"卖完了"这类信息必须由你在工具结果里说清楚，否则它会一直点同一道菜。

### 2.2 两轮循环

```
用户: 查资产 NB-2041，顺便看 zhang.san 有没有 vpn-reset 权限
   │
   ▼  ① POST /v1/chat/completions（带 tools 数组）
┌─────────────────────────────────────────────┐
│ 模型返回: message.tool_calls = [            │
│   {id:"call_1", function:{name:"query_asset",      arguments:'{"assetId":"NB-2041"}'}} , │
│   {id:"call_2", function:{name:"query_permission", arguments:'{"userId":"zhang.san","role":"vpn-reset"}'}} │
│ ], finish_reason="tool_calls"               │
└─────────────────────────────────────────────┘
   │
   ▼  ② 本地执行两个工具（可以并行），拿到结果
   │
   ▼  ③ 第二次 POST：messages 里追加 assistant(tool_calls) + 两条 role:"tool"
┌─────────────────────────────────────────────┐
│ 模型返回: content="查询完成：…；…。据此可以…" │
└─────────────────────────────────────────────┘
```

### 2.3 关键约束（协议层面的，不是可选项）

| 约束 | 为什么 |
|---|---|
| `tools` 数组里每个工具的 `parameters` 必须是 JSON Schema | 模型靠它决定参数形状 |
| 第二次请求必须**原样带回** assistant 那条含 `tool_calls` 的消息 | 否则模型不知道自己在等什么结果，会重复调用 |
| 每条工具结果要带 `tool_call_id` | 模型用它把结果和调用对上 |
| 工具结果只能是**字符串** | 这是协议约定，结构化数据要自己序列化 |

### 2.4 边界：什么时候别用 Function Calling

- **工具数量 > 20** 时，`tools` 数组本身就把上下文吃掉了（每条约 100–200 tokens）。要么分组（让模型先选"域"再选工具），要么上 MCP 让工具由服务端按需暴露（2.2 的主题）。
- **副作用工具**（扣款、删数据）不能让模型自由调用，必须挂审批——那是 3.5 的 interrupt。
- **需要确定性流程**时（每次都必须查资产再查权限），别交给模型决策，写成固定步骤（阶段三的状态图）。

---

## 3. 环境与版本

**无新依赖**。用 1.4 引入的 Jackson 3 解析 `tool_calls` 与拼请求体。

改动的现有文件只有替身：`MockLlmServer` 新增"按问题挑工具"与"复述工具结果"两种行为。

```powershell
$env:JAVA_HOME='C:\Users\meteor\.jdks\ms-21.0.8'
[Console]::OutputEncoding=[System.Text.Encoding]::UTF8
cd servicedesk-agent-java
mvn -q clean test
```

**本节验证过的版本组合**：JDK 21.0.8 / Jackson 3.1.8 / 62 个测试。

---

## 4. 代码实战

### 4.1 `ToolSpec.java`

```java
// file: src/main/java/com/example/servicedesk/tools/ToolSpec.java
package com.example.servicedesk.tools;

import java.util.Map;
import java.util.function.Function;
import tools.jackson.databind.JsonNode;

public record ToolSpec(
        String name,
        String description,
        Map<String, Object> parameters,
        Function<JsonNode, String> executor) {

    /** OpenAI 兼容的 tools 数组元素：{ type: "function", function: {...} }。 */
    public Map<String, Object> toOpenAiTool() {
        return Map.of("type", "function", "function", Map.of(
                "name", name,
                "description", description,
                "parameters", parameters));
    }
}
```

### 4.2 `ToolRegistry.java`

```java
// file: src/main/java/com/example/servicedesk/tools/ToolRegistry.java
package com.example.servicedesk.tools;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;

public final class ToolRegistry {

    private final Map<String, ToolSpec> tools = new LinkedHashMap<>();
    private final JsonMapper mapper = JsonMapper.builder().build();

    public ToolRegistry register(ToolSpec spec) {
        tools.put(spec.name(), spec);
        return this;
    }

    public List<ToolSpec> all() {
        return List.copyOf(tools.values());
    }

    /** 注意：返回的是"给模型看的结果"，不是异常。 */
    public String execute(String name, String argumentsJson) {
        ToolSpec spec = tools.get(name);
        if (spec == null) {
            return "错误：不存在名为 " + name + " 的工具，可用工具: " + tools.keySet();
        }
        try {
            JsonNode args = argumentsJson == null || argumentsJson.isBlank()
                    ? JsonNodeFactory.instance.objectNode()
                    : mapper.readTree(argumentsJson);
            return spec.executor().apply(args);
        } catch (JacksonException e) {
            return "错误：参数不是合法 JSON（" + firstLine(e.getMessage()) + "），请按 schema 重新给出参数";
        } catch (RuntimeException e) {
            return "错误：工具执行失败（" + e.getClass().getSimpleName() + "），请检查参数或稍后重试";
        }
    }

    private static String firstLine(String message) {
        if (message == null) {
            return "无消息";
        }
        int index = message.indexOf('\n');
        return index < 0 ? message : message.substring(0, index);
    }

    /** 演示用的两个业务工具：查资产、查权限。真实场景里它们会去调 CMDB / IAM。 */
    public static ToolRegistry demoRegistry() {
        ToolRegistry registry = new ToolRegistry();

        Map<String, Object> assetParams = Map.of(
                "type", "object",
                "properties", Map.of("assetId", Map.of("type", "string", "description", "资产编号，例如 NB-2041")),
                "required", List.of("assetId"),
                "additionalProperties", false);

        registry.register(new ToolSpec(
                "query_asset",
                "按资产编号查询资产台账：归属人、型号、状态、保修到期时间。当用户问到某台设备时使用。",
                assetParams,
                args -> {
                    String assetId = args.path("assetId").asString("");
                    if (assetId.isBlank()) {
                        throw new IllegalArgumentException("assetId 为空");
                    }
                    if (!"NB-2041".equalsIgnoreCase(assetId)) {
                        return "资产 " + assetId + "：台账中未找到，可能编号有误。";
                    }
                    return "资产 NB-2041：ThinkPad X1 Carbon，归属 zhang.san，状态 在用，保修至 2027-03。";
                }));

        Map<String, Object> permissionParams = Map.of(
                "type", "object",
                "properties", Map.of(
                        "userId", Map.of("type", "string", "description", "账号，例如 zhang.san"),
                        "role", Map.of("type", "string", "description", "角色名，例如 vpn-reset")),
                "required", List.of("userId", "role"),
                "additionalProperties", false);

        registry.register(new ToolSpec(
                "query_permission",
                "查询某个账号是否拥有指定角色。当用户问到自己/他人有没有某项权限时使用。",
                permissionParams,
                args -> {
                    String userId = args.path("userId").asString("");
                    String role = args.path("role").asString("");
                    if (role.isBlank()) {
                        return "错误：缺少 role 参数，无法判断权限。";
                    }
                    if ("zhang.san".equals(userId) && "vpn-reset".equals(role)) {
                        return "zhang.san 拥有 vpn-reset（授予 2026-11-02，来源 服务台组）。";
                    }
                    return userId + " 没有 " + role + "，需在 IAM 申请并由主管审批。";
                }));

        return registry;
    }

    public List<String> names() {
        return new ArrayList<>(tools.keySet());
    }
}
```

### 4.3 `ToolCallingClient.java`

```java
// file: src/main/java/com/example/servicedesk/llm/ToolCallingClient.java
package com.example.servicedesk.llm;

import com.example.servicedesk.tools.ToolRegistry;
import com.example.servicedesk.tools.ToolSpec;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

public final class ToolCallingClient {

    public record Invocation(int round, String id, String name, String argumentsJson, String result) {
    }

    public record ToolRun(
            String content,
            List<Invocation> invocations,
            int rounds,
            int promptTokens,
            int completionTokens) {
    }

    private final HttpClient http;
    private final JsonMapper mapper = JsonMapper.builder().build();
    private final String baseUrl;
    private final String model;
    private final String apiKey;
    private final Duration timeout;
    private final ToolRegistry registry;
    private final int maxRounds;

    public ToolCallingClient(String baseUrl, String model, String apiKey,
                             Duration timeout, ToolRegistry registry, int maxRounds) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.model = model;
        this.apiKey = apiKey;
        this.timeout = timeout;
        this.registry = registry;
        this.maxRounds = maxRounds;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    }

    public ToolRun complete(String userMessage) {
        ArrayNode messages = JsonNodeFactory.instance.arrayNode();
        ObjectNode user = JsonNodeFactory.instance.objectNode();
        user.put("role", "user");
        user.put("content", userMessage);
        messages.add(user);

        List<Invocation> invocations = new ArrayList<>();
        int promptTokens = 0;
        int completionTokens = 0;

        for (int round = 1; round <= maxRounds; round++) {
            JsonNode response = post(messages);
            promptTokens = response.path("usage").path("prompt_tokens").asInt(promptTokens);
            completionTokens = response.path("usage").path("completion_tokens").asInt(completionTokens);

            JsonNode message = response.path("choices").path(0).path("message");
            JsonNode toolCalls = message.path("tool_calls");

            if (!toolCalls.isArray() || toolCalls.isEmpty()) {
                String content = message.path("content").asString("");
                return new ToolRun(content, List.copyOf(invocations), round, promptTokens, completionTokens);
            }

            // 协议要求：assistant 的这条消息（含 tool_calls）必须原样带回
            messages.add(message);

            for (JsonNode call : toolCalls) {
                String id = call.path("id").asString("");
                String name = call.path("function").path("name").asString("");
                String arguments = call.path("function").path("arguments").asString("");
                String result = registry.execute(name, arguments);
                invocations.add(new Invocation(round, id, name, arguments, result));

                ObjectNode toolMessage = JsonNodeFactory.instance.objectNode();
                toolMessage.put("role", "tool");
                toolMessage.put("tool_call_id", id);
                toolMessage.put("content", result);
                messages.add(toolMessage);
            }
        }

        throw new LlmFailure.Fatal("工具调用轮次超过上限 " + maxRounds + "，疑似模型在原地打转", -1, null);
    }

    private JsonNode post(ArrayNode messages) {
        ObjectNode request = JsonNodeFactory.instance.objectNode();
        request.put("model", model);
        request.set("messages", messages);
        request.set("tools", toolsNode());
        request.put("tool_choice", "auto");
        request.put("temperature", 0.2);
        request.put("max_tokens", 512);
        request.put("stream", false);

        HttpRequest httpRequest = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/v1/chat/completions"))
                .timeout(timeout)
                .header("Content-Type", "application/json; charset=utf-8")
                .header("Authorization", "Bearer " + apiKey)
                .POST(HttpRequest.BodyPublishers.ofString(toJson(request), StandardCharsets.UTF_8))
                .build();

        try {
            HttpResponse<String> response = http.send(httpRequest,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200) {
                throw LlmFailure.from(response.statusCode(),
                        "工具调用请求失败: " + response.body(), null);
            }
            return mapper.readTree(response.body());
        } catch (IOException e) {
            throw LlmFailure.from(-1, "工具调用网络失败: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw LlmFailure.from(-1, "工具调用被中断", e);
        }
    }

    /** 把注册表里的工具变成 OpenAI 的 tools 数组——这段就是"工具描述即 prompt"的物理形态。 */
    private ArrayNode toolsNode() {
        ArrayNode tools = JsonNodeFactory.instance.arrayNode();
        for (ToolSpec spec : registry.all()) {
            Map<String, Object> shape = spec.toOpenAiTool();
            tools.add(mapper.valueToTree(shape));
        }
        return tools;
    }

    private String toJson(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (RuntimeException e) {
            throw new LlmFailure.Fatal("请求序列化失败: " + e.getMessage(), -1, e);
        }
    }

    /** 便于测试：看一眼真正发出去的请求体（tools 是否带上、结构是否正确）。 */
    public String requestPreview(String userMessage) {
        ArrayNode messages = JsonNodeFactory.instance.arrayNode();
        ObjectNode user = JsonNodeFactory.instance.objectNode();
        user.put("role", "user");
        user.put("content", userMessage);
        messages.add(user);

        ObjectNode request = JsonNodeFactory.instance.objectNode();
        request.put("model", model);
        request.set("messages", messages);
        request.set("tools", toolsNode());
        request.put("tool_choice", "auto");
        return toJson(request);
    }
}
```

### 4.4 替身要会"挑工具"

```java
// file: src/main/java/com/example/servicedesk/devtools/MockLlmServer.java（节选）
        // 带 tools 且还没有 tool 结果的请求 → 模型"决定调哪个工具"
        if (body.contains("\"tools\"") && !body.contains("\"role\":\"tool\"")) {
            sendToolCalls(exchange, promptTokens, body);
            return;
        }
        // 已经拿到工具结果：模型据此作答
        if (body.contains("\"role\":\"tool\"")) {
            sendToolResultAnswer(exchange, promptTokens, body);
            return;
        }
```

`sendToolCalls` 按问题里的关键词挑工具（真模型靠语义，替身靠关键词——但**返回的协议形状完全一样**），`sendToolResultAnswer` 把所有工具结果拼进回答。

### 4.5 测试

`llm/ToolCallingClientTest` 共 6 个用例：

| 用例 | 断言 |
|---|---|
| `callsTwoToolsInOneRound` | 2 条 invocation、都在第 1 轮、`rounds=2`、答复含两条结果 |
| `answersWithoutToolsWhenNotNeeded` | 0 条 invocation、`rounds=1` |
| `requestCarriesToolSchemas` | 请求体含 `tools`、两个工具名、`required`、`tool_choice:auto` |
| `unknownToolReturnsErrorString` | 返回「错误…可用工具」而非抛异常 |
| `invalidArgumentsReturnsReadableError` | 返回「参数不是合法 JSON」 |
| `guardsAgainstEndlessToolLoop` | `maxRounds=1` 时抛 `Fatal`「轮次超过上限」 |

---

## 5. 逐块拆解

**① 为什么工具描述要写成"什么时候用"，而不是"它是什么"**

`query_asset` 的描述是"**当用户问到某台设备时使用**"，不是"查询资产接口"。模型靠描述做选择——**描述里出现使用场景，选错率立刻下降**。这就是"工具描述即 prompt"：你写的不是文档，是给模型看的触发条件。

**② 为什么必须把 assistant 那条消息原样带回**

因为工具结果是通过 `tool_call_id` 与"某次调用"关联的，而那次调用记录在 **assistant 消息的 `tool_calls` 里**。不回带，模型看到一堆孤立的结果，会认为"我还没调用过"，于是**再来一遍**（线上表现为无限循环 + 账单飙升）。本节的替身用 `role:tool` 判断不需要这条，但真模型需要——所以代码里必须写。

**③ 为什么工具错误要返回字符串**

三件事一起成立：
- 模型能读到错误内容，**自己改参数重试**（实测 4：给它 `{bad`，它拿到"请按 schema 重新给出参数"）；
- 整轮对话不中断，用户仍能拿到答复；
- 你的日志里保留了一条"模型犯错"的可观测记录。

抛异常等于把"可恢复的输入错误"升级成"服务不可用"。

**④ 并列调用为什么是"一条消息里的数组"**

`tool_calls` 是一个数组，不是两次请求。这意味着：**模型在一次生成里就规划好了多个调用**（省一轮往返），而你的代码要能**并发执行**它们（1.2 的虚拟线程正好用上）。本节按顺序执行，是因为两个工具都是毫秒级；真实场景里应该并行。

**⑤ 为什么要有 `maxRounds`**

模型可能"调工具 → 不满意 → 再调 → …"。没有上限就是无限循环 + 无限账单。`maxRounds=3` 是经验值：超过 3 轮还在调，通常说明工具描述有问题或任务本身需要拆解。

**⑥ token 记账为什么按"最后一次"覆盖**

`promptTokens`/`completionTokens` 每轮都会返回，但**每一轮都是独立计费**。本节的写法只保留最后一轮的值——**这是简化**，真实系统应该累加。作业里会让你改成累加并观察差异。

---

## 6. 「故意改坏它」对照实验

### 实验 A：把 `maxRounds` 设成 1

```java
new ToolCallingClient(..., registry, 1)
```

任何需要工具的请求都会在"模型要求调工具"之后就抛 `Fatal`（实测：`轮次超过上限 1`）。**这不是 bug，是边界**——它说明"一次调用 = 一轮对话"是错的：**Function Calling 天然是两轮以上**。

### 实验 B：让模型挑一个不存在的工具

```
execute(no_such_tool) -> 错误：不存在名为 no_such_tool 的工具，可用工具: [query_asset, query_permission]
```

注意错误里**带上了可用工具列表**——这是让模型能自己纠正的关键信息。只回"工具不存在"，它只能乱猜。

### 实验 C：把参数拼坏

```
execute(query_asset, "{bad") -> 错误：参数不是合法 JSON（Unexpected character ('b' (code 98)): was expecting double-quote to start property name），请按 schema 重新给出参数
```

**这两条错误文案本身就是 prompt**。写"参数错误"没用，写"请按 schema 重新给出参数"才能引导它。

> **诚实说明**：本节替身按关键词挑工具，所以"工具描述写得好不好会影响选择"这件事**无法用替身演示**。要验证它，需要真模型 + 评测集（阶段五）。

---

## 7. 验证与预期输出

```powershell
mvn -q clean compile
mvn -q dependency:build-classpath "-Dmdep.outputFile=target/cp.txt"
java -cp "target/classes;$(Get-Content target/cp.txt -Raw)" com.example.servicedesk.devtools.ToolCallingDemo
```

实测输出（原文，完整）：

```
注册的工具: [query_asset, query_permission]

=== ① 需要工具：一句话里同时问资产与权限 ===
问题   : 帮我查一下资产 NB-2041，以及 zhang.san 有没有 vpn-reset 权限
工具调用:
  第1轮 query_asset({"assetId":"NB-2041"})
    -> 资产 NB-2041：ThinkPad X1 Carbon，归属 zhang.san，状态 在用，保修至 2027-03。
  第1轮 query_permission({"userId":"zhang.san","role":"vpn-reset"})
    -> zhang.san 拥有 vpn-reset（授予 2026-11-02，来源 服务台组）。
轮次   : 2
token  : prompt=23 completion=68
回答   : 查询完成：资产 NB-2041：ThinkPad X1 Carbon，归属 zhang.san，状态 在用，保修至 2027-03；zhang.san 拥有 vpn-reset（授予 2026-11-02，来源 服务台组）。据此可以直接进入重置流程。

=== ② 不需要工具：模型直接回答 ===
问题   : VPN 密码忘了怎么办
工具   : （没有调用任何工具）
轮次   : 1
token  : prompt=8 completion=28
回答   : 这个问题不需要查系统，我可以直接回答：请按门户提示操作。

=== ③ 工具名不存在（模拟模型挑错工具）===
execute(no_such_tool) -> 错误：不存在名为 no_such_tool 的工具，可用工具: [query_asset, query_permission]

=== ④ 参数不是合法 JSON（模拟模型把参数拼坏）===
execute(query_asset, "{bad") -> 错误：参数不是合法 JSON（Unexpected character ('b' (code 98)): was expecting double-quote to start property name），请按 schema 重新给出参数
```

**四个读数**

| 读数 | 含义 |
|---|---|
| 两条 invocation 的 `round` 都是 1 | 并列调用发生在**同一次生成**里，不是两轮 |
| `rounds=2` | 一次 Function Calling = 两轮 HTTP：要工具、再要答复 |
| 答复里两条结果都在 | 结果确实回喂了（第一次实现只带回了最后一条，见 §8 坑 4） |
| `completion=68` | 第二轮输出变长，因为要复述工具结果——**工具越啰嗦，答复越贵** |

跑测试：

```
[INFO] Tests run: 6 ... ToolCallingClientTest
[INFO] Tests run: 62, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

---

## 8. 生产环境踩坑实录

### 坑 1：忘了回带 assistant 消息，模型无限重复调用

**现象**：一次请求花掉 8 次模型调用，日志里同一个工具被调了 4 遍，最后轮次超限报错。

**定位**：抓第二次请求的 `messages`——如果里面只有 `role:tool`，没有 `role:assistant` 的 `tool_calls`，就是这个问题。

**根因**：模型靠 assistant 消息里的 `tool_calls` 判断"我在等哪些结果"。缺了它，模型只看到几条"从天而降"的 tool 消息，于是重新发起调用。

**修法**：`messages.add(message)`（把响应里的 assistant 消息原样加回去），并保证 tool 消息的 `tool_call_id` 与之一一对应。

### 坑 2：工具描述写成接口文档，模型选错工具

**现象**：用户问"我的笔记本是谁的"，模型调了 `query_permission`。

**根因**：描述写的是"查询资产台账"，模型不知道"笔记本"属于"资产"。**描述的读者是模型，不是同事。**

**修法**：描述里写**使用场景 + 典型说法**：

```
按资产编号查询资产台账：归属人、型号、状态、保修到期时间。
当用户提到某台设备、电脑、笔记本、显示器（无论是否给出编号）时使用。
```

### 坑 3：工具返回太长，把下一轮上下文撑爆

**现象**：查资产返回了 200 行 JSON，第二轮直接报 `context_length_exceeded`。

**根因**：工具结果是**原样回喂**给模型的。工具返回多少 token，下一轮 prompt 就多多少。

**修法**：工具出口做**摘要/截断**（返回人可读的 5 行以内），或用 1.3b 的 `Tokens.truncate` 强制限长。**工具是给模型用的，不是给机器解析的**——结构化全量数据应该留在你的库里。

### 坑 4：并列调用的结果只回喂了一条（本节真实踩到）

**现象**：两个工具都执行了，日志都在，但最终答复只提到权限、没提资产。

**定位**：看第二次请求的 `messages` 长度——如果只有一条 `role:tool`，说明循环里漏了。

**根因**：本节第一版替身只取"最后一处 content"拼接答复，于是资产结果被丢掉。**模型侧没丢，是替身（模拟模型）逻辑写错了**。

**修法**：`toolContents()` 抓出**所有** tool 消息的 content 再拼接（用正则匹配 `role:"tool" + content`），实测答复里两条结果都在。**教训：并列调用的正确性，必须靠"结果条数"断言，而不能靠"答复看起来对"。**

---

## 9. 自检与作业

**Q1：模型能自己执行工具吗？**

<details><summary>答案</summary>

不能。它只输出"我想调什么、参数是什么"。执行永远在你的进程里——**所以权限校验、限流、审计必须在你这一侧**。如果工具是"给某人开通权限"，你必须在执行前检查调用者有没有这个权力，而不是相信模型。

</details>

**Q2：为什么并列调用要放在一条消息里，而不是分两次请求？**

<details><summary>答案</summary>

因为模型在**一次生成**里就规划好了多个调用，省掉一次往返（延迟 + token）。代价是你的代码要能并发执行它们，并且**每个结果都要带对应的 `tool_call_id`** 回喂，顺序可以乱，id 不能错。

</details>

**Q3：`maxRounds=3` 之后还调工具，说明什么？**

<details><summary>答案</summary>

三种可能：① 工具描述含糊，模型在反复试错；② 工具结果没解决问题（比如"台账未找到"，模型想换个方式查）；③ 任务本身需要多步编排，不该交给单 Agent 自由发挥。前两种改 prompt/工具，第三种该上阶段三的状态图。

</details>

**动手任务（做到这步算通过）**

给 `ToolCallingClient` 的 token 记账改成**累加**（每轮的 prompt/completion 相加），并加一条测试：并列调用场景下 `promptTokens` 大于单轮调用的值。

通过标准：

- 修改后 `callsTwoToolsInOneRound` 仍绿；
- 新增断言：`run.promptTokens() > 单轮场景的 promptTokens`；
- 打印两种场景的 token 对比，解释"为什么第二轮比第一轮贵"（提示：第二轮 prompt 里多了工具结果）。

**拓展挑战**

加第三个工具 `reset_vpn_password`（**有副作用**），然后回答两个问题：① 模型会不会在你没要求时也调它？② 如果要防止"模型擅自重置密码"，你该在哪一层拦？——这就是 3.5 的人工审批门禁要解决的问题。

---

## 10. 本节小结与延伸

**三行回顾**

1. Function Calling = **两轮 HTTP**：模型输出 `tool_calls`（可并列）→ 你执行 → 结果带 `tool_call_id` 回喂 → 模型合成答复。
2. **工具描述即 prompt**：写"什么时候用"，不写"它是什么"；错误信息也要写成能引导纠错的话。
3. **执行权在你手里**：模型只做选择，权限、超时、幂等、审计都必须在你的代码里，而不是指望模型自律。

**延伸阅读**

- OpenAI Function Calling 的协议形状（`tools` / `tool_calls` / `tool_call_id`）：<https://platform.openai.com/docs/guides/function-calling>
- JSON Schema 官方文档：<https://json-schema.org/understanding-json-schema/>
- Spring AI 的 `@Tool` 注解（同一机制的框架封装，2.7 会用到）：<https://docs.spring.io/spring-ai/reference/api/tools.html>

**下一节预告**：2.2 不写代码，先回答一个更根本的问题——**你现在有 2 个工具，如果变成 20 个业务系统、每个系统 5 个工具呢？** 那 100 个 `tools` 定义会把上下文吃光，而且每个 Agent 都要重新接一遍。MCP 就是为这件事出现的。

---

## 修订记录

- 2026-12-06 初稿（实测：并列 2 工具 / 2 轮 / prompt=23 completion=68；工具名错与参数错均返回可读错误）
- 2026-12-06 修：替身改为把**所有**工具结果拼进答复（原实现只取最后一条，导致资产结果丢失）
