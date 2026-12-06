package com.example.servicedesk.graph;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import org.bsc.langgraph4j.CompiledGraph;
import org.bsc.langgraph4j.state.AgentState;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 3.6 的验收：事件顺序正确、审批点前后事件集合不同。
 *
 * <p>不断言时间戳——同一批次的节点可能共享毫秒（框架的批处理），
 * **顺序**才是稳定可测的那部分。
 */
class StreamingGraphTest {

    @TempDir
    Path dir;

    @Test
    @DisplayName("流到审批点：有 retrieve/call_tool，没有 approve/answer")
    void stopsAtApproval() throws Exception {
        CompiledGraph<AgentState> graph = StreamingGraph.build(dir);

        List<StreamingGraph.Event> events = StreamingGraph.streamStart(graph, "s-1");
        List<String> nodes = events.stream().map(StreamingGraph.Event::node).toList();

        assertThat(nodes).contains("retrieve", "call_tool");
        assertThat(nodes).doesNotContain("approve", "answer");
        assertThat(nodes).contains("__START__");
    }

    @Test
    @DisplayName("审批后继续：事件包含 approve 与 answer，并以 __END__ 收尾")
    void resumeStreamsToEnd() throws Exception {
        CompiledGraph<AgentState> graph = StreamingGraph.build(dir);
        StreamingGraph.streamStart(graph, "s-2");

        List<StreamingGraph.Event> events = StreamingGraph.streamResume(graph, "s-2");
        List<String> nodes = events.stream().map(StreamingGraph.Event::node).toList();

        assertThat(nodes).containsExactly("approve", "answer", "__END__");
        assertThat(events).anySatisfy(e ->
                assertThat(e.message()).contains("审批结论: approved"));
    }

    @Test
    @DisplayName("节点事件顺序稳定：retrieve 在 call_tool 之前")
    void eventOrderIsStable() throws Exception {
        CompiledGraph<AgentState> graph = StreamingGraph.build(dir);

        List<String> nodes = StreamingGraph.streamStart(graph, "s-3").stream()
                .map(StreamingGraph.Event::node).toList();

        assertThat(nodes.indexOf("retrieve")).isLessThan(nodes.indexOf("call_tool"));
    }
}
