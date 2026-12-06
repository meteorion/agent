package com.example.servicedesk.devtools;

import com.example.servicedesk.resilience.ResilienceLayer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 5.7 的演示：LLM 全挂 + 50 并发，证明"仍给可用答复且不雪崩"。
 */
public final class ResilienceDemo {

    private ResilienceDemo() {
    }

    public static void main(String[] args) throws Exception {
        AtomicBoolean llmDown = new AtomicBoolean(true);
        ResilienceLayer.CircuitBreaker breaker = new ResilienceLayer.CircuitBreaker(3, Duration.ofMillis(200));
        ResilienceLayer.RateLimiter limiter = new ResilienceLayer.RateLimiter(1000, Duration.ofSeconds(1));
        ResilienceLayer.CostGate costGate = new ResilienceLayer.CostGate(100_000);
        ResilienceLayer layer = new ResilienceLayer(breaker, limiter, costGate, 500);

        ResilienceLayer.Primary primary = request -> {
            if (llmDown.get()) {
                throw new IllegalStateException("LLM 不可用");
            }
            return "正常答复：" + request;
        };

        System.out.println("=== ① 50 并发，LLM 全挂 ===");
        Result result = runConcurrent(layer, primary, 50);
        print(result);
        System.out.printf("主调用实际发生 %d 次（下游只被打了这么多次）%n", breaker.primaryCalls());
        System.out.printf("被熔断短路 %d 次%n", breaker.shortCircuited());

        System.out.println();
        System.out.println("=== ② 冷却后恢复：探针成功 → 闭合 ===");
        llmDown.set(false);
        Thread.sleep(250);
        ResilienceLayer.Outcome probe = layer.execute("探针请求", primary);
        System.out.println("探针路径: " + probe.path() + "，答复: " + probe.answer());
        System.out.println("熔断器是否仍开路: " + breaker.isOpen());

        System.out.println();
        System.out.println("=== ③ 成本闸：预算耗尽后降级 ===");
        ResilienceLayer.CostGate smallBudget = new ResilienceLayer.CostGate(1_000);
        ResilienceLayer tightLayer = new ResilienceLayer(
                new ResilienceLayer.CircuitBreaker(10, Duration.ofSeconds(1)),
                new ResilienceLayer.RateLimiter(100, Duration.ofSeconds(1)),
                smallBudget, 600);
        for (int i = 1; i <= 3; i++) {
            ResilienceLayer.Outcome o = tightLayer.execute("第 " + i + " 次", primary);
            System.out.printf("  第 %d 次: %-8s %s%n", i, o.path(), o.reason());
        }
        System.out.println("  已花费 tokens: " + smallBudget.spent() + " / 1000");

        System.out.println();
        System.out.println("=== ④ 限流：每秒 3 个 ===");
        ResilienceLayer.RateLimiter tight = new ResilienceLayer.RateLimiter(3, Duration.ofSeconds(1));
        ResilienceLayer limited = new ResilienceLayer(
                new ResilienceLayer.CircuitBreaker(10, Duration.ofSeconds(1)),
                tight, new ResilienceLayer.CostGate(100_000), 100);
        for (int i = 1; i <= 5; i++) {
            System.out.printf("  第 %d 次: %s%n", i, limited.execute("r" + i, primary).path());
        }
    }

    private record Result(List<ResilienceLayer.Path> paths, long p95Millis, int emptyAnswers) {
    }

    private static Result runConcurrent(ResilienceLayer layer, ResilienceLayer.Primary primary, int count)
            throws Exception {
        ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
        List<Callable<Long>> tasks = new ArrayList<>();
        List<ResilienceLayer.Outcome> outcomes = Collections.synchronizedList(new ArrayList<>());

        for (int i = 0; i < count; i++) {
            int index = i;
            tasks.add(() -> {
                long start = System.nanoTime();
                ResilienceLayer.Outcome outcome = layer.execute("请求-" + index, primary);
                outcomes.add(outcome);
                return (System.nanoTime() - start) / 1_000_000;
            });
        }

        List<Future<Long>> futures = pool.invokeAll(tasks);
        List<Long> latencies = new ArrayList<>();
        for (Future<Long> future : futures) {
            latencies.add(future.get());
        }
        pool.shutdown();

        Collections.sort(latencies);
        long p95 = latencies.get((int) Math.ceil(latencies.size() * 0.95) - 1);
        List<ResilienceLayer.Path> paths = outcomes.stream().map(ResilienceLayer.Outcome::path).toList();
        int empty = (int) outcomes.stream().filter(o -> o.answer() == null || o.answer().isBlank()).count();
        return new Result(paths, p95, empty);
    }

    private static void print(Result result) {
        long primary = result.paths().stream().filter(p -> p == ResilienceLayer.Path.PRIMARY).count();
        long fallback = result.paths().stream().filter(p -> p == ResilienceLayer.Path.FALLBACK).count();
        long rejected = result.paths().stream().filter(p -> p == ResilienceLayer.Path.REJECTED).count();
        System.out.printf("  请求总数: %d%n", result.paths().size());
        System.out.printf("  PRIMARY=%d FALLBACK=%d REJECTED=%d%n", primary, fallback, rejected);
        System.out.printf("  空答复: %d（必须为 0）%n", result.emptyAnswers());
        System.out.printf("  p95 延迟: %dms%n", result.p95Millis());
    }
}
