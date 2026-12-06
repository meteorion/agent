---
section: "2.5"
title: "Streamable HTTP 与 subscriptions/listen：把 Server 搬上 HTTP"
stage: 2
status: done
depth: L2
difficulty: 5
minutes: 120
milestone: M2
depends_on: ["2.4"]
produces:
  - "src/main/java/com/example/servicedesk/mcp/McpHttpServer.java"
  - "src/main/java/com/example/servicedesk/mcp/McpHttpClient.java"
verifies: "两个并发请求打到不同实例，工具调用都成功且互不影响"
part: null
updated: "2026-12-06"
---

# 2.5 Streamable HTTP 与 subscriptions/listen：把 Server 搬上 HTTP

## 0. 本节导航

**位置**：2.4 的 Server 只能被"启动它的那个进程"用（stdio）。本节把它搬到 HTTP 上，做到**多实例、可并发、可冷启动**——这是能上 Serverless 的最后一步。2.6 再补鉴权与"缺信息"的往返。

**本节你将获得**

1. 一个 HTTP 版的 MCP 端点：`POST /mcp`，一元请求回 JSON，订阅请求回 **SSE 流**。
2. **并发硬证据**：8 个请求交替打到两个实例，响应全部对得上自己的参数，无串扰（虚拟线程池）。
3. 订阅的新形状：`subscriptions/listen` 用**一条响应流**取代旧的"GET 端点 + subscribe 两件套"。
4. 冷启动证据：关掉实例 A，实例 B 继续服务——**因为没有会话可丢**。

**前置检查**

| 检查 | 命令 | 通过标准 |
|---|---|---|
| 2.4 已完成 | `mvn test` | 88 个用例全绿（含本节 6 个） |
| 1.2 的虚拟线程 | —— | 知道"阻塞在 IO 上不占平台线程" |

**难度** ★★★★★　**时长** 120 分钟　**费用** 0 元

---

## 1. 为什么需要它（痛点先行）

**场景一：stdio 只能一个客户端用。**

stdio 的 Server 是被宿主**当子进程**启动的：一个进程服务一个客户端，退出即结束。想让多个 Agent 共享？做不到。

**场景二：想水平扩容，却发现请求"认人"。**

你把 Server 放进负载均衡后面，两个实例轮着接。结果客户端第二次请求打到另一个实例，报"未知会话"（2.3 已经演过这一幕）。**HTTP 化了不等于能扩容**——协议里带着会话，扩容就是灾难。

**场景三：订阅要靠两套机制。**

旧版订阅需要：① 一个常驻 HTTP GET 端点接收推送；② 用 `resources/subscribe` 告诉服务端"我要订阅谁"。两套东西要对齐，中间任何一环断了都不好查。新版把它合成一个方法：`subscriptions/listen`。

---

## 2. 核心概念与架构设计

### 2.1 类比：从"分机"到"总机"

| 电话 | MCP 传输 |
|---|---|
| 分机：插到交换机上，换一台就找不到你 | stdio：绑进程 |
| 总机：报号码就能接通，谁接都行 | HTTP：无状态，任意实例可接 |
| 留言机：留完话自己挂 | `subscriptions/listen`：一条流推完即关 |

> **这个类比在哪儿失效**：总机依赖"号码"这个稳定标识；HTTP 版 MCP 里**没有稳定标识**——每个请求自带版本与参数，服务端不认人。所以"按用户限流"这类能力必须靠 token 或 handle，不能靠连接。

### 2.2 两种响应形态

```
一元请求（tools/list、tools/call、resources/read…）
  POST /mcp  ──▶  200 + application/json 一条响应

订阅（subscriptions/listen）
  POST /mcp  ──▶  200 + text/event-stream
                   data: {"method":"notifications/resources/updated",...}\n\n
                   data: {...}\n\n
                   （服务端关闭流）
```

**一条长连接 POST + 响应流**，是这次改造的关键设计：它把"GET 端点接收推送"和"订阅注册"合成一次请求。**没有 `Last-Event-ID`**：流断了就是丢了，客户端用**新 request id 重发**。

### 2.3 并发为什么必须"每请求独立"

| 有状态实现 | 无状态实现 |
|---|---|
| 请求要粘到同一实例 | 任意实例可接 |
| 实例挂了 → 会话丢 | 实例挂了 → 重试即可 |
| 并发要加锁保护会话 | 并发天然隔离（无共享可变状态） |

本节实测：8 个请求交替打到 A/B，每个响应都对应自己的 `assetId`——**没有串扰，因为根本没有共享状态可串**。

### 2.4 边界：HTTP 化之后仍要处理

