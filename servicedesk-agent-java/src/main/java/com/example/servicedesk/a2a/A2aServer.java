package com.example.servicedesk.a2a;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * 最小 A2A Server：名片发现 + 任务提交 + 状态轮询。
 *
 * <p>任务生命周期：`submitted → working → completed | failed`。
 * 这里用同步执行（提交时就跑完），但**对外仍暴露轮询接口**——因为真实任务会异步，
 * 调用方不该依赖"提交即完成"。
 */
public final class A2aServer implements AutoCloseable {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    /** 一个任务的状态记录。 */
    public record TaskState(String id, String state, String artifact, String error) {
    }

    private final HttpServer server;
    private final int port;
    private final AgentCard card;
    private final Map<String, TaskState> tasks = new ConcurrentHashMap<>();
    private final Function<String, String> skill;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    private A2aServer(HttpServer server, int port, AgentCard card, Function<String, String> skill) {
        this.server = server;
        this.port = port;
        this.card = card;
        this.skill = skill;
    }

    public static A2aServer start(int port, String name, Function<String, String> skill) throws IOException {
        HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        int actualPort = http.getAddress().getPort();
        AgentCard card = new AgentCard(name, name + " 能力", "1.0.0",
                "http://127.0.0.1:" + actualPort,
                java.util.List.of(new AgentCard.Skill("asset-query", "按资产编号查询归属人", java.util.List.of("NB-2041 是谁的"))));

        A2aServer instance = new A2aServer(http, actualPort, card, skill);
        http.setExecutor(instance.executor);
        http.createContext("/.well-known/agent-card.json", instance::serveCard);
        http.createContext("/a2a/tasks", instance::handleTasks);
        http.start();
        return instance;
    }

    public String baseUrl() {
        return "http://127.0.0.1:" + port;
    }

    public AgentCard card() {
        return card;
    }

    @Override
    public void close() {
        server.stop(0);
        executor.shutdownNow();
    }

    private void serveCard(HttpExchange exchange) throws IOException {
        respond(exchange, 200, card.toJson().toString());
    }

    /** POST /a2a/tasks 新建；GET /a2a/tasks?id=... 查询。 */
    private void handleTasks(HttpExchange exchange) throws IOException {
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        if ("POST".equals(exchange.getRequestMethod())) {
            submit(exchange, body);
            return;
        }
        String query = exchange.getRequestURI().getQuery();
        String id = query == null ? "" : query.replace("id=", "");
        TaskState state = tasks.get(id);
        if (state == null) {
            respond(exchange, 404, "{\"error\":\"task not found: " + id + "\"}");
            return;
        }
        respond(exchange, 200, toJson(state).toString());
    }

    /** 提交任务：先落 submitted，再同步执行（真实实现应丢线程池异步跑）。 */
    private void submit(HttpExchange exchange, String body) throws IOException {
        String id = "task-" + UUID.randomUUID().toString().substring(0, 8);
        tasks.put(id, new TaskState(id, "submitted", null, null));

        String text;
        try {
            JsonNode root = MAPPER.readTree(body);
            text = root.path("message").path("parts").path(0).path("text").asString("");
        } catch (RuntimeException e) {
            respond(exchange, 400, "{\"error\":\"非法 JSON\"}");
            return;
        }
        if (text.isBlank()) {
            tasks.put(id, new TaskState(id, "failed", null, "message.parts[0].text 为空"));
            respond(exchange, 200, toJson(tasks.get(id)).toString());
            return;
        }

        try {
            String artifact = skill.apply(text);
            tasks.put(id, new TaskState(id, "completed", artifact, null));
        } catch (RuntimeException e) {
            tasks.put(id, new TaskState(id, "failed", null, e.getMessage()));
        }
        respond(exchange, 200, toJson(tasks.get(id)).toString());
    }

    private static ObjectNode toJson(TaskState state) {
        ObjectNode node = JsonNodeFactory.instance.objectNode();
        node.put("id", state.id());
        ObjectNode status = node.putObject("status");
        status.put("state", state.state());
        if (state.artifact() != null) {
            ObjectNode message = status.putObject("message");
            message.put("role", "agent");
            message.putArray("parts").addObject().put("text", state.artifact());
        }
        if (state.error() != null) {
            status.put("error", state.error());
        }
        return node;
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    /** 演示用：睡眠一小段，模拟真实任务耗时。 */
    static void sleep(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
