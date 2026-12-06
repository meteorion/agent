package com.example.servicedesk.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 2.5 的验收：HTTP 一元调用无 Session、并发互不干扰、订阅走一条流、实例可独立生灭。
 */
class McpHttpServerTest {

    private McpHttpServer instanceA;
    private McpHttpServer instanceB;
    private final McpHttpClient client = new McpHttpClient();

    @BeforeEach
    void setUp() throws Exception {
        instanceA = McpHttpServer.start(0);
        instanceB = McpHttpServer.start(0);
    }

    @AfterEach
    void tearDown() {
        instanceA.close();
        if (!instanceB.baseUrl().isEmpty()) {
            instanceB.close();
        }
    }

    @Test
    @DisplayName("HTTP 一元调用：POST 一条 JSON-RPC 就拿到结果")
    void unaryCallWorks() {
        McpHttpClient.Reply reply = client.post(instanceA.baseUrl(),
                McpHttpServer.toolCall("1", "query_asset", Map.of("assetId", "NB-2041")).toString());

        assertThat(reply.status()).isEqualTo(200);
        assertThat(reply.body()).contains("ThinkPad").contains("\"resultType\":\"complete\"");
    }

    @Test
    @DisplayName("响应里没有 Mcp-Session-Id——协议级 Session 确实没了")
    void noSessionHeader() {
        McpHttpClient.Reply reply = client.post(instanceA.baseUrl(),
                McpHttpServer.toolCall("1", "query_asset", Map.of("assetId", "NB-2041")).toString());

        assertThat(reply.hasSessionHeader()).isFalse();
    }

    @Test
    @DisplayName("8 个并发请求交替打到两个实例：每个响应都对得上自己的参数")
    void concurrentRequestsDoNotInterfere() throws Exception {
        List<Callable<Boolean>> tasks = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            final int index = i;
            final McpHttpServer target = (i % 2 == 0) ? instanceA : instanceB;
            final String assetId = (i % 2 == 0) ? "NB-2041" : "NB-9999";
            tasks.add(() -> {
                McpHttpClient.Reply reply = client.post(target.baseUrl(),
                        McpHttpServer.toolCall("c" + index, "query_asset", Map.of("assetId", assetId)).toString());
                boolean expectFound = "NB-2041".equals(assetId);
                boolean found = reply.body().contains("ThinkPad");
                return reply.status() == 200 && expectFound == found;
            });
        }

        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            long succeeded = pool.invokeAll(tasks).stream().filter(f -> {
                try {
                    return f.get();
                } catch (Exception e) {
                    return false;
                }
            }).count();
            assertThat(succeeded).as("8 个并发请求都应成功且无串扰").isEqualTo(8);
        }
    }

    @Test
    @DisplayName("subscriptions/listen：一条响应流推 3 帧通知")
    void listenStreamsFrames() {
        McpHttpClient.Reply reply = client.post(instanceA.baseUrl(),
                McpHttpServer.unaryCall("sub-1", "subscriptions/listen", null).toString());

        String[] frames = reply.body().split("\n\n");
        assertThat(frames).hasSize(3);
        assertThat(reply.body()).contains("notifications/resources/updated");
        assertThat(reply.body()).contains("event: message");
    }

    @Test
    @DisplayName("缺 _meta 版本：仍然是 JSON-RPC 错误 -32001，而不是 HTTP 500")
    void missingVersionReturnsProtocolError() {
        String body = """
                {"jsonrpc":"2.0","id":"9","method":"tools/list","params":{}}
                """.strip();

        McpHttpClient.Reply reply = client.post(instanceA.baseUrl(), body);

        assertThat(reply.status()).isEqualTo(200);
        assertThat(reply.body()).contains("-32001");
    }

    @Test
    @DisplayName("一个实例关掉，另一个继续服务（无共享会话）")
    void peerShutdownDoesNotAffectOther() {
        instanceA.close();

        McpHttpClient.Reply reply = client.post(instanceB.baseUrl(),
                McpHttpServer.toolCall("2", "query_permission",
                        Map.of("userId", "zhang.san", "role", "vpn-reset")).toString());

        assertThat(reply.ok()).isTrue();
        assertThat(reply.body()).contains("vpn-reset");
    }
}
