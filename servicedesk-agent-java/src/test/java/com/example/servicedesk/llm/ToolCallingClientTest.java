package com.example.servicedesk.llm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.servicedesk.devtools.MockLlmServer;
import com.example.servicedesk.tools.ToolRegistry;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 2.1 的验收：模型能并列挑两个工具、结果能回喂、工具出错不炸整轮。
 */
class ToolCallingClientTest {

    private MockLlmServer server;
    private ToolRegistry registry;
    private ToolCallingClient client;

    @BeforeEach
    void setUp() throws Exception {
        server = MockLlmServer.start(0);
        registry = ToolRegistry.demoRegistry();
        client = new ToolCallingClient(server.baseUrl(), "mock-chat", "mock-key-not-needed",
                Duration.ofSeconds(5), registry, 3);
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    @Test
    @DisplayName("一句话两个诉求：同一轮并列调用两个工具，第二轮给出答复合成")
    void callsTwoToolsInOneRound() {
        ToolCallingClient.ToolRun run = client.complete(
                "帮我查一下资产 NB-2041，以及 zhang.san 有没有 vpn-reset 权限");

        assertThat(run.invocations()).hasSize(2);
        assertThat(run.invocations()).extracting(ToolCallingClient.Invocation::name)
                .containsExactly("query_asset", "query_permission");
        assertThat(run.invocations()).allSatisfy(inv -> assertThat(inv.round()).isEqualTo(1));
        assertThat(run.invocations().get(0).result()).contains("NB-2041").contains("zhang.san");
        assertThat(run.invocations().get(1).result()).contains("vpn-reset");

        assertThat(run.rounds()).isEqualTo(2);
        assertThat(run.content()).contains("查询完成").contains("vpn-reset");
        assertThat(run.promptTokens()).isPositive();
    }

    @Test
    @DisplayName("不需要工具时，模型直接回答，轮次为 1")
    void answersWithoutToolsWhenNotNeeded() {
        ToolCallingClient.ToolRun run = client.complete("VPN 密码忘了怎么办");

        assertThat(run.invocations()).isEmpty();
        assertThat(run.rounds()).isEqualTo(1);
        assertThat(run.content()).isNotBlank();
    }

    @Test
    @DisplayName("请求体里带上了完整的工具 schema（工具描述即 prompt）")
    void requestCarriesToolSchemas() {
        String preview = client.requestPreview("查资产");

        assertThat(preview).contains("\"tools\"");
        assertThat(preview).contains("query_asset").contains("query_permission");
        assertThat(preview).contains("assetId").contains("required");
        assertThat(preview).contains("\"tool_choice\":\"auto\"");
    }

    @Test
    @DisplayName("模型挑错工具：返回错误字符串而不是抛异常")
    void unknownToolReturnsErrorString() {
        String result = registry.execute("no_such_tool", "{}");

        assertThat(result).startsWith("错误").contains("no_such_tool");
        assertThat(result).contains("query_asset");
    }

    @Test
    @DisplayName("参数不是合法 JSON：给出可读错误，让模型自己纠错")
    void invalidArgumentsReturnsReadableError() {
        String result = registry.execute("query_asset", "{bad");

        assertThat(result).contains("参数不是合法 JSON");
    }

    @Test
    @DisplayName("轮次上限保护：只给 1 轮时，工具调用会被判超限而不是无限打转")
    void guardsAgainstEndlessToolLoop() {
        ToolCallingClient tight = new ToolCallingClient(server.baseUrl(), "mock-chat",
                "mock-key-not-needed", Duration.ofSeconds(5), registry, 1);

        assertThatThrownBy(() -> tight.complete("查资产 NB-2041 和权限"))
                .isInstanceOf(LlmFailure.Fatal.class)
                .hasMessageContaining("轮次超过上限");
    }
}
