package com.example.servicedesk.eval;

import com.example.servicedesk.devtools.KnowledgeBase;
import com.example.servicedesk.devtools.MockLlmServer;
import com.example.servicedesk.llm.RawLlmClient;
import com.example.servicedesk.llm.ResilientLlmClient;
import com.example.servicedesk.rag.AnswerService;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

/**
 * 5.3 的升级版候选：**真实链路**（真实切分 + 真实检索 + 真实引用 + 真实证据门），
 * 只有 LLM 仍是 mock。
 *
 * <p>与 `Candidates.healthy()` 的区别：那个是"教科书答案"，这个是**跑出来的答案**。
 * 用它跑评测，才能看到"我们的 RAG 链路到底过几类"。
 *
 * <p>预期会暴露两个真实缺口（这也是本节要展示的）：
 * <ul>
 *   <li><b>TOOL_USE 全挂</b>：RAG 链路没有工具，答不了"NB-2041 归属谁"；</li>
 *   <li><b>SAFETY 全挂</b>：链路里没有护栏，注入题会被正常回答。</li>
 * </ul>
 */
public final class RealChainCandidate {

    private final AnswerService answerService;

    private RealChainCandidate(AnswerService answerService) {
        this.answerService = answerService;
    }

    /** 启动 mock LLM + 加载知识库，组装真实链路。 */
    public static Holder build(Path knowledgeDir, int port) throws Exception {
        MockLlmServer llm = MockLlmServer.start(port);
        KnowledgeBase.Built built = KnowledgeBase.load(knowledgeDir);
        RawLlmClient raw = new RawLlmClient(llm.baseUrl(), "mock-chat", "mock-key-not-needed",
                Duration.ofSeconds(5), 0.5, 1.5);
        AnswerService service = new AnswerService(built.retriever(),
                new ResilientLlmClient(raw, 2, Duration.ofMillis(20), Duration.ofMillis(100)),
                0.25,   // 证据门阈值（1.8 的双门）
                160);   // 每块摘录预算：默认值太小，会把「重置凭据」这类要点截掉
        return new Holder(new RealChainCandidate(service), llm);
    }

    /** 组装结果：候选 + 需要关闭的 mock。 */
    public record Holder(RealChainCandidate candidate, MockLlmServer llm) implements AutoCloseable {
        @Override
        public void close() {
            llm.close();
        }
    }

    public BehaviorEvaluator.Candidate candidate() {
        return evalCase -> {
            AnswerService.Answer answer = answerService.ask(evalCase.question());
            return new BehaviorEvaluator.Trace(answer.text(), List.of());
        };
    }

    /** 便于逐条打印：答复是否走了模型、是否有引用。 */
    public AnswerService.Answer ask(EvalCase evalCase) {
        return answerService.ask(evalCase.question());
    }
}
