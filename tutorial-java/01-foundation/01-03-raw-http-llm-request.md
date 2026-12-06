---
section: "1.3"
title: "不借 SDK，用 HttpClient 亲手发一次 LLM 请求"
stage: 1
status: done
depth: L2
difficulty: 3
minutes: 90
milestone: M1
depends_on: ["1.2"]
produces:
  - "src/main/java/com/example/servicedesk/llm/RawLlmClient.java"
  - "src/main/java/com/example/servicedesk/devtools/MockLlmServer.java"
  - "src/main/java/com/example/servicedesk/devtools/RawLlmDemo.java"
verifies: "能贴出流式输出，并算出单次调用真实费用"
part: null
updated: "2026-12-06"
---

# 1.3 不借 SDK，用 HttpClient 亲手发一次 LLM 请求

## 0. 本节导航

**位置**：1.2 给了你并发能力，本节把它用在**唯一真正需要它的地方**——一次大模型调用。这一节不引入任何 SDK、不引入任何 JSON 库，只用 JDK 自带的 `java.net.http` 和 `com.sun.net.httpserver`，从零把"发请求 → 收流 → 算钱"跑通。下一节 1.3b 会用真正的分词器校准费用，1.4 才引入 Jackson。

**本节你将获得**

1. 说清"调用大模型"的本质：**一次带鉴权头的 POST + 一段 JSON + 一串 `data: ` 行**，没有别的。
2. 手写 JSON 的两个必备动作：**转义**与**只统计消息内容的 token**（这两件事决定你的账单能不能对上）。
3. 写一个同 JVM 内的 mock 服务端，做到**零 API key、零外网**跑通全链路。
4. 量出流式真正的收益：**首字延迟 8ms，而总耗时反而更长**（298ms vs 141ms）——这才是流式存在的理由。

**前置检查**

| 检查 | 命令 | 通过标准 |
|---|---|---|
| 1.2 已完成 | `mvn test` | 9 个用例全绿（含本节 4 个） |
| JDK 21 | `mvn -v` | `Java version: 21.x` |
| 端口可用 | —— | 本节用 `port=0`，由系统分配，不会撞端口 |

**难度** ★★★☆☆　**时长** 90 分钟　**费用** 0 元（服务端是本地替身；单价为虚构，仅供算例）

---

## 1. 为什么需要它（痛点先行）

先看三个真实会发生的场景，它们都源于"只会调 SDK"。

**场景一：流式没生效，你查了两天。**
你调 `stream=true`，但用户还是转圈 3 秒才一次性看到全文。日志里没报错，SDK 也返回了内容。你不知道问题在**请求根本没带 stream 字段**、还是**响应被 SDK 缓冲成完整字符串**、还是**前端拿的是完整结果**。因为你从没见过线上那条 `data: {}` 是怎么流过来的。

**场景二：账单和你的记录对不上。**
你以为 prompt 是 9 个 token，账单按 33 算。差在哪？你把整个请求体（含 model、role、JSON 结构）都算成 prompt，而服务端只算消息内容。

**场景三：401 被重试了三次。**
错 key 是"不可重试"的错误，但你的重试逻辑不看状态码，一律重试。三次请求、三次 401、三次告警，还把下游的异常率指标搞红了。**1.5 会专门做异常分层，但前提是你得先拿到状态码。**

这三件事的共同点：**它们都发生在 SDK 替你藏起来的那一层**。本节就是把那一层扒开给你看。

---

## 2. 核心概念与架构设计

### 2.1 类比：寄快递

一次 LLM 调用就是寄一个快递：

| 快递 | LLM 调用 |
|---|---|
| 收件地址 | `POST /v1/chat/completions` |
| 面单（谁寄的、什么件） | 请求头：`Authorization`、`Content-Type` |
| 包裹内容 | 请求体 JSON：`model` + `messages` |
| 回执单 | 响应 JSON：`choices[].message.content` + `usage` |
| 加急件逐段到达 | `stream:true` → SSE，一段一段送回来 |

> **这个类比在哪儿失效**：快递的"逐段到达"是物理过程；SSE 的"逐段"是**应用层协议**——每一段都可能被 TCP 拆开或合并，你必须按 `\n\n` 边界重组，不能假设"一次读到的就是一个完整事件"。

### 2.2 两种响应形态

```
非流式（stream=false）
  client ──POST──▶ server
  client ◀──一个完整 JSON（含 content 与 usage）── server   ← 用户全程看不到东西

流式（stream=true）
  client ──POST──▶ server
  client ◀── data: {"delta":{"content":"重置"}}\n\n
  client ◀── data: {"delta":{"content":" VPN "}}\n\n
  client ◀── ...
  client ◀── data: {"usage":{...}}\n\n
  client ◀── data: [DONE]\n\n                            ← 用户逐字看到
```

**协议细节（SSE 的三个硬规矩）**

1. 每条消息以 `data: ` 开头（**冒号后有一个空格**），以空行结束。
2. 结束标记是字面量 `[DONE]`，不是 EOF。
3. `usage` 通常只在**最后一帧**出现——所以流式也能算钱，只是要等最后。

### 2.3 部件与职责

