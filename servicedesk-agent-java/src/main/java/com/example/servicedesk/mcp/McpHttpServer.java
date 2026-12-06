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

/**
 * 把 2.4 的 Server 搬上 HTTP（Streamable HTTP 的最小实现）。
 *
 * <p>两条传输形态：
 * <ul>
 *   <li><b>一元请求</b>：POST 一条 JSON-RPC，回一条 JSON —— 无状态，任何实例都能接；</li>
 *   <li><b>订阅</b>：POST `subscriptions/listen`，用**一条响应流**持续推送通知，
 *       取代旧版的"HTTP GET 端点 + resources/subscribe"两套机制。</li>
 * </ul>
 *
 * <p>刻意没有 `Mcp-Session-Id`：谁需要跨调用状态，用 2.3 的 handle。
 */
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

    /** 每个实例都有自己的 core；实例之间只共享"外部存储"（这里是知识/工具数据本身，只读）。 */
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

        ObjectNode response = core.handle(request, bearerToken(exchange));
        respond(exchange, 200, response.toString());
    }

    /** 从 Authorization 头取 bearer token；没有就是匿名。 */
    private static String bearerToken(HttpExchange exchange) {
        String header = exchange.getRequestHeaders().getFirst("Authorization");
        if (header == null) {
            return "";
        }
        String trimmed = header.strip();
        return trimmed.regionMatches(true, 0, "Bearer ", 0, 7) ? trimmed.substring(7).strip() : trimmed;
    }

    /**
     * 订阅：一条响应流推送 N 条通知后关闭。
     *
     * <p>真实实现会挂到资源变更事件上；这里用定时帧模拟"有更新发生"，把**传输形状**讲清楚。
     * 注意：没有 `Last-Event-ID`，也没有事件 ID——断了就是断了，客户端要用**新 request id 重发**（2.3）。
     */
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
                // 旧版用 event id 支持断线续传；新版没有——这一点在正文里会展开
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
