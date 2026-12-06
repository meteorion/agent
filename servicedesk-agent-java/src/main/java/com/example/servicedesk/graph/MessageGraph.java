package com.example.servicedesk.graph;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.bsc.langgraph4j.CompiledGraph;
import org.bsc.langgraph4j.GraphDefinition;
import org.bsc.langgraph4j.GraphStateException;
import org.bsc.langgraph4j.StateGraph;
import org.bsc.langgraph4j.action.AsyncNodeAction;
import org.bsc.langgraph4j.state.Channel;
import org.bsc.langgraph4j.state.Channels;

/**
 * 3.2 的核心对照：**同一个图，只差一个合并规则**。
 *
 * <p>{@link #withAppend()} 给 messages 声明 appender 通道（追加）；{@link #withReplace()}
 * 不声明（默认覆盖）。三个节点各写一条消息，前者剩 3 条，后者只剩最后 1 条。
 */
public final class MessageGraph {

    private MessageGraph() {
    }

    /** 正确写法：messages 用追加合并。 */
    public static CompiledGraph<MemoryState> withAppend() throws GraphStateException {
        Map<String, Channel<?>> schema = Map.of(
                // appender：节点返回的 List 会被**追加**进已有列表，而不是替换
                "messages", Channels.appender(ArrayList::new));
        return build(schema);
    }

    /** 错误写法：不给 messages 声明通道 → 默认覆盖（后写的把前面全冲掉）。 */
    public static CompiledGraph<MemoryState> withReplace() throws GraphStateException {
        return build(Map.of());
    }

    private static CompiledGraph<MemoryState> build(Map<String, Channel<?>> schema)
            throws GraphStateException {
        return new StateGraph<MemoryState>(schema, MemoryState::new)
                // 注意：每个节点只返回**这一条新消息**，不自己拼历史——拼接是 reducer 的职责
                .addNode("turn1", AsyncNodeAction.node_async(
                        state -> Map.of("messages", List.of("user: VPN 密码忘了"), "turn", 1)))
                .addNode("turn2", AsyncNodeAction.node_async(
                        state -> Map.of("messages", List.of("assistant: 分三步，先登录门户"), "turn", 2)))
                .addNode("turn3", AsyncNodeAction.node_async(
                        state -> Map.of("messages", List.of("user: 第二步提示无权限"),
                                "turn", 3, "answer", "需要主管授予 vpn-reset")))
                .addEdge(GraphDefinition.START, "turn1")
                .addEdge("turn1", "turn2")
                .addEdge("turn2", "turn3")
                .addEdge("turn3", GraphDefinition.END)
                .compile();
    }

    /** 跑一遍，返回最终状态。 */
    public static MemoryState run(CompiledGraph<MemoryState> graph) {
        return graph.invoke(Map.of())
                .orElseThrow(() -> new IllegalStateException("图没有产出最终状态"));
    }
}