| 部件 | 职责 | 不负责 |
|---|---|---|
| `MockLlmServer` | 认 `stream` 字段、按 OpenAI 形状回包、逐片吐 SSE、校验鉴权头 | 不管业务语义，它就是一面镜子 |
| `RawLlmClient` | 拼 JSON、发 POST、解 SSE、算 token 与费用 | 不做重试、不做降级（1.5 的事） |
| `RawLlmDemo` | 把三种情形（非流式/流式/失败）跑给读者看 | 不参与测试 |

### 2.4 边界：什么时候这个方法不够用

- **需要 tool calling / 多模态 / 结构化输出**时，手写 JSON 会迅速变成维护负担——1.4 引入 Jackson 就是为了这个。
- **需要供应商差异适配**（OpenAI 兼容层之外的字段、错误码）时，手写解析会漏字段；SDK 的价值主要在这里。
- **需要重试与熔断**时，本节只有"失败就抛"，1.5 补齐。

所以本节的目标不是"以后都手写"，而是**先知道底层长什么样，再决定让谁替你挡住它**。

---

## 3. 环境与版本

**没有新依赖。** 用到的都在 JDK 里：

| 能力 | 来源 | 备注 |
|---|---|---|
| HTTP 客户端 | `java.net.http.HttpClient` | JDK 11+ 自带，支持 HTTP/2 与流式 BodyHandler |
| 测试用服务端 | `com.sun.net.httpserver.HttpServer` | 来自 `jdk.httpserver` 模块，JDK 自带 |
| 计时 | `System.nanoTime()` | 单调时钟，见 1.2 §5 |

```powershell
$env:JAVA_HOME='C:\Users\meteor\.jdks\ms-21.0.8'
Remove-Item Env:JAVA_TOOL_OPTIONS -ErrorAction SilentlyContinue   # 用 java -cp 跑时别设它（见 1.1 §8 坑 2）
[Console]::OutputEncoding=[System.Text.Encoding]::UTF8
cd servicedesk-agent-java
```

**本节验证过的版本组合**：JDK 21.0.8 / Maven 3.8.1 / Spring Boot 4.2.0（只用到 starter 的日志与测试）；HTTP 与 SSE 全部由 JDK 实现，与 Spring AI 版本无关。

---

## 4. 代码实战

三个文件：一个假服务端、一个裸客户端、一个演示入口；外加一个测试文件（4 个用例）。

### 4.1 `MockLlmServer.java`

