package com.example.servicedesk.mcp;

import com.example.servicedesk.tools.ToolRegistry;
import com.example.servicedesk.tools.ToolSpec;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * 第一个"真的"无状态 MCP Server（手写版）：实现 server/discover + 三原语。
 *
 * <p>三原语对应三种不同的"给模型看的东西"：
 * <ul>
 *   <li><b>tools</b>：可执行的函数（模型能调用，有副作用可能）；</li>
 *   <li><b>resources</b>：可读的数据（模型只能读，不能改）；</li>
 *   <li><b>prompts</b>：预置的提示词模板（由用户/宿主选择，不由模型自动执行）。</li>
 * </ul>
 *
 * <p>没有 Session、没有握手：每个请求自带 `_meta` 版本，任何实例都能处理（2.3）。
 */
public final class McpServer {

    public static final String VERSION = "2026-07-28";

    private final JsonMapper mapper = JsonMapper.builder().build();
    private final ToolRegistry tools;
    private final Map<String, String> resources;
    private final Map<String, PromptTemplate> prompts;
    private final Auth auth;
    private final Mrtr mrtr;

    /** 工具 → 所需作用域。不在表里的工具视为只读、免鉴权（演示用简化）。 */
    private static final Map<String, String> REQUIRED_SCOPE = Map.of(
            "reset_vpn_password", Auth.TICKET_WRITE);

    /** 需要"审批人"的工具：缺就返回 input_required（MRTR）。 */
    private static final java.util.Set<String> APPROVAL_REQUIRED = java.util.Set.of("reset_vpn_password");

    public static final int INSUFFICIENT_SCOPE = -32003;

    /** 一个提示词模板：参数名列表 + 渲染函数。 */
    public record PromptTemplate(String name, String description, List<String> arguments,
                                 java.util.function.Function<Map<String, String>, String> renderer) {
    }

    public McpServer(ToolRegistry tools, Map<String, String> resources, List<PromptTemplate> prompts) {
        this(tools, resources, prompts, Auth.demo(), new Mrtr());
    }

    public McpServer(ToolRegistry tools, Map<String, String> resources, List<PromptTemplate> prompts,
                     Auth auth, Mrtr mrtr) {
        this.tools = tools;
        this.resources = new LinkedHashMap<>(resources);
        this.auth = auth;
        this.mrtr = mrtr;
        Map<String, PromptTemplate> byName = new LinkedHashMap<>();
        for (PromptTemplate prompt : prompts) {
            byName.put(prompt.name(), prompt);
        }
        this.prompts = byName;
    }

    /** 一行 JSON-RPC 进，一行 JSON-RPC 出。stdout 只写这个，别混日志。 */
    public ObjectNode handle(JsonNode request) {
        return handle(request, "");
    }

    /** @param token 传输层带来的 bearer token；空串表示匿名 */
    public ObjectNode handle(JsonNode request, String token) {
        String id = JsonRpc.id(request);
        String method = JsonRpc.method(request);
        Auth.Identity identity = auth.authenticate(token);

        try {
            return dispatch(id, method, JsonRpc.params(request), identity);
        } catch (RuntimeException e) {
            return JsonRpc.error(id, JsonRpc.INVALID_REQUEST, "处理失败: " + e.getMessage());
        }
    }

    private ObjectNode dispatch(String id, String method, JsonNode params, Auth.Identity identity) {
        if ("server/discover".equals(method)) {
            return JsonRpc.result(id, discover());
        }

        String version = params.path("_meta").path(JsonRpc.META_VERSION_KEY).asString("");
        if (!VERSION.equals(version)) {
            return JsonRpc.error(id, JsonRpc.UNSUPPORTED_PROTOCOL_VERSION,
                    "UnsupportedProtocolVersionError: 需要 " + VERSION + "，收到 "
                            + (version.isBlank() ? "（缺失）" : version));
        }
        if (!identity.authenticated()) {
            return JsonRpc.error(id, JsonRpc.SESSION_REQUIRED,
                    "Unauthorized: token 无法识别（401）。请检查 Authorization: Bearer 是否为有效 token。");
        }

        return switch (method) {
            case "tools/list" -> JsonRpc.result(id, listTools());
            case "tools/call" -> callTool(id, params, identity);
            case "resources/list" -> JsonRpc.result(id, listResources());
            case "resources/read" -> readResource(id, params);
            case "prompts/list" -> JsonRpc.result(id, listPrompts());
            case "prompts/get" -> getPrompt(id, params);
            default -> JsonRpc.error(id, JsonRpc.METHOD_NOT_FOUND, "未知方法: " + method);
        };
    }

    // ---------- server/discover ----------

    private ObjectNode discover() {
        ObjectNode result = JsonNodeFactory.instance.objectNode();
        result.putArray("protocolVersions").add(VERSION);
        ObjectNode capabilities = result.putObject("capabilities");
        capabilities.putObject("tools");
        capabilities.putObject("resources");
        capabilities.putObject("prompts");
        ObjectNode info = result.putObject("serverInfo");
        info.put("name", "servicedesk-mcp");
        info.put("version", "0.2.0");
        result.put("resultType", "complete");
        return result;
    }

    // ---------- tools ----------

    private ObjectNode listTools() {
        ObjectNode result = JsonNodeFactory.instance.objectNode();
        var array = result.putArray("tools");
        for (ToolSpec spec : tools.all()) {
            ObjectNode node = array.addObject();
            node.put("name", spec.name());
            node.put("description", spec.description());
            node.set("inputSchema", mapper.valueToTree(spec.parameters()));
        }
        result.put("resultType", "complete");
        return result;
    }

