package com.example.servicedesk.mcp;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * 新版（2026-07-28）的无状态 Server 模型。
 *
 * <p>三条硬规则：
 * <ol>
 *   <li><b>没有 initialize / 没有 Session</b>：每个请求自带协议版本与客户端能力（在 `_meta` 里）；</li>
 *   <li><b>必须实现 server/discover</b>：广播版本、能力、身份，供客户端做前置协商；</li>
 *   <li><b>跨调用状态用"服务端签发的 handle"</b>，作为普通工具参数传入——状态本身必须放在外部存储，
 *       不能指望实例内存（否则一样死在冷启动上）。</li>
 * </ol>
 */
public final class StatelessMcpServer {

    public static final String VERSION = "2026-07-28";

    /** 外置状态：可以是 Redis / 数据库；这里用注入的共享 Map 模拟。传空 Map 就等于"全新实例且无共享存储"。 */
    private final Map<String, String> jobStore;

    public StatelessMcpServer() {
        this(new ConcurrentHashMap<>());
    }

    public StatelessMcpServer(Map<String, String> jobStore) {
        this.jobStore = jobStore;
    }

    public ObjectNode handle(JsonNode request) {
        String id = JsonRpc.id(request);
        String method = JsonRpc.method(request);

        // server/discover 不需要版本协商，它本身就是用来协商的
        if ("server/discover".equals(method)) {
            ObjectNode result = JsonNodeFactory.instance.objectNode();
            result.putArray("protocolVersions").add(VERSION).add("2025-11-25");
            ObjectNode capabilities = result.putObject("capabilities");
            capabilities.putObject("tools");
            capabilities.putObject("resources");
            capabilities.putObject("prompts");
            ObjectNode serverInfo = result.putObject("serverInfo");
            serverInfo.put("name", "servicedesk-assets");
            serverInfo.put("version", "0.1.0");
            return JsonRpc.result(id, result);
        }

        String version = JsonRpc.protocolVersion(request);
        if (!VERSION.equals(version)) {
            return JsonRpc.error(id, JsonRpc.UNSUPPORTED_PROTOCOL_VERSION,
                    "UnsupportedProtocolVersionError: 支持 " + VERSION + "，收到 "
                            + (version.isBlank() ? "（缺失）" : version) + "。请先调用 server/discover 协商。");
        }

        return switch (method) {
            case "tools/list" -> listTools(id);
            case "tools/call" -> callTool(id, JsonRpc.params(request));
            default -> JsonRpc.error(id, JsonRpc.METHOD_NOT_FOUND, "未知方法: " + method);
        };
    }

    private ObjectNode listTools(String id) {
        ObjectNode result = JsonNodeFactory.instance.objectNode();
        var tools = result.putArray("tools");
        tools.addObject().put("name", "query_asset").put("description", "查询资产台账（只读、无状态）");
        tools.addObject().put("name", "start_job").put("description", "发起一次批量任务，返回 handle");
        tools.addObject().put("name", "get_job").put("description", "用 handle 查询任务进度");
        return JsonRpc.result(id, result);
    }

    private ObjectNode callTool(String id, JsonNode params) {
        String name = params.path("name").asString("");
        JsonNode arguments = params.path("arguments");

        ObjectNode result = JsonNodeFactory.instance.objectNode();
        var content = result.putArray("content");

        switch (name) {
            case "query_asset" -> content.addObject()
                    .put("type", "text")
                    .put("text", "资产 NB-2041：归属 zhang.san（无 Session，直接可调）");
            case "start_job" -> {
                String handle = "job-" + (1_000 + jobStore.size());
                jobStore.put(handle, "running");
                content.addObject().put("type", "text").put("text", "已受理，handle=" + handle);
                // 注意：handle 是**返回值的一部分**，不是协议头里的 Session
                result.put("handle", handle);
            }
            case "get_job" -> {
                String handle = arguments.path("handle").asString("");
                String state = jobStore.get(handle);
                content.addObject().put("type", "text").put("text",
                        state == null ? "handle " + handle + " 已失效或不存在" : "任务 " + handle + " 状态: " + state);
            }
            default -> {
                return JsonRpc.error(id, JsonRpc.INVALID_PARAMS, "未知工具: " + name);
            }
        }

        result.put("resultType", "complete");
        return JsonRpc.result(id, result);
    }

    public int jobCount() {
        return jobStore.size();
    }

    /** 便于演示：新建一个"共享存储"的实例池。 */
    public static Map<String, String> newSharedStore() {
        return new HashMap<>();
    }
}