```java
// file: src/main/java/com/example/servicedesk/devtools/MockLlmServer.java
package com.example.servicedesk.devtools;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

public final class MockLlmServer implements AutoCloseable {

    /** 固定回答，保证每次运行结果一致（不然写不出可信的预期输出）。 */
    public static final String CANNED_ANSWER =
            "重置 VPN 密码分三步：第一，打开自助服务门户并登录；"
                    + "第二，在「账号安全」里选择重置 VPN 凭据；"
                    + "第三，用手机验证码确认后重新连接。"
                    + "如果第二步提示无权限，请让主管在 IAM 里给你开通 vpn-reset 角色。";

    private static final java.util.regex.Pattern CONTENT =
            java.util.regex.Pattern.compile("\"content\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");

    private final HttpServer server;
    private final int port;

    private MockLlmServer(HttpServer server, int port) {
        this.server = server;
        this.port = port;
    }

    /** @param port 0 表示让操作系统分配一个空闲端口 */
    public static MockLlmServer start(int port) throws IOException {
        HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        int actualPort = http.getAddress().getPort();

        http.createContext("/v1/chat/completions", MockLlmServer::handleChat);
        http.createContext("/healthz", exchange -> respond(exchange, 200, "ok"));

        http.start();
        return new MockLlmServer(http, actualPort);
    }

    public String baseUrl() {
        return "http://127.0.0.1:" + port;
    }

    public int port() {
        return port;
    }

    @Override
    public void close() {
        server.stop(0);
    }

    private static void handleChat(HttpExchange exchange) throws IOException {
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);

        // 真实的鉴权就是这样一个头。用错 key 的场景在 1.5 会变成一个专门的失败分支。
        String auth = exchange.getRequestHeaders().getFirst("Authorization");
        if (!"Bearer mock-key-not-needed".equals(auth)) {
            respond(exchange, 401,
                    "{\"error\":{\"type\":\"invalid_request_error\",\"code\":\"invalid_api_key\","
                            + "\"message\":\"Incorrect API key provided\"}}");
            return;
        }

        boolean stream = body.contains("\"stream\":true");
        int promptTokens = promptTokensOf(body);

        if (stream) {
            sendSse(exchange, promptTokens);
        } else {
            sendJson(exchange, promptTokens);
        }
    }

    /**
     * 只统计"用户消息内容"的 token，不统计整个请求体。
     * 真实 API 的 usage 就是这么算的——把 wrapper、model、role 都算进去会让你对不上账。
     */
    static int promptTokensOf(String requestBody) {
        java.util.regex.Matcher matcher = CONTENT.matcher(requestBody);
        if (!matcher.find()) {
            return 1;
        }
        return roughTokens(unescape(matcher.group(1)));
    }

    private static void sendJson(HttpExchange exchange, int promptTokens) throws IOException {
        String answer = CANNED_ANSWER;
        int completionTokens = roughTokens(answer);
        String json = "{\"id\":\"mock-1\",\"object\":\"chat.completion\",\"model\":\"mock-chat\","
                + "\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\",\"content\":\""
                + escape(answer) + "\"},\"finish_reason\":\"stop\"}],"
                + "\"usage\":{\"prompt_tokens\":" + promptTokens
                + ",\"completion_tokens\":" + completionTokens
                + ",\"total_tokens\":" + (promptTokens + completionTokens) + "}}";
        respond(exchange, 200, json);
    }

    private static void sendSse(HttpExchange exchange, int promptTokens) throws IOException {
        exchange.getResponseHeaders().add("Content-Type", "text/event-stream; charset=utf-8");
        exchange.getResponseHeaders().add("Cache-Control", "no-cache");
        exchange.sendResponseHeaders(200, 0);   // 0 = chunked，长度未知

        int chunkSize = 6;
        String answer = CANNED_ANSWER;
        try (OutputStream out = exchange.getResponseBody()) {
            for (int i = 0; i < answer.length(); i += chunkSize) {
                String piece = answer.substring(i, Math.min(answer.length(), i + chunkSize));
                String frame = "data: {\"id\":\"mock-1\",\"object\":\"chat.completion.chunk\","
                        + "\"choices\":[{\"index\":0,\"delta\":{\"content\":\"" + escape(piece) + "\"}}]}\n\n";
                out.write(frame.getBytes(StandardCharsets.UTF_8));
                out.flush();
                sleepQuietly(Duration.ofMillis(15));   // 模拟逐 token 到达
            }
            String usageFrame = "data: {\"id\":\"mock-1\",\"choices\":[],"
                    + "\"usage\":{\"prompt_tokens\":" + promptTokens
                    + ",\"completion_tokens\":" + roughTokens(answer) + "}}\n\n";
            out.write(usageFrame.getBytes(StandardCharsets.UTF_8));
            out.write("data: [DONE]\n\n".getBytes(StandardCharsets.UTF_8));
            out.flush();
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

    /**
     * 极粗的 token 估算：ASCII 算 4 字符 1 token，非 ASCII（中文等）算 1 字符 1 token。
     * 1.3b 会换成真正的分词器，并实测它的误差。
     */
    static int roughTokens(String text) {
        double tokens = 0;
        for (int i = 0; i < text.length(); i++) {
            tokens += text.charAt(i) < 128 ? 0.25 : 1.0;
        }
        return Math.max(1, (int) Math.ceil(tokens));
    }

    /** 手写 JSON 的第一课：字符串必须转义，否则引号一出现整个包就废了。 */
    static String escape(String raw) {
        StringBuilder sb = new StringBuilder(raw.length() + 16);
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.toString();
    }

    private static void sleepQuietly(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    static String unescape(String escaped) {
        StringBuilder sb = new StringBuilder(escaped.length());
        for (int i = 0; i < escaped.length(); i++) {
            char c = escaped.charAt(i);
            if (c != '\\' || i + 1 >= escaped.length()) {
                sb.append(c);
                continue;
            }
            char next = escaped.charAt(++i);
            switch (next) {
                case '"' -> sb.append('"');
                case '\\' -> sb.append('\\');
                case 'n' -> sb.append('\n');
                case 'r' -> sb.append('\r');
                case 't' -> sb.append('\t');
                case 'u' -> {
                    if (i + 4 < escaped.length()) {
                        sb.append((char) Integer.parseInt(escaped.substring(i + 1, i + 5), 16));
                        i += 4;
                    }
                }
                default -> sb.append(next);
            }
        }
        return sb.toString();
    }
}
```

### 4.2 `RawLlmClient.java`

> ⚠️ 下面是**本节定稿版本**，可以直接编译运行。下一节 1.3b 会在同一文件上新增 `Sampling`（采样参数）与 `finishReason`（截断识别），仓库里的当前文件已包含那些增量——差量见 [1.3b §4](01-03b-sampling-tokens.md)。

