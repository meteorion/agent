package com.example.servicedesk.concurrency;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 1.2 的对照实验：同一批"模型调用"，用平台线程池跑和用虚拟线程跑，差多少？
 *
 * <p>刻意只用 JDK 自带类，不引 Spring、不引日志框架——
 * 证明并发能力来自 JDK 本身，而不是框架魔法。所以它可以用
 * {@code java -cp target/classes ...} 直接跑，不需要容器。
 */
public final class AsyncDemo {

    /** 一次批量实验的结果。 */
    public record Measurement(String mode, int tasks, int workers, long elapsedMillis, int completed) {
    }

    private AsyncDemo() {
    }

    /**
     * 提交 tasks 个任务，每个任务"工作" work 这么久（模拟一次 LLM 调用），测总墙钟时间。
     *
     * @param mode    "platform" 或 "virtual"
     * @param workers 平台线程池的线程数；虚拟线程模式忽略它
     */
    public static Measurement runBatch(String mode, int tasks, int workers, Duration work)
            throws InterruptedException {
        ExecutorService pool = "virtual".equals(mode)
                ? Executors.newVirtualThreadPerTaskExecutor()
                : Executors.newFixedThreadPool(workers);

        AtomicInteger completed = new AtomicInteger();
        long startNanos = System.nanoTime();

        // try-with-resources：close() 会 shutdown 并等待所有任务结束（Java 19+ 的 ExecutorService 实现 AutoCloseable）
        try (pool) {
            for (int i = 0; i < tasks; i++) {
                pool.submit(() -> {
                    sleepQuietly(work);
                    completed.incrementAndGet();
                });
            }
        }

        long elapsedMillis = Duration.ofNanos(System.nanoTime() - startNanos).toMillis();
        return new Measurement(mode, tasks, workers, elapsedMillis, completed.get());
    }

    /**
     * 取消实验：Future.cancel(true) 会不会真的让任务停下来？
     *
     * @return true 表示任务在被打断后立即结束（而不是傻等 10 秒）
     */
    public static boolean cancelInterruptsTask() throws InterruptedException {
        ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
        CountDownLatch inSleep = new CountDownLatch(1);
        CountDownLatch stopped = new CountDownLatch(1);
        AtomicBoolean sawInterrupt = new AtomicBoolean(false);

        Future<?> future = pool.submit(() -> {
            try {
                inSleep.countDown();
                Thread.sleep(Duration.ofSeconds(10));
            } catch (InterruptedException e) {
                sawInterrupt.set(true);
                Thread.currentThread().interrupt();
            } finally {
                stopped.countDown();
            }
        });

        inSleep.await();                                  // 任务已经开始跑
        Thread.sleep(50);                                 // 确保它真的进了 sleep
        long startNanos = System.nanoTime();
        boolean cancelled = future.cancel(true);           // 真正的打断请求
        boolean stoppedInTime = stopped.await(2, TimeUnit.SECONDS);
        long elapsedMillis = Duration.ofNanos(System.nanoTime() - startNanos).toMillis();
        pool.shutdownNow();

        System.out.printf("  取消实验: cancel(true)=%s, 线程收到 interrupt=%s, 2s 内结束=%s, 耗时=%dms%n",
                cancelled, sawInterrupt.get(), stoppedInTime, elapsedMillis);
        return cancelled && sawInterrupt.get() && stoppedInTime && elapsedMillis < 1000;
    }

