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

/**
 * 适配器：把**远端 MCP Server 的工具**变成**本地 ToolRegistry 的工具**。
 *
 * <p>这是 M2 的收口件——它证明 2.1 的 Agent 不需要知道工具在哪：
 * 工具的 schema 从 `tools/list` 动态拉，执行从 `tools/call` 转发。
 *
 * <p>三个必须处理的差异：
 * <ul>
 *   <li>MCP 的返回是 `content[]`，要压成模型能读的一段文本；</li>
 *   <li>MCP 可能返回 `input_required`（2.6），要转成"还得补什么"的一句话，而不是当失败；</li>
 *   <li>协议错误（JSON-RPC `error`）要转成工具错误字符串，让模型能纠错（2.1 的原则）。</li>
 * </ul>
 */
public final class McpToolBridge {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private McpToolBridge() {
    }

    /**
     * 从远端拉取工具清单，构建本地注册表。
     *
     * @param endpoint MCP 的 HTTP 端点（如 http://127.0.0.1:port/mcp）
     * @param token    bearer token；空串表示匿名（只有只读能力）
     */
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

    /** 便于日志：远端工具名 → 本地注册表名（这里同名，保留方法表达"可能改名"）。 */
    public static Map<String, String> nameMapping(ToolRegistry remote) {
        Map<String, String> mapping = new LinkedHashMap<>();
        for (ToolSpec spec : remote.all()) {
            mapping.put(spec.name(), spec.name());
        }
        return mapping;
    }

    /** 便于演示：列出注册表名字。 */
    public static List<String> names(ToolRegistry registry) {
        return registry.names();
    }
}
