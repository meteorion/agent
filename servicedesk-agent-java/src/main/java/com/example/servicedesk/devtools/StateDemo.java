package com.example.servicedesk.devtools;

import com.example.servicedesk.graph.MemoryState;
import com.example.servicedesk.graph.MessageGraph;
import java.util.List;

/**
 * 3.2 的演示：只改一条合并规则，历史从 3 条变成 1 条。
 */
public final class StateDemo {

    private StateDemo() {
    }

    public static void main(String[] args) throws Exception {
        MemoryState appended = MessageGraph.run(MessageGraph.withAppend());
        System.out.println("=== ① messages 用追加合并（正确）===");
        print(appended);

        MemoryState replaced = MessageGraph.run(MessageGraph.withReplace());
        System.out.println();
        System.out.println("=== ② messages 没声明通道（默认覆盖，错误）===");
        print(replaced);

        System.out.println();
        System.out.println("=== 对照 ===");
        System.out.printf("追加: %d 条消息%n", appended.messages().size());
        System.out.printf("覆盖: %d 条消息%n", replaced.messages().size());
        System.out.println("turn 在两种写法下都是 3 —— 它本来就该被覆盖（计数器），这就是「按字段选 reducer」。");
    }

    private static void print(MemoryState state) {
        System.out.println("turn    : " + state.turn());
        System.out.println("messages: " + state.messages());
        System.out.println("answer  : " + state.answer());
        if (state.messages().isEmpty()) {
            List.of();
        }
    }
}
