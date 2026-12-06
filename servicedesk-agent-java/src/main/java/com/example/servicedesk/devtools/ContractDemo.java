package com.example.servicedesk.devtools;

import com.example.servicedesk.llm.PromptContract;
import com.example.servicedesk.models.Ticket;
import com.example.servicedesk.models.TicketParser;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 1.4b 的演示：同一个任务，模型先给一段人话、再给一份缺字段的 JSON、最后给对。
 *
 * <p>用"脚本化模型"（按顺序吐三条固定回复）是为了可复现——
 * 真实模型没法保证"第一次一定不乖"，而我们要演示的正是**不乖之后怎么办**。
 */
public final class ContractDemo {

    private static final String TASK = """
            zhang.san 反馈 VPN 连不上，想重置密码。他说这已经是本周第三次了，比较着急。
            希望今天能处理完。
            """;

    private static final String CHAT = "好的，我已经帮你把这张工单记下来了，优先级比较高。";

    private static final String MISSING_TITLE = """
            {
              "ticket_id": "SD-2026-101",
              "priority": "HIGH",
              "requester": "zhang.san",
              "created_at": "2026-12-06T09:30:00Z"
            }
            """;

    private static final String EXTRA_FIELD = """
            {
              "ticket_id": "SD-2026-102",
              "title": "VPN 连不上",
              "priority": "HIGH",
              "requester": "zhang.san",
              "tags": ["vpn"],
              "created_at": "2026-12-06T09:30:00Z",
              "confidence": 0.97
            }
            """;

    private static final String GOOD = """
            {
              "ticket_id": "SD-2026-103",
              "title": "VPN 连不上，需重置密码",
              "priority": "HIGH",
              "requester": "zhang.san",
              "tags": ["vpn", "password"],
              "created_at": "2026-12-06T09:30:00Z"
            }
            """;

    private ContractDemo() {
    }

    public static void main(String[] args) {
        try (TicketParser parser = new TicketParser()) {
            PromptContract contract = new PromptContract(parser);

            System.out.println("=== ① 从 record 生成的 JSON Schema ===");
            System.out.println(contract.schemaJson());

            System.out.println();
            System.out.println("=== ② 首轮 prompt（节选前 520 字符）===");
            String firstPrompt = contract.renderPrompt(TASK);
            System.out.println(PromptContract.truncate(firstPrompt, 520));
            System.out.printf("%n首轮 prompt 长度: %d 字符%n", firstPrompt.length());

            System.out.println();
            System.out.println("=== ③ 三轮往返：人话 → 缺字段 → 多余字段 → 正确 ===");
            List<String> replies = List.of(CHAT, MISSING_TITLE, EXTRA_FIELD, GOOD);
            AtomicInteger index = new AtomicInteger();

            PromptContract.Run run = contract.runWithRepair(
                    TASK,
                    prompt -> replies.get(Math.min(index.getAndIncrement(), replies.size() - 1)),
                    4);

            for (PromptContract.Attempt attempt : run.attempts()) {
                System.out.printf("第 %d 轮: ok=%s, 问题=%s%n",
                        attempt.round(), attempt.ok(), attempt.problems());
                System.out.println("  模型说: " + PromptContract.truncate(attempt.rawOutput(), 90));
            }

            System.out.println();
            System.out.println("=== ④ 最终结果 ===");
            System.out.println("成功: " + run.ok());
            if (run.ticket() != null) {
                Ticket t = run.ticket();
                System.out.println("工单: " + t.ticketId() + " / " + t.title() + " / "
                        + t.priority() + " / " + t.tags());
            }
            System.out.printf("总轮次: %d（每多一轮，就多一次 token 费用）%n", run.attempts().size());

            System.out.println();
            System.out.println("=== ⑤ 纠错提示长什么样（第一次失败后）===");
            TicketParser.ParseResult bad = parser.parse(CHAT);
            String repair = contract.repairPrompt(TASK, CHAT, bad);
            System.out.println("纠错 prompt 长度: " + repair.length() + " 字符");
            System.out.println(PromptContract.truncate(repair, 700));
        }
    }
}
