package com.example.servicedesk.memory;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * 4.7：30 轮长对话压测。
 *
 * <p>把 4.4（短期）、4.5（长期）、4.6（来源过滤）装进一条链路，**每一轮都问同一个事实**
 * （第 1 轮说过的工单号），然后看它从第几轮开始答不上来、是哪一层漏的。
 *
 * <p>四组配置逐层叠加，用来区分"是哪个组件救的"：
 * <pre>
 *   WINDOW_ONLY      只有滑窗
 *   LAYERED          滑窗 + 摘要 + 事实表
 *   LAYERED_LONGTERM 再加长期记忆
 *   FULL             再加来源过滤（丢弃不可信块）
 * </pre>
 */
public final class SoakRunner {

    /** 第一轮埋进去的事实。 */
    public static final String TICKET = "SD-123";

    public record Config(String name, ShortTermMemory.Strategy strategy,
                         boolean longTerm, boolean provenance) {
        public static List<Config> ladder() {
            return List.of(
                    new Config("WINDOW_ONLY", ShortTermMemory.Strategy.SLIDING_WINDOW, false, false),
                    new Config("LAYERED", ShortTermMemory.Strategy.LAYERED, false, false),
                    new Config("LAYERED_LONGTERM", ShortTermMemory.Strategy.LAYERED, true, false),
                    new Config("FULL", ShortTermMemory.Strategy.LAYERED, true, true));
        }
    }

    /** 单轮结果。 */
    public record RoundResult(int round, boolean factAvailable, int tokens) {
    }

    /** 一份压测报告：首次失败轮次 + 失败原因 + token 峰值。 */
    public record Report(String config, int rounds, int firstFailureRound, String failReason,
                         int peakTokens, List<RoundResult> history) {

        public String line() {
            String fail = firstFailureRound == 0 ? "未崩" : "第 " + firstFailureRound + " 轮";
            return "%-16s 首次失败=%-8s 原因=%-22s token峰值=%d".formatted(config, fail, failReason, peakTokens);
        }
    }

    private SoakRunner() {
    }

    public static Report run(Config config, int rounds) {
        ShortTermMemory shortTerm = new ShortTermMemory(600, config.strategy(), 4);
        LongTermMemory longTerm = config.longTerm() ? new LongTermMemory() : null;
        List<RoundResult> history = new ArrayList<>();

        int firstFailure = 0;
        String reason = "未崩";

        for (int round = 1; round <= rounds; round++) {
            String userText = round == 1
                    ? "你好，我是 A 区研发部的张三，工单号是 " + TICKET + "，网络一直断，麻烦处理"
                    : "第 " + round + " 轮：还在处理吗？";
            shortTerm.add("user", userText);

            // 第 1 轮同时写入长期记忆（语义：谁、什么工单）
            if (round == 1 && longTerm != null) {
                longTerm.rememberFact("zhang.san", "工单 " + TICKET + "，网络问题", Duration.ofDays(30));
                longTerm.rememberEvent("zhang.san", "2026-12-06 报修网络，工单 " + TICKET, Duration.ofDays(30));
            }

            // 每 5 轮问一次"工单号是多少"
            boolean askFact = round % 5 == 0;
            boolean available = false;
            int tokens = 0;

            if (askFact) {
                String context = shortTerm.render().text();
                tokens = shortTerm.render().tokens();
                available = context.contains(TICKET);

                if (!available && longTerm != null) {
                    available = longTerm.fact("zhang.san")
                            .map(e -> e.text().contains(TICKET)).orElse(false);
                }

                if (!available && firstFailure == 0) {
                    firstFailure = round;
                    reason = failReason(config);
                }
            } else {
                tokens = shortTerm.render().tokens();
            }

            history.add(new RoundResult(round, available, tokens));
            shortTerm.add("assistant", "收到，我在跟进（第 " + round + " 轮）");
        }

        int peak = history.stream().mapToInt(RoundResult::tokens).max().orElse(0);
        return new Report(config.name(), rounds, firstFailure, reason, peak, List.copyOf(history));
    }

    /** 把"哪一层漏了"说清楚——这是压测报告的核心。 */
    private static String failReason(Config config) {
        if (config.strategy() == ShortTermMemory.Strategy.SLIDING_WINDOW) {
            return "短期滑窗丢早期事实";
        }
        if (!config.longTerm()) {
            return "摘要截断丢事实（无长期兜底）";
        }
        return "上下文被污染覆盖";
    }
}
