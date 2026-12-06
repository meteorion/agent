package com.example.servicedesk.a2a;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * A2A 客户端：**先看名片，再委派，再轮询**。
 *
 * <p>三步都不许省：
 * <ol>
 *   <li>`agent-card.json`：确认对方会什么（而不是假设它会）；</li>
 *   <li>提交任务：拿 task id；</li>
 *   <li>轮询状态：直到 `completed`/`failed`，或超时。</li>
 * </ol>
 */
public final class A2aClient {

    /** 委派结果：状态 + 产物（或错误）。 */
    public record Delegation(String taskId, String state, String artifact, String error) {
        public boolean completed() {
            return "completed".equals(state);
        }
    }

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .build();

    public AgentCard fetchCard(String baseUrl) {
        String body = get(baseUrl + "/.well-known/agent-card.json");
        JsonNode node = MAPPER.readTree(body);
        java.util.List<AgentCard.Skill> skills = new java.util.ArrayList<>();
        for (JsonNode skill : node.path("skills")) {
            java.util.List<String> examples = new java.util.ArrayList<>();
            skill.path("examples").forEach(e -> examples.add(e.asString()));
            skills.add(new AgentCard.Skill(skill.path("id").asString(), skill.path("description").asString(), examples));
        }
        return new AgentCard(
                node.path("name").asString(""),
                node.path("description").asString(""),
                node.path("version").asString(""),
                node.path("url").asString(""),
                skills);
    }

    /** 提交并轮询，直到终态或超时。 */
    public Delegation delegate(String baseUrl, String text, Duration timeout) {
        ObjectNode payload = JsonNodeFactory.instance.objectNode();
        ObjectNode message = payload.putObject("message");
        message.put("role", "user");
        message.putArray("parts").addObject().put("type", "text").put("text", text);

        String created = post(baseUrl + "/a2a/tasks", payload.toString());
        String taskId = MAPPER.readTree(created).path("id").asString();

        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            String status = get(baseUrl + "/a2a/tasks?id=" + taskId);
            JsonNode node = MAPPER.readTree(status);
            String state = node.path("status").path("state").asString("unknown");
            if ("completed".equals(state) || "failed".equals(state)) {
                String artifact = node.path("status").path("message").path("parts").path(0).path("text").asString("");
                String error = node.path("status").path("error").asString("");
                return new Delegation(taskId, state,
                        artifact.isBlank() ? null : artifact,
                        error.isBlank() ? null : error);
            }
            sleep(Duration.ofMillis(20));
        }
        return new Delegation(taskId, "timeout", null, "委派超时（" + timeout.toMillis() + "ms）");
    }

    private String get(String url) {
        return send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(5)).GET().build());
    }

    private String post(String url, String body) {
        return send(HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(5))
                .header("Content-Type", "application/json; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build());
    }

    private String send(HttpRequest request) {
        try {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() >= 400) {
                throw new IllegalStateException("A2A HTTP " + response.statusCode() + ": " + response.body());
            }
            return response.body();
        } catch (IOException e) {
            throw new IllegalStateException("A2A 调用失败: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("A2A 调用被中断", e);
        }
    }

    private static void sleep(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
