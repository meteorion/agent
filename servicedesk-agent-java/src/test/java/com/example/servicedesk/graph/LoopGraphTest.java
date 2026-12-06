package com.example.servicedesk.graph;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.concurrent.CompletionException;
import org.bsc.langgraph4j.state.AgentState;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 3.3 的验收：循环能正常退出、能靠上限收手、写错条件会撞迭代上限（且异常被包装）。
 */
class LoopGraphTest {

    @Test
    @DisplayName("第 2 次命中：循环在 state 的 found 上退出，只需 2 次尝试")
    void stopsWhenFound() throws Exception {
        AgentState state = LoopGraph.run(
                LoopGraph.build(LoopGraph.Config.succeedsAt(2), 10, true), "VPN 密码怎么重置");

        assertThat(state.<Integer>value("attempts").orElse(0)).isEqualTo(2);
        assertThat(state.<Boolean>value("found").orElse(false)).isTrue();
        assertThat(state.value("answer", "")).contains("第 2 次尝试");
    }

    @Test
    @DisplayName("一直找不到：靠 state 里的 maxAttempts 退出，不是无限转")
    void stopsAtMaxAttempts() throws Exception {
        AgentState state = LoopGraph.run(
                LoopGraph.build(LoopGraph.Config.neverSucceeds(), 10, true), "食堂几点开饭");

        assertThat(state.<Integer>value("attempts").orElse(0)).isEqualTo(3);
        assertThat(state.<Boolean>value("found").orElse(false)).isFalse();
        assertThat(state.value("answer", "")).contains("未找到依据").contains("3 次");
    }

    @Test
    @DisplayName("每次循环都改变输入：最终 query 与原始问题不同")
    void loopMakesProgress() throws Exception {
        AgentState state = LoopGraph.run(
                LoopGraph.build(LoopGraph.Config.neverSucceeds(), 10, true), "食堂几点开饭");

        assertThat(state.value("query", "")).contains("换关键词").isNotEqualTo("食堂几点开饭");
    }

    @Test
    @DisplayName("删掉退出条件：撞迭代上限，异常被 CompletionException 包装")
    void runawayLoopHitsIterationLimit() {
        assertThatThrownBy(() -> LoopGraph.run(
                LoopGraph.build(LoopGraph.Config.neverSucceeds(), 8, false), "食堂几点开饭"))
                .isInstanceOf(CompletionException.class)
                .hasCauseInstanceOf(IllegalStateException.class)
                .rootCause()
                .hasMessageContaining("Maximum number of iterations (8) reached");
    }
}
