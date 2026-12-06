package com.example.servicedesk.graph;

import java.nio.file.Path;
import java.util.Map;
import org.bsc.langgraph4j.CompileConfig;
import org.bsc.langgraph4j.CompiledGraph;
import org.bsc.langgraph4j.GraphDefinition;
import org.bsc.langgraph4j.GraphInput;
import org.bsc.langgraph4j.GraphStateException;
import org.bsc.langgraph4j.RunnableConfig;
import org.bsc.langgraph4j.StateGraph;
import org.bsc.langgraph4j.action.AsyncEdgeAction;
import org.bsc.langgraph4j.action.AsyncNodeAction;
import org.bsc.langgraph4j.checkpoint.FileSystemSaver;
import org.bsc.langgraph4j.serializer.std.ObjectStreamStateSerializer;
import org.bsc.langgraph4j.state.AgentState;

/**
 * 3.7：子图 + 主图，M3 端到端验收。
 *
 * <p>结构：
 * <pre>
 *   主图：intake → tools(子图) → 有货? → approve(门禁) → approved? → act | fallback → answer
 *                                    └─ 无货 ──────────────────────▶ human  ─────▶ answer
 *   子图：query_asset → query_permission
 * </pre>
 *
 * <p>为什么拆子图：查资产与查权限是**可以独立复用**的能力（2.7 的 MCP 工具就是它们）。
 * 拆出去之后，主图只关心"有没有货、批不批"，不再关心查了几步。
 */
public final class M3Graph {

    public static final String PAUSE_BEFORE = "approve";

    private M3Graph() {
    }

    /** 子图：查资产 → 查权限。独立编译、可单独测试。 */
    public static CompiledGraph<AgentState> toolsSubgraph() throws GraphStateException {
        return new StateGraph<AgentState>(AgentState::new)
                .addNode("query_asset", AsyncNodeAction.node_async(state -> {
                    String assetId = state.value("assetId", "");
                    boolean found = "NB-2041".equalsIgnoreCase(assetId);
                    return Map.of("found", found,
                            "assetInfo", found ? "NB-2041 归属 zhang.san" : "台账无此资产");
                }))
                .addNode("query_permission", AsyncNodeAction.node_async(state -> {
                    String role = state.value("role", "");
                    boolean hasPermission = "vpn-reset".equals(role);
                    return Map.of("hasPermission", hasPermission,
                            "permissionInfo", hasPermission ? "拥有 vpn-reset" : "无 vpn-reset");
                }))
                .addEdge(GraphDefinition.START, "query_asset")
                .addEdge("query_asset", "query_permission")
                .addEdge("query_permission", GraphDefinition.END)
                .compile();
    }

    public static CompiledGraph<AgentState> build(Path checkpointDir, Runnable beforeAct)
            throws GraphStateException {
        FileSystemSaver saver = new FileSystemSaver(checkpointDir,
                new ObjectStreamStateSerializer<AgentState>(AgentState::new));

        return new StateGraph<AgentState>(AgentState::new)
                .addNode("intake", AsyncNodeAction.node_async(state -> Map.of("step", "intake")))
                // 子图作为主图的一个节点
                .addNode("tools", toolsSubgraph())
                .addNode("approve", AsyncNodeAction.node_async(state -> {
                    boolean approved = state.<Boolean>value("approved").orElse(false);
                    return Map.of("step", "approve", "decision", approved ? "approved" : "rejected");
                }))
                .addNode("act", AsyncNodeAction.node_async(state -> {
                    beforeAct.run();
                    return Map.of("step", "act", "result", "已提交重置 RST-0001");
                }))
                .addNode("fallback", AsyncNodeAction.node_async(
                        state -> Map.of("step", "fallback", "result", "审批被拒，已转人工复核")))
                .addNode("human", AsyncNodeAction.node_async(
                        state -> Map.of("step", "human", "result", "资产不存在，转人工核对编号")))
                .addNode("answer", AsyncNodeAction.node_async(
                        state -> Map.of("step", "answer", "answer", "完成：" + state.value("result", ""))))
                .addEdge(GraphDefinition.START, "intake")
                .addEdge("intake", "tools")
                // 子图跑完后：没找到资产就不必审批，直接转人工
                .addConditionalEdges("tools",
                        AsyncEdgeAction.edge_async(state -> state.<Boolean>value("found").orElse(false)
                                ? "approve" : "human"),
                        Map.of("approve", "approve", "human", "human"))
                .addConditionalEdges(PAUSE_BEFORE,
                        AsyncEdgeAction.edge_async(state -> state.value("decision", "rejected")),
                        Map.of("approved", "act", "rejected", "fallback"))
                .addEdge("act", "answer")
                .addEdge("fallback", "answer")
                .addEdge("human", "answer")
                .addEdge("answer", GraphDefinition.END)
                .compile(CompileConfig.builder()
                        .checkpointSaver(saver)
                        .interruptBefore(PAUSE_BEFORE)
                        .recursionLimit(15)
                        .build());
    }

    public static RunnableConfig config(String threadId) {
        return RunnableConfig.builder().threadId(threadId).build();
    }

    public static AgentState start(CompiledGraph<AgentState> graph, String threadId,
                                   String assetId, String role) {
        return graph.invoke(Map.of("assetId", assetId, "role", role), config(threadId))
                .orElseThrow(() -> new IllegalStateException("没有产出状态"));
    }

    public static AgentState approve(CompiledGraph<AgentState> graph, String threadId, boolean approved) {
        return graph.invoke(GraphInput.resume(Map.of("approved", approved)), config(threadId))
                .orElseThrow(() -> new IllegalStateException("没有产出状态"));
    }
}
