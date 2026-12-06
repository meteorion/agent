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
 * 3.3 的循环图：「检索 → 判断够不够 → 不够就换关键词再检索」。
 *
 * <p>三个必须同时成立的东西：
 * <ol>
 *   <li><b>退出条件写在 state</b>（attempts / found），不能靠节点里的局部计数器——
 *       否则 3.4 的 checkpointer 恢复后，计数归零，环会重新开始；</li>
 *   <li><b>每次循环都要改变输入</b>（这里给 query 加"尝试轮次"），否则原地打转；</li>
 *   <li><b>迭代上限只做保底</b>（撞上就是 bug 信号），不要拿它当正常退出路径。</li>
 * </ol>
 */
public final class LoopGraph {

    /** maxAttempts：正常退出阈值；succeedAtAttempt=0 表示"永远检索不到"。 */
    public record Config(int maxAttempts, int succeedAtAttempt) {
        public static Config succeedsAt(int attempt) {
            return new Config(3, attempt);
        }

        public static Config neverSucceeds() {
            return new Config(3, 0);
        }
    }

    private LoopGraph() {
    }

    /**
     * @param respectMaxAttempts false 时故意不给正常退出条件——用来观察"撞上迭代上限"
     */
    public static CompiledGraph<AgentState> build(Config config, int maxIterations,
                                                  boolean respectMaxAttempts) throws GraphStateException {
        var graph = new StateGraph<AgentState>(AgentState::new)
                .addNode("retrieve", AsyncNodeAction.node_async(state -> {
                    int attempt = state.<Integer>value("attempts").orElse(0) + 1;
                    String query = state.value("query", "");
                    // 假检索：只有到第 succeedAtAttempt 次才命中（确定性，便于断言）
                    boolean found = config.succeedAtAttempt() > 0 && attempt >= config.succeedAtAttempt();
                    return Map.of(
                            "attempts", attempt,
                            "found", found,
                            "hit", found ? "知识库命中（第 " + attempt + " 次尝试）：" + query : "未命中");
                }))
                .addNode("refine", AsyncNodeAction.node_async(state -> {
                    int attempt = state.<Integer>value("attempts").orElse(1);
                    // 关键：每次换关键词，保证循环有进展（否则就是原地打转）
                    String next = state.value("question", "") + " 【换关键词 #" + (attempt + 1) + "】";
                    return Map.of("query", next);
                }))
                .addNode("answer", AsyncNodeAction.node_async(state -> {
                    boolean found = state.<Boolean>value("found").orElse(false);
                    int attempts = state.<Integer>value("attempts").orElse(0);
                    return Map.of("answer", found
                            ? "检索成功（共 " + attempts + " 次尝试）：" + state.value("hit", "")
                            : "知识库中未找到依据（已尝试 " + attempts + " 次），建议转人工。");
                }))
                .addEdge(GraphDefinition.START, "retrieve")
                .addConditionalEdges("retrieve",
                        AsyncEdgeAction.edge_async(state -> {
                            boolean found = state.<Boolean>value("found").orElse(false);
                            int attempts = state.<Integer>value("attempts").orElse(0);
                            if (found) {
                                return "answer";
                            }
                            // 正常退出：试够次数就收手
                            if (respectMaxAttempts && attempts >= config.maxAttempts()) {
                                return "answer";
                            }
                            // 否则回头再试
                            return "refine";
                        }),
                        Map.of("answer", "answer", "refine", "refine"))
                .addEdge("refine", "retrieve")
                .addEdge("answer", GraphDefinition.END);

        var compiled = graph.compile();
        compiled.setMaxIterations(maxIterations);
        return compiled;
    }

    public static AgentState run(CompiledGraph<AgentState> graph, String question) {
        return graph.invoke(Map.of("question", question, "query", question))
                .orElseThrow(() -> new IllegalStateException("图没有产出最终状态"));
    }
}
