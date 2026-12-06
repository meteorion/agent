package com.example.servicedesk.devtools;

import com.example.servicedesk.llm.LlmFailure;
import com.example.servicedesk.llm.RawLlmClient;
import com.example.servicedesk.llm.ResilientLlmClient;
import java.time.Duration;

/**
 * 1.5 的演示：四种故障，四种命运。
 *
 * <p>故障由 {@link MockLlmServer} 注入，完全确定性——所以这些输出可以写进文档当作验收标准。
 */
public final class ResilientDemo {

    private ResilientDemo() {
    }

    public static void main(String[] args) throws Exception {
        try (MockLlmServer server = MockLlmServer.start(0)) {
            RawLlmClient raw = new RawLlmClient(server.baseUrl(), "mock-chat", "mock-key-not-needed",
                    Duration.ofMillis(300), 2.0, 8.0);
            ResilientLlmClient client = new ResilientLlmClient(raw, 3, Duration.ofMillis(100), Duration.ofMillis(400));

            System.out.println("=== ① 500 连续失败 2 次，第 3 次成功 ===");
            server.failNext(500, 2);
            report(client.complete("VPN 密码忘了怎么办？"));

            System.out.println();
            System.out.println("=== ② 429 一直失败：重试耗尽后抛出 ===");
            server.failNext(429, 99);
            reportFailure(() -> client.complete("VPN 密码忘了怎么办？"));

            System.out.println();
            System.out.println("=== ③ 401：第一次就停，不重试 ===");
            server.clearFaults();
            server.failNext(401, 1);
            reportFailure(() -> client.complete("VPN 密码忘了怎么办？"));

            System.out.println();
            System.out.println("=== ④ 402：钱的问题，机器不该重试 ===");
            server.failNext(402, 1);
            reportFailure(() -> client.complete("VPN 密码忘了怎么办？"));

            System.out.println();
            System.out.println("=== ⑤ 超时：服务端 600ms，客户端只等 300ms ===");
            server.clearFaults();
            server.delayNext(600);
            reportFailure(() -> client.complete("VPN 密码忘了怎么办？"));
            server.clearFaults();

            System.out.println();
            System.out.println("=== ⑥ 退避时间序列（含抖动）===");
            for (int attempt = 1; attempt <= 4; attempt++) {
                System.out.printf("第 %d 次失败后等待: %d ms%n",
                        attempt, client.backoff(attempt).toMillis());
            }
        }
    }

    private static void report(ResilientLlmClient.Outcome outcome) {
        for (String line : outcome.timeline()) {
            System.out.println("  " + line);
        }
        System.out.printf("结果: 成功，共 %d 次尝试，总耗时 %d ms%n",
                outcome.attempts(), outcome.elapsedMillis());
        System.out.println("内容: " + outcome.result().content().substring(0, 24) + "…");
    }

    private static void reportFailure(Runnable action) {
        long start = System.nanoTime();
        try {
            action.run();
            System.out.println("不应该走到这里");
        } catch (LlmFailure failure) {
            var pattern = switch (failure) {
                case LlmFailure.Retryable ignored -> "可重试";
                case LlmFailure.NeedsHuman ignored -> "需人工";
                case LlmFailure.Fatal ignored -> "不可重试";
            };
            System.out.printf("抛出: %s / %s / status=%d%n",
                    failure.getClass().getSimpleName(), pattern, failure.statusCode());
            System.out.println("原因: " + failure.getMessage());
            System.out.printf("总耗时: %d ms（含退避等待）%n", Duration.ofNanos(System.nanoTime() - start).toMillis());
        }
    }
}
