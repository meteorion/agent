package com.example.servicedesk.resilience;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 5.7：熔断、限流、成本闸与降级。
 *
 * <p>四件事各管一段：
 * <ul>
 *   <li><b>限流</b>：挡住洪水（每秒最多 N 个）；</li>
 *   <li><b>成本闸</b>：挡住账单（每天最多 N tokens）；</li>
 *   <li><b>熔断</b>：下游挂了就别再打（连续失败 N 次 → OPEN）；</li>
 *   <li><b>降级</b>：熔断/预算耗尽时给一句**可用**的话，而不是 500。</li>
 * </ul>
 *
 * <p>关键指标不是"成功率"，而是**主调用次数**：雪崩的定义是"下游已经挂了，你还在拼命调它"。
 */
public final class ResilienceLayer {

    public enum Path { PRIMARY, FALLBACK, REJECTED }

    /** 一次请求的去向与原因。 */
    public record Outcome(Path path, String answer, String reason) {
    }

    /** 熔断器：连续失败到阈值就开路，冷却后放一个探针。 */
    public static final class CircuitBreaker {
        private final int failureThreshold;
        private final Duration cooldown;

        private int consecutiveFailures;
        private volatile long openedAtNanos = -1;
        private volatile boolean halfOpenProbeInFlight;
        private final AtomicInteger primaryCalls = new AtomicInteger();
        private final AtomicInteger shortCircuited = new AtomicInteger();

        public CircuitBreaker(int failureThreshold, Duration cooldown) {
            this.failureThreshold = failureThreshold;
            this.cooldown = cooldown;
        }

        public boolean allowCall() {
            if (openedAtNanos < 0) {
                primaryCalls.incrementAndGet();
                return true;
            }
            if (System.nanoTime() - openedAtNanos >= cooldown.toNanos()) {
                // 冷却结束：只放一个探针
                synchronized (this) {
                    if (halfOpenProbeInFlight) {
                        shortCircuited.incrementAndGet();
                        return false;
                    }
                    halfOpenProbeInFlight = true;
                }
                primaryCalls.incrementAndGet();
                return true;
            }
            shortCircuited.incrementAndGet();
            return false;
        }

        public void recordSuccess() {
            halfOpenProbeInFlight = false;
            openedAtNanos = -1;
            consecutiveFailures = 0;
        }

        public void recordFailure() {
            halfOpenProbeInFlight = false;
            consecutiveFailures++;
            if (openedAtNanos < 0 && consecutiveFailures >= failureThreshold) {
                openedAtNanos = System.nanoTime();
            }
        }

        public boolean isOpen() {
            if (openedAtNanos < 0) {
                return false;
            }
            return System.nanoTime() - openedAtNanos < cooldown.toNanos();
        }

        public int primaryCalls() {
            return primaryCalls.get();
        }

        public int shortCircuited() {
            return shortCircuited.get();
        }
    }

    /** 滑动窗口限流：窗口内最多 permits 个。 */
    public static final class RateLimiter {
        private final int permits;
        private final Duration window;
        private final AtomicLong windowStart = new AtomicLong(System.nanoTime());
        private final AtomicInteger used = new AtomicInteger();

        public RateLimiter(int permits, Duration window) {
            this.permits = permits;
            this.window = window;
        }

        public boolean tryAcquire() {
            long now = System.nanoTime();
            if (now - windowStart.get() >= window.toNanos()) {
                windowStart.set(now);
                used.set(0);
            }
            return used.incrementAndGet() <= permits;
        }
    }

    /** 成本闸：预算耗尽后一律降级。 */
    public static final class CostGate {
        private final long dailyBudget;
        private final AtomicLong spent = new AtomicLong();

        public CostGate(long dailyBudget) {
            this.dailyBudget = dailyBudget;
        }

        public boolean trySpend(long tokens) {
            long now = spent.addAndGet(tokens);
            if (now > dailyBudget) {
                spent.addAndGet(-tokens);
                return false;
            }
            return true;
        }

        public long spent() {
            return spent.get();
        }
    }

    /** 主调用（会失败）。 */
    public interface Primary {
        String call(String request) throws Exception;
    }

    private final CircuitBreaker breaker;
    private final RateLimiter limiter;
    private final CostGate costGate;
    private final long tokensPerCall;

    public ResilienceLayer(CircuitBreaker breaker, RateLimiter limiter, CostGate costGate, long tokensPerCall) {
        this.breaker = breaker;
        this.limiter = limiter;
        this.costGate = costGate;
        this.tokensPerCall = tokensPerCall;
    }

    /** 一次带保护的主流程。 */
    public Outcome execute(String request, Primary primary) {
        if (!limiter.tryAcquire()) {
            return new Outcome(Path.REJECTED, null, "限流：超过每秒配额");
        }
        if (!breaker.allowCall()) {
            return fallback(request, "熔断：下游连续失败，已短路");
        }
        if (!costGate.trySpend(tokensPerCall)) {
            return fallback(request, "成本闸：今日 token 预算已耗尽");
        }
        try {
            String answer = primary.call(request);
            breaker.recordSuccess();
            return new Outcome(Path.PRIMARY, answer, "主调用成功");
        } catch (Exception e) {
            breaker.recordFailure();
            return fallback(request, "主调用失败：" + e.getClass().getSimpleName());
        }
    }

    /** 降级答复：**必须是有用的话**，不是 500，也不是空字符串。 */
    static Outcome fallback(String request, String reason) {
        String answer = "系统繁忙，已记录你的问题（" + abbreviate(request, 20)
                + "），稍后会由人工follow-up；如需紧急处理请拨 400-000-0000。";
        return new Outcome(Path.FALLBACK, answer, reason);
    }

    private static String abbreviate(String text, int max) {
        if (text == null) {
            return "";
        }
        return text.length() <= max ? text : text.substring(0, max) + "…";
    }
}
