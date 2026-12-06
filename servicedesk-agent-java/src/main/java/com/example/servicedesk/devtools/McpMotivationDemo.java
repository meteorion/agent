package com.example.servicedesk.devtools;

import com.example.servicedesk.tools.ToolBudget;
import java.util.List;

/**
 * 2.2 的演示："多接几个系统"到底有多贵——两个成本，两个数。
 */
public final class McpMotivationDemo {

    private McpMotivationDemo() {
    }

    public static void main(String[] args) {
        System.out.println("=== ① 工具定义吃掉的上下文（每个系统 5 个工具）===");
        for (int window : new int[] {8_192, 128_000}) {
            System.out.printf("%n上下文窗口 %,d tokens：%n", window);
            System.out.printf("%-8s %-8s %-10s %-10s%n", "系统数", "工具数", "tools tokens", "占窗口");
            List<ToolBudget.Point> curve = ToolBudget.curve(20, 5, window);
            for (ToolBudget.Point point : curve) {
                System.out.printf("%-8d %-8d %-12d %.1f%%%s%n",
                        point.systems(), point.toolCount(), point.tokens(), point.percentOfWindow(),
                        point.overBudget() ? "  ← 超了" : "");
            }
        }

        System.out.println();
        System.out.println("=== ② 集成套数：N 个 Agent × M 个系统 ===");
        System.out.printf("%-10s %-10s %-16s %-16s%n", "Agent", "系统", "不用协议(相乘)", "用协议(相加)");
        for (int[] pair : new int[][] {{1, 5}, {3, 5}, {5, 5}, {5, 20}}) {
            int agents = pair[0];
            int systems = pair[1];
            System.out.printf("%-10d %-10d %-18d %-18d%n",
                    agents, systems,
                    ToolBudget.integrationsWithoutProtocol(agents, systems),
                    ToolBudget.integrationsWithProtocol(agents, systems));
        }

        System.out.println();
        System.out.println("=== ③ 结论 ===");
        System.out.println("上下文这一侧：工具定义按 token 计费，而且每次请求都重新付一遍。");
        System.out.println("集成这一侧：不统一协议，适配套数随 Agent 数 × 系统数增长；统一协议后变成相加。");
        System.out.println("MCP 解决的是这两件事的交集：工具由服务端统一暴露，客户端按需发现。");
    }
}
