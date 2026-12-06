package com.example.servicedesk.llm;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 给裸客户端套上三件套：超时（由 RawLlmClient 负责）、重试、异常分层。
 *
 * <p>重试只做一件事：**判断这次失败值不值得再来一次**。
 * 所以它先按 {@link LlmFailure} 分类，再决定退避多久、还能试几次。
 */
public final class ResilientLlmClient {

    /** 一次调用的完整记录：结果、试了几次、每次发生了什么。 */
    public record Outcome(
            RawLlmClient.ChatResult result,
            int attempts,
            long elapsedMillis,
            List<String> timeline) {
    }

    private final RawLlmClient raw;
    private final int maxAttempts;
    private final Duration baseDelay;
    private final Duration maxDelay;

    public ResilientLlmClient(RawLlmClient raw) {
        this(raw, 3, Duration.ofMillis(100), Duration.ofSeconds(2));
    }

    public ResilientLlmClient(RawLlmClient raw, int maxAttempts, Duration baseDelay, Duration maxDelay) {
        this.raw = raw;
        this.maxAttempts = maxAttempts;
        this.baseDelay = baseDelay;
        this.maxDelay = maxDelay;
    }

    public Outcome complete(String prompt) {
        return complete(prompt, RawLlmClient.Sampling.defaults());
    }

    public Outcome complete(String prompt, RawLlmClient.Sampling sampling) {
        List<String> timeline = new ArrayList<>();
        long start = System.nanoTime();

        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                RawLlmClient.ChatResult result = raw.complete(prompt, sampling);
                timeline.add("第 %d 次: 成功（%d ms）".formatted(attempt, result.elapsedMillis()));
                return new Outcome(result, attempt, elapsed(start), List.copyOf(timeline));
            } catch (RawLlmClient.LlmCallException e) {
                LlmFailure failure = LlmFailure.from(e.statusCode(), e.getMessage(), e);

                if (!(failure instanceof LlmFailure.Retryable retryable) || attempt == maxAttempts) {
                    timeline.add("第 %d 次: %s，不再重试".formatted(attempt, typeName(failure)));
                    throw failure;
                }

                Duration delay = backoff(attempt);
                timeline.add("第 %d 次: %s，%dms 后重试".formatted(
                        attempt, typeName(failure), delay.toMillis()));
                sleep(delay);
            }
        }
        throw new IllegalStateException("不可达：循环必然返回或抛出");
    }

    /**
     * 指数退避 + 抖动。
     *
     * <p>为什么要有抖动：如果 1000 个请求同时收到 429，它们会同时醒来、同时重发——
     * 这叫"重试风暴"，会把刚恢复的下游再打垮一次。抖动把它们的唤醒时间打散。
     */
    /** 退避策略对外可见，方便演示与测试；调用方不该依赖它的具体值。 */
    public Duration backoff(int attempt) {
        long base = baseDelay.toMillis() * (1L << (attempt - 1));       // 100ms, 200ms, 400ms...
        long capped = Math.min(base, maxDelay.toMillis());
        long jitter = ThreadLocalRandom.current().nextLong(capped / 2 + 1);   // 0..50%
        return Duration.ofMillis(capped + jitter);
    }

    private static String typeName(LlmFailure failure) {
        return switch (failure) {
            case LlmFailure.Retryable ignored -> "可重试(" + failure.statusCode() + ")";
            case LlmFailure.NeedsHuman ignored -> "需人工(" + failure.statusCode() + ")";
            case LlmFailure.Fatal ignored -> "不可重试(" + failure.statusCode() + ")";
        };
    }

    private static void sleep(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LlmFailure.Retryable("重试等待被中断", -1, e);
        }
    }

    private static long elapsed(long startNanos) {
        return Duration.ofNanos(System.nanoTime() - startNanos).toMillis();
    }
}