- **幂等**：客户端重发是常态（没有续传），写操作必须带幂等键。
- **鉴权**：stdio 靠"谁能启动进程"，HTTP 靠 OAuth（2.6）。**裸 HTTP 的 MCP 端点等于公开 API**。
- **超时与取消**：长连接的 `subscriptions/listen` 要设上限（本节推 3 帧就关），否则连接堆积。
- **SSE 中间设备**：反向代理可能缓冲流——必须关缓冲（`X-Accel-Buffering: no` 之类），否则"实时"变成"最后一次性送达"。

---

## 3. 环境与版本

**无新依赖**：HTTP 用 JDK 的 `com.sun.net.httpserver.HttpServer`，客户端复用 `java.net.http.HttpClient`（1.3 就在用）。

```powershell
$env:JAVA_HOME='C:\Users\meteor\.jdks\ms-21.0.8'
[Console]::OutputEncoding=[System.Text.Encoding]::UTF8
cd servicedesk-agent-java
mvn -q clean test
```

**本节验证过的版本组合**：JDK 21.0.8 / Jackson 3.1.8 / 88 个测试。

---

## 4. 代码实战

### 4.1 `McpHttpServer.java`

```java
// file: src/main/java/com/example/servicedesk/mcp/McpHttpServer.java
package com.example.servicedesk.mcp;

import com.example.servicedesk.tools.ToolRegistry;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

public final class McpHttpServer implements AutoCloseable {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();
    private static final int NOTIFICATION_COUNT = 3;

    private final HttpServer server;
    private final McpServer core;
    private final int port;
    private final ExecutorService executor;

    private McpHttpServer(HttpServer server, McpServer core, int port, ExecutorService executor) {
        this.server = server;
        this.core = core;
        this.port = port;
        this.executor = executor;
    }

    public static McpHttpServer start(int port) throws IOException {
        HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        // 虚拟线程池：并发请求各占一个虚拟线程，阻塞在 IO 上也不占平台线程（1.2）
        ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
        http.setExecutor(pool);

        McpServer core = new McpServer(ToolRegistry.demoRegistry(),
                McpStdioServer.knowledge(), McpStdioServer.prompts());
        McpHttpServer instance = new McpHttpServer(http, core, http.getAddress().getPort(), pool);

        http.createContext("/mcp", instance::handle);
        http.createContext("/healthz", exchange -> respond(exchange, 200, "ok"));
        http.start();
        return instance;
    }

    public String baseUrl() {
        return "http://127.0.0.1:" + port + "/mcp";
    }

    public int port() {
        return port;
    }

    @Override
    public void close() {
        server.stop(0);
        executor.shutdownNow();
    }

    private void handle(HttpExchange exchange) throws IOException {
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);

        if (!"POST".equals(exchange.getRequestMethod())) {
            respond(exchange, 405, "{\"error\":\"只支持 POST\"}");
            return;
        }

        JsonNode request;
        try {
            request = MAPPER.readTree(body);
        } catch (RuntimeException e) {
            respond(exchange, 200,
                    JsonRpc.error("", JsonRpc.PARSE_ERROR, "不是合法 JSON: " + e.getMessage()).toString());
            return;
        }

        if ("subscriptions/listen".equals(JsonRpc.method(request))) {
            streamNotifications(exchange, request);
            return;
        }

        ObjectNode response = core.handle(request);
        respond(exchange, 200, response.toString());
    }

    /** 订阅：一条响应流推送 N 条通知后关闭。 */
    private void streamNotifications(HttpExchange exchange, JsonNode request) throws IOException {
        var params = JsonRpc.params(request);
        String version = params.path("_meta").path(JsonRpc.META_VERSION_KEY).asString("");
        if (!McpServer.VERSION.equals(version)) {
            respond(exchange, 200, JsonRpc.error(JsonRpc.id(request),
                    JsonRpc.UNSUPPORTED_PROTOCOL_VERSION, "需要 " + McpServer.VERSION).toString());
            return;
        }

        exchange.getResponseHeaders().add("Content-Type", "text/event-stream; charset=utf-8");
        exchange.getResponseHeaders().add("Cache-Control", "no-cache");
        exchange.sendResponseHeaders(200, 0);

        try (OutputStream out = exchange.getResponseBody()) {
            for (int i = 1; i <= NOTIFICATION_COUNT; i++) {
                ObjectNode notification = JsonNodeFactory.instance.objectNode();
                notification.put("jsonrpc", "2.0");
                notification.put("method", "notifications/resources/updated");
                ObjectNode payload = notification.putObject("params");
                payload.put("uri", "knowledge://vpn.md");
                payload.put("seq", i);
                out.write(("event: message\ndata: " + notification + "\n\n")
                        .getBytes(StandardCharsets.UTF_8));
                out.flush();
                sleep(Duration.ofMillis(30));
            }
        }
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static void sleep(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** 演示/测试用：构造一条一元请求。 */
    public static ObjectNode unaryCall(String id, String method, java.util.function.Consumer<ObjectNode> customizer) {
        ObjectNode request = JsonRpc.request(id, method);
        ObjectNode params = (ObjectNode) request.get("params");
        params.putObject("_meta").put(JsonRpc.META_VERSION_KEY, McpServer.VERSION);
        if (customizer != null) {
            customizer.accept(params);
        }
        return request;
    }

    /** 演示用：把工具调用包成一条请求。 */
    public static ObjectNode toolCall(String id, String name, Map<String, Object> arguments) {
        return unaryCall(id, "tools/call", params -> {
            params.put("name", name);
            ObjectNode args = params.putObject("arguments");
            arguments.forEach((key, value) -> args.set(key, JsonNodeFactory.instance.pojoNode(value)));
        });
    }

    public List<String> toolNames() {
        return core.toolList();
    }
}
```

