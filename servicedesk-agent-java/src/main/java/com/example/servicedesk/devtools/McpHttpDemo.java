package com.example.servicedesk.devtools;

import com.example.servicedesk.mcp.McpHttpClient;
import com.example.servicedesk.mcp.McpHttpServer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * 2.5 的演示：HTTP 一元调用、并发打到两个实例、订阅流。
 *
 * <p>要证明的只有一件事：**并发请求互相不影响，且两个实例都能独立服务**。
 */
public final class McpHttpDemo {

    private McpHttpDemo() {
    }

    public static void main(String[] args) throws Exception {
        try (McpHttpServer instanceA = McpHttpServer.start(0);
             McpHttpServer instanceB = McpHttpServer.start(0)) {

            System.out.printf("实例 A: %s（工具 %s）%n", instanceA.baseUrl(), instanceA.toolNames());
            System.out.printf("实例 B: %s（工具 %s）%n", instanceB.baseUrl(), instanceB.toolNames());

            McpHttpClient client = new McpHttpClient();

            System.out.println();
            System.out.println("=== ① 一元调用（无 Session）===");
            McpHttpClient.Reply reply = client.post(instanceA.baseUrl(),
                    McpHttpServer.toolCall("1", "query_asset", Map.of("assetId", "NB-2041")).toString());
            System.out.println("A/B 同一请求 -> status=" + reply.status()
                    + ", 有 Mcp-Session-Id=" + reply.hasSessionHeader());
            System.out.println("响应: " + abbreviate(reply.body(), 140));

            System.out.println();
            System.out.println("=== ② 8 个并发请求，交替打到 A/B 两个实例 ===");
            List<Callable<String>> tasks = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                final int index = i;
                final McpHttpServer target = (i % 2 == 0) ? instanceA : instanceB;
                final String assetId = (i % 2 == 0) ? "NB-2041" : "NB-9999";
                tasks.add(() -> {
                    McpHttpClient.Reply r = client.post(target.baseUrl(),
                            McpHttpServer.toolCall("c" + index, "query_asset", Map.of("assetId", assetId)).toString());
                    boolean expectFound = "NB-2041".equals(assetId);
                    boolean found = r.body().contains("ThinkPad");
                    boolean crossTalk = expectFound != found;
                    return "%s -> status=%d, 结果符合预期=%s%s".formatted(
                            assetId, r.status(), !crossTalk, crossTalk ? "  ← 串了！" : "");
                });
            }
            try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
                List<Future<String>> futures = pool.invokeAll(tasks);
                for (Future<String> future : futures) {
                    System.out.println("  " + future.get());
                }
            }

            System.out.println();
            System.out.println("=== ③ 订阅流（subscriptions/listen）===");
            McpHttpClient.Reply stream = client.post(instanceA.baseUrl(),
                    McpHttpServer.unaryCall("sub-1", "subscriptions/listen", null).toString());
            String[] frames = stream.body().split("\n\n");
            System.out.println("帧数: " + frames.length + "，Content-Type 由服务端设为 text/event-stream");
            for (String frame : frames) {
                System.out.println("  " + abbreviate(frame, 110));
            }

            System.out.println();
            System.out.println("=== ④ 冷启动：关掉 A，B 独立继续服务 ===");
            instanceA.close();
            McpHttpClient.Reply afterClose = client.post(instanceB.baseUrl(),
                    McpHttpServer.toolCall("2", "query_permission",
                            Map.of("userId", "zhang.san", "role", "vpn-reset")).toString());
            System.out.println("B 仍然可用: " + afterClose.ok());
            System.out.println("响应: " + abbreviate(afterClose.body(), 140));
        }
    }

    private static String abbreviate(String text, int max) {
        String flat = text.replace('\n', ' ');
        return flat.length() <= max ? flat : flat.substring(0, max) + "…";
    }
}
