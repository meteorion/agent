package com.example.servicedesk.devtools;

import com.example.servicedesk.graph.HandoffGraph;
import com.example.servicedesk.graph.SupervisorGraph;
import java.util.List;
import org.bsc.langgraph4j.state.AgentState;

/**
 * 4.3 的演示：同一个问题，两种拓扑的"上下文归属"与"谁写答复"。
 */
public final class TopologyDemo {

    private TopologyDemo() {
    }

    public static void main(String[] args) throws Exception {
        List<String> questions = List.of("账单争议怎么提交", "zhang.san 有 vpn-reset 权限吗", "会议室在哪");

        System.out.println("=== 拓扑 A：Supervisor（主管持有上下文并汇总）===");
        for (String question : questions) {
            AgentState state = SupervisorGraph.run(SupervisorGraph.build(), question);
            System.out.printf("  Q: %-26s route=%-7s answer=%s%n",
                    question, state.value("route", ""), state.value("answer", ""));
        }

        System.out.println();
        System.out.println("=== 拓扑 B：Handoff（上下文移交，工人直接答复）===");
        for (String question : questions) {
            AgentState state = HandoffGraph.run(HandoffGraph.build(), question);
            System.out.printf("  Q: %-26s active=%-7s answer=%s%n",
                    question, state.value("activeAgent", ""), state.value("answer", ""));
        }

        System.out.println();
        System.out.println("=== 对照 ===");
        System.out.println("Supervisor: 主管写 answer，工人只写 workerResult；多一次汇总往返");
        System.out.println("Handoff   : 工人写 answer，主管退出；少一次往返，但主管无法再纠正措辞");
    }
}
