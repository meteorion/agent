package com.example.servicedesk.tools;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.servicedesk.devtools.MockLlmServer;
import com.example.servicedesk.llm.ToolCallingClient;
import com.example.servicedesk.mcp.McpHttpServer;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 2.7 的验收（M2）：一次回答串起三个 MCP 工具，且 Agent 侧没有业务实现。
 */
class McpToolBridgeTest {

    private McpHttpServer mcp;
    private MockLlmServer llm;

    @BeforeEach
    void setUp() throws Exception {
        mcp = McpHttpServer.start(0);
        llm = MockLlmServer.start(0);
    }

    @AfterEach
    void tearDown() {
        mcp.close();
        llm.close();
    }

    @Test
    @DisplayName("从远端拉取工具清单：四个工具全部进本地注册表")
    void bridgePullsRemoteTools() {
        ToolRegistry bridged = McpToolBridge.fromHttp(mcp.baseUrl(), "");

        assertThat(bridged.names()).containsExactly(
                "query_asset", "query_permission", "reset_vpn_password", "search_knowledge");
        assertThat(bridged.all().get(0).parameters()).containsKey("required");
    }

    @Test
    @DisplayName("执行经 MCP 转发：本地调用拿到远端结果")
    void bridgeExecutesThroughMcp() {
        ToolRegistry bridged = McpToolBridge.fromHttp(mcp.baseUrl(), "");

        String result = bridged.execute("query_asset", "{\"assetId\":\"NB-2041\"}");

        assertThat(result).contains("ThinkPad").contains("zhang.san");
    }

    @Test
    @DisplayName("协议错误被转成可读错误，让模型能纠错（不是抛异常）")
    void bridgeSurfacesProtocolError() {
        ToolRegistry bridged = McpToolBridge.fromHttp(mcp.baseUrl(), "");

        String result = bridged.execute("reset_vpn_password", "{\"userId\":\"zhang.san\"}");

        assertThat(result).startsWith("错误").contains("-32003").contains("ticket:write");
    }

    @Test
    @DisplayName("MRTR 被转成一句话：模型能读到「还缺审批人」而不是失败")
    void inputRequiredIsSurfacedToModel() {
        ToolRegistry bridged = McpToolBridge.fromHttp(mcp.baseUrl(), "dev-token");

        String result = bridged.execute("reset_vpn_password", "{\"userId\":\"zhang.san\"}");

        assertThat(result).contains("需要补充信息").contains("审批人").contains("requestState");
    }

    @Test
    @DisplayName("M2 验收：一次回答串起查资产 → 查权限 → 查步骤，共 3 个工具、2 轮")
    void endToEndUsesThreeTools() {
        ToolRegistry bridged = McpToolBridge.fromHttp(mcp.baseUrl(), "");
        ToolCallingClient agent = new ToolCallingClient(llm.baseUrl(), "mock-chat",
                "mock-key-not-needed", Duration.ofSeconds(5), bridged, 3);

        ToolCallingClient.ToolRun run = agent.complete(
                "帮我看看 zhang.san 的资产 NB-2041 和 vpn-reset 权限，然后给出重置步骤");

        List<String> used = run.invocations().stream().map(ToolCallingClient.Invocation::name).toList();
        assertThat(used).containsExactly("query_asset", "query_permission", "search_knowledge");
        assertThat(run.rounds()).isEqualTo(2);
        assertThat(run.content()).contains("ThinkPad").contains("vpn-reset").contains("分三步");
    }
}
