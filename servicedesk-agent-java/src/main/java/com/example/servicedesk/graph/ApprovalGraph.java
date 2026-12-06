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
 * 3.5：人工审批门禁。
 *
 * <p>形状：`draft → [在此暂停等审批] → approve → (批准→act | 拒绝→fallback) → finish`。
 *
 * <p>三件事一起成立才算"门禁"：
 * <ol>
 *   <li>暂停点由**代码**指定（`interruptBefore("approve")`），不由模型决定；</li>
 *   <li>审批结论作为**输入**注入（`GraphInput.resume(Map)`），不是让模型猜；</li>
 *   <li>拒绝必须走**降级路径**，而不是异常结束。</li>
 * </ol>
 */
public final class ApprovalGraph {

    public static final String PAUSE_BEFORE = "approve";

    private ApprovalGraph() {
    }

    public static CompiledGraph<AgentState> build(Path checkpointDir, Runnable beforeAct)
            throws GraphStateException {
        FileSystemSaver saver = new FileSystemSaver(checkpointDir,
                new ObjectStreamStateSerializer<AgentState>(AgentState::new));

        CompileConfig config = CompileConfig.builder()
                .checkpointSaver(saver)
                .interruptBefore(PAUSE_BEFORE)     // ← 门禁：执行 approve 之前停下
                .recursionLimit(10)
                .build();

        return new StateGraph<AgentState>(AgentState::new)
                .addNode("draft", AsyncNodeAction.node_async(
                        state -> Map.of("step", "draft", "proposal", "为 zhang.san 重置 VPN 凭据")))
                // approve 节点只做一件事：把审批输入翻译成 decision
                .addNode(PAUSE_BEFORE, AsyncNodeAction.node_async(state -> {
                    boolean approved = state.<Boolean>value("approved").orElse(false);
                    return Map.of("step", "approve", "decision", approved ? "approved" : "rejected");
                }))
                .addNode("act", AsyncNodeAction.node_async(state -> {
                    beforeAct.run();
                    int count = state.<Integer>value("actCount").orElse(0) + 1;
                    return Map.of("step", "act", "actCount", count, "result", "已提交重置 RST-0001");
                }))
                .addNode("fallback", AsyncNodeAction.node_async(
                        state -> Map.of("step", "fallback", "result", "已取消，转人工复核")))
                .addNode("finish", AsyncNodeAction.node_async(
                        state -> Map.of("step", "finish", "answer", "完成：可回复用户")))
                .addEdge(GraphDefinition.START, "draft")
                .addEdge("draft", PAUSE_BEFORE)
                .addConditionalEdges(PAUSE_BEFORE,
                        AsyncEdgeAction.edge_async(state -> state.value("decision", "rejected")),
                        Map.of("approved", "act", "rejected", "fallback"))
                .addEdge("act", "finish")
                .addEdge("fallback", "finish")
                .addEdge("finish", GraphDefinition.END)
                .compile(config);
    }

    public static RunnableConfig config(String threadId) {
        return RunnableConfig.builder().threadId(threadId).build();
    }

    /** 跑到审批点就停。 */
    public static AgentState start(CompiledGraph<AgentState> graph, String threadId) {
        return graph.invoke(Map.of("request", "重置 zhang.san 的 VPN 凭据"), config(threadId))
                .orElseThrow(() -> new IllegalStateException("没有产出状态"));
    }

    /** 注入审批结论并继续。 */
    public static AgentState approve(CompiledGraph<AgentState> graph, String threadId, boolean approved) {
        return graph.invoke(GraphInput.resume(Map.of("approved", approved)), config(threadId))
                .orElseThrow(() -> new IllegalStateException("没有产出状态"));
    }
}
