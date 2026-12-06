package com.example.servicedesk.graph;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.bsc.langgraph4j.CompileConfig;
import org.bsc.langgraph4j.CompiledGraph;
import org.bsc.langgraph4j.GraphDefinition;
import org.bsc.langgraph4j.GraphInput;
import org.bsc.langgraph4j.GraphStateException;
import org.bsc.langgraph4j.NodeOutput;
import org.bsc.langgraph4j.RunnableConfig;
import org.bsc.langgraph4j.StateGraph;
import org.bsc.langgraph4j.action.AsyncNodeAction;
import org.bsc.langgraph4j.checkpoint.FileSystemSaver;
import org.bsc.langgraph4j.serializer.std.ObjectStreamStateSerializer;
import org.bsc.langgraph4j.state.AgentState;

/**
 * 3.6：把"图在干嘛"流式讲给用户。
 *
 * <p>关键认识：**流式的单位是"节点事件"，不是"字"**。
 * 用户看到的进度（检索中 → 调工具 → 等审批）就是节点输出的顺序；
 * 只发最终答案 = 用户盯着空白等 8 秒。
 */
public final class StreamingGraph {

    /** 一条对用户可见的事件：节点名 + 该节点的说明 + 相对开始的毫秒。 */
    public record Event(String node, String message, long elapsedMillis) {
    }

    private StreamingGraph() {
    }

    public static CompiledGraph<AgentState> build(Path checkpointDir) throws GraphStateException {
        FileSystemSaver saver = new FileSystemSaver(checkpointDir,
                new ObjectStreamStateSerializer<AgentState>(AgentState::new));

        return new StateGraph<AgentState>(AgentState::new)
                .addNode("retrieve", AsyncNodeAction.node_async(state -> {
                    sleep(120);
                    return Map.of("step", "retrieve", "hit", "知识库命中 2 条");
                }))
                .addNode("call_tool", AsyncNodeAction.node_async(state -> {
                    sleep(160);
                    return Map.of("step", "call_tool", "tool", "query_permission -> 有 vpn-reset");
                }))
                .addNode("approve", AsyncNodeAction.node_async(state -> {
                    boolean approved = state.<Boolean>value("approved").orElse(false);
                    return Map.of("step", "approve", "decision", approved ? "approved" : "rejected");
                }))
                .addNode("answer", AsyncNodeAction.node_async(state -> {
                    sleep(100);
                    return Map.of("step", "answer", "answer", "已按知识库给出重置步骤，并记录审批结论");
                }))
                .addEdge(GraphDefinition.START, "retrieve")
                .addEdge("retrieve", "call_tool")
                .addEdge("call_tool", "approve")
                .addEdge("approve", "answer")
                .addEdge("answer", GraphDefinition.END)
                .compile(CompileConfig.builder()
                        .checkpointSaver(saver)
                        .interruptBefore("approve")     // 审批点：流到这里就停
                        .recursionLimit(10)
                        .build());
    }

    public static RunnableConfig config(String threadId) {
        return RunnableConfig.builder().threadId(threadId).build();
    }

    /** 开始一次流式执行，收集事件（跑到审批点为止）。 */
    public static List<Event> streamStart(CompiledGraph<AgentState> graph, String threadId) {
        long start = System.nanoTime();
        List<Event> events = new ArrayList<>();
        for (NodeOutput<AgentState> output : graph.stream(
                Map.of("request", "重置 zhang.san 的 VPN 凭据"), config(threadId))) {
            events.add(new Event(output.node(), describe(output), elapsed(start)));
        }
        return List.copyOf(events);
    }

    /** 批准后继续流式执行。 */
    public static List<Event> streamResume(CompiledGraph<AgentState> graph, String threadId) {
        long start = System.nanoTime();
        List<Event> events = new ArrayList<>();
        for (NodeOutput<AgentState> output : graph.stream(
                GraphInput.resume(Map.of("approved", true)), config(threadId))) {
            events.add(new Event(output.node(), describe(output), elapsed(start)));
        }
        return List.copyOf(events);
    }

    private static String describe(NodeOutput<AgentState> output) {
        AgentState state = output.state();
        String step = state.value("step", "");
        return switch (output.node()) {
            case "retrieve" -> "检索中… " + state.value("hit", "");
            case "call_tool" -> "调工具… " + state.value("tool", "");
            case "approve" -> "审批结论: " + state.value("decision", "");
            case "answer" -> "生成答复… " + step;
            default -> step.isBlank() ? output.node() : output.node() + "(" + step + ")";
        };
    }

    private static long elapsed(long startNanos) {
        return Duration.ofNanos(System.nanoTime() - startNanos).toMillis();
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
