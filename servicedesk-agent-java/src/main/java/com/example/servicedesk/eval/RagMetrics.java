package com.example.servicedesk.eval;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 5.2：RAG 四指标（Java 没有 RAGAS，自己实现）。
 *
 * <p>四个指标各盯一层，**掉哪个就修哪层**：
 * <ul>
 *   <li><b>Context Recall</b>：检索回来的内容覆盖了多少"必须命中的要点" → 掉它 = 检索/切分有问题；</li>
 *   <li><b>Context Precision</b>：检索回来的东西有多大比例真相关（按位置加权）→ 掉它 = 排序/噪音问题；</li>
 *   <li><b>Faithfulness</b>：答案里的要点是否都能在上下文里找到依据 → 掉它 = 模型在编；</li>
 *   <li><b>Answer Relevance</b>：答案是否回应了问题 → 掉它 = 跑题（上下文再准也没用）。</li>
 * </ul>
 *
 * <p>指标全部用**确定性词元**（中文二元组 + ASCII 词），因此可单测、可进 CI；
 * 代价是它判"字面覆盖"而非"语义等价"，语义判分留给 5.3。
 */
public final class RagMetrics {

    /** 一次评测的输入。 */
    public record Sample(
            String question,
            List<String> mustMention,
            List<String> contexts,
            String answer) {
    }

    /** 四指标 + 便于定位的细节。 */
    public record Scores(
            double contextRecall,
            double contextPrecision,
            double faithfulness,
            double answerRelevance,
            List<String> missedPoints) {
    }

    private RagMetrics() {
    }

    public static Scores score(Sample sample) {
        Set<String> points = new LinkedHashSet<>(sample.mustMention());
        String allContext = String.join("\n", sample.contexts()).toLowerCase(Locale.ROOT);
        String answer = sample.answer().toLowerCase(Locale.ROOT);
        String question = sample.question().toLowerCase(Locale.ROOT);

        // ① Context Recall：要点有多少被检索到的上下文覆盖
        List<String> missed = new ArrayList<>();
        int covered = 0;
        for (String point : points) {
            if (allContext.contains(point.toLowerCase(Locale.ROOT))) {
                covered++;
            } else {
                missed.add(point);
            }
        }
        double recall = points.isEmpty() ? 1.0 : (double) covered / points.size();

        // ② Context Precision@k：命中块排得越前越好
        double precision = contextsPrecision(sample.contexts(), points);

        // ③ Faithfulness：答案里出现的要点，有多少能在上下文里找到依据
        int mentioned = 0;
        int grounded = 0;
        for (String point : points) {
            if (answer.contains(point.toLowerCase(Locale.ROOT))) {
                mentioned++;
                if (allContext.contains(point.toLowerCase(Locale.ROOT))) {
                    grounded++;
                }
            }
        }
        double faithfulness = mentioned == 0 ? 1.0 : (double) grounded / mentioned;

        // ④ Answer Relevance：答案覆盖了多少问题里的实词
        Set<String> questionTerms = terms(question);
        double relevance = questionTerms.isEmpty() ? 1.0
                : (double) questionTerms.stream().filter(answer::contains).count() / questionTerms.size();

        return new Scores(recall, precision, faithfulness, relevance, List.copyOf(missed));
    }

    /** precision@k：每个"相关块"所在位置的精确率取平均（相关块越靠前分越高）。 */
    private static double contextsPrecision(List<String> contexts, Set<String> points) {
        if (contexts.isEmpty() || points.isEmpty()) {
            return 0.0;
        }
        double sum = 0;
        int relevant = 0;
        for (int i = 0; i < contexts.size(); i++) {
            String chunk = contexts.get(i).toLowerCase(Locale.ROOT);
            boolean hit = points.stream().anyMatch(p -> chunk.contains(p.toLowerCase(Locale.ROOT)));
            if (hit) {
                relevant++;
                sum += (double) relevant / (i + 1);
            }
        }
        return relevant == 0 ? 0.0 : sum / relevant;
    }

    /** 粗分词：中文按单字（保证重叠可算），ASCII 取词（长度 ≥2）。 */
    static Set<String> terms(String text) {
        Set<String> result = new LinkedHashSet<>();
        String cleaned = text.replaceAll("[^\\p{IsHan}a-z0-9]+", " ");
        for (String part : cleaned.split("\\s+")) {
            if (part.isBlank()) {
                continue;
            }
            if (part.codePoints().allMatch(cp -> Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN)) {
                for (int i = 0; i < part.length(); i++) {
                    result.add(part.substring(i, i + 1));
                }
            } else if (part.length() >= 2) {
                result.add(part);
            }
        }
        return result;
    }

    /** 一行摘要，便于报告与门禁输出。 */
    public static String line(Scores s) {
        return "recall=%.2f precision=%.2f faithfulness=%.2f relevance=%.2f missed=%s"
                .formatted(s.contextRecall(), s.contextPrecision(), s.faithfulness(),
                        s.answerRelevance(), s.missedPoints());
    }
}
