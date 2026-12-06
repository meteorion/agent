package com.example.servicedesk.llm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.servicedesk.models.TicketParser;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 1.4b 的验收：schema 与解析器说同一件事；纠错回喂能在有限轮次内收敛。
 */
class PromptContractTest {

    private static final String TASK = "zhang.san 反馈 VPN 连不上，想重置密码。";

    private static final String CHAT = "好的，我已经帮你把这张工单记下来了。";

    private static final String MISSING_TITLE = """
            {"ticket_id":"SD-1","priority":"HIGH","requester":"zhang.san","created_at":"2026-12-06T09:30:00Z"}
            """;

    private static final String EXTRA_FIELD = """
            {"ticket_id":"SD-2","title":"VPN","priority":"HIGH","requester":"zhang.san",
             "created_at":"2026-12-06T09:30:00Z","confidence":0.9}
            """;

    private static final String GOOD = """
            {"ticket_id":"SD-3","title":"VPN 连不上","priority":"HIGH","requester":"zhang.san",
             "tags":["vpn"],"created_at":"2026-12-06T09:30:00Z"}
            """;

    private static TicketParser parser;
    private static PromptContract contract;

    @BeforeAll
    static void init() {
        parser = new TicketParser();
        contract = new PromptContract(parser);
    }

    @AfterAll
    static void close() {
        parser.close();
    }

    @Test
    @DisplayName("schema 的字段名必须与解析器一致（都用 @JsonProperty 的名字）")
    @SuppressWarnings("unchecked")
    void schemaUsesJsonPropertyNames() {
        Map<String, Object> properties = (Map<String, Object>) contract.schema().get("properties");

        assertThat(properties).containsKeys("ticket_id", "title", "priority", "requester", "tags", "created_at");
        assertThat(properties).doesNotContainKeys("ticketId", "createdAt");
    }

    @Test
    @DisplayName("schema 是封闭的：additionalProperties=false，且每个字段都 required")
    void schemaIsClosedAndComplete() {
        assertThat(contract.schema().get("additionalProperties")).isEqualTo(false);

        @SuppressWarnings("unchecked")
        List<String> required = (List<String>) contract.schema().get("required");
        assertThat(required).containsExactly("ticket_id", "title", "priority", "requester", "tags", "created_at");

        @SuppressWarnings("unchecked")
        Map<String, Object> priority = (Map<String, Object>) properties("priority");
        assertThat((List<String>) priority.get("enum")).containsExactly("LOW", "NORMAL", "HIGH", "URGENT");
    }

    @Test
    @DisplayName("生成器遇到不认识的类型直接报错，而不是猜一个 schema 出来")
    void unsupportedTypeFailsLoudly() {
        assertThatThrownBy(() -> PromptContract.buildSchema(Weird.class))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("还不支持");
    }

    record Weird(Map<String, String> extra) {
    }

    @Test
    @DisplayName("纠错循环：人话 → 缺字段 → 正确，第 3 轮收敛")
    void repairLoopConverges() {
        List<String> replies = List.of(CHAT, MISSING_TITLE, GOOD);
        AtomicInteger index = new AtomicInteger();

        PromptContract.Run run = contract.runWithRepair(
                TASK, prompt -> replies.get(Math.min(index.getAndIncrement(), replies.size() - 1)), 3);

        assertThat(run.ok()).isTrue();
        assertThat(run.attempts()).hasSize(3);
        assertThat(run.attempts().get(0).problems()).anyMatch(p -> p.startsWith("不是合法 JSON"));
        assertThat(run.attempts().get(1).problems()).anyMatch(p -> p.startsWith("title:"));
        assertThat(run.attempts().get(2).problems()).isEmpty();
        assertThat(run.ticket().ticketId()).isEqualTo("SD-3");
    }

    @Test
    @DisplayName("多余字段也算失败——契约里写着 additionalProperties=false")
    void unknownFieldFailsDespiteSuccessfulParse() {
        AtomicInteger index = new AtomicInteger();
        PromptContract.Run run = contract.runWithRepair(
                TASK, prompt -> index.getAndIncrement() == 0 ? EXTRA_FIELD : GOOD, 2);

        assertThat(run.attempts().get(0).ok()).isFalse();
        assertThat(run.attempts().get(0).problems()).anyMatch(p -> p.contains("多余字段"));
        assertThat(run.ok()).isTrue();
        assertThat(run.attempts()).hasSize(2);
    }

    @Test
    @DisplayName("始终不听话时，循环在 maxRounds 处停下，不无限重试")
    void givesUpAfterMaxRounds() {
        PromptContract.Run run = contract.runWithRepair(TASK, prompt -> CHAT, 3);

        assertThat(run.ok()).isFalse();
        assertThat(run.ticket()).isNull();
        assertThat(run.attempts()).hasSize(3);
        assertThat(run.attempts()).allMatch(a -> !a.ok());
    }

    @Test
    @DisplayName("纠错提示要具体，而且不能把超长原文原样回喂")
    void repairPromptIsSpecificAndBounded() {
        String huge = "好的，" + "啰嗦".repeat(2000);
        String repair = contract.repairPrompt(TASK, huge, parser.parse(huge));

        assertThat(repair).contains("已截断");
        assertThat(repair).contains("【问题】");
        assertThat(repair).contains("ticket_id");
        assertThat(repair.length()).isLessThan(4000);
    }

    private Object properties(String key) {
        @SuppressWarnings("unchecked")
        Map<String, Object> props = (Map<String, Object>) contract.schema().get("properties");
        return props.get(key);
    }

    @Test
    @DisplayName("schema 的字段顺序与 record 组件顺序一致（可读性，也便于人眼比对）")
    void schemaOrderMatchesRecordOrder() {
        @SuppressWarnings("unchecked")
        Map<String, Object> properties = (Map<String, Object>) contract.schema().get("properties");
        assertThat(properties.keySet())
                .containsExactly("ticket_id", "title", "priority", "requester", "tags", "created_at");
    }
}
