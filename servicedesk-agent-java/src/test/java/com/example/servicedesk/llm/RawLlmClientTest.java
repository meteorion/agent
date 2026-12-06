package com.example.servicedesk.llm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.servicedesk.devtools.MockLlmServer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 1.3 的验收：裸 HTTP 能拿到内容、流式能逐片到达、错 key 会立刻失败。
 *
 * <p>整个测试不需要 API key、不需要外网——服务端是同一个 JVM 里的 mock。
 */
class RawLlmClientTest {

    private static MockLlmServer server;
    private static RawLlmClient client;

    @BeforeAll
    static void startServer() throws Exception {
        server = MockLlmServer.start(0);
        client = new RawLlmClient(server.baseUrl(), "mock-chat", "mock-key-not-needed",
                Duration.ofSeconds(5), 2.0, 8.0);
    }

    @AfterAll
    static void stopServer() {
        server.close();
    }

    @Test
    @DisplayName("非流式：拿到完整内容与用量，费用按 token 算出来")
    void completeReturnsContentAndUsage() {
        RawLlmClient.ChatResult result = client.complete("VPN 密码忘了怎么办？");

        assertThat(result.content()).isEqualTo(MockLlmServer.CANNED_ANSWER);
        assertThat(result.promptTokens()).isPositive();
        assertThat(result.completionTokens()).isPositive();
        assertThat(result.costCny()).isPositive();
        assertThat(result.streamed()).isFalse();
        // 2 元/百万输入 + 8 元/百万输出，一次约 ¥0.0007
        assertThat(result.costCny()).isLessThan(0.01);
    }

    @Test
    @DisplayName("流式：分多片到达，拼起来与非流式完全一致")
    void streamMatchesNonStream() {
        List<String> pieces = new ArrayList<>();
        RawLlmClient.ChatResult streamed = client.stream("VPN 密码忘了怎么办？", pieces::add);

        assertThat(pieces).hasSizeGreaterThan(5);                  // 确实是逐片，不是一次性
        assertThat(String.join("", pieces)).isEqualTo(streamed.content());
        assertThat(streamed.content()).isEqualTo(MockLlmServer.CANNED_ANSWER);
        assertThat(streamed.streamed()).isTrue();
        // 流式总耗时反而更长（mock 每片之间停 15ms），但它更早让用户看到东西
        assertThat(streamed.elapsedMillis()).isPositive();
    }

    @Test
    @DisplayName("错 key：服务端 401，客户端抛出带状态码的异常")
    void wrongKeyFailsFast() {
        RawLlmClient wrong = new RawLlmClient(server.baseUrl(), "mock-chat", "sk-wrong-key",
                Duration.ofSeconds(5), 2.0, 8.0);

        long start = System.nanoTime();
        assertThatThrownBy(() -> wrong.complete("VPN 密码忘了怎么办？"))
                .isInstanceOf(RawLlmClient.LlmCallException.class)
                .hasMessageContaining("401")
                .satisfies(e -> assertThat(((RawLlmClient.LlmCallException) e).statusCode()).isEqualTo(401));
        long elapsed = Duration.ofNanos(System.nanoTime() - start).toMillis();

        // 401 是"不可重试"的错误，必须立刻失败，而不是重试三次
        assertThat(elapsed).isLessThan(2000);
    }

    @Test
    @DisplayName("转义往返：引号/换行/中文都不破坏 JSON")
    void escapingRoundTrips() {
        String tricky = "他说\"你好\"\n\t第一行\\结尾 中文🙂";

        assertThat(RawLlmClient.unescape(RawLlmClient.escape(tricky))).isEqualTo(tricky);
    }
}
