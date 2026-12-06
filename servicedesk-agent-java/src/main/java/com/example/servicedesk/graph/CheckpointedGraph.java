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
import org.bsc.langgraph4j.action.AsyncNodeAction;
import org.bsc.langgraph4j.checkpoint.FileSystemSaver;
import org.bsc.langgraph4j.serializer.std.ObjectStreamStateSerializer;
import org.bsc.langgraph4j.state.AgentState;

/**
 * 3.4：把每个节点的产出落到磁盘，进程被杀后能从上一个检查点继续。
 *
 * <p>三个关键 API（LangGraph4j 1.8.7）：
 * <ul>
 *   <li>{@link FileSystemSaver}：检查点写文件，跨进程可读；</li>
 *   <li>{@link RunnableConfig} 的 `threadId`：同一个会话的检查点归到一条"线程"下；</li>
 *   <li>{@link GraphInput#resume()}：不给新输入，从最后检查点继续。</li>
 * </ul>
 *
 * <p>注意 `act` 节点的 `beforeAct` 钩子：CLI 用它 `System.exit` 模拟"执行到一半被杀"，
 * 测试用它抛异常模拟崩溃——**同一个崩溃点，两种验证方式**。
 */
public final class CheckpointedGraph {

    public static final String NODE_PLAN = "plan";
    public static final String NODE_ACT = "act";
    public static final String NODE_FINISH = "finish";

    private CheckpointedGraph() {
    }

    /** @param beforeAct 在 act 节点真正写结果之前执行；抛异常或退出进程就模拟"崩溃" */
    public static CompiledGraph<AgentState> build(Path checkpointDir, Runnable beforeAct)
            throws GraphStateException {
        FileSystemSaver saver = new FileSystemSaver(checkpointDir,
                new ObjectStreamStateSerializer<AgentState>(AgentState::new));

        CompileConfig config = CompileConfig.builder()
                .checkpointSaver(saver)
                .recursionLimit(10)
                .build();

        return new StateGraph<AgentState>(AgentState::new)
                .addNode(NODE_PLAN, AsyncNodeAction.node_async(
                        state -> Map.of("step", NODE_PLAN, "plan", "查资产 + 核对权限")))
                .addNode(NODE_ACT, AsyncNodeAction.node_async(state -> {
                    beforeAct.run();   // ← 崩溃点
                    return Map.of("step", NODE_ACT, "result", "已提交重置请求 RST-0001");
                }))
                .addNode(NODE_FINISH, AsyncNodeAction.node_async(
                        state -> Map.of("step", NODE_FINISH, "answer", "完成：可回复用户")))
                .addEdge(GraphDefinition.START, NODE_PLAN)
                .addEdge(NODE_PLAN, NODE_ACT)
                .addEdge(NODE_ACT, NODE_FINISH)
                .addEdge(NODE_FINISH, GraphDefinition.END)
                .compile(config);
    }

    public static RunnableConfig config(String threadId) {
        return RunnableConfig.builder().threadId(threadId).build();
    }

    /** 第一次执行：给初始输入。 */
    public static AgentState start(CompiledGraph<AgentState> graph, String threadId, Map<String, Object> input) {
        return graph.invoke(input, config(threadId))
                .orElseThrow(() -> new IllegalStateException("图没有产出最终状态"));
    }

    /** 续跑：**不给新输入**，从最后检查点继续。 */
    public static AgentState resume(CompiledGraph<AgentState> graph, String threadId) {
        return graph.invoke(GraphInput.resume(), config(threadId))
                .orElseThrow(() -> new IllegalStateException("恢复后没有产出最终状态"));
    }
}
