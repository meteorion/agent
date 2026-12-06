package com.example.servicedesk.graph;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CompletionException;
import org.bsc.langgraph4j.CompiledGraph;
import org.bsc.langgraph4j.state.AgentState;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 3.4 的验收：崩溃后检查点还在；新建图实例、同一 threadId 能接着跑完。
 *
 * <p>JUnit 里不杀进程（会把测试 JVM 干掉），用"节点抛异常"模拟崩溃；
 * 真进程退出留给 {@code CheckpointCli} 的两个进程演示。
 */
class CheckpointedGraphTest {

    @TempDir
    Path dir;

    @Test
    @DisplayName("崩溃后重新建图、同 threadId 续跑：从 plan 之后继续到 finish")
    void resumesAfterCrash() throws Exception {
        CompiledGraph<AgentState> first = CheckpointedGraph.build(dir,
                () -> {
                    throw new IllegalStateException("模拟进程被杀");
                });

        assertThatThrownBy(() -> CheckpointedGraph.start(first, "t-crash", Map.of("question", "重置密码")))
                .isInstanceOf(CompletionException.class)
                .rootCause()
                .hasMessageContaining("模拟进程被杀");

        // 检查点已落盘（哪怕进程死了）
        assertThat(Files.list(dir).count()).isPositive();

        // 全新图实例（= 重启后的进程），同一 threadId，resume 不给新输入
        CompiledGraph<AgentState> second = CheckpointedGraph.build(dir, () -> { });
        AgentState state = CheckpointedGraph.resume(second, "t-crash");

        assertThat(state.value("step", "")).isEqualTo("finish");
        assertThat(state.value("answer", "")).contains("完成");
        assertThat(state.value("result", "")).contains("RST-0001");
    }

    @Test
    @DisplayName("不崩溃的正常路径：一次跑完 finish")
    void normalRunCompletes() throws Exception {
        CompiledGraph<AgentState> graph = CheckpointedGraph.build(dir, () -> { });

        AgentState state = CheckpointedGraph.start(graph, "t-ok", Map.of("question", "重置密码"));

        assertThat(state.value("step", "")).isEqualTo("finish");
        assertThat(state.value("result", "")).contains("RST-0001");
    }

    @Test
    @DisplayName("不同 threadId 的检查点互不干扰")
    void threadsAreIsolated() throws Exception {
        CompiledGraph<AgentState> graphA = CheckpointedGraph.build(dir, () -> { });
        CheckpointedGraph.start(graphA, "thread-a", Map.of("question", "A 的问题"));

        // 用另一个 threadId 恢复：它没有检查点，resume 得到的是空/失败，而不是 A 的状态
        CompiledGraph<AgentState> graphB = CheckpointedGraph.build(dir, () -> { });

        assertThatThrownBy(() -> CheckpointedGraph.resume(graphB, "thread-b"))
                .isInstanceOf(RuntimeException.class);
    }
}
