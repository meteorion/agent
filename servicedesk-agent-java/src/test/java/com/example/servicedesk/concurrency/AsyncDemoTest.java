package com.example.servicedesk.concurrency;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 1.2 的验收：并发模型能解释清楚，取消语义能实测。
 *
 * <p>注意计时断言的写法：只断"量级差"（快 2 倍以上），不断"具体毫秒"。
 * 在 CI 或负载高的机器上，绝对耗时必然漂移；断具体数字等于给未来的自己埋雷。
 */
class AsyncDemoTest {

    @Test
    @DisplayName("同样 64 个 IO 任务，虚拟线程的墙钟时间不到固定线程池的一半")
    void virtualThreadsBeatFixedPool() throws Exception {
        int tasks = 64;
        int workers = 4;
        Duration work = Duration.ofMillis(40);

        AsyncDemo.Measurement platform = AsyncDemo.runBatch("platform", tasks, workers, work);
        AsyncDemo.Measurement virtual = AsyncDemo.runBatch("virtual", tasks, workers, work);

        assertThat(platform.completed()).isEqualTo(tasks);
        assertThat(virtual.completed()).isEqualTo(tasks);
        // 理论值：平台池 16 轮 × 40ms = 640ms；虚拟线程约 1 轮 ≈ 40ms
        assertThat(virtual.elapsedMillis())
                .as("虚拟线程耗时 %dms，平台线程耗时 %dms", virtual.elapsedMillis(), platform.elapsedMillis())
                .isLessThan(platform.elapsedMillis() / 2);
    }

    @Test
    @DisplayName("Future.cancel(true) 会打断线程，任务真的停下来")
    void cancelInterruptsTask() throws Exception {
        assertThat(AsyncDemo.cancelInterruptsTask()).isTrue();
    }

    @Test
    @DisplayName("反例：CompletableFuture.cancel(true) 只改状态，不打断线程")
    void completableFutureCancelDoesNotInterrupt() throws Exception {
        assertThat(AsyncDemo.completableFutureCancelDoesNotInterrupt()).isTrue();
    }
}
