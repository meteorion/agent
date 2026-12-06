package com.example.servicedesk.devtools;

import com.example.servicedesk.mcp.Auth;
import com.example.servicedesk.mcp.JsonRpc;
import com.example.servicedesk.mcp.McpServer;
import com.example.servicedesk.mcp.McpStdioServer;
import com.example.servicedesk.mcp.Mrtr;
import com.example.servicedesk.tools.ToolRegistry;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * 2.6 的演示：缺权限（403）与缺信息（MRTR）是两条完全不同的路。
 */
public final class MrtrDemo {

    private static final String TOKEN = "dev-token";

    private MrtrDemo() {
    }

    public static void main(String[] args) {
        Map<String, Mrtr.Pending> shared = Mrtr.newSharedStore();
        McpServer instanceA = new McpServer(ToolRegistry.demoRegistry(),
                McpStdioServer.knowledge(), McpStdioServer.prompts(), Auth.demo(), new Mrtr(shared));
        McpServer instanceB = new McpServer(ToolRegistry.demoRegistry(),
                McpStdioServer.knowledge(), McpStdioServer.prompts(), Auth.demo(), new Mrtr(shared));
        McpServer isolated = new McpServer(ToolRegistry.demoRegistry(),
                McpStdioServer.knowledge(), McpStdioServer.prompts());

        System.out.println("=== ① 匿名调高危工具：缺权限 → 403 ===");
        JsonNode denied = instanceA.handle(resetCall("1", "zhang.san", null, null), "");
        System.out.println("  " + summarize(denied));

        System.out.println();
        System.out.println("=== ② 有权限但缺审批人：缺信息 → input_required ===");
        JsonNode first = instanceA.handle(resetCall("2", "zhang.san", null, null), TOKEN);
        String state = first.path("result").path("requestState").asString();
        System.out.println("  resultType : " + first.path("result").path("resultType").asString());
        System.out.println("  requestState: " + state);
        System.out.println("  还缺什么   : " + first.path("result").path("inputRequired").path("inputRequests").path(0).path("prompt").asString());
        System.out.println("  给客户端的提示: " + first.path("result").path("resultTypeHint").asString());

        System.out.println();
        System.out.println("=== ③ 补齐 inputResponses 后重发同一请求（换到实例 B）===");
        JsonNode second = instanceB.handle(resetCall("3", "zhang.san", state, "li.si"), TOKEN);
        System.out.println("  resultType : " + second.path("result").path("resultType").asString());
        System.out.println("  输出       : " + text(second));

        System.out.println();
        System.out.println("=== ④ 反例：挂起状态不共享，实例 B 认不出 ===");
        JsonNode firstAgain = instanceA.handle(resetCall("4", "zhang.san", null, null), TOKEN);
        String stateOnA = firstAgain.path("result").path("requestState").asString();
        JsonNode lost = isolated.handle(resetCall("5", "zhang.san", stateOnA, "li.si"), TOKEN);
        System.out.println("  " + summarize(lost));
        System.out.println("  结论：MRTR 的 requestState 也必须放共享存储，否则和 2.3 的 Session 一个下场。");

        System.out.println();
        System.out.println("=== ⑤ 只读 token 也能查资产（作用域分层）===");
        JsonNode read = instanceA.handle(queryCall("6", "NB-2041"), "readonly-token");
        System.out.println("  " + text(read));
        JsonNode writeAttempt = instanceA.handle(resetCall("7", "zhang.san", null, null), "readonly-token");
        System.out.println("  只读 token 调重置 -> " + summarize(writeAttempt));
    }

    private static ObjectNode resetCall(String id, String userId, String state, String approver) {
        ObjectNode request = baseCall(id, "reset_vpn_password");
        ObjectNode params = (ObjectNode) request.get("params");
        ObjectNode args = params.putObject("arguments");
        args.put("userId", userId);
        if (state != null) {
            params.put("requestState", state);
        }
        if (approver != null) {
            params.putObject("inputResponses").put("approver", approver);
        }
        return request;
    }

    private static ObjectNode queryCall(String id, String assetId) {
        ObjectNode request = baseCall(id, "query_asset");
        ((ObjectNode) request.get("params")).putObject("arguments").put("assetId", assetId);
        return request;
    }

    private static ObjectNode baseCall(String id, String toolName) {
        ObjectNode request = JsonRpc.request(id, "tools/call");
        ObjectNode params = (ObjectNode) request.get("params");
        params.putObject("_meta").put(JsonRpc.META_VERSION_KEY, McpServer.VERSION);
        params.put("name", toolName);
        return request;
    }

    private static String text(JsonNode response) {
        return response.path("result").path("content").path(0).path("text").asString("");
    }

    private static String summarize(JsonNode response) {
        if (JsonRpc.isError(response)) {
            return "错误(" + JsonRpc.errorCode(response) + "): " + JsonRpc.errorMessage(response);
        }
        return "resultType=" + response.path("result").path("resultType").asString()
                + " | " + text(response);
    }

    // 便于阅读：显式标注用到的 JsonNodeFactory（避免 IDE 误报未使用）
    static final JsonNodeFactory NODES = JsonNodeFactory.instance;
}
