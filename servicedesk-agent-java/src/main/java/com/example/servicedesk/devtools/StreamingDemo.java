package com.example.servicedesk.devtools;

import com.example.servicedesk.graph.StreamingGraph;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.bsc.langgraph4j.CompiledGraph;
import org.bsc.langgraph4j.state.AgentState;

/** 3.6 的演示：节点事件流 vs 只发最终答案。 */
public final class StreamingDemo {

    private StreamingDemo() {
    }

    public static void main(String[] args) throws Exception {
        Path dir = Path.of("target/streaming-demo");
        Files.createDirectories(dir);
        CompiledGraph<AgentState> graph = StreamingGraph.build(dir);

        System.out.println("=== ① 流式执行（到审批点停）===");
        List<StreamingGraph.Event> before = StreamingGraph.streamStart(graph, "s-1");
        print(before);
        System.out.println("事件数: " + before.size()
                + "，是否有 answer 事件: " + before.stream().anyMatch(e -> e.node().equals("answer")));

        System.out.println();
        System.out.println("=== ② 审批通过后继续流式执行 ===");
        List<StreamingGraph.Event> after = StreamingGraph.streamResume(graph, "s-1");
        print(after);

        System.out.println();
        System.out.println("=== ③ 对照：首个业务事件 vs 阶段完成 ===");
        long firstNode = firstNodeMillis(before);
        long last = before.isEmpty() ? 0 : before.get(before.size() - 1).elapsedMillis();
        System.out.printf("首个业务事件: %dms（用户此刻看到「检索中」）%n", firstNode);
        System.out.printf("阶段完成    : %dms（用户看到「等审批」）%n", last);
        System.out.println("若只发最终答案：用户在这段时间里看到的是空白。");
        System.out.println();
        System.out.println("注意：__START__/__END__ 也是事件（框架的边界标记）；");
        System.out.println("      同一批次的多个节点可能共享时间戳——**顺序可信，逐节点延迟不可信**。");
    }

    private static long firstNodeMillis(List<StreamingGraph.Event> events) {
        return events.stream()
                .filter(e -> !e.node().startsWith("__"))
                .findFirst()
                .map(StreamingGraph.Event::elapsedMillis)
                .orElse(0L);
    }

    private static void print(List<StreamingGraph.Event> events) {
        for (StreamingGraph.Event event : events) {
            System.out.printf("  [%4dms] %-12s %s%n",
                    event.elapsedMillis(), event.node(), event.message());
        }
    }
}