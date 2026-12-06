package com.example.servicedesk.devtools;

import com.example.servicedesk.llm.LlmFailure;
import com.example.servicedesk.llm.RawLlmClient;
import com.example.servicedesk.llm.ResilientLlmClient;
import com.example.servicedesk.rag.AnswerService;
import java.nio.file.Path;
import java.time.Duration;

/**
 * 1.8 的命令行入口，也是 M1 的验收命令：
 *
 * <pre>
 *   java ... AskCommand "691 错误码锁定多久"
 *   java ... AskCommand "公司年会在哪办"          # 应该明确说查不到
 * </pre>
 */
public final class AskCommand {

    private AskCommand() {
    }

    public static void main(String[] args) throws Exception {
        String question = args.length == 0 ? "691 错误码锁定多久，期间能反复试吗" : String.join(" ", args);

        KnowledgeBase.Built kb = KnowledgeBase.load(Path.of("src/main/resources/knowledge"));

        try (MockLlmServer server = MockLlmServer.start(0)) {
            RawLlmClient raw = new RawLlmClient(server.baseUrl(), "mock-chat", "mock-key-not-needed",
                    Duration.ofSeconds(5), 2.0, 8.0);
            ResilientLlmClient llm = new ResilientLlmClient(raw, 3, Duration.ofMillis(50), Duration.ofMillis(200));
            AnswerService service = new AnswerService(kb.retriever(), llm);

            System.out.printf("知识库: %d 篇 / %d 块%n", kb.documents(), kb.chunks());
            System.out.println("问题: " + question);
            System.out.println("----------------------------------------");

            try {
                AnswerService.Answer answer = service.ask(question);
                System.out.println("回答: " + answer.text());
                System.out.println("可采信: " + answer.answered());
                System.out.println("调用了模型: " + answer.modelCalled());
                System.out.printf("检索最高分: %.3f（词法覆盖 %.3f，罕见词命中 %s）%n",
                        answer.topScore(), answer.topLexical(), answer.rareTermHit());
                if (!answer.citations().isEmpty()) {
                    System.out.println("引用:");
                    for (AnswerService.Citation citation : answer.citations()) {
                        System.out.printf("  [%d] %s > %s%n",
                                citation.index(), citation.docId(), citation.headingPath());
                    }
                }
                if (!answer.warnings().isEmpty()) {
                    System.out.println("告警: " + answer.warnings());
                }
            } catch (LlmFailure failure) {
                System.out.printf("调用失败: %s（status=%d）%n", failure.getMessage(), failure.statusCode());
            }
        }
    }
}
