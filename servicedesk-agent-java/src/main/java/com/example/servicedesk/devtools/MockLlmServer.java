package com.example.servicedesk.devtools;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * 一个假的 LLM 服务端：协议形状对齐 OpenAI 的 /v1/chat/completions，
 * 但内容是本地的、确定性的、不要钱的。
 *
 * <p>为什么不用 Python 的 mock server？因为教程要能"一条命令跑完"，
 * 不该让读者为了一个测试替身去装另一门语言。
 *
 * <p>它只做三件事：认 stream 字段、按 OpenAI 的 JSON 形状回包、逐片吐 SSE。
 */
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

    /** 故障注入：接下来 times 次请求返回 status；delayMillis>0 时先睡再回。 */
    private volatile int failStatus;
    private volatile int failRemaining;
    private volatile long delayMillis;

    /** 1.8 起：让替身模拟三种"回答行为"，用来验证引用校验与证据门。 */
    public enum CiteMode {
        /** 正常：引用资料 [1] */
        REAL,
        /** 不引用任何资料（模型自己说） */
        NONE,
        /** 伪造引用：引用一个不存在的编号 */
        FAKE_OUT_OF_RANGE
    }

    private volatile CiteMode citeMode = CiteMode.REAL;

    public void setCiteMode(CiteMode mode) {
        this.citeMode = mode;
    }

    private MockLlmServer(HttpServer server, int port) {
        this.server = server;
        this.port = port;
    }

    /** 让接下来 times 次请求都返回 status（用于演示重试与不重试）。 */
    public void failNext(int status, int times) {
        this.failStatus = status;
        this.failRemaining = times;
    }

    /** 让接下来的请求先延迟 delayMillis 毫秒（用于演示超时）。 */
    public void delayNext(long delayMillis) {
        this.delayMillis = delayMillis;
    }

    /** 清空故障注入，恢复正常。 */
    public void clearFaults() {
        this.failRemaining = 0;
        this.delayMillis = 0;
    }

    /** 还剩多少次注入的失败没被消费——测试用它数"客户端到底发了几次请求"。 */
    public int remainingFaults() {
        return failRemaining;
    }

    /** @param port 0 表示让操作系统分配一个空闲端口 */
    public static MockLlmServer start(int port) throws IOException {
        HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        MockLlmServer instance = new MockLlmServer(http, http.getAddress().getPort());

        http.createContext("/v1/chat/completions", instance::handleChat);
        http.createContext("/healthz", exchange -> respond(exchange, 200, "ok"));

        // 刻意不设置自定义线程池：默认实现会在同一个分发线程里跑处理器。
        // 对"一个客户端、顺序请求"的替身足够了；真实服务当然要池化。
        http.start();
        return instance;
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

    private void handleChat(HttpExchange exchange) throws IOException {
        // 先把请求体读完再做任何事：不读干净会让 keep-alive 连接复用出错，
        // 客户端会收到 IOException 而不是我们注入的状态码（本项目真实踩过）。
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);

        if (delayMillis > 0) {
            sleepQuietly(Duration.ofMillis(delayMillis));
        }

        if (failRemaining > 0) {
            failRemaining--;
            int status = failStatus;
            respond(exchange, status,
                    "{\"error\":{\"type\":\"mock_fault\",\"code\":\"injected_" + status + "\","
                            + "\"message\":\"Injected failure for testing\"}}");
            return;
        }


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

        // 2.1 起：带 tools 且还没有 tool 结果的请求 → 模型"决定调哪个工具"
        if (body.contains("\"tools\"") && !body.contains("\"role\":\"tool\"")) {
            sendToolCalls(exchange, promptTokens, body);
            return;
        }
        // 已经拿到工具结果：模型据此作答
        if (body.contains("\"role\":\"tool\"")) {
            sendToolResultAnswer(exchange, promptTokens, body);
            return;
        }

        // 1.3b 起，服务端要真的尊重 max_tokens 与 stop，否则"截断"这件事无从观察
        java.util.List<String> stops = stopSequencesOf(body);
        int maxTokens = intOf(body, MAX_TOKENS, Integer.MAX_VALUE);
        // 1.8 起：如果 prompt 里带了【资料 n】，就按资料作答（并由 citeMode 决定引不引用）
        String baseAnswer = body.contains("【资料 1】") ? evidenceAnswer(body) : CANNED_ANSWER;
        String answer = applyStop(baseAnswer, stops);
        String finishReason = "stop";
        if (roughTokens(answer) > maxTokens) {
            answer = cutToTokens(answer, maxTokens);
            finishReason = "length";
        }

        if (stream) {
            sendSse(exchange, promptTokens, answer, finishReason);
        } else {
            sendJson(exchange, promptTokens, answer, finishReason);
        }
    }

    /** 模拟"看着资料回答"的三种行为。真模型的行为更像哪一种，取决于 prompt 写得够不够硬。 */
    private String evidenceAnswer(String requestBody) {
        return switch (citeMode) {
            case REAL -> "根据资料 [1]：" + firstEvidenceSnippet(requestBody) + " 其余步骤按门户提示操作。";
            case NONE -> "重置 VPN 密码需要三步，请按自助门户提示操作即可。";
            case FAKE_OUT_OF_RANGE -> "根据资料 [9]，可以直接用管理员账号绕过重置流程。";
        };
    }

    /** 从 prompt 里截出第一条资料的正文，让替身的"回答"看起来真的读过资料。 */
    static String firstEvidenceSnippet(String requestBody) {
        String marker = "【资料 1】";
        int start = requestBody.indexOf(marker);
        if (start < 0) {
            return "";
        }
        String rest = requestBody.substring(start + marker.length());
        int next = rest.indexOf("【资料 2】");
        if (next > 0) {
            rest = rest.substring(0, next);
        }
        String flat = rest.replace("\\n", " ")
                .replace("\\r", " ")
                .replace("\\t", " ")
                .replaceAll("\\s+", " ")
                .strip();
        // 60 太少：真实 chunk 的要点常在 60 字之后（如「重置凭据」），
        // 截断会让评测误判为「缺少要点」，掩盖真正的检索问题。160 覆盖典型步骤。
        return flat.length() <= 160 ? flat : flat.substring(0, 160) + "…";
    }

    /**
     * 模拟"模型自己选工具"：从用户问题里认出实体，挑对应的工具，并发起 1~2 个并列调用。
     * 真模型由 sampler 决定调哪个工具；替身由关键词决定——行为确定，才能写断言。
     */
    private static void sendToolCalls(HttpExchange exchange, int promptTokens, String requestBody)
            throws IOException {
        String question = firstUserContent(requestBody);
        String lower = question.toLowerCase();

        java.util.List<String[]> calls = new java.util.ArrayList<>();
        if (lower.contains("资产") || lower.contains("asset")) {
            calls.add(new String[] {"query_asset", "{\"assetId\":\"NB-2041\"}"});
        }
        if (lower.contains("权限") || lower.contains("permission")) {
            calls.add(new String[] {"query_permission", "{\"userId\":\"zhang.san\",\"role\":\"vpn-reset\"}"});
        }
        // 注意：只认「步骤/流程」，不认裸的「怎么」——"怎么办"是求助，不是问操作步骤
        if (lower.contains("步骤") || lower.contains("流程")) {
            calls.add(new String[] {"search_knowledge", "{\"query\":\"重置 VPN 密码\"}"});
        }

        if (calls.isEmpty()) {
            // 问题不需要工具：直接给答复（这也是一种正确行为）
            sendJson(exchange, promptTokens, "这个问题不需要查系统，我可以直接回答：请按门户提示操作。", "stop");
            return;
        }

        StringBuilder toolCalls = new StringBuilder("[");
        for (int i = 0; i < calls.size(); i++) {
            if (i > 0) {
                toolCalls.append(',');
            }
            String[] entry = calls.get(i);
            toolCalls.append("{\"id\":\"call_").append(i + 1).append("\",\"type\":\"function\",")
                    .append("\"function\":{\"name\":\"").append(entry[0]).append("\",")
                    .append("\"arguments\":\"").append(escape(entry[1])).append("\"}}");
        }
        toolCalls.append(']');

        String json = "{\"id\":\"mock-tool\",\"object\":\"chat.completion\",\"model\":\"mock-chat\","
                + "\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\",\"content\":null,"
                + "\"tool_calls\":" + toolCalls + "},\"finish_reason\":\"tool_calls\"}],"
                + "\"usage\":{\"prompt_tokens\":" + promptTokens
                + ",\"completion_tokens\":" + roughTokens(question) + "}}";
        respond(exchange, 200, json);
    }

    /** 拿到工具结果后回答：把这一轮**所有**工具结果拼进答复，证明并列调用的结果都回来了。 */
    private static void sendToolResultAnswer(HttpExchange exchange, int promptTokens, String requestBody)
            throws IOException {
        java.util.List<String> results = toolContents(requestBody);
        String joined = results.stream()
                .map(r -> r.replaceAll("[。；\\s]+$", ""))
                .collect(java.util.stream.Collectors.joining("；"));
        String answer = "查询完成：" + joined + "。据此可以直接进入重置流程。";
        sendJson(exchange, promptTokens, answer, "stop");
    }

    /** 抓出请求里所有 tool 消息的 content（按出现顺序）。 */
    static java.util.List<String> toolContents(String requestBody) {
        java.util.regex.Matcher matcher = TOOL_MESSAGE.matcher(requestBody);
        java.util.List<String> contents = new java.util.ArrayList<>();
        while (matcher.find()) {
            contents.add(unescape(matcher.group(1)));
        }
        return contents;
    }

    private static final java.util.regex.Pattern TOOL_MESSAGE = java.util.regex.Pattern.compile(
            "\"role\"\\s*:\\s*\"tool\"[^}]*?\"content\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");

    static String firstUserContent(String requestBody) {
        java.util.regex.Matcher matcher = CONTENT.matcher(requestBody);
        return matcher.find() ? unescape(matcher.group(1)) : "";
    }

    /** 取最后一处 content——请求里最后一条通常是 tool 的结果。 */
    static String lastUserContent(String requestBody) {
        java.util.regex.Matcher matcher = CONTENT.matcher(requestBody);
        String last = "";
        while (matcher.find()) {
            last = unescape(matcher.group(1));
        }
        return last;
    }

    private static final java.util.regex.Pattern MAX_TOKENS =
            java.util.regex.Pattern.compile("\"max_tokens\"\\s*:\\s*(\\d+)");
    private static final java.util.regex.Pattern STOP_ARRAY =
            java.util.regex.Pattern.compile("\"stop\"\\s*:\\s*\\[([^\\]]*)\\]");
    private static final java.util.regex.Pattern QUOTED =
            java.util.regex.Pattern.compile("\"([^\"]*)\"");

    static java.util.List<String> stopSequencesOf(String requestBody) {
        java.util.regex.Matcher array = STOP_ARRAY.matcher(requestBody);
        if (!array.find()) {
            return java.util.List.of();
        }
        java.util.List<String> stops = new java.util.ArrayList<>();
        java.util.regex.Matcher quoted = QUOTED.matcher(array.group(1));
        while (quoted.find()) {
            stops.add(unescape(quoted.group(1)));
        }
        return stops;
    }

    static int intOf(String requestBody, java.util.regex.Pattern pattern, int fallback) {
        java.util.regex.Matcher matcher = pattern.matcher(requestBody);
        return matcher.find() ? Integer.parseInt(matcher.group(1)) : fallback;
    }

    /** 遇到任一 stop 序列就截到它前面——这就是"模型自己停住"的本地等价物。 */
    static String applyStop(String answer, java.util.List<String> stops) {
        int cut = -1;
        for (String stop : stops) {
            if (stop.isEmpty()) {
                continue;
            }
            int index = answer.indexOf(stop);
            if (index >= 0 && (cut < 0 || index < cut)) {
                cut = index;
            }
        }
        return cut < 0 ? answer : answer.substring(0, cut);
    }

    /** 按 token 上限裁字符（替身足够用；真实模型是按 token 边界裁的）。 */
    static String cutToTokens(String answer, int maxTokens) {
        String candidate = answer;
        while (!candidate.isEmpty() && roughTokens(candidate) > maxTokens) {
            candidate = candidate.substring(0, candidate.length() - 1);
        }
        return candidate;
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

    private static void sendJson(HttpExchange exchange, int promptTokens, String answer, String finishReason)
            throws IOException {
        int completionTokens = roughTokens(answer);
        String json = "{\"id\":\"mock-1\",\"object\":\"chat.completion\",\"model\":\"mock-chat\","
                + "\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\",\"content\":\""
                + escape(answer) + "\"},\"finish_reason\":\"" + finishReason + "\"}],"
                + "\"usage\":{\"prompt_tokens\":" + promptTokens
                + ",\"completion_tokens\":" + completionTokens
                + ",\"total_tokens\":" + (promptTokens + completionTokens) + "}}";
        respond(exchange, 200, json);
    }

    private static void sendSse(HttpExchange exchange, int promptTokens, String answer, String finishReason)
            throws IOException {
        exchange.getResponseHeaders().add("Content-Type", "text/event-stream; charset=utf-8");
        exchange.getResponseHeaders().add("Cache-Control", "no-cache");
        exchange.sendResponseHeaders(200, 0);   // 0 = chunked，长度未知

        int chunkSize = 6;
        try (OutputStream out = exchange.getResponseBody()) {
            for (int i = 0; i < answer.length(); i += chunkSize) {
                String piece = answer.substring(i, Math.min(answer.length(), i + chunkSize));
                String frame = "data: {\"id\":\"mock-1\",\"object\":\"chat.completion.chunk\","
                        + "\"choices\":[{\"index\":0,\"delta\":{\"content\":\"" + escape(piece) + "\"}}]}\n\n";
                out.write(frame.getBytes(StandardCharsets.UTF_8));
                out.flush();
                sleepQuietly(Duration.ofMillis(15));   // 模拟逐 token 到达
            }
            // 单独一帧交代"为什么停"，与 OpenAI 的 delta 形状一致
            String finishFrame = "data: {\"id\":\"mock-1\",\"choices\":[{\"index\":0,\"delta\":{},"
                    + "\"finish_reason\":\"" + finishReason + "\"}]}\n\n";
            out.write(finishFrame.getBytes(StandardCharsets.UTF_8));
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