### 4.2 `McpHttpClient.java`（测试与演示共用）

```java
// file: src/main/java/com/example/servicedesk/mcp/McpHttpClient.java
package com.example.servicedesk.mcp;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

public final class McpHttpClient {

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .build();

    public record Reply(int status, String body, boolean hasSessionHeader) {
        public boolean ok() {
            return status == 200 && !body.contains("\"error\"");
        }
    }

    public Reply post(String baseUrl, String jsonBody) {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json; charset=utf-8")
                .header("Accept", "application/json, text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8))
                .build();
        try {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return new Reply(response.statusCode(), response.body(),
                    response.headers().firstValue("Mcp-Session-Id").isPresent());
        } catch (IOException e) {
            throw new IllegalStateException("HTTP 调用失败: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("HTTP 调用被中断", e);
        }
    }
}
```

### 4.3 测试

`mcp/McpHttpServerTest` 共 6 个用例：

| 用例 | 断言 |
|---|---|
| `unaryCallWorks` | 200 + 含 ThinkPad + `resultType: complete` |
| `noSessionHeader` | 响应无 `Mcp-Session-Id` |
| `concurrentRequestsDoNotInterfere` | 8 并发交替两实例，每个响应与自己的 assetId 对应 |
| `listenStreamsFrames` | SSE 正文切成 3 帧、含 `notifications/resources/updated` |
| `missingVersionReturnProtocolError` | HTTP 200 但 body 是 `-32001`（不是 500） |
| `peerShutdownDoesNotAffectOther` | 关 A 后 B 仍正常 |

---

## 5. 逐块拆解

**① 为什么用虚拟线程池，而不是固定线程池**

HTTP 端点会阻塞在 IO（读请求体、写响应、等下游）。1.2 实测过：8 平台线程跑 100 个阻塞任务要 1429ms，虚拟线程 120ms。**MCP Server 是典型的 IO 密集**，用固定池会把并发上限绑死在池大小上。

**② 为什么 `subscriptions/listen` 用"POST + 响应流"**

因为它把**订阅注册**与**接收推送**合并成一次请求：POST 体里写"我要听什么"，响应流就是推送通道。旧版需要"GET 端点 + subscribe 方法"两件套，两端状态要对齐，断了不好恢复。

**③ 为什么流里没有 event id**

新版删掉了 `Last-Event-ID` 续传。**没有 id 意味着客户端无法从断点续接**，只能整体重发（新 request id）。这是有意的取舍：续传要服务端保存每一条事件，重连才能回放——那又是状态。

**④ 为什么并发测试要"交替打两个实例"**

因为只打一个实例，测不出"有没有实例粘性"。交替打才能真正验证：**请求不认实例**。本节的断言是"每个响应都含自己请求的 assetId"，比"都返回 200"强得多——后者在串扰下也会绿。

**⑤ 为什么版本错误返回 HTTP 200 而不是 400**

因为它在**协议层**是合法请求（JSON-RPC 格式正确），只是版本不被支持。JSON-RPC 的错误装在响应体里，HTTP 状态码只表达传输层结果。**混用两者，客户端就会把"版本不对"当"服务挂了"重试。**

**⑥ 为什么 `close()` 要 `shutdownNow()` 线程池**

`HttpServer.stop(0)` 只是停止监听并关闭现有连接，**不会回收你设置的 executor**。不关线程池，进程会挂着不退（1.2 §5 的老问题）。

---