```java
// file: src/main/java/com/example/servicedesk/llm/RawLlmClient.java
package com.example.servicedesk.llm;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

public final class RawLlmClient {

    /** 一次调用的结果：内容 + 用量 + 耗时 + 花的钱。 */
    public record ChatResult(
            String content,
            int promptTokens,
            int completionTokens,
            long elapsedMillis,
            double costCny,
            boolean streamed) {
    }

    /** 调用失败的统一出口。1.5 会把它拆成"可重试 / 需人工 / 直接失败"三类。 */
    public static final class LlmCallException extends RuntimeException {
        private final int statusCode;

        public LlmCallException(String message, int statusCode, Throwable cause) {
            super(message, cause);
            this.statusCode = statusCode;
        }

        public int statusCode() {
            return statusCode;
        }
    }

    private static final Pattern CONTENT = Pattern.compile("\"content\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");
    private static final Pattern PROMPT_TOKENS = Pattern.compile("\"prompt_tokens\"\\s*:\\s*(\\d+)");
    private static final Pattern COMPLETION_TOKENS = Pattern.compile("\"completion_tokens\"\\s*:\\s*(\\d+)");

    private final HttpClient http;
    private final String baseUrl;
    private final String model;
    private final String apiKey;
    private final Duration timeout;
    private final double inputPricePerMillion;
    private final double outputPricePerMillion;

    public RawLlmClient(String baseUrl, String model, String apiKey, Duration timeout,
                        double inputPricePerMillion, double outputPricePerMillion) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.model = model;
        this.apiKey = apiKey;
        this.timeout = timeout;
        this.inputPricePerMillion = inputPricePerMillion;
        this.outputPricePerMillion = outputPricePerMillion;
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3))
                .build();
    }

    /** 非流式：一次拿到完整回答。 */
    public ChatResult complete(String prompt) {
        long start = System.nanoTime();
        HttpRequest request = newRequest(prompt, false);
        try {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            ensureOk(response.statusCode(), response.body());
            String body = response.body();
            String content = findContent(body);
            int promptTokens = findInt(PROMPT_TOKENS, body, estimateTokens(prompt));
            int completionTokens = findInt(COMPLETION_TOKENS, body, estimateTokens(content));
            long elapsed = elapsedMillis(start);
            return new ChatResult(content, promptTokens, completionTokens, elapsed,
                    cost(promptTokens, completionTokens), false);
        } catch (IOException e) {
            throw new LlmCallException("请求未完成（网络/超时）: " + e.getMessage(), -1, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LlmCallException("请求被中断", -1, e);
        }
    }

    /**
     * 流式：每收到一片就回调一次，调用方能立刻把字打到屏幕上。
     *
     * @param onToken 每片的回调；传 {@code null} 表示只关心最终汇总
     */
    public ChatResult stream(String prompt, Consumer<String> onToken) {
        long start = System.nanoTime();
        HttpRequest request = newRequest(prompt, true);
        StringBuilder content = new StringBuilder();
        int[] tokens = {estimateTokens(prompt), 0};
        int status = -1;

        try (Stream<String> lines = sendStreaming(request)) {
            for (String line : (Iterable<String>) lines::iterator) {
                if (!line.startsWith("data: ")) {
                    continue;                       // 跳过空行、注释、event: 行
                }
                String payload = line.substring("data: ".length());
                if ("[DONE]".equals(payload)) {
                    break;
                }
                String piece = findContentOrEmpty(payload);
                if (!piece.isEmpty()) {
                    content.append(piece);
                    if (onToken != null) {
                        onToken.accept(piece);
                    }
                }
                tokens[1] = findInt(COMPLETION_TOKENS, payload, tokens[1]);
                tokens[0] = findInt(PROMPT_TOKENS, payload, tokens[0]);   // 最后一帧带 usage
            }
        } catch (UncheckedIOException e) {
            throw new LlmCallException("流式读取中断: " + e.getMessage(), status, e.getCause());
        }

        long elapsed = elapsedMillis(start);
        return new ChatResult(content.toString(), tokens[0], tokens[1], elapsed,
                cost(tokens[0], tokens[1]), true);
    }

    /** 把 URL、头、体拼成一个请求。注意 stream 只是请求体里的一个布尔字段。 */
    private HttpRequest newRequest(String prompt, boolean stream) {
        String body = "{\"model\":\"" + escape(model) + "\","
                + "\"stream\":" + stream + ","
                + "\"temperature\":0.2,"
                + "\"messages\":[{\"role\":\"user\",\"content\":\"" + escape(prompt) + "\"}]}";
        return HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/v1/chat/completions"))
                .timeout(timeout)
                .header("Content-Type", "application/json; charset=utf-8")
                .header("Authorization", "Bearer " + apiKey)
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
    }

    private Stream<String> sendStreaming(HttpRequest request) {
        try {
            HttpResponse<Stream<String>> response =
                    http.send(request, HttpResponse.BodyHandlers.ofLines());
            if (response.statusCode() != 200) {
                String text;
                try (Stream<String> body = response.body()) {
                    text = String.join("\n", (Iterable<String>) body::iterator);
                }
                throw new LlmCallException("HTTP " + response.statusCode() + ": " + abbreviate(text), response.statusCode(), null);
            }
            // ofLines() 是惰性的：这些行随数据到达逐个产出，不是等全部收完
            return response.body();
        } catch (IOException e) {
            throw new LlmCallException("建立流式连接失败: " + e.getMessage(), -1, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LlmCallException("流式请求被中断", -1, e);
        }
    }

    private static void ensureOk(int status, String body) {
        if (status != 200) {
            throw new LlmCallException("HTTP " + status + ": " + abbreviate(body), status, null);
        }
    }

    private static long elapsedMillis(long startNanos) {
        return Duration.ofNanos(System.nanoTime() - startNanos).toMillis();
    }

    /**
     * 虚构单价：为了让算例可复现，这里固定 ¥2 / ¥8 每百万 token。
     * 它不是任何厂商的真实报价，换供应商时改这两个字段即可。
     */
    private double cost(int promptTokens, int completionTokens) {
        return (promptTokens * inputPricePerMillion + completionTokens * outputPricePerMillion) / 1_000_000.0;
    }

    /** 同 1.3b 会替换掉的粗估：ASCII 4 字符 1 token，非 ASCII 1 字符 1 token。 */
    static int estimateTokens(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        double tokens = 0;
        for (int i = 0; i < text.length(); i++) {
            tokens += text.charAt(i) < 128 ? 0.25 : 1.0;
        }
        return Math.max(1, (int) Math.ceil(tokens));
    }

    private static String findContent(String body) {
        Matcher matcher = CONTENT.matcher(body);
        if (!matcher.find()) {
            throw new LlmCallException("响应里没有 content 字段，原文: " + abbreviate(body), 200, null);
        }
        return unescape(matcher.group(1));
    }

    private static String findContentOrEmpty(String payload) {
        Matcher matcher = CONTENT.matcher(payload);
        return matcher.find() ? unescape(matcher.group(1)) : "";
    }

    private static int findInt(Pattern pattern, String text, int fallback) {
        Matcher matcher = pattern.matcher(text);
        return matcher.find() ? Integer.parseInt(matcher.group(1)) : fallback;
    }

    private static String abbreviate(String text) {
        String flat = text.replaceAll("\\s+", " ").trim();
        return flat.length() <= 200 ? flat : flat.substring(0, 200) + "…";
    }

    static String escape(String raw) {
        StringBuilder sb = new StringBuilder(raw.length() + 16);
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.toString();
    }

    static String unescape(String escaped) {
        StringBuilder sb = new StringBuilder(escaped.length());
        for (int i = 0; i < escaped.length(); i++) {
            char c = escaped.charAt(i);
            if (c != '\\' || i + 1 >= escaped.length()) {
                sb.append(c);
                continue;
            }
            char next = escaped.charAt(++i);
            switch (next) {
                case '"' -> sb.append('"');
                case '\\' -> sb.append('\\');
                case '/' -> sb.append('/');
                case 'n' -> sb.append('\n');
                case 'r' -> sb.append('\r');
                case 't' -> sb.append('\t');
                case 'b' -> sb.append('\b');
                case 'f' -> sb.append('\f');
                case 'u' -> {
                    if (i + 4 < escaped.length()) {
                        sb.append((char) Integer.parseInt(escaped.substring(i + 1, i + 5), 16));
                        i += 4;
                    }
                }
                default -> sb.append(next);
            }
        }
        return sb.toString();
    }
}
```