    /**
     * 反例：CompletableFuture.cancel(true) 看起来像"取消并打断"，其实不会打断线程。
     *
     * @return true 表示验证到了这个反直觉行为（任务在被 cancel 后仍然跑完了）
     */
    public static boolean completableFutureCancelDoesNotInterrupt() throws InterruptedException {
        AtomicBoolean finishedAnyway = new AtomicBoolean(false);

        CompletableFuture<Void> future = CompletableFuture.runAsync(() -> {
            try {
                Thread.sleep(Duration.ofMillis(800));
                finishedAnyway.set(true);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });

        Thread.sleep(100);
        boolean cancelled = future.cancel(true);
        Thread.sleep(1000);

        System.out.printf("  反例: cf.cancel(true)=%s, isCancelled=%s, 但任务仍然跑完=%s%n",
                cancelled, future.isCancelled(), finishedAnyway.get());
        return cancelled && finishedAnyway.get();
    }

    /**
     * CPU 密集对照：同样的调度方式，但任务不睡眠、只烧 CPU。
     * 用来证明虚拟线程解决的是"阻塞等待"，不是"算得更快"。
     */
    public static Measurement runCpuBatch(String mode, int tasks, int workers)
            throws InterruptedException {
        ExecutorService pool = "virtual".equals(mode)
                ? Executors.newVirtualThreadPerTaskExecutor()
                : Executors.newFixedThreadPool(workers);

        AtomicInteger completed = new AtomicInteger();
        long startNanos = System.nanoTime();

        try (pool) {
            for (int i = 0; i < tasks; i++) {
                pool.submit(() -> {
                    burnCpu();
                    completed.incrementAndGet();
                });
            }
        }

        long elapsedMillis = Duration.ofNanos(System.nanoTime() - startNanos).toMillis();
        return new Measurement(mode, tasks, workers, elapsedMillis, completed.get());
    }

    /** 纯 CPU 工作：约 300 万次开方，量级在几十毫秒。 */
    private static void burnCpu() {
        double acc = 0;
        for (int i = 0; i < 3_000_000; i++) {
            acc += Math.sqrt(i);
        }
        if (acc < 0) {
            throw new IllegalStateException("不可能发生，只是防止循环被优化掉");
        }
    }

    private static void sleepQuietly(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static int intArg(String[] args, String key, int fallback) {
        for (String arg : args) {
            if (arg.startsWith(key + "=")) {
                return Integer.parseInt(arg.substring(key.length() + 1));
            }
        }
        return fallback;
    }

    public static void main(String[] args) throws Exception {
        int tasks = intArg(args, "--tasks", 100);
        int workers = intArg(args, "--workers", 8);
        Duration work = Duration.ofMillis(intArg(args, "--work-ms", 100));

        System.out.println("=== 1.2 并发对照实验 ===");
        System.out.printf("条件: %d 个任务，每个模拟 %dms 的模型调用（sleep），平台线程池大小 %d%n%n",
                tasks, work.toMillis(), workers);

        Measurement platform = runBatch("platform", tasks, workers, work);
        System.out.printf("平台线程池 (FixedThreadPool %d) : %,6d ms   完成 %,d/%d%n",
                workers, platform.elapsedMillis(), platform.completed(), tasks);

        Measurement virtual = runBatch("virtual", tasks, workers, work);
        System.out.printf("虚拟线程 (VirtualThread/Task)   : %,6d ms   完成 %,d/%d%n",
                virtual.elapsedMillis(), virtual.completed(), tasks);

        double speedup = (double) platform.elapsedMillis() / Math.max(1, virtual.elapsedMillis());
        System.out.printf("墙钟时间比: %.1fx（注意：这不是 CPU 快了 %.1f 倍）%n%n", speedup, speedup);

        System.out.println("=== 反例：同样 48 个任务，但任务改成烧 CPU（不睡眠） ===");
        int cores = Runtime.getRuntime().availableProcessors();
        System.out.printf("可用处理器数: %d%n", cores);
        AsyncDemo.Measurement cpu8 = runCpuBatch("platform", 48, 8);
        AsyncDemo.Measurement cpuCores = runCpuBatch("platform", 48, cores);
        AsyncDemo.Measurement cpuVirtual = runCpuBatch("virtual", 48, cores);
        System.out.printf("平台线程池 (8 线程)      : %6d ms   完成 %d/48%n",
                cpu8.elapsedMillis(), cpu8.completed());
        System.out.printf("平台线程池 (%d 线程=核数) : %6d ms   完成 %d/48%n",
                cores, cpuCores.elapsedMillis(), cpuCores.completed());
        System.out.printf("虚拟线程                 : %6d ms   完成 %d/48%n",
                cpuVirtual.elapsedMillis(), cpuVirtual.completed());
        System.out.println("结论: CPU 密集时，快慢只取决于「能用几个核」。");
        System.out.println("      平台池给到核数后，虚拟线程不再有任何优势——它换的是「等待」，不是「算力」。");
        System.out.println();

        System.out.println("=== 取消语义 ===");
        boolean ok = cancelInterruptsTask();
        System.out.println("  结论: Future.cancel(true) 会打断线程，任务真的停了 -> " + ok);
        boolean gotcha = completableFutureCancelDoesNotInterrupt();
        System.out.println("  结论: CompletableFuture.cancel(true) 只改状态，不打断线程 -> " + gotcha);
    }
}
