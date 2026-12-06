package com.example.servicedesk.mcp;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * JSON-RPC 2.0 的最小封装 + MCP 用到的几个错误码。
 *
 * <p>为什么错误码要单独列出来：2026-07-28 之后，**版本不匹配**是一个正式的协议错误
 * （`UnsupportedProtocolVersionError`），客户端要据此降级或换 Server，而不是当网络错误重试。
 */
public final class JsonRpc {

    public static final int PARSE_ERROR = -32700;
    public static final int INVALID_REQUEST = -32600;
    public static final int METHOD_NOT_FOUND = -32601;
    public static final int INVALID_PARAMS = -32602;

    /** 旧版（有状态）专用：请求没带 Session，或 Session 已失效。 */
    public static final int SESSION_REQUIRED = -32000;
    /** 新版专用：`_meta` 里的协议版本不被支持。 */
    public static final int UNSUPPORTED_PROTOCOL_VERSION = -32001;

    /** 协议版本在 `_meta` 里的键名——这是 2026-07-28 的硬约定，不是随便起的。 */
    public static final String META_VERSION_KEY = "io.modelcontextprotocol/protocolVersion";
    public static final String META_CAPABILITIES_KEY = "io.modelcontextprotocol/clientCapabilities";

    private JsonRpc() {
    }

    public static ObjectNode request(String id, String method) {
        ObjectNode node = JsonNodeFactory.instance.objectNode();
        node.put("jsonrpc", "2.0");
        node.put("id", id);
        node.put("method", method);
        node.set("params", JsonNodeFactory.instance.objectNode());
        return node;
    }

    public static ObjectNode result(String id, ObjectNode result) {
        ObjectNode node = JsonNodeFactory.instance.objectNode();
        node.put("jsonrpc", "2.0");
        node.put("id", id);
        node.set("result", result);
        return node;
    }

    public static ObjectNode error(String id, int code, String message) {
        ObjectNode node = JsonNodeFactory.instance.objectNode();
        node.put("jsonrpc", "2.0");
        node.put("id", id);
        ObjectNode error = node.putObject("error");
        error.put("code", code);
        error.put("message", message);
        return node;
    }

    public static String method(JsonNode request) {
        return request.path("method").asString("");
    }

    public static String id(JsonNode request) {
        return request.path("id").asString("");
    }

    public static JsonNode params(JsonNode request) {
        return request.path("params");
    }

    /** 从 `_meta` 里取协议版本；旧版请求没有这个字段（它靠 initialize 握手）。 */
    public static String protocolVersion(JsonNode request) {
        return params(request).path("_meta").path(META_VERSION_KEY).asString("");
    }

    public static boolean isError(JsonNode response) {
        return response.has("error");
    }

    public static int errorCode(JsonNode response) {
        return response.path("error").path("code").asInt(0);
    }

    public static String errorMessage(JsonNode response) {
        return response.path("error").path("message").asString("");
    }
}
