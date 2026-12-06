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
 * 同一个分诊流程，用状态图写。
 *
 * <p>三个肉眼可见的差别（3.1 的核心论点）：
 * <ol>
 *   <li><b>分支集中在一处</b>：`addConditionalEdges` 一张映射表写完，不在业务代码中间；</li>
 *   <li><b>加节点不动别人</b>：插一个"计费争议"只要 addNode + addEdge + 映射表加一行；</li>
 *   <li><b>能画出来</b>：节点与边就是数据结构，图不是画出来的，是定义本身（见正文 Mermaid）。</li>
 * </ol>
 *
 * <p>注意 LangGraph4j 的 API 与 Python 版**不同名**：Java 侧 `StateGraph` → `compile()` →
 * `CompiledGraph.invoke(...)` 返回 `Optional<State>`；同步节点用 `AsyncNodeAction.node_async(...)` 包一层。
 */
public final class TriageGraph {

    private final CompiledGraph<AgentState> compiled;

    public TriageGraph() {
        try {
            compiled = build().compile();
        } catch (GraphStateException e) {
            // 图定义错误（缺节点、缺边）应该在启动时就炸，而不是等到第一次请求
            throw new IllegalStateException("状态图编译失败: " + e.getMessage(), e);
        }
        compiled.setMaxIterations(10);
    }

    private static StateGraph<AgentState> build() throws GraphStateException {
        return new StateGraph<AgentState>(AgentState::new)
                .addNode("classify", AsyncNodeAction.node_async(
                        state -> Map.of("route", classify(state.value("question", "")))))
                .addNode("kb", AsyncNodeAction.node_async(
                        state -> Map.of("answer", "知识库答复：重置 VPN 密码分三步，第一步登录门户…")))
                .addNode("permission", AsyncNodeAction.node_async(
                        state -> Map.of("answer", "权限答复：zhang.san 拥有 vpn-reset，可直接执行。")))
                .addNode("human", AsyncNodeAction.node_async(
                        state -> Map.of("answer", "转人工：该问题不在知识库与权限系统的覆盖范围内。")))
                .addEdge(GraphDefinition.START, "classify")
                // 分支只有这一处：classify 的返回值 → 节点名
                .addConditionalEdges("classify", AsyncEdgeAction.edge_async(
                                state -> state.value("route", "human")),
                        Map.of("kb", "kb", "permission", "permission", "human", "human"))
                .addEdge("kb", GraphDefinition.END)
                .addEdge("permission", GraphDefinition.END)
                .addEdge("human", GraphDefinition.END);
    }

    /** 与 IfFlow 完全相同的输入输出契约，便于对照。 */
    public IfFlow.Decision run(String question) {
        AgentState state = compiled.invoke(Map.of("question", question == null ? "" : question))
                .orElseThrow(() -> new IllegalStateException("图没有产出最终状态"));
        return new IfFlow.Decision(state.value("route", ""), state.value("answer", ""));
    }

    /** 分诊规则：抽成静态方法，节点里只做"读状态、算、写状态"。 */
    static String classify(String question) {
        String q = question == null ? "" : question.toLowerCase();
        if (q.contains("怎么") || q.contains("步骤") || q.contains("流程")) {
            return "kb";
        }
        if (q.contains("权限") || q.contains("角色")) {
            return "permission";
        }
        return "human";
    }
}
