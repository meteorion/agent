package com.example.servicedesk.mcp;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * 旧版（2025-11-25 及更早）的有状态 Server 模型。
 *
 * <p>它的问题不是"设计不好"，而是**状态长在实例内存里**：
 * 一旦这个实例被回收（Serverless 冷启动、滚动发布、扩容缩容），Session 就没了，
 * 而客户端手里还攥着那个 `Mcp-Session-Id`。
 */
public final class LegacySessionServer {

    public static final String VERSION = "2025-11-25";

    private final Map<String, Boolean> sessions = new HashMap<>();

    public ObjectNode handle(JsonNode request) {
        String id = JsonRpc.id(request);
        String method = JsonRpc.method(request);

        return switch (method) {
            case "initialize" -> {
                String sessionId = "sess-" + UUID.randomUUID().toString().substring(0, 8);
                sessions.put(sessionId, true);
                ObjectNode result = JsonNodeFactory.instance.objectNode();
                result.put("protocolVersion", VERSION);
                result.put("sessionId", sessionId);
                ObjectNode capabilities = result.putObject("capabilities");
                capabilities.putObject("tools");
                yield JsonRpc.result(id, result);
            }
            case "tools/call" -> callTool(id, JsonRpc.params(request));
            case "tools/list" -> {
                ObjectNode result = JsonNodeFactory.instance.objectNode();
                result.putArray("tools").addObject()
                        .put("name", "query_asset").put("description", "查询资产");
                yield JsonRpc.result(id, result);
            }
            default -> JsonRpc.error(id, JsonRpc.METHOD_NOT_FOUND, "未知方法: " + method);
        };
    }

    private ObjectNode callTool(String id, JsonNode params) {
        // 旧版把 Session 放在 HTTP 头里；这里为演示方便，放进 params 的 _sessionId
        String sessionId = params.path("_sessionId").asString("");
        if (sessionId.isBlank() || !sessions.containsKey(sessionId)) {
            return JsonRpc.error(id, JsonRpc.SESSION_REQUIRED,
                    "session not found: " + (sessionId.isBlank() ? "（请求未带 Session）" : sessionId));
        }
        ObjectNode result = JsonNodeFactory.instance.objectNode();
        ObjectNode content = result.putArray("content").addObject();
        content.put("type", "text");
        content.put("text", "资产 NB-2041：归属 zhang.san");
        return JsonRpc.result(id, result);
    }

    public int sessionCount() {
        return sessions.size();
    }
}