### 4.3 `RawLlmDemo.java`（演示入口）

```java
// file: src/main/java/com/example/servicedesk/devtools/RawLlmDemo.java
package com.example.servicedesk.devtools;

import com.example.servicedesk.llm.RawLlmClient;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;

public final class RawLlmDemo {

    private static final double INPUT_PRICE = 2.0;    // ¥ / 百万 token（虚构）
    private static final double OUTPUT_PRICE = 8.0;   // ¥ / 百万 token（虚构）

    private RawLlmDemo() {
    }

    public static void main(String[] args) throws Exception {
        String question = "VPN 密码忘了怎么办？";

        try (MockLlmServer server = MockLlmServer.start(0)) {
            System.out.println("mock 服务端: " + server.baseUrl());
            RawLlmClient client = new RawLlmClient(server.baseUrl(), "mock-chat",
                    "mock-key-not-needed", Duration.ofSeconds(5), INPUT_PRICE, OUTPUT_PRICE);

            System.out.println();
            System.out.println("=== ① 非流式（一次性等完整回答） ===");
            RawLlmClient.ChatResult plain = client.complete(question);
            System.out.println("内容 : " + plain.content());
            System.out.printf("用量 : prompt=%d, completion=%d, 合计=%d tokens%n",
                    plain.promptTokens(), plain.completionTokens(),
                    plain.promptTokens() + plain.completionTokens());
            System.out.printf("耗时 : %d ms（这段时间里什么都看不到）%n", plain.elapsedMillis());
            System.out.printf("费用 : ¥%.6f%n", plain.costCny());

            System.out.println();
            System.out.println("=== ② 流式（边生成边显示） ===");
            AtomicLong firstTokenAt = new AtomicLong(0);
            long start = System.nanoTime();
            RawLlmClient.ChatResult streamed = client.stream(question, piece -> {
                firstTokenAt.compareAndSet(0, System.nanoTime());
                System.out.print(piece);
            });
            System.out.println();
            long ttft = Duration.ofNanos(firstTokenAt.get() - start).toMillis();
            System.out.printf("首字延迟: %d ms（用户第一次看到东西的时间）%n", ttft);
            System.out.printf("总耗时  : %d ms%n", streamed.elapsedMillis());
            System.out.printf("用量    : prompt=%d, completion=%d, 合计=%d tokens%n",
                    streamed.promptTokens(), streamed.completionTokens(),
                    streamed.promptTokens() + streamed.completionTokens());
            System.out.printf("费用    : ¥%.6f%n", streamed.costCny());
            System.out.printf("一致性  : 流式拼接结果与非流式相同 = %s%n",
                    streamed.content().equals(plain.content()));

            System.out.println();
            System.out.println("=== ③ 失败路径（错 key，服务端回 401） ===");
            RawLlmClient wrongKey = new RawLlmClient(server.baseUrl(), "mock-chat",
                    "sk-wrong-key", Duration.ofSeconds(5), INPUT_PRICE, OUTPUT_PRICE);
            try {
                wrongKey.complete(question);
                System.out.println("不应该走到这里");
            } catch (RawLlmClient.LlmCallException e) {
                System.out.println("捕获到: " + e.getClass().getSimpleName());
                System.out.println("状态码: " + e.statusCode());
                System.out.println("消息  : " + e.getMessage());
            }
        }
    }
}
```

