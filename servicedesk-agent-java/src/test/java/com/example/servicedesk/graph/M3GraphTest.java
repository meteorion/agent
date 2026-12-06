package com.example.servicedesk.graph;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.bsc.langgraph4j.CompiledGraph;
import org.bsc.langgraph4j.state.AgentState;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 3.7 的验收（M3）：三个用例全过，且中断-恢复在需审批用例上成立。
 */
class M3GraphTest {

    @TempDir
    Path dir;

    @Test
    @DisplayName("子图可独立运行：查资产 → 查权限")
    void subgraphRunsIndependently() throws Exception {
        AgentState state = M3Graph.toolsSubgraph()
                .invoke(Map.of("assetId", "NB-2041", "role", "vpn-reset"))
                .orElseThrow();

        assertThat(state.<Boolean>value("found").orElse(false)).isTrue();
        assertThat(state.<Boolean>value("hasPermission").orElse(false)).isTrue();
        assertThat(state.value("assetInfo", "")).contains("zhang.san");
    }

    @Test
    @DisplayName("用例1：批准 → 执行一次副作用、给出最终答复")
    void approvedCaseCompletes() throws Exception {
        AtomicInteger sideEffects = new AtomicInteger();
        CompiledGraph<AgentState> graph = M3Graph.build(dir, sideEffects::incrementAndGet);

        AgentState paused = M3Graph.start(graph, "m3-1", "NB-2041", "vpn-reset");
        assertThat(paused.value("answer", "")).as("审批前没有答复").isBlank();
        assertThat(paused.value("decision", "")).isBlank();

        AgentState done = M3Graph.approve(graph, "m3-1", true);

        assertThat(done.value("answer", "")).contains("RST-0001");
        assertThat(sideEffects.get()).isEqualTo(1);
    }

    @Test
    @DisplayName("用例2：拒绝 → 走降级路径，副作用为零")
    void rejectedCaseFallsBack() throws Exception {
        AtomicInteger sideEffects = new AtomicInteger();
        CompiledGraph<AgentState> graph = M3Graph.build(dir, sideEffects::incrementAndGet);

        M3Graph.start(graph, "m3-2", "NB-2041", "vpn-reset");
        AgentState done = M3Graph.approve(graph, "m3-2", false);

        assertThat(done.value("answer", "")).contains("转人工复核");
        assertThat(sideEffects.get()).isZero();
    }

    @Test
    @DisplayName("用例3：资产不存在 → 跳过审批，直接转人工")
    void missingAssetSkipsApproval() throws Exception {
        AtomicInteger sideEffects = new AtomicInteger();
        CompiledGraph<AgentState> graph = M3Graph.build(dir, sideEffects::incrementAndGet);

        AgentState done = M3Graph.start(graph, "m3-3", "NB-9999", "vpn-reset");

        assertThat(done.value("answer", "")).contains("资产不存在");
        assertThat(done.value("decision", "")).as("没走审批").isBlank();
        assertThat(sideEffects.get()).isZero();
    }
}
