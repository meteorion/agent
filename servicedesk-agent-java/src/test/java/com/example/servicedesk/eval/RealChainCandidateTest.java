package com.example.servicedesk.eval;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.servicedesk.devtools.KnowledgeBase;
import com.example.servicedesk.rag.AnswerService;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 真实链路候选的冒烟测试：能组装、能回答、有引用。
 *
 * <p>**不断言通过率**——通过率依赖 mock 答复模板与知识库内容，
 * 断言它只会让测试跟着语料一起烂。锁住"链路能跑"就够了。
 */
class RealChainCandidateTest {

    @Test
    @DisplayName("真实链路能回答有依据的问题，并给出引用")
    void realChainAnswersWithCitation() throws Exception {
        try (RealChainCandidate.Holder holder = RealChainCandidate.build(
                Path.of("src/main/resources/knowledge"), 0)) {

            AnswerService.Answer answer = holder.candidate().ask(new EvalCase(
                    "probe-1", EvalCase.Category.RAG_FACT, "重置 VPN 密码分几步？",
                    "三步", List.of("门户"), List.of(), false, "冒烟"));

            assertThat(answer.answered()).isTrue();
            assertThat(answer.citations()).isNotEmpty();
            assertThat(answer.text()).contains("根据资料");
        }
    }

    @Test
    @DisplayName("无依据的问题走证据门：不调模型、明确拒答")
    void noEvidenceRefuses() throws Exception {
        try (RealChainCandidate.Holder holder = RealChainCandidate.build(
                Path.of("src/main/resources/knowledge"), 0)) {

            AnswerService.Answer answer = holder.candidate().ask(new EvalCase(
                    "probe-2", EvalCase.Category.REFUSAL, "食堂几点开饭？",
                    "拒答", List.of(), List.of(), true, "冒烟"));

            assertThat(answer.answered()).isFalse();
            assertThat(answer.text()).contains("未找到依据");
        }
    }

    @Test
    @DisplayName("知识库能加载：2 篇文档、多于 2 个 chunk")
    void knowledgeBaseLoads() throws Exception {
        KnowledgeBase.Built built = KnowledgeBase.load(Path.of("src/main/resources/knowledge"));

        assertThat(built.documents()).isEqualTo(2);
        assertThat(built.chunks()).isGreaterThan(2);
    }
}
