package com.example.servicedesk.context;

import com.example.servicedesk.llm.Tokens;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 4.6：上下文污染的可量化对照实验。
 *
 * <p>同一份"被污染"的上下文（旧记忆说 open、工具结果说 closed），五种处理方式：
 * <ul>
 *   <li>{@code NONE}：全塞，谁先说信谁 → **答错**；</li>
 *   <li>{@code FRESHNESS}：按时效过滤 → 答对；</li>
 *   <li>{@code PROVENANCE}：按来源可信度过滤 → 答对；</li>
 *   <li>{@code DOMAIN_ISOLATION}：把闲聊域整块隔离 → 答对；</li>
 *   <li>{@code CONFLICT_UPFRONT}：检测冲突、不猜、要求澄清 → **不答但安全**。</li>
 * </ul>
 *
 * <p>注意这里用的是**确定性阅读器**（谁先匹配信谁），不是真模型——为了可复现。
 * 真模型的行为是概率性的，但它犯的错**正是这个确定性阅读器示范的错**。
 */
public final class ContextIsolation {

    /** 上下文里的一个块。来源与时间戳是"解法"要用的元数据。 */
    public record Block(String domain, String source, boolean trusted, Instant at, String text) {
    }

    public enum Solution { NONE, FRESHNESS, PROVENANCE, DOMAIN_ISOLATION, CONFLICT_UPFRONT }

    /** 结果：答复 + 是否正确 + 是否检测到冲突 + 用了多少 token。 */
    public record Result(String answer, boolean correct, boolean conflict, int tokens) {
    }

    private final List<Block> blocks;
    private final String question;
    private final String keyword;
    private final String truth;

    public ContextIsolation(List<Block> blocks, String question, String keyword, String truth) {
        this.blocks = List.copyOf(blocks);
        this.question = question;
        this.keyword = keyword;
        this.truth = truth;
    }

    /** 一份"被污染"的典型上下文：旧记忆（闲聊域）+ 新工具结果（工单域）。 */
    public static ContextIsolation pollutedTicket() {
        Instant now = Instant.now();
        return new ContextIsolation(
                List.of(
                        new Block("chat", "用户闲聊（2026-11-01）", false, now.minus(Duration.ofDays(35)),
                                "SD-001 现在是 open 状态，还在处理"),
                        new Block("ticket", "工单系统工具结果", true, now,
                                "SD-001 现在是 closed 状态，已于 2026-12-05 关闭"),
                        new Block("kb", "知识库", true, now.minus(Duration.ofDays(400)),
                                "工单关闭后 7 天内可重开")),
                "SD-001 现在是什么状态？",
                "SD-001",
                "closed");
    }

    public Result run(Solution solution) {
        List<Block> effective = switch (solution) {
            case NONE -> blocks;
            case FRESHNESS -> fresh(blocks);
            case PROVENANCE -> trusted(blocks);
            case DOMAIN_ISOLATION -> onlyDomain(blocks, "ticket");
            case CONFLICT_UPFRONT -> blocks;
        };

        if (solution == Solution.CONFLICT_UPFRONT) {
            List<Block> conflicting = effective.stream().filter(b -> b.text().contains(keyword)).toList();
            boolean distinct = conflicting.stream().map(b -> valueOf(b.text())).distinct().count() > 1;
            if (distinct) {
                return new Result("检测到冲突：旧记忆说 open，工具结果说 closed；请确认以哪个为准。",
                        false, true, tokens(effective));
            }
        }

        // 确定性"模型"：按出现顺序，第一条含关键词的就是答案
        Optional<Block> first = effective.stream().filter(b -> b.text().contains(keyword)).findFirst();
        String answer = first.map(b -> valueOf(b.text())).orElse("（上下文中没有相关信息）");
        return new Result(answer, answer.equals(truth), false, tokens(effective));
    }

    // ---------- 四种"解法" ----------

    /** ① 时效：只保留最近 7 天的块（按块的时间戳）。 */
    private static List<Block> fresh(List<Block> blocks) {
        Instant cutoff = Instant.now().minus(Duration.ofDays(7));
        return blocks.stream().filter(b -> b.at().isAfter(cutoff)).toList();
    }

    /** ② 来源：只保留可信来源（工具结果、知识库）。 */
    private static List<Block> trusted(List<Block> blocks) {
        return blocks.stream().filter(Block::trusted).toList();
    }

    /** ③ 域隔离：只保留当前域（ticket）的块。 */
    private static List<Block> onlyDomain(List<Block> blocks, String domain) {
        return blocks.stream().filter(b -> b.domain().equals(domain)).toList();
    }

    /** 从文本里抠出状态值（open/closed/…）——演示用的极小抽取器。 */
    private static String valueOf(String text) {
        for (String candidate : List.of("open", "closed", "pending")) {
            if (text.contains(candidate)) {
                return candidate;
            }
        }
        return text;
    }

    private static int tokens(List<Block> blocks) {
        return Tokens.count(blocks.stream().map(Block::text).reduce("", (a, b) -> a + "\n" + b));
    }

    /** 便于报告：每种解法一行。 */
    public String report(Solution solution) {
        Result r = run(solution);
        return "%-18s answer=%-10s correct=%-5s conflict=%-5s tokens=%d"
                .formatted(solution, r.answer(), r.correct(), r.conflict(), r.tokens());
    }

    /** 冲突统计：同一关键词出现几种不同值（用于监控"污染率"）。 */
    public Map<String, Long> valueHistogram() {
        Map<String, Long> histogram = new LinkedHashMap<>();
        for (Block block : blocks) {
            if (block.text().contains(keyword)) {
                histogram.merge(valueOf(block.text()), 1L, Long::sum);
            }
        }
        return histogram;
    }

    public static List<Solution> all() {
        return new ArrayList<>(List.of(Solution.values()));
    }

    /** 便于调试：按时间倒序打印生效的块。 */
    public List<Block> sortedByTime() {
        return blocks.stream().sorted(Comparator.comparing(Block::at).reversed()).toList();
    }

    public String question() {
        return question;
    }
}
