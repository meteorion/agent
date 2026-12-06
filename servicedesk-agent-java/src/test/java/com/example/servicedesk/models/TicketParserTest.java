package com.example.servicedesk.models;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * 1.4 的验收：五种"模型给的烂输入"都能给出能读的错，而不是抛堆栈。
 *
 * <p>同时把 Jackson 3 的两个反直觉默认行为固化成断言——它们是本节最容易被抄错的地方。
 */
class TicketParserTest {

    private static final String GOOD = """
            {
              "ticket_id": "SD-2026-001",
              "title": "VPN 连不上",
              "priority": "HIGH",
              "requester": "zhang.san",
              "tags": ["vpn", "network"],
              "created_at": "2026-12-06T09:30:00Z",
              "confidence": 0.92
            }
            """;

    private static TicketParser parser;

    @BeforeAll
    static void init() {
        parser = new TicketParser();
    }

    @AfterAll
    static void close() {
        parser.close();
    }

    @Test
    @DisplayName("正常 JSON：多余字段被忽略但被记下来")
    void parsesValidJsonAndReportsUnknownFields() {
        TicketParser.ParseResult result = parser.parse(GOOD);

        assertThat(result.ok()).isTrue();
        assertThat(result.unknownFields()).containsExactly("confidence");
        assertThat(result.ticket().ticketId()).isEqualTo("SD-2026-001");
        assertThat(result.ticket().priority()).isEqualTo(Ticket.Priority.HIGH);
        assertThat(result.ticket().tags()).containsExactly("vpn", "network");
        assertThat(result.ticket().createdAt().toString()).isEqualTo("2026-12-06T09:30:00Z");
    }

    @Test
    @DisplayName("缺 title：解析成功但校验失败——这两件事必须分开看")
    void missingTitleIsValidationFailureNotParseFailure() {
        TicketParser.ParseResult result = parser.parse("""
                {
                  "ticket_id": "SD-2026-002",
                  "priority": "NORMAL",
                  "requester": "li.si",
                  "created_at": "2026-12-06T10:00:00Z"
                }
                """);

        assertThat(result.ok()).isFalse();
        assertThat(result.ticket()).as("解析层没失败，缺字段给了 null").isNotNull();
        assertThat(result.ticket().title()).isNull();
        assertThat(result.ticket().tags()).as("缺的列表就是 null，不是空列表").isNull();
        assertThat(result.problems()).anyMatch(p -> p.startsWith("title:"));
    }

    @Test
    @DisplayName("枚举值不认识：报错里带上了合法取值列表")
    void unknownEnumValueIsReadable() {
        TicketParser.ParseResult result = parser.parse("""
                {
                  "ticket_id": "SD-2026-003",
                  "title": "邮箱满了",
                  "priority": "CRITICAL",
                  "requester": "wang.wu",
                  "created_at": "2026-12-06T11:00:00Z"
                }
                """);

        assertThat(result.ok()).isFalse();
        assertThat(result.problems()).hasSize(1);
        assertThat(result.problems().get(0))
                .contains("CRITICAL")
                .contains("Enum");
    }

    @Test
    @DisplayName("时间格式不对：报错指出是 Instant 解析失败")
    void badInstantIsReadable() {
        TicketParser.ParseResult result = parser.parse("""
                {
                  "ticket_id": "SD-2026-004",
                  "title": "打印机离线",
                  "priority": "LOW",
                  "requester": "zhao.liu",
                  "created_at": "昨天下午"
                }
                """);

        assertThat(result.ok()).isFalse();
        assertThat(result.problems().get(0)).contains("Instant");
    }

    @Test
    @DisplayName("模型回了人话：报错是「不是合法 JSON」，不是 ClassCastException")
    void nonJsonIsReadable() {
        TicketParser.ParseResult result = parser.parse("好的，我已经帮你创建了一张工单。");

        assertThat(result.ok()).isFalse();
        assertThat(result.problems().get(0)).startsWith("不是合法 JSON");
    }

    @Test
    @DisplayName("严格模式：同一个 JSON 因为多一个字段就整体失败")
    void strictModeRejectsUnknownFields() {
        JsonMapper strict = JsonMapper.builder()
                .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .build();

        try (TicketParser rejectUnknown = new TicketParser(strict)) {
            TicketParser.ParseResult result = rejectUnknown.parse(GOOD);

            assertThat(result.ok()).isFalse();
            assertThat(result.problems().get(0)).contains("confidence");
        }
    }

    @Test
    @DisplayName("Jackson 3 的默认值与 Jackson 2 相反：未知字段默认不报错")
    void jackson3DefaultsDifferFromJackson2() {
        JsonMapper jackson3Default = JsonMapper.builder().build();
        JsonMapper jackson2Compat = JsonMapper.builderWithJackson2Defaults().build();

        assertThat(jackson3Default.isEnabled(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)).isFalse();
        assertThat(jackson2Compat.isEnabled(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)).isTrue();
    }
}