## 6. 「故意改坏它」对照实验

### 实验 A：把并发从 8 提到 64

把 `McpHttpDemo` 的循环改成 64。你会看到：全部成功，耗时几乎不变（虚拟线程 + 每请求独立）。**再换成 `Executors.newFixedThreadPool(4)`** 跑一次——吞吐立刻掉到 1/16，因为 4 个平台线程被阻塞占满。

### 实验 B：订阅流不 flush

把 `out.flush()` 删掉。客户端会**等流结束才一次性拿到全部帧**（或者被中间缓冲攒着）。这就是"实时推送变成了批处理"——SSE 必须逐帧 flush，反向代理还要关缓冲。

### 实验 C：给响应加一个 `Mcp-Session-Id` 头

```java
exchange.getResponseHeaders().add("Mcp-Session-Id", UUID.randomUUID().toString());
```

功能完全不受影响，但**客户端会以为存在会话**，于是可能开始做"粘性路由""会话续期"这类适配——**协议里的字段一旦出现，就会有人依赖它**。删掉它，是给未来的自己省事。

---

## 7. 验证与预期输出

```powershell
mvn -q clean compile
mvn -q dependency:build-classpath "-Dmdep.outputFile=target/cp.txt"
java -cp "target/classes;$(Get-Content target/cp.txt -Raw)" com.example.servicedesk.devtools.McpHttpDemo
```

实测输出（原文，完整）：

```
实例 A: http://127.0.0.1:60967/mcp（工具 [query_asset, query_permission, reset_vpn_password]）
实例 B: http://127.0.0.1:60968/mcp（工具 [query_asset, query_permission, reset_vpn_password]）

=== ① 一元调用（无 Session）===
A/B 同一请求 -> status=200, 有 Mcp-Session-Id=false
响应: {"jsonrpc":"2.0","id":"1","result":{"content":[{"type":"text","text":"资产 NB-2041：ThinkPad X1 Carbon，归属 zhang.san，状态 在用，保修至 2027-03。"}],"isEr…

=== ② 8 个并发请求，交替打到 A/B 两个实例 ===
  NB-2041 -> status=200, 结果符合预期=true
  NB-9999 -> status=200, 结果符合预期=true
  NB-2041 -> status=200, 结果符合预期=true
  NB-9999 -> status=200, 结果符合预期=true
  NB-2041 -> status=200, 结果符合预期=true
  NB-9999 -> status=200, 结果符合预期=true
  NB-2041 -> status=200, 结果符合预期=true
  NB-9999 -> status=200, 结果符合预期=true

=== ③ 订阅流（subscriptions/listen）===
帧数: 3，Content-Type 由服务端设为 text/event-stream
  event: message data: {"jsonrpc":"2.0","method":"notifications/resources/updated","params":{"uri":"knowledge://…
  event: message data: {"jsonrpc":"2.0","method":"notifications/resources/updated","params":{"uri":"knowledge://…
  event: message data: {"jsonrpc":"2.0","method":"notifications/resources/updated","params":{"uri":"knowledge://…

=== ④ 冷启动：关掉 A，B 独立继续服务 ===
B 仍然可用: true
响应: {"jsonrpc":"2.0","id":"2","result":{"content":[{"type":"text","text":"zhang.san 拥有 vpn-reset（授予 2026-11-02，来源 服务台组）。"}],"isError":false,"res…
```

**四个读数**

| 读数 | 含义 |
|---|---|
| `有 Mcp-Session-Id=false` | 协议级会话确实删了，不是藏起来了 |
| 8/8 `结果符合预期=true` | 并发无串扰——因为无共享状态 |
| 订阅 3 帧、`text/event-stream` | 一条 POST 换一条流，注册与推送合并 |
| 关 A 后 B 仍可用 | 实例之间不共享会话，谁都可以退出 |

跑测试：

