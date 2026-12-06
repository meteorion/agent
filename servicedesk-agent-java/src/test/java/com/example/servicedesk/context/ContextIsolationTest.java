package com.example.servicedesk.context;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 4.6 的验收：不处理会答错，四种解法各自能纠正，冲突显式化能识别矛盾。
 */
class ContextIsolationTest {

    private final ContextIsolation experiment = ContextIsolation.pollutedTicket();

    @Test
    @DisplayName("不处理：先出现的旧记忆赢，答错（污染的基线）")
    void noneIsWrong() {
        ContextIsolation.Result result = experiment.run(ContextIsolation.Solution.NONE);

        assertThat(result.answer()).isEqualTo("open");
        assertThat(result.correct()).isFalse();
        assertThat(result.tokens()).isGreaterThan(0);
    }

    @Test
    @DisplayName("时效过滤：丢掉 35 天前的块，答对且 token 下降")
    void freshnessFixesIt() {
        ContextIsolation.Result polluted = experiment.run(ContextIsolation.Solution.NONE);
        ContextIsolation.Result fixed = experiment.run(ContextIsolation.Solution.FRESHNESS);

        assertThat(fixed.correct()).isTrue();
        assertThat(fixed.answer()).isEqualTo("closed");
        assertThat(fixed.tokens()).isLessThan(polluted.tokens());
    }

    @Test
    @DisplayName("来源过滤：只信工具结果，答对（最低成本）")
    void provenanceFixesIt() {
        ContextIsolation.Result fixed = experiment.run(ContextIsolation.Solution.PROVENANCE);

        assertThat(fixed.correct()).isTrue();
        assertThat(fixed.answer()).isEqualTo("closed");
    }

    @Test
    @DisplayName("域隔离：闲聊域整块隔离，答对")
    void domainIsolationFixesIt() {
        ContextIsolation.Result fixed = experiment.run(ContextIsolation.Solution.DOMAIN_ISOLATION);

        assertThat(fixed.correct()).isTrue();
        assertThat(fixed.answer()).isEqualTo("closed");
    }

    @Test
    @DisplayName("冲突显式化：识别出两条矛盾，不猜答案")
    void conflictUpfrontDetects() {
        ContextIsolation.Result result = experiment.run(ContextIsolation.Solution.CONFLICT_UPFRONT);

        assertThat(result.conflict()).isTrue();
        assertThat(result.correct()).as("没有猜测，所以不计为正确").isFalse();
        assertThat(result.answer()).contains("冲突").contains("open").contains("closed");
    }

    @Test
    @DisplayName("冲突直方图能看到两个不同的值")
    void histogramExposesConflict() {
        assertThat(experiment.valueHistogram()).containsKeys("open", "closed");
    }
}
