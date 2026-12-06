package com.example.servicedesk.mcp;

import com.example.servicedesk.tools.ToolRegistry;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * stdio 传输的启动入口：一行请求进、一行响应出。
 *
 * <p>MCP 的 stdio 传输规矩很简单：**stdout 只能写协议消息**，日志一律走 stderr。
 * 混了日志，客户端解析就会失败——这是新手第一天上手最常踩的坑。
 */
public final class McpStdioServer {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private McpStdioServer() {
    }

    public static void main(String[] args) throws IOException {
        McpServer server = new McpServer(ToolRegistry.demoRegistry(), knowledge(), prompts());

        try (BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
             PrintWriter out = new PrintWriter(System.out, true, StandardCharsets.UTF_8)) {
            String line;
            while ((line = in.readLine()) != null) {
                if (line.isBlank()) {
                    continue;
                }
                String response = handleLine(server, line);
                out.println(response);
            }
        }
    }

    /** 抽出来便于测试：一行输入 → 一行输出。 */
    public static String handleLine(McpServer server, String line) {
        // 防御：某些管道/编辑器会给第一行带上 BOM（U+FEFF），JSON 解析器会因此整行失败
        String cleaned = line.startsWith("\uFEFF") ? line.substring(1) : line;
        JsonNode request;
        try {
            request = MAPPER.readTree(cleaned);
        } catch (RuntimeException e) {
            return JsonRpc.error("", JsonRpc.PARSE_ERROR, "不是合法 JSON: " + e.getMessage()).toString();
        }
        ObjectNode response = server.handle(request);
        return response.toString();
    }

    public static Map<String, String> knowledge() {
        return Map.of(
                "vpn.md", """
                        # VPN 接入规范

                        ## 常见错误码

                        错误码 691 表示用户名或密码错误。同一账号连续 3 次失败会被锁定 15 分钟。
                        """,
                "iam.md", """
                        # IAM 权限规范

                        ## 常见角色

                        vpn-reset 允许重置他人 VPN 凭据，仅限 IT 服务台成员持有。
                        """);
    }

    public static List<McpServer.PromptTemplate> prompts() {
        return List.of(new McpServer.PromptTemplate(
                "ticket-triage",
                "把一段用户描述整理成待核对的工单草稿",
                List.of("description"),
                args -> """
                        请把下面的问题整理成工单草稿，字段为 ticket_id / title / priority / requester。
                        如果信息不足，只列出缺哪些字段，不要编造。
                        问题描述：%s
                        """.formatted(args.getOrDefault("description", ""))));
    }
}