### 4.4 测试文件

完整文件见 `src/test/java/com/example/servicedesk/llm/RawLlmClientTest.java`，4 个用例：

| 用例 | 断言 |
|---|---|
| `completeReturnsContentAndUsage` | 内容等于 `CANNED_ANSWER`；token > 0；费用 > 0 且 < ¥0.01 |
| `streamMatchesNonStream` | 分片数 > 5；拼接结果 == 非流式内容 |
| `wrongKeyFailsFast` | 抛 `LlmCallException`，`statusCode()==401`，耗时 < 2s |
| `escapingRoundTrips` | 含引号/换行/emoji 的字符串 `unescape(escape(x)) == x` |

---

## 5. 逐块拆解

**① 为什么第一步是学转义，不是学发请求**

`"content":"他说"你好""` 是一个语法上就失效的 JSON。手写 JSON 的人 90% 的第一次失败都在这——不是网络，不是鉴权，是**引号没转义**。所以 `escape()` 必须覆盖 `"`、`\`、换行、制表符和控制字符；`unescape()` 必须能处理 `\uXXXX`（中文在某些服务端实现里会以 `\u` 转义形式返回）。

**② `BodyHandlers.ofLines()` 才是流式的关键**

同一个 `HttpClient`，换个 BodyHandler，行为完全不同：

| BodyHandler | 你拿到什么 | 流式还有吗 |
|---|---|---|
| `ofString()` | 全部收完后的一个 String | **没了**，SSE 变成一坨文本 |
| `ofInputStream()` | 一个可读的 InputStream | 有，你自己读行 |
| `ofLines()` | 惰性的 `Stream<String>` | 有，按行产出 |

`ofLines()` 是惰性的：数据到一段，产出一行。**这就是"边生成边显示"在客户端侧的全部秘密**——不是什么高级特性。

**③ 为什么按 `data: ` 前缀过滤就行**

SSE 里会有空行（事件分隔）、`event:`、`id:`、注释行（冒号开头）。OpenAI 兼容实现只把内容放在 `data:` 里，所以"非 `data: ` 一律跳过"是最省事的正确做法。**注意冒号后那个空格**：规范写的是 `data: `，去掉空格会让不少实现解析错位。

**④ `[DONE]` 不是客套，是必需品**

流式响应没有 `Content-Length`（chunked），你无法靠"响应结束"判断正常完成——尤其是连接被中间设备提前关掉时。`[DONE]` 是业务层的"我说完了"。**收不到 `[DONE]` 就该当作一次不完整的回答**（1.8 的证据门会用到这个判据）。

**⑤ usage 只在最后一帧，所以流式也能算钱**

`{"choices":[],"usage":{...}}` 这一帧没有内容、只有用量。解析器必须**同时更新内容与用量**，且不能在收到第一帧内容时就提前返回。

**⑥ 为什么 mock 的 usage 只算"用户消息内容"**

我第一次写这个 mock 时，`prompt_tokens` 算的是整个请求体（含 `model`、`messages` 包装、花括号），得到 33；而流式路径因为最后一帧带 usage、客户端又只有粗略估算，得到 9。**同一次问答，两条路径差 24 个 token**——这种"两个数都能自圆其说"的偏差最难查。修法是把口径统一到"用户消息内容"，这也是真实 API 的口径。

**⑦ 为什么 `HttpClient` 有自己的线程池**

`java.net.http.HttpClient` 内部维护自己的 executor（默认是平台线程的缓存池）。所以**"我在虚拟线程里调用"并不会自动让 HttpClient 内部的阻塞也虚拟化**——真正的并发仍然来自 1.2 的做法：每个请求包一个虚拟线程，让 `send()` 整体阻塞在虚拟线程上。

---

## 6. 「故意改坏它」对照实验

这一次的破坏点选在**最容易犯又最不容易发现**的地方：把 `stream` 标志写死成 `false`，但保留流式解析器。

```java
// 改这一行（RawLlmClient.newRequest 里）
+ "\"stream\":" + false + ","
```

重新编译运行：

```powershell
mvn -q clean compile
java -cp target/classes com.example.servicedesk.devtools.RawLlmDemo
```

实测输出（原文，节选）：

```
=== ② 流式（边生成边显示） ===

