package com.example.servicedesk.llm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.servicedesk.devtools.MockLlmServer;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 1.5 的验收：可重试的会重试、不可重试的立刻停、退避有上限。
 *
 * <p><b>为什么每个用例都新建一个 server</b>：本类的替身是单线程分发的。
 * 超时用例会"放弃"几个还在服务端排队的请求，它们之后仍会逐个跑完——
 * 如果和其他用例共用同一个 server，这些迟到的请求会消耗掉下一个用例注入的故障。
 * 这个坑我真实踩过：单独跑全过，一起跑就有 2 个用例互相污染。
 */
class ResilientLlmClientTest {

    private MockLlmServer server;
    private ResilientLlmClient client;

    @BeforeEach
    void startServer() throws Exception {
        server = MockLlmServer.start(0);
        RawLlmClient raw = new RawLlmClient(server.baseUrl(), "mock-chat", "mock-key-not-needed",
                Duration.ofMillis(300), 2.0, 8.0);
        client = new ResilientLlmClient(raw, 3, Duration.ofMillis(50), Duration.ofMillis(200));
    }

    @AfterEach
    void stopServer() {
        server.close();
    }

    @Test
    @DisplayName("500 两次后恢复：第 3 次成功，timeline 记录每次判断")
    void retriesUntilSuccess() {
        server.failNext(500, 2);

        ResilientLlmClient.Outcome outcome = client.complete("VPN 密码忘了怎么办？");

        assertThat(outcome.attempts()).isEqualTo(3);
        assertThat(outcome.result().content()).isNotBlank();
        assertThat(outcome.timeline()).hasSize(3);
        assertThat(outcome.timeline().get(0)).contains("可重试(500)");
        assertThat(outcome.timeline().get(2)).contains("成功");
        assertThat(server.remainingFaults()).isZero();
    }

    @Test
    @DisplayName("401 是致命错：只发一次请求，不进退避")
    void doesNotRetryFatal() {
        server.failNext(401, 5);

        long start = System.nanoTime();
        assertThatThrownBy(() -> client.complete("VPN 密码忘了怎么办？"))
                .isInstanceOf(LlmFailure.Fatal.class);
        long elapsedMillis = Duration.ofNanos(System.nanoTime() - start).toMillis();

        assertThat(elapsedMillis).isLessThan(300);
        assertThat(server.remainingFaults()).as("只消费了一次故障").isEqualTo(4);
    }

    @Test
    @DisplayName("402 需要人工：也不重试")
    void needsHumanIsNotRetried() {
        server.failNext(402, 5);

        assertThatThrownBy(() -> client.complete("VPN 密码忘了怎么办？"))
                .isInstanceOf(LlmFailure.NeedsHuman.class);
        assertThat(server.remainingFaults()).isEqualTo(4);
    }

    @Test
    @DisplayName("一直 429：试满 maxAttempts 次后放弃")
    void exhaustsAllAttempts() {
        server.failNext(429, 99);

        assertThatThrownBy(() -> client.complete("VPN 密码忘了怎么办？"))
                .isInstanceOf(LlmFailure.Retryable.class)
                .hasMessageContaining("429");

        assertThat(server.remainingFaults()).as("3 次尝试即 3 次消耗").isEqualTo(96);
    }

    @Test
    @DisplayName("超时归入可重试，并且真的会重试")
    void timeoutIsRetryable() {
        server.delayNext(600);

        long start = System.nanoTime();
        assertThatThrownBy(() -> client.complete("VPN 密码忘了怎么办？"))
                .isInstanceOf(LlmFailure.Retryable.class)
                .satisfies(e -> assertThat(((LlmFailure) e).statusCode()).isEqualTo(-1));

        long elapsedMillis = Duration.ofNanos(System.nanoTime() - start).toMillis();
        assertThat(elapsedMillis).as("三次各 300ms 超时 + 退避").isGreaterThan(900);
    }

    @Test
    @DisplayName("状态码到命运的映射表：每个分支都能说出理由")
    void classificationTable() {
        assertThat(LlmFailure.from(-1, "x", null)).isInstanceOf(LlmFailure.Retryable.class);
        assertThat(LlmFailure.from(408, "x", null)).isInstanceOf(LlmFailure.Retryable.class);
        assertThat(LlmFailure.from(429, "x", null)).isInstanceOf(LlmFailure.Retryable.class);
        assertThat(LlmFailure.from(503, "x", null)).isInstanceOf(LlmFailure.Retryable.class);
        assertThat(LlmFailure.from(599, "x", null)).as("未知 5xx").isInstanceOf(LlmFailure.Retryable.class);

        assertThat(LlmFailure.from(401, "x", null)).isInstanceOf(LlmFailure.Fatal.class);
        assertThat(LlmFailure.from(403, "x", null)).isInstanceOf(LlmFailure.Fatal.class);
        assertThat(LlmFailure.from(400, "x", null)).isInstanceOf(LlmFailure.Fatal.class);
        assertThat(LlmFailure.from(422, "x", null)).isInstanceOf(LlmFailure.Fatal.class);
        assertThat(LlmFailure.from(418, "x", null)).as("未知 4xx").isInstanceOf(LlmFailure.Fatal.class);

        assertThat(LlmFailure.from(402, "x", null)).isInstanceOf(LlmFailure.NeedsHuman.class);
        assertThat(LlmFailure.from(451, "x", null)).isInstanceOf(LlmFailure.NeedsHuman.class);
    }

    @Test
    @DisplayName("退避：指数增长、有上限、带抖动")
    void backoffGrowsButIsCapped() {
        long first = client.backoff(1).toMillis();
        long third = client.backoff(3).toMillis();
        long tenth = client.backoff(10).toMillis();

        assertThat(first).isBetween(50L, 75L);          // 50ms + 0..25ms 抖动
        assertThat(third).isBetween(200L, 300L);        // 200ms 封顶 + 0..100ms
        assertThat(tenth).as("超过上限后不再增长").isBetween(200L, 300L);
    }
}
