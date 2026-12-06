package com.example.servicedesk.graph;

import java.util.ArrayList;
import java.util.List;

/**
 * 4.1：把"要不要多 Agent"从争论变成一次打分。
 *
 * <p>判据只有五条，每条都能给出**证据**（工具数、共享状态字段数、是否独立部署等），
 * 而不是"感觉复杂了"。分数落在哪一档，对应三种部署形态：
 * <b>单图 / 子图 / 多 Agent（A2A）</b>。
 *
 * <p>注意：分数只做**决策辅助**，最终仍然是人拍板——尤其是"团队独立迭代"这类组织因素，
 * 代码永远算不出来。
 */
public final class MultiAgentDecision {

    /**
     * 一个需求的形态。
     *
     * @param toolCount          需要暴露给模型的动作数（>12 时上下文压力明显）
     * @param sharedStateFields  多个能力要共享的状态字段数（越多耦合越重）
     * @param independentDeploy  是否需要独立部署/独立扩缩容
     * @param independentTeam    是否由不同团队独立迭代发布
     * @param avgSteps           一次任务的典型步数
     * @param needsHardIsolation 是否必须做"上下文强隔离"（例如敏感域互不可见）
     */
    public record Criteria(
            int toolCount,
            int sharedStateFields,
            boolean independentDeploy,
            boolean independentTeam,
            int avgSteps,
            boolean needsHardIsolation) {
    }

    /** 结论：单图 / 子图 / 多 Agent，外加分数与逐条理由。 */
    public record Verdict(String shape, int score, List<String> reasons) {
    }

    private MultiAgentDecision() {
    }

    public static Verdict evaluate(Criteria c) {
        int score = 0;
        List<String> reasons = new ArrayList<>();

        if (c.toolCount() > 12) {
            score += 3;   // 上下文压力是"拆"的强信号
            reasons.add("工具 " + c.toolCount() + " 个（>12）：单 Agent 的 tools 定义会吃掉大量上下文");
        } else {
            reasons.add("工具 " + c.toolCount() + " 个（≤12）：上下文压力可接受");
        }

        if (c.sharedStateFields() > 8) {
            score += 2;
            reasons.add("共享状态 " + c.sharedStateFields() + " 个字段（>8）：拆开后状态同步成本高");
        } else {
            reasons.add("共享状态 " + c.sharedStateFields() + " 个字段：耦合可控");
        }

        if (c.independentDeploy()) {
            score += 2;
            reasons.add("需要独立部署/扩缩容：进程内函数调用做不到");
        }
        if (c.independentTeam()) {
            score += 3;   // 组织分层：发布节奏不同，是最硬的理由
            reasons.add("不同团队独立迭代：发布节奏不同，硬塞一个进程会互相拖死");
        }
        if (c.avgSteps() > 8) {
            score += 1;
            reasons.add("典型 " + c.avgSteps() + " 步：单图仍可表达，但要靠子图分块");
        }
        if (c.needsHardIsolation()) {
            score += 2;
            reasons.add("需要上下文强隔离：不同域的数据不能进同一个 prompt");
        }

        String shape = score >= 5 ? "多 Agent（A2A）" : score >= 3 ? "子图 / 单一进程内拆分" : "单图就够";
        return new Verdict(shape, score, List.copyOf(reasons));
    }

    /** 便于日志的一行摘要。 */
    public static String summarize(String name, Criteria c) {
        Verdict v = evaluate(c);
        return "%s -> %s（score=%d）".formatted(name, v.shape(), v.score());
    }
}
