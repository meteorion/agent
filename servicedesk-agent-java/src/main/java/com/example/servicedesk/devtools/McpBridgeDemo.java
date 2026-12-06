package com.example.servicedesk.devtools;

import com.example.servicedesk.llm.ToolCallingClient;
import com.example.servicedesk.mcp.McpHttpServer;
import com.example.servicedesk.tools.McpToolBridge;
import com.example.servicedesk.tools.ToolRegistry;
import java.time.Duration;
import java.util.List;

/**
 * 2.7 的演示（M2 验收）：Agent 完全不知道工具在远端。
 *
 * <p>链路：模型选工具 → 本地 ToolRegistry → 适配器 → HTTP → MCP Server。
 */
public final class McpBridgeDemo {

    private McpBridgeDemo() {
    }

    public static void main(String[] args) throws Exception {
        try (McpHttpServer server = McpHttpServer.start(0)) {
            System.out.println("MCP Server: " + server.baseUrl());

            // 匿名 token：只读能力，足够跑完三个只读工具
            ToolRegistry bridged = McpToolBridge.fromHttp(server.baseUrl(), "");
            System.out.println("从远端拉到的工具: " + bridged.names());

            // Agent 用的是"模型客户端"，工具却经适配器打到 MCP Server——两件事不混在一起
            try (MockLlmServer llm = MockLlmServer.start(0)) {
                ToolCallingClient agent = new ToolCallingClient(llm.baseUrl(), "mock-chat",
                        "mock-key-not-needed", Duration.ofSeconds(5), bridged, 3);

                String question = "帮我看看 zhang.san 的资产 NB-2041 和 vpn-reset 权限，然后给出重置步骤";
                System.out.println();
                System.out.println("问题: " + question);
                System.out.println("----------------------------------------");

                ToolCallingClient.ToolRun run = agent.complete(question);
                System.out.println("工具调用链:");
                for (ToolCallingClient.Invocation invocation : run.invocations()) {
                    System.out.printf("  [%d] %s(%s)%n      -> %s%n",
                            invocation.round(), invocation.name(), invocation.argumentsJson(),
                            abbreviate(invocation.result(), 70));
                }
                System.out.println("轮次: " + run.rounds() + "，工具数: " + run.invocations().size());
                System.out.println();
                System.out.println("最终回答: " + run.content());

                System.out.println();
                System.out.println("=== 验收判定 ===");
                List<String> used = run.invocations().stream()
                        .map(ToolCallingClient.Invocation::name).toList();
                boolean ok = used.containsAll(List.of("query_asset", "query_permission", "search_knowledge"));
                System.out.println("三个工具是否都被串起: " + ok);
                System.out.println("（工具执行全部经由 MCP Server 的 tools/call，Agent 侧没有任何业务实现）");
            }
        }
    }

    private static String abbreviate(String text, int max) {
        String flat = text.replace('\n', ' ');
        return flat.length() <= max ? flat : flat.substring(0, max) + "…";
    }
}
