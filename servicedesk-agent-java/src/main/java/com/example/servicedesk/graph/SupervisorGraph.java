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
 * 4.3 拓扑一：**Supervisor（主管分派 + 汇总）**。
 *
 * <p>谁持有上下文：**主管**。工人只做一件事、返回结果，答复由主管统一生成。
 * 好处是口径统一、易加"驳回重做"；代价是多一次往返，且工人在流程里没话语权。
 */
public final class SupervisorGraph {

    private SupervisorGraph() {
    }

    public static CompiledGraph<AgentState> build() throws GraphStateException {
        return new StateGraph<AgentState>(AgentState::new)
                .addNode("supervisor", AsyncNodeAction.node_async(state -> {
                    String q = state.value("question", "");
                    String route = q.contains("账单") ? "billing" : q.contains("权限") ? "tech" : "human";
                    return Map.of("route", route, "supervisorNotes", "主管已分派给 " + route);
                }))
                .addNode("billing", AsyncNodeAction.node_async(
                        state -> Map.of("workerResult", "账单问题：已核对，需在 BILL-01 提交争议")))
                .addNode("tech", AsyncNodeAction.node_async(
                        state -> Map.of("workerResult", "权限问题：zhang.san 拥有 vpn-reset")))
                .addNode("human", AsyncNodeAction.node_async(
                        state -> Map.of("workerResult", "无法分派：需要人工介入")))
                // 主管汇总：只有这里能写 answer
                .addNode("aggregate", AsyncNodeAction.node_async(state ->
                        Map.of("answer", "【主管汇总】" + state.value("workerResult", "")
                                + "（分派依据：" + state.value("supervisorNotes", "") + "）")))
                .addEdge(GraphDefinition.START, "supervisor")
                .addConditionalEdges("supervisor",
                        AsyncEdgeAction.edge_async(state -> state.value("route", "human")),
                        Map.of("billing", "billing", "tech", "tech", "human", "human"))
                .addEdge("billing", "aggregate")
                .addEdge("tech", "aggregate")
                .addEdge("human", "aggregate")
                .addEdge("aggregate", GraphDefinition.END)
                .compile();
    }

    public static AgentState run(CompiledGraph<AgentState> graph, String question) {
        return graph.invoke(Map.of("question", question))
                .orElseThrow(() -> new IllegalStateException("没有产出状态"));
    }
}
