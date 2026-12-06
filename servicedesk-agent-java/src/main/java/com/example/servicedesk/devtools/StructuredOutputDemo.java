package com.example.servicedesk.devtools;

import com.example.servicedesk.models.Ticket;
import com.example.servicedesk.models.TicketParser;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * 1.4 的演示：把模型吐出来的几种"文字"喂给解析器，看它怎么给错。
 *
 * <p>特别演示一组对照：同一个"多一个字段"的 JSON，在宽松模式与严格模式下的两种命运。
 */
public final class StructuredOutputDemo {

    private StructuredOutputDemo() {
    }

    public static void main(String[] args) {
        String good = """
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

        String missingTitle = """
                {
                  "ticket_id": "SD-2026-002",
                  "priority": "NORMAL",
                  "requester": "li.si",
                  "created_at": "2026-12-06T10:00:00Z"
                }
                """;

        String badEnum = """
                {
                  "ticket_id": "SD-2026-003",
                  "title": "邮箱满了",
                  "priority": "CRITICAL",
                  "requester": "wang.wu",
                  "created_at": "2026-12-06T11:00:00Z"
                }
                """;

        String badInstant = """
                {
                  "ticket_id": "SD-2026-004",
                  "title": "打印机离线",
                  "priority": "LOW",
                  "requester": "zhao.liu",
                  "created_at": "昨天下午"
                }
                """;

        String notJson = "好的，我已经帮你创建了一张工单，优先级是高，负责人是张三。";

        try (TicketParser parser = new TicketParser()) {
            show("① 正常 JSON（但多了一个 confidence 字段）", parser.parse(good));
            show("② 缺 title", parser.parse(missingTitle));
            show("③ priority 给了不认识的值 CRITICAL", parser.parse(badEnum));
            show("④ created_at 不是时间", parser.parse(badInstant));
            show("⑤ 模型直接回了一段人话", parser.parse(notJson));
        }

        System.out.println();
        System.out.println("=== ⑥ 同一个 JSON，宽松 vs 严格 ===");
        JsonMapper strict = JsonMapper.builder()
                .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .build();
        try (TicketParser lenient = new TicketParser();
             TicketParser rejectUnknown = new TicketParser(strict)) {

            System.out.println("宽松(默认) -> ok=" + lenient.parse(good).ok()
                    + ", unknownFields=" + lenient.parse(good).unknownFields());
            TicketParser.ParseResult strictResult = rejectUnknown.parse(good);
            System.out.println("严格       -> ok=" + strictResult.ok() + ", problems=" + strictResult.problems());
        }
    }

    private static void show(String title, TicketParser.ParseResult result) {
        System.out.println();
        System.out.println("=== " + title + " ===");
        System.out.println("ok          : " + result.ok());
        if (result.ticket() != null) {
            Ticket t = result.ticket();
            System.out.println("ticket      : " + t.ticketId() + " / " + t.title()
                    + " / " + t.priority() + " / tags=" + t.tags() + " / " + t.createdAt());
        }
        if (!result.unknownFields().isEmpty()) {
            System.out.println("多余字段    : " + result.unknownFields());
        }
        if (!result.problems().isEmpty()) {
            System.out.println("问题        : " + result.problems());
        }
    }
}