    private ObjectNode callTool(String id, JsonNode params, Auth.Identity identity) {
        String name = params.path("name").asString("");
        if (!tools.names().contains(name)) {
            return JsonRpc.error(id, JsonRpc.INVALID_PARAMS,
                    "未知工具: " + name + "，可用: " + tools.names());
        }
        String arguments = params.path("arguments").isMissingNode()
                ? "{}"
                : params.path("arguments").toString();

        // ① 权限：认得出人，但作用域不够 → 403（不是 401，重授权也没用，要换 token）
        String scope = REQUIRED_SCOPE.get(name);
        if (scope != null && !identity.hasScope(scope)) {
            return JsonRpc.error(id, INSUFFICIENT_SCOPE,
                    "Forbidden: 工具 " + name + " 需要作用域 " + scope + "，当前身份 "
                            + identity.name() + " 只有 " + identity.scopes() + "（403）。");
        }

        // ② 缺信息：缺审批人就返回 input_required，补齐后**重试原请求**
        if (APPROVAL_REQUIRED.contains(name)) {
            String requestState = params.path("requestState").asString("");
            String approver = params.path("inputResponses").path("approver").asString("");

            if (approver.isBlank()) {
                String state = mrtr.create(name, arguments,
                        Mrtr.singlePrompt("approver", "请提供审批人账号，例如 li.si"));
                return JsonRpc.result(id, Mrtr.inputRequiredResult(
                        name, state, "approver", "请提供审批人账号，例如 li.si", "string", true));
            }

            Mrtr.Pending pending = mrtr.get(requestState);
            if (pending == null || !pending.tool().equals(name)) {
                return JsonRpc.error(id, JsonRpc.INVALID_PARAMS,
                        "requestState 无效或已过期: " + requestState
                                + "（若跨实例重试，挂起状态必须放在共享存储里）");
            }
            arguments = withField(pending.argumentsJson(), "approver", approver);
            mrtr.complete(requestState);
        }

        String output = tools.execute(name, arguments);

        ObjectNode result = JsonNodeFactory.instance.objectNode();
        ObjectNode content = result.putArray("content").addObject();
        content.put("type", "text");
        content.put("text", output);
        result.put("isError", false);
        result.put("resultType", "complete");
        return JsonRpc.result(id, result);
    }

    /** 把 MRTR 补齐的字段并回原始参数。 */
    private String withField(String argumentsJson, String field, String value) {
        try {
            ObjectNode node = (ObjectNode) mapper.readTree(argumentsJson);
            node.put(field, value);
            return node.toString();
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("原始参数不是 JSON 对象: " + argumentsJson, e);
        }
    }

    // ---------- resources ----------

    private ObjectNode listResources() {
        ObjectNode result = JsonNodeFactory.instance.objectNode();
        var array = result.putArray("resources");
        for (Map.Entry<String, String> entry : resources.entrySet()) {
            ObjectNode node = array.addObject();
            node.put("uri", "knowledge://" + entry.getKey());
            node.put("name", entry.getKey());
            node.put("mimeType", "text/markdown");
        }
        result.put("resultType", "complete");
        return result;
    }

    private ObjectNode readResource(String id, JsonNode params) {
        String uri = params.path("uri").asString("");
        String key = uri.startsWith("knowledge://") ? uri.substring("knowledge://".length()) : uri;
        String text = resources.get(key);
        if (text == null) {
            return JsonRpc.error(id, JsonRpc.INVALID_PARAMS,
                    "资源不存在: " + uri + "，可用: " + resources.keySet());
        }
        ObjectNode result = JsonNodeFactory.instance.objectNode();
        ObjectNode content = result.putArray("contents").addObject();
        content.put("uri", uri);
        content.put("mimeType", "text/markdown");
        content.put("text", text);
        result.put("resultType", "complete");
        return JsonRpc.result(id, result);
    }

    // ---------- prompts ----------

    private ObjectNode listPrompts() {
        ObjectNode result = JsonNodeFactory.instance.objectNode();
        var array = result.putArray("prompts");
        for (PromptTemplate prompt : prompts.values()) {
            ObjectNode node = array.addObject();
            node.put("name", prompt.name());
            node.put("description", prompt.description());
            var args = node.putArray("arguments");
            for (String argument : prompt.arguments()) {
                args.addObject().put("name", argument).put("required", true);
            }
        }
        result.put("resultType", "complete");
        return result;
    }

    private ObjectNode getPrompt(String id, JsonNode params) {
        String name = params.path("name").asString("");
        PromptTemplate prompt = prompts.get(name);
        if (prompt == null) {
            return JsonRpc.error(id, JsonRpc.INVALID_PARAMS,
                    "提示词不存在: " + name + "，可用: " + prompts.keySet());
        }
        Map<String, String> arguments = new LinkedHashMap<>();
        JsonNode given = params.path("arguments");
        for (String argument : prompt.arguments()) {
            String value = given.path(argument).asString("");
            if (value.isBlank()) {
                return JsonRpc.error(id, JsonRpc.INVALID_PARAMS, "缺少提示词参数: " + argument);
            }
            arguments.put(argument, value);
        }

        ObjectNode result = JsonNodeFactory.instance.objectNode();
        ObjectNode message = result.putArray("messages").addObject();
        message.put("role", "user");
        ObjectNode content = message.putObject("content");
        content.put("type", "text");
        content.put("text", prompt.renderer().apply(arguments));
        result.put("resultType", "complete");
        return JsonRpc.result(id, result);
    }

    public int toolCount() {
        return tools.all().size();
    }

    /** 便于 HTTP 层自检：当前暴露了哪些工具。 */
    public List<String> toolList() {
        return tools.names();
    }
}
