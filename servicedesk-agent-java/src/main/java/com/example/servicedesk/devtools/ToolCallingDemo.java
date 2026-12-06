package com.example.servicedesk.devtools;

import com.example.servicedesk.llm.ToolCallingClient;
import com.example.servicedesk.tools.ToolRegistry;
import java.time.Duration;

/**
 * 2.1 的演示：一句话里两个诉求，模型自己挑两个工具并列调用，再把结果合成答复。
 */
public final class ToolCallingDemo {

    private ToolCallingDemo() {
    }

    public static void main(String[] args) throws Exception {
        ToolRegistry registry = ToolRegistry.demoRegistry();

        try (MockLlmServer server = MockLlmServer.start(0)) {
            ToolCallingClient client = new ToolCallingClient(server.baseUrl(), "mock-chat",
                    "mock-key-not-needed", Duration.ofSeconds(5), registry, 3);

            System.out.println("注册的工具: " + registry.names());
            System.out.println();

            System.out.println("=== ① 需要工具：一句话里同时问资产与权限 ===");
            ask(client, "帮我查一下资产 NB-2041，以及 zhang.san 有没有 vpn-reset 权限");

            System.out.println();
            System.out.println("=== ② 不需要工具：模型直接回答 ===");
            ask(client, "VPN 密码忘了怎么办");

            System.out.println();
            System.out.println("=== ③ 工具名不存在（模拟模型挑错工具）===");
            System.out.println("execute(no_such_tool) -> " + registry.execute("no_such_tool", "{}"));

            System.out.println();
            System.out.println("=== ④ 参数不是合法 JSON（模拟模型把参数拼坏）===");
            System.out.println("execute(query_asset, \"{bad\") -> "
                    + registry.execute("query_asset", "{bad"));
        }
    }

    private static void ask(ToolCallingClient client, String question) {
        ToolCallingClient.ToolRun run = client.complete(question);
        System.out.println("问题   : " + question);
        if (run.invocations().isEmpty()) {
            System.out.println("工具   : （没有调用任何工具）");
        } else {
            System.out.println("工具调用:");
            for (ToolCallingClient.Invocation invocation : run.invocations()) {
                System.out.printf("  第%d轮 %s(%s)%n    -> %s%n",
                        invocation.round(), invocation.name(),
                        invocation.argumentsJson(), invocation.result());
            }
        }
        System.out.println("轮次   : " + run.rounds());
        System.out.printf("token  : prompt=%d completion=%d%n", run.promptTokens(), run.completionTokens());
        System.out.println("回答   : " + run.content());
    }
}
