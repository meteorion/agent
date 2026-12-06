package com.example.servicedesk.rag;

import com.example.servicedesk.llm.ResilientLlmClient;
import com.example.servicedesk.llm.RawLlmClient;
import com.example.servicedesk.llm.Tokens;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 把"检索"接成"回答"，并且**在证据不足时明确说不知道**。
 *
 * <p>三个必须一起做的动作：
 * <ol>
 *   <li><b>证据门</b>：检索分低于阈值就**不调模型**——既省钱，也避免"硬答"；</li>
 *   <li><b>预算控制</b>：把资料按 token 预算塞进 prompt，不是能塞多少塞多少；</li>
 *   <li><b>引用校验</b>：模型说了 [3]，而资料只有 3 条？说 [9]？**引用不可信，回答就不可信**。</li>
 * </ol>
 */
public final class AnswerService {

    /** 一条被采信的引用：编号 + 它指向的资料。 */
    public record Citation(int index, String docId, String headingPath) {
    }

    /**
     * @param answered   是否给出**可采信**的回答（证据不足 / 引用无效时为 false）
     * @param modelCalled 是否真的调了模型（证据门拦截时为 false，这是省钱的关键指标）
     * @param text       模型原文；即使不可采信也保留，便于排查
     */
    public record Answer(
            String text,
            boolean answered,
            boolean modelCalled,
            List<Citation> citations,
            List<String> warnings,
            double topScore,
            double topLexical,
            boolean rareTermHit) {
    }

    public static final String REFUSAL = "知识库中未找到依据，建议转人工处理或补充相关文档。";

    private static final Pattern CITATION = Pattern.compile("\\[(\\d+)]");

    private final Retriever retriever;
    private final ResilientLlmClient llm;
    private final double minTopScore;
    private final int perChunkTokenBudget;

    public AnswerService(Retriever retriever, ResilientLlmClient llm) {
        this(retriever, llm, 0.25, 120);
    }

    public AnswerService(Retriever retriever, ResilientLlmClient llm,
                         double minTopScore, int perChunkTokenBudget) {
        this.retriever = retriever;
        this.llm = llm;
        this.minTopScore = minTopScore;
        this.perChunkTokenBudget = perChunkTokenBudget;
    }

    public Answer ask(String question) {
        List<Retriever.Hit> hits = retriever.retrieve(question);
        double topScore = hits.isEmpty() ? 0.0 : hits.get(0).finalScore();
        double topLexical = hits.isEmpty() ? 0.0 : hits.get(0).lexicalScore();
        boolean rareHit = !hits.isEmpty() && hits.get(0).rareTermHit();

        // ① 证据门（两道）：分数过线 + **罕见词命中**。
        // 只靠分数会误放行（实测「食堂几点开饭」0.211 能过 0.25 以下的任何低阈值）；
        // 只靠词法覆盖也不行（「年假怎么申请」覆盖率 0.268，靠的是"申请"这种常见词）。
        if (hits.isEmpty() || topScore < minTopScore || !rareHit) {
            return new Answer(REFUSAL, false, false, List.of(),
                    List.of("证据不足：最高分 %.3f（阈值 %.2f）、词法覆盖 %.3f、罕见词命中 %s，未调用模型"
                            .formatted(topScore, minTopScore, topLexical, rareHit)),
                    topScore, topLexical, rareHit);
        }

        String prompt = buildPrompt(question, hits);
        ResilientLlmClient.Outcome outcome = llm.complete(prompt, promptSampling());
        String text = outcome.result().content();

        // ② 引用校验：编号越界、或一条都没引用，都不可采信
        List<String> warnings = new ArrayList<>();
        Set<Integer> cited = extractCitationIndices(text);

        List<Integer> invalid = cited.stream().filter(index -> index < 1 || index > hits.size()).toList();
        if (!invalid.isEmpty()) {
            warnings.add("出现了不存在的引用编号: " + invalid);
        }

        List<Citation> citations = new ArrayList<>();
        for (int index : cited) {
            if (index >= 1 && index <= hits.size()) {
                Chunk chunk = hits.get(index - 1).chunk();
                citations.add(new Citation(index, chunk.docId(), chunk.headingPath()));
            }
        }

        if (citations.isEmpty()) {
            warnings.add("回答没有任何有效引用，按「不可采信」处理");
            return new Answer(text, false, true, List.of(), warnings, topScore, topLexical, rareHit);
        }

        return new Answer(text, true, true, List.copyOf(citations), List.copyOf(warnings), topScore, topLexical, rareHit);
    }

    /** 拼 prompt：编号 + 标题路径 + 受预算约束的正文。 */
    String buildPrompt(String question, List<Retriever.Hit> hits) {
        StringBuilder evidence = new StringBuilder();
        int usedTokens = 0;
        for (int i = 0; i < hits.size(); i++) {
            Chunk chunk = hits.get(i).chunk();
            String body = Tokens.truncate(chunk.text(), perChunkTokenBudget);
            usedTokens += Tokens.count(body);
            evidence.append("【资料 ").append(i + 1).append("】（")
                    .append(chunk.docId()).append(" > ").append(chunk.headingPath()).append("）\n")
                    .append(body).append("\n\n");
        }

        return """
                你是企业 IT 服务台助手。只使用下面提供的资料回答，不要使用资料以外的知识。
                每个结论后面必须标出它依据的编号，例如 [1]；可以用多条，如 [1][2]。
                如果资料不足以回答，就直接回复「知识库中未找到依据」，**不要猜测、不要编造**。

                %s
                用户问题：%s
                """.formatted(evidence, question);
    }

    private RawLlmClient.Sampling promptSampling() {
        return RawLlmClient.Sampling.defaults().withMaxTokens(256).withStop(List.of());
    }

    /** 从回答里抽出所有 [n]，保持出现顺序、去重。 */
    static LinkedHashSet<Integer> extractCitationIndices(String text) {
        LinkedHashSet<Integer> indices = new LinkedHashSet<>();
        if (text == null) {
            return indices;
        }
        Matcher matcher = CITATION.matcher(text);
        while (matcher.find()) {
            indices.add(Integer.parseInt(matcher.group(1)));
        }
        return indices;
    }
}

