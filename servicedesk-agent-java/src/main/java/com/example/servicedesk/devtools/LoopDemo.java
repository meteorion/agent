package com.example.servicedesk.devtools;

import com.example.servicedesk.graph.LoopGraph;
import org.bsc.langgraph4j.state.AgentState;

/**
 * 3.3 的演示：循环的三种结局。
 */
public final class LoopDemo {

    private LoopDemo() {
    }

    public static void main(String[] args) throws Exception {
        System.out.println("=== ① 循环有进展、且能正常退出（第 2 次命中）===");
        AgentState ok = LoopGraph.run(LoopGraph.build(LoopGraph.Config.succeedsAt(2), 10, true),
                "VPN 密码怎么重置");
        print(ok);

        System.out.println();
        System.out.println("=== ② 一直检索不到：靠 state 里的 maxAttempts 收手 ===");
        AgentState giveUp = LoopGraph.run(LoopGraph.build(LoopGraph.Config.neverSucceeds(), 10, true),
                "食堂几点开饭");
        print(giveUp);

        System.out.println();
        System.out.println("=== ③ 删掉正常退出条件：只能撞迭代上限 ===");
        try {
            LoopGraph.run(LoopGraph.build(LoopGraph.Config.neverSucceeds(), 8, false),
                    "食堂几点开饭");
            System.out.println("不应该走到这里");
        } catch (RuntimeException e) {
            System.out.println("抛出: " + e.getClass().getName());
            System.out.println("消息: " + e.getMessage());
            System.out.println("结论：迭代上限是**刹车**，不是退出机制；撞上它说明循环条件写错了。");
        }
    }

    private static void print(AgentState state) {
        System.out.println("attempts: " + state.<Integer>value("attempts").orElse(0));
        System.out.println("found   : " + state.<Boolean>value("found").orElse(false));
        System.out.println("query   : " + state.value("query", ""));
        System.out.println("answer  : " + state.value("answer", ""));
    }
}
