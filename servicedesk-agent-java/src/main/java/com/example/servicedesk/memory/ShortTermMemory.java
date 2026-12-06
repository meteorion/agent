package com.example.servicedesk.memory;

import com.example.servicedesk.llm.Tokens;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 4.4：短期会话记忆与三种压缩策略。
 *
 * <p>要回答的问题：**30 轮之后，模型还记不记得第 1 轮说过的工单号？**
 * 三种策略的答案分别是：滑窗——不记得；截断式摘要——不记得；分层——记得（靠独立的事实表）。
 *
 * <p>核心结论：**摘要不等于保真**。摘要是有损压缩，必须配一个"不可压缩的事实层"。
 */
public final class ShortTermMemory {

    /** 压缩策略。 */
    public enum Strategy {
        /** 只保留最近 N 轮。 */
        SLIDING_WINDOW,
        /** 旧轮次压成一行摘录（每轮只留前若干字符）。 */
        SUMMARY,
        /** 摘要 + 独立事实表 + 最近窗口。 */
        LAYERED
    }

    /** 一轮对话。 */
    public record Turn(String role, String text) {
    }

    /** 一次渲染的结果：给模型看的文本 + 用了多少 token + 是否保住了关键事实。 */
    public record Rendered(String text, int tokens, int turnsKept, boolean keptFact) {
    }

    /** 事实：工单号/资产号这类"必须原样记住"的短标识。 */
    private static final Pattern FACT = Pattern.compile("\\b[A-Z]{2}-\\d{3,6}\\b");

    private final int budgetTokens;
    private final Strategy strategy;
    private final int recentTurns;
    private final int summaryCharsPerTurn = 20;
    /** 摘要总长上限：超过就二次压缩（否则摘要本身会线性增长）。 */
    private final int maxSummaryChars = 240;

    private final List<Turn> turns = new ArrayList<>();
    private final Set<String> facts = new LinkedHashSet<>();

    public ShortTermMemory(int budgetTokens, Strategy strategy, int recentTurns) {
        this.budgetTokens = budgetTokens;
        this.strategy = strategy;
        this.recentTurns = recentTurns;
    }

    public void add(String role, String text) {
        turns.add(new Turn(role, text));
        Matcher matcher = FACT.matcher(text);
        while (matcher.find()) {
            facts.add(matcher.group());
        }
    }

    public int turnCount() {
        return turns.size();
    }

    /** 渲染成 prompt 里的"历史"段。 */
    public Rendered render() {
        String text = switch (strategy) {
            case SLIDING_WINDOW -> window();
            case SUMMARY -> summaryOnly();
            case LAYERED -> factsBlock() + summaryOnly();
        };
        boolean kept = facts.stream().allMatch(text::contains);
        return new Rendered(text, Tokens.count(text), Math.min(turns.size(), recentTurns), kept);
    }

    /** 只保留最近 N 轮。 */
    private String window() {
        int from = Math.max(0, turns.size() - recentTurns);
        return turns.subList(from, turns.size()).stream()
                .map(t -> t.role() + ": " + t.text())
                .collect(Collectors.joining("\n"));
    }

    /** 旧轮次截断成摘录 + 最近窗口。 */
    private String summaryOnly() {
        int from = Math.max(0, turns.size() - recentTurns);
        String old = turns.subList(0, from).stream()
                .map(t -> t.text().length() <= summaryCharsPerTurn
                        ? t.text()
                        : t.text().substring(0, summaryCharsPerTurn) + "…")
                .collect(Collectors.joining("；"));
        // 摘要必须设上限：否则它自己会随轮数线性增长（4.7 压测实测 132→732）
        if (old.length() > maxSummaryChars) {
            old = old.substring(0, maxSummaryChars / 2)
                    + "…（其余 " + from + " 轮已省略）";
        }
        return (old.isBlank() ? "" : "【摘要】" + old + "\n") + window();
    }

    /** 事实表：**不可压缩**，原样保留。 */
    private String factsBlock() {
        return facts.isEmpty() ? "" : "【关键事实】" + String.join("、", facts) + "\n";
    }

    /** 便于演示：预算与策略的一行说明。 */
    public String describe() {
        return "%s（预算 %d tokens，保留最近 %d 轮）".formatted(strategy, budgetTokens, recentTurns);
    }
}
