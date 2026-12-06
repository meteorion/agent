package com.example.servicedesk.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * 2.3 的验收：冷启动这件事，旧版必死、新版必活；跨调用状态必须外置。
 *
 * <p>断言都落在"换一个全新实例"上——这是有状态/无状态的唯一分水岭。
 */
class StatelessProtocolTest {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private static ObjectNode call(String id, String method) {
        ObjectNode request = JsonRpc.request(id, method);
        ((ObjectNode) request.get("params")).putObject("_meta")
                .put(JsonRpc.META_VERSION_KEY, StatelessMcpServer.VERSION);
        return request;
    }

    private static ObjectNode toolCall(String id, String name, String argumentsJson) {
        ObjectNode request = call(id, "tools/call");
        ObjectNode params = (ObjectNode) request.get("params");
        params.put("name", name);
        params.set("arguments", argumentsJson == null
                ? JsonNodeFactory.instance.objectNode()
                : MAPPER.readTree(argumentsJson));
        return request;
    }

    private static String text(JsonNode response) {
        return response.path("result").path("content").path(0).path("text").asString("");
    }

    @Test
    @DisplayName("旧版：Session 在 A 实例有效，换到冷启动的 B 实例立刻失效")
    void legacySessionDiesOnColdStart() {
        LegacySessionServer a = new LegacySessionServer();
        JsonNode init = a.handle(call("1", "initialize"));
        String sessionId = init.path("result").path("sessionId").asString();
        assertThat(sessionId).isNotBlank();

        ObjectNode onA = toolCall("2", "query_asset", null);
        ((ObjectNode) onA.get("params")).put("_sessionId", sessionId);
        assertThat(text(a.handle(onA))).contains("NB-2041");

        ObjectNode onB = toolCall("3", "query_asset", null);
        ((ObjectNode) onB.get("params")).put("_sessionId", sessionId);
        JsonNode response = new LegacySessionServer().handle(onB);

        assertThat(JsonRpc.isError(response)).isTrue();
        assertThat(JsonRpc.errorCode(response)).isEqualTo(JsonRpc.SESSION_REQUIRED);
        assertThat(JsonRpc.errorMessage(response)).contains("session not found");
    }

    @Test
    @DisplayName("新版：两个全新实例各处理一次同一请求，都不需要 Session")
    void statelessHandlesOnAnyInstance() {
        for (String label : new String[] {"B", "C"}) {
            JsonNode response = new StatelessMcpServer().handle(toolCall("1", "query_asset", null));
            assertThat(JsonRpc.isError(response)).as("%s 实例", label).isFalse();
            assertThat(text(response)).contains("无 Session");
        }
    }

    @Test
    @DisplayName("不带协议版本的请求会被拒绝，并提示先 discover")
    void missingVersionIsRejected() {
        ObjectNode noMeta = JsonRpc.request("1", "tools/call");
        ObjectNode params = (ObjectNode) noMeta.get("params");
        params.put("name", "query_asset");
        params.set("arguments", JsonNodeFactory.instance.objectNode());

        JsonNode response = new StatelessMcpServer().handle(noMeta);

        assertThat(JsonRpc.errorCode(response)).isEqualTo(JsonRpc.UNSUPPORTED_PROTOCOL_VERSION);
        assertThat(JsonRpc.errorMessage(response)).contains("server/discover");
    }

    @Test
    @DisplayName("server/discover 广播版本、能力与身份")
    void discoverBroadcastsCapabilities() {
        JsonNode result = new StatelessMcpServer()
                .handle(JsonRpc.request("1", "server/discover")).path("result");

        assertThat(result.path("protocolVersions").toString()).contains("2026-07-28").contains("2025-11-25");
        assertThat(result.path("capabilities").has("tools")).isTrue();
        assertThat(result.path("serverInfo").path("name").asString()).isEqualTo("servicedesk-assets");
    }

    @Test
    @DisplayName("server-minted handle：共享存储时跨实例可用")
    void handleSurvivesWithSharedStore() {
        Map<String, String> shared = StatelessMcpServer.newSharedStore();

        String handle = new StatelessMcpServer(shared)
                .handle(toolCall("1", "start_job", "{}")).path("result").path("handle").asString();
        assertThat(handle).isNotBlank();

        JsonNode response = new StatelessMcpServer(shared)
                .handle(toolCall("2", "get_job", "{\"handle\":\"" + handle + "\"}"));

        assertThat(text(response)).contains("running");
    }

    @Test
    @DisplayName("反例：handle 指向的状态若只在内存里，换实例就丢了")
    void handleLostWithoutSharedStore() {
        String handle = new StatelessMcpServer()
                .handle(toolCall("1", "start_job", "{}")).path("result").path("handle").asString();

        JsonNode response = new StatelessMcpServer()
                .handle(toolCall("2", "get_job", "{\"handle\":\"" + handle + "\"}"));

        assertThat(text(response)).contains("已失效");
    }
}