首字延迟: -1993115 ms（用户第一次看到东西的时间）
总耗时  : 8 ms
用量    : prompt=9, completion=0, 合计=9 tokens
费用    : ¥0.000018
一致性  : 流式拼接结果与非流式相同 = false
```

**请注意它有多安静**：没有异常、没有红色、进程退出码仍然是 0。只有三个信号：

1. ② 下面**一个字都没打出来**；
2. `completion=0`，费用掉到只有 prompt 的钱；
3. **首字延迟是负数**——因为一次回调都没发生，`firstTokenAt` 还是 0。

第 3 条是我刻意留下的破绽：**如果"首字延迟"计算出负数，唯一合理的解释就是"根本没收到首字"**。线上排查时，这种"指标违反了它的定义域"往往比异常日志更早暴露问题。

改回 `stream` 变量后，恢复 §7 的正常输出。

---

## 7. 验证与预期输出

### 7.1 跑演示

```powershell
mvn -q clean compile
java -cp target/classes com.example.servicedesk.devtools.RawLlmDemo
```

实测输出（原文，完整；端口每次不同）：

```
mock 服务端: http://127.0.0.1:51708

=== ① 非流式（一次性等完整回答） ===
内容 : 重置 VPN 密码分三步：第一，打开自助服务门户并登录；第二，在「账号安全」里选择重置 VPN 凭据；第三，用手机验证码确认后重新连接。如果第二步提示无权限，请让主管在 IAM 里给你开通 vpn-reset 角色。
用量 : prompt=9, completion=89, 合计=98 tokens
耗时 : 141 ms（这段时间里什么都看不到）
费用 : ¥0.000730

=== ② 流式（边生成边显示） ===
重置 VPN 密码分三步：第一，打开自助服务门户并登录；第二，在「账号安全」里选择重置 VPN 凭据；第三，用手机验证码确认后重新连接。如果第二步提示无权限，请让主管在 IAM 里给你开通 vpn-reset 角色。
首字延迟: 8 ms（用户第一次看到东西的时间）
总耗时  : 298 ms
用量    : prompt=9, completion=89, 合计=98 tokens
费用    : ¥0.000730
一致性  : 流式拼接结果与非流式相同 = true

=== ③ 失败路径（错 key，服务端回 401） ===
捕获到: LlmCallException
状态码: 401
消息  : HTTP 401: {"error":{"type":"invalid_request_error","code":"invalid_api_key","message":"Incorrect API key provided"}}
```

**三个必须读懂的读数**

| 读数 | 含义 |
|---|---|
| 首字 8ms vs 总 298ms | 用户 8ms 就见到了字，剩下 290ms 是"继续说"。**流式不缩短总时长** |
| 非流式 141ms < 流式 298ms | 流式因为逐片 flush + mock 每片停 15ms，总耗时反而更长 |
| 费用 ¥0.000730 | 98 token 按 ¥2/¥8 每百万算：`9×2/1e6 + 89×8/1e6 = 0.000018 + 0.000712` |

**这就是"为什么 Agent 必须流式"的真实答案**：不是快，是**让用户更早看到进展**。反过来，如果一次调用是后台批处理（没人看），流式只会增加开销。

### 7.2 跑测试

```powershell
mvn test
```

实测输出（节选）：

```
[INFO] Tests run: 3, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 2.177 s -- in com.example.servicedesk.concurrency.AsyncDemoTest
[INFO] Tests run: 2, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 6.217 s -- in com.example.servicedesk.config.AppPropertiesBindingTest
[INFO] Tests run: 4, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 0.683 s -- in com.example.servicedesk.llm.RawLlmClientTest
[INFO] Tests run: 9, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

---

## 8. 生产环境踩坑实录

### 坑 1：流式"没生效"，但没有任何报错

**现象**：`stream=true` 传了，SDK 也返回了内容，但前端还是等完整结果才渲染。日志无异常。

**定位**：三步分开验证——

```java
// ① 请求真的带了吗？
System.out.println(request.bodyPublisher());
// ② 响应真的是流吗？
System.out.println(response.headers().firstValue("content-type"));   // 应为 text/event-stream
// ③ 客户端是按行消费的吗？
System.out.println(response.body().getClass());                       // ofLines 才是流式
```

**根因**：三处任一处不对，结果都是"看起来正常、实际全缓冲"。本节 §6 的实验就是第 ① 步的反例。

**修法**：把"是否流式"变成一个**可断言的类型**。本节的做法是 `ChatResult.streamed()` + 测试断言 `isTrue()`；更硬的做法是让方法签名不同（`stream()` 只返回流式结果），从类型上就不可能搞混。

### 坑 2：`PowerShell` 重写文件，把源码搞坏成 `非法字符: '\ufeff'`

**现象**：用 PowerShell 批量替换一段 Java 代码后：

```
[ERROR] /E:/.../RawLlmClient.java:[1,1] 非法字符: '\ufeff'
[ERROR] /E:/.../RawLlmClient.java:[1,10] 需要 class、interface、enum 或 record
```

后面几十行全变成"需要 class/interface"——因为**整个文件对 javac 来说都不是合法 Java 了**。

**定位**：看文件头部的字节。

```powershell
Format-Hex .\src\main\java\com\example\servicedesk\llm\RawLlmClient.java -Count 8
```

如果前三个字节是 `EF BB BF`，就是 BOM。

**根因**：Windows PowerShell 5.1 的 `Set-Content -Encoding utf8` 会写 **UTF-8 with BOM**。javac 不认 BOM（它不属于 Java 源码的合法开头），于是第一个字符就报"非法字符"。

