package com.example.servicedesk.devtools;

import com.example.servicedesk.mcp.JsonRpc;
import com.example.servicedesk.mcp.LegacySessionServer;
import com.example.servicedesk.mcp.StatelessMcpServer;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * 2.3 的演示：同一组操作，在"有状态旧版"和"无状态新版"下的两种命运。
 *
 * <p>关键判据不是"能不能调通"，而是**换一个全新实例之后还能不能调通**。
 */
public final class StatelessDemo {

    private StatelessDemo() {
    }

    public static void main(String[] args) {
        legacy();
        stateless();
        serverMintedHandle();
    }

    private static void legacy() {
        System.out.println("=== ① 旧版：initialize 建 Session，然后调工具 ===");
        LegacySessionServer instanceA = new LegacySessionServer();

        ObjectNode init = JsonRpc.request("1", "initialize");
        JsonNode initResp = instanceA.handle(init);
        String sessionId = initResp.path("result").path("sessionId").asString();
        System.out.println("initialize -> protocolVersion=" + initResp.path("result").path("protocolVersion").asString()
                + ", sessionId=" + sessionId);

        ObjectNode call = toolCall("2", "query_asset", null);
        ((ObjectNode) call.get("params")).put("_sessionId", sessionId);
        System.out.println("A 实例 tools/call -> " + text(instanceA.handle(call)));

        System.out.println();
        System.out.println("--- 现在模拟冷启动：请求落到一个全新实例 B ---");
        LegacySessionServer instanceB = new LegacySessionServer();
        ObjectNode call2 = toolCall("3", "query_asset", null);
        ((ObjectNode) call2.get("params")).put("_sessionId", sessionId);
        JsonNode resp = instanceB.handle(call2);
        System.out.println("B 实例 tools/call -> " + summarize(resp));
        System.out.println("结论：Session 长在实例内存里，实例一换就认不出你了。");
        System.out.println();
    }

    private static void stateless() {
        System.out.println("=== ② 新版：没有握手、没有 Session，直接带版本调 ===");
        StatelessMcpServer instanceA = new StatelessMcpServer();

        JsonNode discover = instanceA.handle(JsonRpc.request("1", "server/discover"));
        System.out.println("server/discover -> protocolVersions="
                + discover.path("result").path("protocolVersions")
                + ", serverInfo.name=" + discover.path("result").path("serverInfo").path("name").asString());

        System.out.println();
        System.out.println("--- 冷启动：两个全新实例，各自独立处理同一个请求 ---");
        for (String label : new String[] {"B", "C"}) {
            StatelessMcpServer fresh = new StatelessMcpServer();
            JsonNode resp = fresh.handle(withMeta(toolCall("2", "query_asset", null)));
            System.out.printf("%s 实例 tools/call -> %s%n", label, text(resp));
        }
        System.out.println("结论：无状态 = 每个请求自带版本，任何实例都能处理。");
        System.out.println();
    }

    private static void serverMintedHandle() {
        System.out.println("=== ③ 跨调用状态：server-minted handle（必须外置）===");
        Map<String, String> sharedStore = StatelessMcpServer.newSharedStore();

        StatelessMcpServer instanceA = new StatelessMcpServer(sharedStore);
        JsonNode startResp = instanceA.handle(withMeta(toolCall("1", "start_job", "{}")));
        String handle = startResp.path("result").path("handle").asString();
        System.out.println("A 实例 start_job -> " + text(startResp) + "（handle=" + handle + "）");

        StatelessMcpServer instanceB = new StatelessMcpServer(sharedStore);
        System.out.println("B 实例 get_job(handle) -> "
                + text(instanceB.handle(withMeta(toolCall("2", "get_job", "{\"handle\":\"" + handle + "\"}")))));

        System.out.println();
        System.out.println("--- 反例：状态放在实例内存里（不共享存储）---");
        StatelessMcpServer isolated = new StatelessMcpServer();
        System.out.println("孤立实例 get_job(handle) -> "
                + text(isolated.handle(withMeta(toolCall("3", "get_job", "{\"handle\":\"" + handle + "\"}")))));
        System.out.println("结论：无状态协议 ≠ 无状态业务。业务状态必须放外部存储，handle 只是它的钥匙。");
        System.out.println();
    }

    private static ObjectNode toolCall(String id, String name, String argumentsJson) {
        ObjectNode request = JsonRpc.request(id, "tools/call");
        ObjectNode params = (ObjectNode) request.path("params");
        params.put("name", name);
        params.set("arguments", argumentsJson == null || argumentsJson.isBlank()
                ? JsonNodeFactory.instance.objectNode()
                : MAPPER.readTree(argumentsJson));
        return request;
    }

    private static final tools.jackson.databind.json.JsonMapper MAPPER =
            tools.jackson.databind.json.JsonMapper.builder().build();

    private static ObjectNode withMeta(ObjectNode request) {
        ObjectNode params = (ObjectNode) request.path("params");
        ObjectNode meta = params.putObject("_meta");
        meta.put(JsonRpc.META_VERSION_KEY, StatelessMcpServer.VERSION);
        ObjectNode capabilities = meta.putObject(JsonRpc.META_CAPABILITIES_KEY);
        capabilities.putObject("tools");
        return request;
    }

    private static String text(JsonNode response) {
        if (JsonRpc.isError(response)) {
            return "错误(" + JsonRpc.errorCode(response) + "): " + JsonRpc.errorMessage(response);
        }
        return response.path("result").path("content").path(0).path("text").asString("");
    }

    private static String summarize(JsonNode response) {
        return JsonRpc.isError(response)
                ? "错误(" + JsonRpc.errorCode(response) + "): " + JsonRpc.errorMessage(response)
                : text(response);
    }
}
