package com.example.servicedesk.graph;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import org.bsc.langgraph4j.CompiledGraph;
import org.bsc.langgraph4j.state.AgentState;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 3.5 的验收：停在审批点、批准执行一次副作用、拒绝不执行、重复恢复不重复执行。
 */
class ApprovalGraphTest {

    @TempDir
    Path dir;

    @Test
    @DisplayName("跑到 approve 之前暂停：有 draft、没有 answer、审批节点未执行")
    void pausesBeforeApproval() throws Exception {
        CompiledGraph<AgentState> graph = ApprovalGraph.build(dir, () -> { });

        AgentState paused = ApprovalGraph.start(graph, "t-1");

        assertThat(paused.value("step", "")).isEqualTo("draft");
        assertThat(paused.value("answer", "")).isBlank();
        assertThat(paused.value("decision", "")).as("审批还没发生").isBlank();
        assertThat(Files.list(dir).count()).as("暂停时检查点已落盘").isPositive();
    }

    @Test
    @DisplayName("批准：副作用执行一次，走到 finish")
    void approvalRunsSideEffectOnce() throws Exception {
        AtomicInteger sideEffects = new AtomicInteger();
        CompiledGraph<AgentState> graph = ApprovalGraph.build(dir, sideEffects::incrementAndGet);

        ApprovalGraph.start(graph, "t-2");
        AgentState done = ApprovalGraph.approve(graph, "t-2", true);

        assertThat(done.value("step", "")).isEqualTo("finish");
        assertThat(done.value("result", "")).contains("RST-0001");
        assertThat(done.<Integer>value("actCount").orElse(0)).isEqualTo(1);
        assertThat(sideEffects.get()).isEqualTo(1);
    }

    @Test
    @DisplayName("拒绝：走降级路径，副作用一次都不执行")
    void rejectionSkipsSideEffect() throws Exception {
        AtomicInteger sideEffects = new AtomicInteger();
        CompiledGraph<AgentState> graph = ApprovalGraph.build(dir, sideEffects::incrementAndGet);

        ApprovalGraph.start(graph, "t-3");
        AgentState done = ApprovalGraph.approve(graph, "t-3", false);

        assertThat(done.value("step", "")).isEqualTo("finish");
        assertThat(done.value("result", "")).contains("取消").contains("人工复核");
        assertThat(done.<Integer>value("actCount").orElse(0)).isZero();
        assertThat(sideEffects.get()).isZero();
    }

    @Test
    @DisplayName("重复恢复已完成的会话：不重复执行副作用")
    void resumingCompletedThreadDoesNotRerun() throws Exception {
        AtomicInteger sideEffects = new AtomicInteger();
        CompiledGraph<AgentState> graph = ApprovalGraph.build(dir, sideEffects::incrementAndGet);

        ApprovalGraph.start(graph, "t-4");
        ApprovalGraph.approve(graph, "t-4", true);
        AgentState again = ApprovalGraph.approve(graph, "t-4", true);

        assertThat(again.<Integer>value("actCount").orElse(0)).isEqualTo(1);
        assertThat(sideEffects.get()).as("副作用只发生一次").isEqualTo(1);
    }
}
