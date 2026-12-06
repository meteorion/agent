package com.example.servicedesk.resilience;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 5.7 的验收：全挂时每人都拿到可用答复、主调用次数被熔断限制、探针能恢复。
 */
class ResilienceLayerTest {

    private static ResilienceLayer.Primary failing() {
        return request -> {
            throw new IllegalStateException("LLM 不可用");
        };
    }

    private static ResilienceLayer layer(ResilienceLayer.CircuitBreaker breaker) {
        return new ResilienceLayer(breaker, new ResilienceLayer.RateLimiter(1000, Duration.ofSeconds(1)),
                new ResilienceLayer.CostGate(1_000_000), 100);
    }

    @Test
    @DisplayName("熔断：连续失败到阈值后开路，后续请求不再打下游")
    void breakerOpensAndShortCircuits() {
        ResilienceLayer.CircuitBreaker breaker = new ResilienceLayer.CircuitBreaker(3, Duration.ofSeconds(5));
        ResilienceLayer layer = layer(breaker);

        for (int i = 0; i < 10; i++) {
            ResilienceLayer.Outcome o = layer.execute("q" + i, failing());
            assertThat(o.path()).isEqualTo(ResilienceLayer.Path.FALLBACK);
            assertThat(o.answer()).isNotBlank();
        }

        assertThat(breaker.primaryCalls()).as("只打了阈值次").isEqualTo(3);
        assertThat(breaker.shortCircuited()).isEqualTo(7);
    }

    @Test
    @DisplayName("降级答复是有用的话（含请求摘要与后续路径），不是空")
    void fallbackIsUseful() {
        ResilienceLayer layer = layer(new ResilienceLayer.CircuitBreaker(1, Duration.ofSeconds(5)));

        ResilienceLayer.Outcome o = layer.execute("重置 zhang.san 的 VPN 密码", failing());

        assertThat(o.path()).isEqualTo(ResilienceLayer.Path.FALLBACK);
        assertThat(o.answer()).contains("系统繁忙").contains("人工").contains("400");
    }

    @Test
    @DisplayName("恢复：冷却后探针成功 → 熔断器闭合")
    void halfOpenProbeRestores() throws Exception {
        ResilienceLayer.CircuitBreaker breaker = new ResilienceLayer.CircuitBreaker(2, Duration.ofMillis(50));
        ResilienceLayer layer = layer(breaker);

        for (int i = 0; i < 3; i++) {
            layer.execute("q" + i, failing());
        }
        assertThat(breaker.isOpen()).isTrue();

        Thread.sleep(80);
        ResilienceLayer.Outcome probe = layer.execute("probe", request -> "恢复后的正常答复");

        assertThat(probe.path()).isEqualTo(ResilienceLayer.Path.PRIMARY);
        assertThat(breaker.isOpen()).isFalse();
    }

    @Test
    @DisplayName("成本闸：预算耗尽后降级，且不再扣费")
    void costGateStopsSpending() {
        ResilienceLayer.CostGate gate = new ResilienceLayer.CostGate(1_000);
        ResilienceLayer layer = new ResilienceLayer(
                new ResilienceLayer.CircuitBreaker(10, Duration.ofSeconds(1)),
                new ResilienceLayer.RateLimiter(100, Duration.ofSeconds(1)),
                gate, 600);

        layer.execute("a", request -> "ok");
        layer.execute("b", request -> "ok");
        ResilienceLayer.Outcome third = layer.execute("c", request -> "ok");

        assertThat(third.path()).isEqualTo(ResilienceLayer.Path.FALLBACK);
        assertThat(third.reason()).contains("预算");
        assertThat(gate.spent()).as("被拒的那次不扣费").isEqualTo(600);
    }

    @Test
    @DisplayName("限流：超过窗口配额直接拒绝")
    void rateLimiterRejects() {
        ResilienceLayer layer = new ResilienceLayer(
                new ResilienceLayer.CircuitBreaker(10, Duration.ofSeconds(1)),
                new ResilienceLayer.RateLimiter(3, Duration.ofSeconds(1)),
                new ResilienceLayer.CostGate(1_000_000), 10);

        assertThat(layer.execute("1", request -> "ok").path()).isEqualTo(ResilienceLayer.Path.PRIMARY);
        assertThat(layer.execute("2", request -> "ok").path()).isEqualTo(ResilienceLayer.Path.PRIMARY);
        assertThat(layer.execute("3", request -> "ok").path()).isEqualTo(ResilienceLayer.Path.PRIMARY);
        ResilienceLayer.Outcome fourth = layer.execute("4", request -> "ok");

        assertThat(fourth.path()).isEqualTo(ResilienceLayer.Path.REJECTED);
        assertThat(fourth.reason()).contains("限流");
    }
}
