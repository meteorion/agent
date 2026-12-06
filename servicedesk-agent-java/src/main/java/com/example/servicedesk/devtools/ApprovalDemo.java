package com.example.servicedesk.devtools;

import com.example.servicedesk.graph.ApprovalGraph;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.bsc.langgraph4j.CompiledGraph;
import org.bsc.langgraph4j.StateGraph;
import org.bsc.langgraph4j.state.AgentState;

/**
 * 3.5 的演示：暂停、批准、拒绝、重复恢复。
 */
public final class ApprovalDemo {

    private ApprovalDemo() {
    }

    public static void main(String[] args) throws Exception {
        Path dir = Path.of("target/approval-demo");
        Files.createDirectories(dir);

        System.out.println("=== ① 跑到审批点：图停住了 ===");
        CompiledGraph<AgentState> graph = ApprovalGraph.build(dir, () -> { });
        AgentState paused = ApprovalGraph.start(graph, "t-approve");
        System.out.println("step      : " + paused.value("step", ""));
        System.out.println("proposal  : " + paused.value("proposal", ""));
        System.out.println("有 answer 吗: " + (!paused.value("answer", "").isBlank()));

        System.out.println();
        System.out.println("=== ② 批准：注入 approved=true 并继续 ===");
        AgentState approved = ApprovalGraph.approve(graph, "t-approve", true);
        System.out.println("step   : " + approved.value("step", ""));
        System.out.println("result : " + approved.value("result", ""));
        System.out.println("actCount: " + approved.<Integer>value("actCount").orElse(0));

        System.out.println();
        System.out.println("=== ③ 拒绝：另一个会话，走降级路径 ===");
        CompiledGraph<AgentState> graph2 = ApprovalGraph.build(dir, () -> { });
        ApprovalGraph.start(graph2, "t-reject");
        AgentState rejected = ApprovalGraph.approve(graph2, "t-reject", false);
        System.out.println("step   : " + rejected.value("step", ""));
        System.out.println("result : " + rejected.value("result", ""));
        System.out.println("actCount: " + rejected.<Integer>value("actCount").orElse(0) + "（拒绝时不执行副作用）");

        System.out.println();
        System.out.println("=== ④ 重复恢复已完成的会话：副作用不重复 ===");
        AgentState again = ApprovalGraph.approve(graph, "t-approve", true);
        System.out.println("step   : " + again.value("step", ""));
        System.out.println("actCount: " + again.<Integer>value("actCount").orElse(0) + "（与 ② 相同）");
        System.out.println("模板元数据: " + Map.of("threads", "2 个（t-approve / t-reject）"));
        // 避免 IDE 报未使用
        StateGraph.class.getName();
    }
}
