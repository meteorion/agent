package com.example.servicedesk.devtools;

import com.example.servicedesk.context.ContextIsolation;

/**
 * 4.6 的演示：同一份污染上下文，五种处理的答案与代价。
 */
public final class ContextPollutionDemo {

    private ContextPollutionDemo() {
    }

    public static void main(String[] args) {
        ContextIsolation experiment = ContextIsolation.pollutedTicket();

        System.out.println("问题: " + experiment.question());
        System.out.println("真相: SD-001 = closed（工具结果，最新）");
        System.out.println("污染: 旧闲聊说 open（35 天前，不可信）");
        System.out.println();
        System.out.println("=== 五种处理 ===");
        for (ContextIsolation.Solution solution : ContextIsolation.all()) {
            System.out.println(experiment.report(solution));
        }

        System.out.println();
        System.out.println("=== 冲突直方图（监控用）===");
        experiment.valueHistogram().forEach((value, count) ->
                System.out.printf("  %-8s 出现 %d 次%n", value, count));

        System.out.println();
        System.out.println("=== 结论 ===");
        System.out.println("NONE            : 先说的赢 → 答错（这就是「污染」的定义）");
        System.out.println("FRESHNESS       : 按时间过滤 → 答对，但会误伤长期有效的知识");
        System.out.println("PROVENANCE      : 按来源过滤 → 答对，成本最低");
        System.out.println("DOMAIN_ISOLATION: 按域隔离 → 答对，适合多 Agent 场景");
        System.out.println("CONFLICT_UPFRONT: 检测到两条矛盾 → 不猜，要求澄清（最安全）");
    }
}
