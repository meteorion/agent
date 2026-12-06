package com.example.servicedesk.devtools;

import com.example.servicedesk.llm.RawLlmClient;
import com.example.servicedesk.llm.ResilientLlmClient;
import com.example.servicedesk.rag.AnswerService;
import java.nio.file.Path;
import java.time.Duration;

/**
 * 1.8 的演示：四种情形放一起，看"证据门"和"引用校验"分别拦住了什么。
 */
public final class AskDemo {

    private AskDemo() {
    }

    public static void main(String[] args) throws Exception {
        KnowledgeBase.Built kb = KnowledgeBase.load(Path.of("src/main/resources/knowledge"));
        System.out.printf("知识库: %d 篇 / %d 块%n", kb.documents(), kb.chunks());

        try (MockLlmServer server = MockLlmServer.start(0)) {
            RawLlmClient raw = new RawLlmClient(server.baseUrl(), "mock-chat", "mock-key-not-needed",
                    Duration.ofSeconds(5), 2.0, 8.0);
            ResilientLlmClient llm = new ResilientLlmClient(raw, 3, Duration.ofMillis(50), Duration.ofMillis(200));
            AnswerService service = new AnswerService(kb.retriever(), llm);

            System.out.println();
            System.out.println("### ① 知识库里有答案：正常回答 + 引用");
            run(service, "691 错误码锁定多久，期间能反复试吗");

            System.out.println();
            System.out.println("### ② 完全不相干：证据门拦截，不调模型");
            run(service, "食堂几点开饭");

            System.out.println();
            System.out.println("### ③ 沾边但没答案：门挡不住（已知限制，见 §8 坑 3）");
            run(service, "公司年会在哪里办");

            System.out.println();
            System.out.println("### ④ 模型伪造引用 [9]：引用校验拦截");
            server.setCiteMode(MockLlmServer.CiteMode.FAKE_OUT_OF_RANGE);
            run(service, "怎么重置 VPN 密码");
            server.setCiteMode(MockLlmServer.CiteMode.REAL);

            System.out.println();
            System.out.println("### ⑤ 模型不引用任何资料：按不可采信处理");
            server.setCiteMode(MockLlmServer.CiteMode.NONE);
            run(service, "怎么重置 VPN 密码");
            server.setCiteMode(MockLlmServer.CiteMode.REAL);
        }
    }

    private static void run(AnswerService service, String question) {
        AnswerService.Answer answer = service.ask(question);
        System.out.println("问题     : " + question);
        System.out.println("回答     : " + answer.text());
        System.out.println("可采信   : " + answer.answered());
        System.out.println("调模型   : " + answer.modelCalled());
        System.out.printf("检索最高分: %.3f   词法覆盖: %.3f   罕见词命中: %s%n",
                answer.topScore(), answer.topLexical(), answer.rareTermHit());
        System.out.println("引用     : " + (answer.citations().isEmpty() ? "（无）"
                : answer.citations().stream()
                        .map(c -> "[" + c.index() + "] " + c.docId() + " > " + c.headingPath())
                        .toList()));
        System.out.println("告警     : " + (answer.warnings().isEmpty() ? "（无）" : answer.warnings()));
    }
}