```
[INFO] Tests run: 6 ... McpHttpServerTest
[INFO] Tests run: 88, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

---

## 8. 生产环境踩坑实录

### 坑 1：反向代理缓冲 SSE，实时推送变成"最后一次性到达"

**现象**：本地测得好好的订阅，上了 Nginx/网关后，前端在最后才收到全部通知。

**定位**：看响应头有没有 `X-Accel-Buffering`，以及是否开了 gzip/buffer。

**根因**：中间设备默认**攒够一批再转发**。SSE 靠"边产生边 flush"，被缓冲就失去实时性。

**修法**：① 服务端逐帧 `flush()`（本节这么做）；② 网关侧关缓冲（Nginx `proxy_buffering off` / `X-Accel-Buffering: no`）；③ 前端用 `EventSource` 并处理重连。

### 坑 2：`executor` 没回收，进程停不下来

**现象**：关掉 Server 后 JVM 不退，CI 卡在最后一步。

**根因**：`HttpServer.stop()` 不会关闭你 `setExecutor` 传入的线程池；虚拟线程池里的线程虽是守护性质，但 `ExecutorService` 本身要显式关。

**修法**：`close()` 里 `server.stop(0)` + `executor.shutdownNow()`（本节代码即如此）。

### 坑 3：把"版本错误"当 HTTP 500 返回，客户端疯狂重试

**现象**：客户端升级后版本不匹配，网关日志显示大量 5xx，重试把后端打满。

**根因**：服务端把协议错误映射成了 5xx。客户端的重试策略对 4xx/5xx 的处理不同（1.5 的分层），5xx 会重试。

**修法**：**JSON-RPC 错误一律 HTTP 200 + 错误体**；HTTP 状态码只表达传输层（401/403/429/5xx）。本节实测：缺版本时 HTTP 200、body 里 `-32001`。

---

## 9. 自检与作业

**Q1：为什么 HTTP 版的 Server 不需要"粘性会话"？**

<details><summary>答案</summary>

因为请求自包含：每次带 `_meta` 版本、每次带完整参数，服务端不记任何与连接相关的状态。粘性会话是为了"让同一客户端总落同一实例"，而这里的答案是——**不需要它是同一实例**。

</details>

**Q2：`subscriptions/listen` 的流断了，客户端该怎么恢复？**

<details><summary>答案</summary>

用**新的 request id 重发一次 listen**。旧版有 `Last-Event-ID` 可以续，新版没有——所以客户端要接受"期间的事件可能丢"，并在重连后**主动拉一次完整状态**（例如 `resources/read`）来补齐。

</details>

**Q3：并发测试为什么不断言"总耗时"？**

<details><summary>答案</summary>

因为耗时受机器负载影响，断言绝对时间会让 CI 随机红（1.2 §7 踩过）。这里断的是**正确性**（每个响应匹配自己的参数）与**成功率**（8/8），这两者在任何机器上都稳定。

</details>

**动手任务（做到这步算通过）**

给 `/mcp` 加一个**极简限流**：每个来源 IP 每秒最多 5 个请求，超出返回 `429` + `Retry-After: 1`。

通过标准：

- 并发 10 个请求时，至少 5 个成功、其余 429；
- 客户端收到 429 后按 `Retry-After` 退避重试能成功（复用 1.5 的退避思想）；
- 用 `mvn test` 加一条断言：429 响应带 `Retry-After` 头。

**拓展挑战**

把 `McpHttpServer` 改成**同时支持 stdio 与 HTTP**（同一个 `McpServer` core，两种传输入口）。然后回答：**两种传输下的错误表达该不该一致？**（提示：stdio 里没有 HTTP 状态码，只有 JSON-RPC error；那么"限流"在 stdio 下怎么表达？）

---

## 10. 本节小结与延伸

**三行回顾**

1. **HTTP 化 = 去掉会话 + 每请求自包含**：一元请求回 JSON，订阅回 SSE 流；响应里没有 `Mcp-Session-Id`。
2. **并发靠"无共享状态"**：8 个请求交替打两个实例，全部对得上自己的参数；虚拟线程池让阻塞不占平台线程。
3. **`subscriptions/listen` 合并了注册与接收**：一条 POST 换一条流；没有事件 id、没有续传，断了就重发。

**延伸阅读**

- Streamable HTTP 传输规范：<https://modelcontextprotocol.io/specification/2026-07-28/basic/transports#streamable-http>
- `subscriptions/listen` 与变更通知：<https://modelcontextprotocol.io/specification/2026-07-28/server/utilities/subscriptions>
- SSE 的浏览器端行为（重连与 `Last-Event-ID`，对比新版为何删掉它）：<https://html.spec.whatwg.org/multipage/server-sent-events.html>

**下一节预告**：2.6 补两块最容易被忽略、上线必被问的东西——**缺信息怎么办（MRTR：返回 `input_required`，客户端补完重试）** 与 **缺权限怎么办（OAuth 2.0）**。这一节会把"工具说缺审批人 → 补上后重试成功"的完整往返跑出来。

---

## 修订记录

- 2026-12-06 初稿（实测：8 并发 8/8 无串扰；SSE 3 帧；关 A 后 B 可用；无 Mcp-Session-Id；88 个测试）
- 2026-12-06 同步：2.6 新增高危工具 `reset_vpn_password` 后，工具列表变为 3 个；本节的演示输出已按现状更新（并发与订阅结论不变）
