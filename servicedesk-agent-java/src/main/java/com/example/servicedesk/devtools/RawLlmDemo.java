package com.example.servicedesk.devtools;

import com.example.servicedesk.llm.RawLlmClient;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 1.3 的命令行演示：非流式、流式、失败路径各跑一次。
 *
 * <p>用 {@code System.out} 而不是 SLF4J，是为了让它能脱离 Spring 容器、
 * 用 {@code java -cp target/classes ...} 直接跑——本节的主题就是"不借任何东西"。
 */
public final class RawLlmDemo {

    private static final double INPUT_PRICE = 2.0;    // ¥ / 百万 token（虚构）
    private static final double OUTPUT_PRICE = 8.0;   // ¥ / 百万 token（虚构）

    private RawLlmDemo() {
    }

    public static void main(String[] args) throws Exception {
        String question = "VPN 密码忘了怎么办？";

        try (MockLlmServer server = MockLlmServer.start(0)) {
            System.out.println("mock 服务端: " + server.baseUrl());
            RawLlmClient client = new RawLlmClient(server.baseUrl(), "mock-chat",
                    "mock-key-not-needed", Duration.ofSeconds(5), INPUT_PRICE, OUTPUT_PRICE);

            System.out.println();
            System.out.println("=== ① 非流式（一次性等完整回答） ===");
            RawLlmClient.ChatResult plain = client.complete(question);
            System.out.println("内容 : " + plain.content());
            System.out.printf("用量 : prompt=%d, completion=%d, 合计=%d tokens%n",
                    plain.promptTokens(), plain.completionTokens(),
                    plain.promptTokens() + plain.completionTokens());
            System.out.printf("耗时 : %d ms（这段时间里什么都看不到）%n", plain.elapsedMillis());
            System.out.printf("费用 : ¥%.6f%n", plain.costCny());

            System.out.println();
            System.out.println("=== ② 流式（边生成边显示） ===");
            AtomicLong firstTokenAt = new AtomicLong(0);
            long start = System.nanoTime();
            RawLlmClient.ChatResult streamed = client.stream(question, piece -> {
                firstTokenAt.compareAndSet(0, System.nanoTime());
                System.out.print(piece);
            });
            System.out.println();
            long ttft = Duration.ofNanos(firstTokenAt.get() - start).toMillis();
            System.out.printf("首字延迟: %d ms（用户第一次看到东西的时间）%n", ttft);
            System.out.printf("总耗时  : %d ms%n", streamed.elapsedMillis());
            System.out.printf("用量    : prompt=%d, completion=%d, 合计=%d tokens%n",
                    streamed.promptTokens(), streamed.completionTokens(),
                    streamed.promptTokens() + streamed.completionTokens());
            System.out.printf("费用    : ¥%.6f%n", streamed.costCny());
            System.out.printf("一致性  : 流式拼接结果与非流式相同 = %s%n",
                    streamed.content().equals(plain.content()));

            System.out.println();
            System.out.println("=== ③ 失败路径（错 key，服务端回 401） ===");
            RawLlmClient wrongKey = new RawLlmClient(server.baseUrl(), "mock-chat",
                    "sk-wrong-key", Duration.ofSeconds(5), INPUT_PRICE, OUTPUT_PRICE);
            try {
                wrongKey.complete(question);
                System.out.println("不应该走到这里");
            } catch (RawLlmClient.LlmCallException e) {
                System.out.println("捕获到: " + e.getClass().getSimpleName());
                System.out.println("状态码: " + e.statusCode());
                System.out.println("消息  : " + e.getMessage());
            }
        }
    }
}
