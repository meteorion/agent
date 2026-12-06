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

/**
 * Function Calling 的调用循环：**模型决定调哪个工具 → 我们执行 → 结果回喂 → 模型再决定**。
 *
 * <p>关键认识：模型不会自己执行工具。它只会输出"我想调 query_asset，参数是这个"。
 * 真正干活的是你的代码，所以**权限校验、超时、审计必须在你这一侧**——模型只是个决策者。
 */
public final class ToolCallingClient {

    /** 一次工具调用记录：谁、第几轮、什么参数、拿到什么结果。 */
    public record Invocation(int round, String id, String name, String argumentsJson, String result) {
    }

    /** 整轮结果。 */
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

            // 协议要求：assistant 的这条消息（含 tool_calls）必须原样带回，否则模型不知道自己在等什么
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

    /** 把注册表里的工具变成 OpenAI 的 tools 数组——**这段就是"工具描述即 prompt"的物理形态**。 */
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
