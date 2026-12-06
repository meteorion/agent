package com.example.servicedesk.graph;

import java.util.Map;
import org.bsc.langgraph4j.CompiledGraph;
import org.bsc.langgraph4j.GraphDefinition;
import org.bsc.langgraph4j.GraphStateException;
import org.bsc.langgraph4j.StateGraph;
import org.bsc.langgraph4j.action.AsyncEdgeAction;
import org.bsc.langgraph4j.action.AsyncNodeAction;
import org.bsc.langgraph4j.state.AgentState;

/**
 * 4.3 拓扑二：**Handoff（移交会话）**。
 *
 * <p>谁持有上下文：**被移交的工人**。triage 只做一次路由，然后整个会话交给工人，
 * 由工人直接对用户负责——主管不再出现，也不再汇总。
 *
 * <p>与 Supervisor 的差别是"**谁能写 answer**"：这里工人写，主管不写。
 */
public final class HandoffGraph {

    private HandoffGraph() {
    }

    public static CompiledGraph<AgentState> build() throws GraphStateException {
        return new StateGraph<AgentState>(AgentState::new)
                .addNode("triage", AsyncNodeAction.node_async(state -> {
                    String q = state.value("question", "");
                    String target = q.contains("账单") ? "billing" : q.contains("权限") ? "tech" : "human";
                    // 移交时把"已归属谁"写进状态：后续任何人（包括用户）都能看到当前负责人
                    return Map.of("activeAgent", target, "handoffAt", "triage",
                            "history", java.util.List.of("user: " + q));
                }))
                // 工人直接写 answer（不经主管）
                .addNode("billing", AsyncNodeAction.node_async(state ->
                        Map.of("answer", "【账单专员】已受理：请在 BILL-01 提交争议，我直接跟进。",
                                "activeAgent", "billing")))
                .addNode("tech", AsyncNodeAction.node_async(state ->
                        Map.of("answer", "【权限专员】已受理：zhang.san 拥有 vpn-reset，可直接重置。",
                                "activeAgent", "tech")))
                .addNode("human", AsyncNodeAction.node_async(state ->
                        Map.of("answer", "【服务台】这个问题不在我的范围，已转人工。",
                                "activeAgent", "human")))
                .addEdge(GraphDefinition.START, "triage")
                .addConditionalEdges("triage",
                        AsyncEdgeAction.edge_async(state -> state.value("activeAgent", "human")),
                        Map.of("billing", "billing", "tech", "tech", "human", "human"))
                .addEdge("billing", GraphDefinition.END)
                .addEdge("tech", GraphDefinition.END)
                .addEdge("human", GraphDefinition.END)
                .compile();
    }

    public static AgentState run(CompiledGraph<AgentState> graph, String question) {
        return graph.invoke(Map.of("question", question))
                .orElseThrow(() -> new IllegalStateException("没有产出状态"));
    }
}
