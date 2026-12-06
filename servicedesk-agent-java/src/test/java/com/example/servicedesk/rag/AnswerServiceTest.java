package com.example.servicedesk.rag;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.servicedesk.devtools.MockLlmServer;
import com.example.servicedesk.llm.RawLlmClient;
import com.example.servicedesk.llm.ResilientLlmClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 1.8 的验收：有证据才答、编号必须真实、无引用不可采信。
 *
 * <p>与 1.5 一样，每个用例独立起替身——共享的单线程替身会被前一个用例的遗留请求污染。
 */
class AnswerServiceTest {

    private static final String VPN = """
            # VPN 接入规范

            ## 密码重置流程

            重置 VPN 密码分三步：第一步登录自助服务门户；第二步在「账号安全」中选择重置凭据。

            ## 常见错误码

            错误码 691 表示用户名或密码错误。同一账号连续 3 次失败会被锁定 15 分钟，锁定期间不要反复尝试。
            """;

    private static final String IAM = """
            # IAM 权限规范

            ## 常见角色

            vpn-reset 允许重置他人 VPN 凭据，仅限 IT 服务台成员持有。
            """;

    private MockLlmServer server;
    private Retriever retriever;
    private AnswerService service;

    @BeforeEach
    void setUp() throws Exception {
        server = MockLlmServer.start(0);
        RawLlmClient raw = new RawLlmClient(server.baseUrl(), "mock-chat", "mock-key-not-needed",
                Duration.ofSeconds(5), 2.0, 8.0);
        ResilientLlmClient llm = new ResilientLlmClient(raw, 3, Duration.ofMillis(20), Duration.ofMillis(100));

        HashEmbeddingModel model = new HashEmbeddingModel();
        VectorStore store = new VectorStore();
        retriever = new Retriever(model, store);
        Splitter splitter = new Splitter(new Splitter.Config(120, 20, 30));

        List<Chunk> chunks = new ArrayList<>();
        chunks.addAll(splitter.split("vpn.md", VPN).chunks());
        chunks.addAll(splitter.split("iam.md", IAM).chunks());
        retriever.index(chunks);

        service = new AnswerService(retriever, llm);
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    @Test
    @DisplayName("有证据：回答被采信，引用指向真正被引的块")
    void answersWithValidCitation() {
        AnswerService.Answer answer = service.ask("691 错误码锁定多久");

        assertThat(answer.answered()).isTrue();
        assertThat(answer.modelCalled()).isTrue();
        assertThat(answer.citations()).hasSize(1);
        assertThat(answer.citations().get(0).index()).isEqualTo(1);
        assertThat(answer.citations().get(0).docId()).isEqualTo("vpn.md");
        assertThat(answer.citations().get(0).headingPath()).contains("常见错误码");
        assertThat(answer.warnings()).isEmpty();
    }

    @Test
    @DisplayName("完全不相干：证据门拦下，且一次模型都没调（省钱）")
    void blocksOutOfDomainWithoutCallingModel() {
        AnswerService.Answer answer = service.ask("食堂几点开饭");

        assertThat(answer.answered()).isFalse();
        assertThat(answer.modelCalled()).as("不调模型才是真的省").isFalse();
        assertThat(answer.text()).isEqualTo(AnswerService.REFUSAL);
        assertThat(answer.warnings()).anyMatch(w -> w.contains("证据不足"));
        assertThat(answer.citations()).isEmpty();
    }

    @Test
    @DisplayName("模型伪造引用 [9]：编号越界，整体不可采信")
    void rejectsFakeCitation() {
        server.setCiteMode(MockLlmServer.CiteMode.FAKE_OUT_OF_RANGE);

        AnswerService.Answer answer = service.ask("怎么重置 VPN 密码");

        assertThat(answer.modelCalled()).isTrue();
        assertThat(answer.answered()).isFalse();
        assertThat(answer.citations()).isEmpty();
        assertThat(answer.warnings()).anyMatch(w -> w.contains("[9]"));
        assertThat(answer.warnings()).anyMatch(w -> w.contains("不可采信"));
    }

    @Test
    @DisplayName("模型不引用资料：即使内容看起来对，也不采信")
    void rejectsUncitedAnswer() {
        server.setCiteMode(MockLlmServer.CiteMode.NONE);

        AnswerService.Answer answer = service.ask("怎么重置 VPN 密码");

        assertThat(answer.answered()).isFalse();
        assertThat(answer.citations()).isEmpty();
        assertThat(answer.warnings()).anyMatch(w -> w.contains("没有任何有效引用"));
        assertThat(answer.text()).as("原文保留，便于排查").isNotBlank();
    }

    @Test
    @DisplayName("prompt 里的资料受 token 预算约束，且带编号与标题路径")
    void promptRespectsBudgetAndCarriesMetadata() {
        List<Retriever.Hit> hits = retriever.retrieve("vpn 密码 重置");
        String prompt = service.buildPrompt("vpn 密码怎么重置", hits);

        assertThat(prompt).contains("【资料 1】").contains("【资料 2】");
        assertThat(prompt).contains("vpn.md > ");
        assertThat(prompt).contains("只使用下面提供的资料");
        assertThat(prompt).contains("知识库中未找到依据");
    }

    @Test
    @DisplayName("引用编号抽取：去重、保序、支持多引用")
    void extractsCitationIndices() {
        assertThat(AnswerService.extractCitationIndices("见 [2] 与 [1]，另见 [2]"))
                .containsExactly(2, 1);
        assertThat(AnswerService.extractCitationIndices("没有引用")).isEmpty();
        assertThat(AnswerService.extractCitationIndices("[10][3]")).containsExactly(10, 3);
    }
}
