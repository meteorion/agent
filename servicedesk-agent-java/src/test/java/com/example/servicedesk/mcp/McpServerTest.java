package com.example.servicedesk.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.servicedesk.tools.ToolRegistry;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * 2.4 的验收：discover 能广播、三原语都能用、两次独立请求都不需要握手。
 */
class McpServerTest {

    private static McpServer newServer() {
        return new McpServer(ToolRegistry.demoRegistry(), McpStdioServer.knowledge(), McpStdioServer.prompts());
    }

    private static ObjectNode request(String id, String method) {
        ObjectNode node = JsonRpc.request(id, method);
        ((ObjectNode) node.get("params")).putObject("_meta")
                .put(JsonRpc.META_VERSION_KEY, McpServer.VERSION);
        return node;
    }

    private static ObjectNode callTool(String name, Map<String, Object> arguments) {
        ObjectNode request = request("1", "tools/call");
        ObjectNode params = (ObjectNode) request.get("params");
        params.put("name", name);
        ObjectNode args = params.putObject("arguments");
        arguments.forEach((key, value) -> args.set(key, JsonNodeFactory.instance.pojoNode(value)));
        return request;
    }

    @Test
    @DisplayName("server/discover：广播版本、三原语能力与身份")
    void discoverWorks() {
        JsonNode result = newServer().handle(JsonRpc.request("1", "server/discover")).path("result");

        assertThat(result.path("protocolVersions").path(0).asString()).isEqualTo(McpServer.VERSION);
        assertThat(result.path("capabilities").has("tools")).isTrue();
        assertThat(result.path("capabilities").has("resources")).isTrue();
        assertThat(result.path("capabilities").has("prompts")).isTrue();
        assertThat(result.path("serverInfo").path("name").asString()).isEqualTo("servicedesk-mcp");
        assertThat(result.path("resultType").asString()).isEqualTo("complete");
    }

    @Test
    @DisplayName("tools/list：每条工具都带 inputSchema（否则模型没法填参数）")
    void toolsListCarriesSchema() {
        JsonNode tools = newServer().handle(request("1", "tools/list")).path("result").path("tools");

        assertThat(tools.size()).isEqualTo(4);
        assertThat(tools.path(0).path("name").asString()).isEqualTo("query_asset");
        assertThat(tools.path(0).path("inputSchema").path("required").toString()).contains("assetId");
    }

    @Test
    @DisplayName("两次独立调用（不同实例、无握手）得到同样结果")
    void twoIndependentCallsNeedNoHandshake() {
        ObjectNode call = callTool("query_asset", Map.of("assetId", "NB-2041"));

        String first = newServer().handle(call).path("result").path("content").path(0).path("text").asString();
        String second = newServer().handle(call).path("result").path("content").path(0).path("text").asString();

        assertThat(first).contains("NB-2041");
        assertThat(second).isEqualTo(first);
    }

    @Test
    @DisplayName("resources/read：按 uri 返回 Markdown 正文")
    void readResource() {
        ObjectNode read = request("1", "resources/read");
        ((ObjectNode) read.get("params")).put("uri", "knowledge://vpn.md");

        JsonNode contents = newServer().handle(read).path("result").path("contents");

        assertThat(contents.path(0).path("mimeType").asString()).isEqualTo("text/markdown");
        assertThat(contents.path(0).path("text").asString()).contains("691");
    }

    @Test
    @DisplayName("prompts/get：参数缺失时报 -32602，而不是编一个默认值")
    void promptRequiresArguments() {
        ObjectNode get = request("1", "prompts/get");
        ((ObjectNode) get.get("params")).put("name", "ticket-triage");

        JsonNode response = newServer().handle(get);

        assertThat(JsonRpc.isError(response)).isTrue();
        assertThat(JsonRpc.errorCode(response)).isEqualTo(JsonRpc.INVALID_PARAMS);
        assertThat(JsonRpc.errorMessage(response)).contains("description");
    }

    @Test
    @DisplayName("未知工具：错误里列出可用工具，便于模型自我纠正")
    void unknownToolListsAlternatives() {
        ObjectNode call = callTool("query_assets", Map.of("assetId", "X"));

        JsonNode response = newServer().handle(call);

        assertThat(JsonRpc.errorCode(response)).isEqualTo(JsonRpc.INVALID_PARAMS);
        assertThat(JsonRpc.errorMessage(response)).contains("query_asset");
    }

    @Test
    @DisplayName("版本不匹配：-32001，且消息指明需要的版本")
    void versionMismatchRejected() {
        ObjectNode request = JsonRpc.request("1", "tools/list");
        ((ObjectNode) request.get("params")).putObject("_meta")
                .put(JsonRpc.META_VERSION_KEY, "2025-11-25");

        JsonNode response = newServer().handle(request);

        assertThat(JsonRpc.errorCode(response)).isEqualTo(JsonRpc.UNSUPPORTED_PROTOCOL_VERSION);
        assertThat(JsonRpc.errorMessage(response)).contains("2026-07-28").contains("2025-11-25");
    }

    @Test
    @DisplayName("stdio 单行处理：BOM 开头的行也能解析（管道陷阱）")
    void stdioToleratesBom() {
        String line = "\uFEFF" + "{\"jsonrpc\":\"2.0\",\"id\":\"1\",\"method\":\"server/discover\"}";

        String response = McpStdioServer.handleLine(newServer(), line);

        assertThat(response).contains("protocolVersions").doesNotContain("PARSE_ERROR");
    }

    @Test
    @DisplayName("stdio 单行处理：非 JSON 返回 -32700 而不是崩掉")
    void stdioHandlesGarbage() {
        String response = McpStdioServer.handleLine(newServer(), "not json");

        assertThat(response).contains("-32700");
    }

    @Test
    @DisplayName("三个原语都能列出（工具 4 个、资源 2 个、提示词 1 个）")
    void allPrimitivesAreListed() {
        McpServer server = newServer();

        assertThat(server.handle(request("1", "tools/list")).path("result").path("tools").size()).isEqualTo(4);
        assertThat(server.handle(request("2", "resources/list")).path("result").path("resources").size()).isEqualTo(2);
        assertThat(server.handle(request("3", "prompts/list")).path("result").path("prompts").size()).isEqualTo(1);

        List<String> promptNames = List.of(
                server.handle(request("4", "prompts/list")).path("result").path("prompts").path(0).path("name").asString());
        assertThat(promptNames).containsExactly("ticket-triage");
    }
}