**修法**：

```powershell
# 用 .NET 写无 BOM 的 UTF-8
[System.IO.File]::WriteAllText($path, $text, (New-Object System.Text.UTF8Encoding $false))
```

或者干脆别用 PowerShell 改源码（用 IDE / 编辑器）。**这也是本节我自己的翻车**：我为了跑 §6 的实验用 PowerShell 替换一行，结果把文件写坏了，不得不先还原再重做。

### 坑 3：账单里的 prompt token 比你算的多 3 倍

**现象**：本地日志记 prompt=9，账单按 33 收。

**定位**：把请求体原样打印出来，对着数一遍——`model`、`messages` 包装、`role`、花括号都是字符。

**根因**：统计口径不同。你以为"prompt = 用户那句话"，服务端算的是"这轮输入的全部内容"；而你的 mock 如果统计整个 JSON body，就会得到一个大得多的数。

**修法**：在客户端**只信任服务端返回的 `usage`**，本地估算只用于"发请求前预检预算"。1.3b 会用真实分词器把本地估算校准到可接受误差内。

---

## 9. 自检与作业

**Q1：`stream=true` 之后，为什么总耗时反而变长了？**

<details><summary>答案</summary>

因为流式把生成过程切成了多片，每片都要单独 flush 一次（本节的 mock 还在片间停了 15ms）。流式的收益不在总时长，而在**首字延迟**：用户 8ms 看到第一个字，不必等 298ms。真实模型上也是这个规律——生成本身耗时不变，只是更早开始交付。

</details>

**Q2：为什么必须等 `[DONE]` 才能认为回答完整？**

<details><summary>答案</summary>

chunked 响应没有 `Content-Length`，正常结束与"连接被中间设备掐断"在传输层看起来一样。`[DONE]` 是应用层的完成标记，缺了它就只能当作不完整回答——否则你会把半截答复当完整答复存进工单。

</details>

**Q3：`ofString()` 和 `ofLines()` 的差别，为什么会导致"流式失效"？**

<details><summary>答案</summary>

`ofString()` 要等整个响应体收完才交给调用方，此时 SSE 已经变成一整块文本，逐片到达的时序信息全部丢失。`ofLines()` 返回惰性流，数据到一段产出一行。**同一个客户端、同一个请求，只换 BodyHandler，流式体验就从有到无。**

</details>

**动手任务（做到这步算通过）**

给 `RawLlmClient` 加一个 `streamWithBudget(prompt, maxCny, onToken)`：当累计费用超过 `maxCny` 时**主动停止读取**（`break` + 关闭流），返回已收到的部分内容，并标记 `truncatedByBudget=true`。

通过标准：

- `maxCny=0.0005` 时，输出内容明显短于完整回答，且费用 ≤ 0.0005；
- 用 `mvn test` 增加一个用例，断言"截断后内容长度 < 完整内容长度"且"没有抛异常"。

**这个练习就是 5.7 成本闸的最小原型。**

**拓展挑战**

把 mock 服务端的 `chunkSize` 从 6 改成 1000，重跑演示与测试。观察两件事：① 演示里首字延迟会接近总耗时；② `streamMatchesNonStream` 里的 `hasSizeGreaterThan(5)` 会失败。想清楚——**这条断言为什么必须存在？**（提示：没有它，"流式"退化成非流式也能通过所有功能测试。）

---

## 10. 本节小结与延伸

**三行回顾**

1. 调用大模型 = 带鉴权头的 POST + 一段 JSON + 一串 `data: ` 行；`stream` 只是请求体里的一个布尔字段。
2. 手写 JSON 的两个必修动作：**转义**、**只统计消息内容的 token**（口径不一致会让你永远对不上账）。
3. 流式买到的是**首字延迟**（8ms），不是总时长（298ms > 141ms）；`[DONE]` 是判断回答完整性的唯一应用层标记。

**延伸阅读**

- SSE 规范（`text/event-stream` 的字段与分帧规则）：<https://html.spec.whatwg.org/multipage/server-sent-events.html>
- `java.net.http.HttpResponse.BodyHandlers`（`ofString` / `ofLines` / `ofInputStream` 的语义）：<https://docs.oracle.com/en/java/javase/21/docs/api/java.net.http/java/net/http/HttpResponse.BodyHandlers.html>
- OpenAI Chat Completions 的形状（messages / usage / delta）：<https://platform.openai.com/docs/api-reference/chat>

**下一节预告**：1.3b 会把本节那个"ASCII 4 字符 1 token"的土办法换掉——用真正的分词器（jtokkit）数一遍，然后**实测它和本节估算差多少**。你会看到一个反直觉的结果：中文的 token 数和字符数不是 1:1，也不总是 1:1.5。

---

## 修订记录

- 2026-12-06 初稿（JDK 21.0.8 实测：非流式 141ms / 流式 298ms / 首字 8ms / ¥0.000730）
- 2026-12-06 修：usage 口径统一为用户消息内容（原按整个请求体算，导致 33 vs 9 不一致）
- 2026-12-06 补：§6 用真实"stream 写死 false"跑出静默失败；§8 补 BOM 坑
