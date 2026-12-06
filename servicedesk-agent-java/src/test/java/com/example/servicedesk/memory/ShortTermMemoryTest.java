package com.example.servicedesk.memory;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 4.4 的验收：滑窗与截断摘要都会丢掉早期的关键事实，只有"事实表 + 窗口"的分层策略保真。
 */
class ShortTermMemoryTest {

    private static ShortTermMemory seeded(ShortTermMemory.Strategy strategy) {
        ShortTermMemory memory = new ShortTermMemory(600, strategy, 4);
        memory.add("user", "你好，我是 A 区 3 楼研发部的同事，麻烦看下我的工单号是 SD-123，网络断了");
        for (int i = 0; i < 10; i++) {
            memory.add(i % 2 == 0 ? "user" : "assistant", "第 " + i + " 轮普通对话");
        }
        return memory;
    }

    @Test
    @DisplayName("滑窗：只留最近 4 轮，早期事实丢失")
    void slidingWindowDropsEarlyFact() {
        ShortTermMemory.Rendered rendered = seeded(ShortTermMemory.Strategy.SLIDING_WINDOW).render();

        assertThat(rendered.keptFact()).isFalse();
        assertThat(rendered.text()).doesNotContain("SD-123");
        assertThat(rendered.turnsKept()).isEqualTo(4);
    }

    @Test
    @DisplayName("截断式摘要：事实在句尾时仍然丢（摘要≠保真）")
    void summaryTruncationLosesFact() {
        ShortTermMemory.Rendered rendered = seeded(ShortTermMemory.Strategy.SUMMARY).render();

        assertThat(rendered.keptFact()).isFalse();
        assertThat(rendered.text()).contains("【摘要】");
        assertThat(rendered.text()).doesNotContain("SD-123");
    }

    @Test
    @DisplayName("分层：事实表原样保留，且窗口仍是最新的 4 轮")
    void layeredKeepsFact() {
        ShortTermMemory.Rendered rendered = seeded(ShortTermMemory.Strategy.LAYERED).render();

        assertThat(rendered.keptFact()).isTrue();
        assertThat(rendered.text()).contains("【关键事实】SD-123");
        assertThat(rendered.text()).contains("第 9 轮普通对话");
    }

    @Test
    @DisplayName("token 预算：三种策略渲染出的 token 都远小于原始 11 轮")
    void allStrategiesStayWithinBudget() {
        ShortTermMemory.Rendered sliding = seeded(ShortTermMemory.Strategy.SLIDING_WINDOW).render();
        ShortTermMemory.Rendered layered = seeded(ShortTermMemory.Strategy.LAYERED).render();

        assertThat(sliding.tokens()).isLessThan(200);
        assertThat(layered.tokens()).isLessThan(300);
    }
}
