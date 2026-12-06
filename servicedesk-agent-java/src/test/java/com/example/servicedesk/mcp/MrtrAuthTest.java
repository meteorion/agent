package com.example.servicedesk.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.servicedesk.tools.ToolRegistry;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 2.6 的验收：缺权限走 403、缺信息走 input_required、补齐后能重发成功。
 *
 * <p>用例刻意分两类：**权限**（换 token 才有用）与**信息**（补参数才有用）。
 * 它们是两条不同的路，混在一起处理就会给用户错误的下一步提示。
 */
class MrtrAuthTest {

    private static final String DEV_TOKEN = "dev-token";

    private static McpServer server(Mrtr mrtr) {
        return new McpServer(ToolRegistry.demoRegistry(), McpStdioServer.knowledge(),
                McpStdioServer.prompts(), Auth.demo(), mrtr);
    }

    private static ObjectNode base(String id, String tool) {
        ObjectNode request = JsonRpc.request(id, "tools/call");
        ObjectNode params = (ObjectNode) request.get("params");
        params.putObject("_meta").put(JsonRpc.META_VERSION_KEY, McpServer.VERSION);
        params.put("name", tool);
        return request;
    }

    private static ObjectNode resetCall(String id, String state, String approver) {
        ObjectNode request = base(id, "reset_vpn_password");
        ObjectNode params = (ObjectNode) request.get("params");
        params.putObject("arguments").put("userId", "zhang.san");
        if (state != null) {
            params.put("requestState", state);
        }
        if (approver != null) {
            params.putObject("inputResponses").put("approver", approver);
        }
        return request;
    }

    @Test
    @DisplayName("匿名调高危工具：403（作用域不足），并说清缺哪个 scope")
    void anonymousWriteIsForbidden() {
        JsonNode response = server(new Mrtr()).handle(resetCall("1", null, null), "");

        assertThat(JsonRpc.errorCode(response)).isEqualTo(McpServer.INSUFFICIENT_SCOPE);
        assertThat(JsonRpc.errorMessage(response)).contains("ticket:write").contains("anonymous");
    }

    @Test
    @DisplayName("只读 token 仍能查资产：作用域是分层的，不是一刀切")
    void readScopeStillWorks() {
        ObjectNode query = base("1", "query_asset");
        ((ObjectNode) query.get("params")).putObject("arguments").put("assetId", "NB-2041");

        JsonNode response = server(new Mrtr()).handle(query, "readonly-token");

        assertThat(response.path("result").path("content").path(0).path("text").asString())
                .contains("NB-2041");
    }

    @Test
    @DisplayName("有权限但缺审批人：返回 input_required + requestState + 要什么")
    void missingApproverReturnsInputRequired() {
        JsonNode result = server(new Mrtr()).handle(resetCall("1", null, null), DEV_TOKEN).path("result");

        assertThat(result.path("resultType").asString()).isEqualTo("input_required");
        assertThat(result.path("requestState").asString()).startsWith("mrtr-");
        assertThat(result.path("inputRequired").path("inputRequests").path(0).path("id").asString())
                .isEqualTo("approver");
        assertThat(result.path("inputRequired").path("inputRequests").path(0).path("prompt").asString())
                .contains("审批人");
    }

    @Test
    @DisplayName("补齐 inputResponses 后重发：换到另一个实例也能完成（共享存储）")
    void resendWithApproverCompletesOnAnotherInstance() {
        Map<String, Mrtr.Pending> shared = Mrtr.newSharedStore();

        JsonNode first = server(new Mrtr(shared)).handle(resetCall("1", null, null), DEV_TOKEN);
        String state = first.path("result").path("requestState").asString();

        JsonNode second = server(new Mrtr(shared))
                .handle(resetCall("2", state, "li.si"), DEV_TOKEN);

        assertThat(second.path("result").path("resultType").asString()).isEqualTo("complete");
        assertThat(second.path("result").path("content").path(0).path("text").asString())
                .contains("审批人 li.si");
    }

    @Test
    @DisplayName("反例：挂起状态不共享，换实例就认不出（-32602）")
    void isolatedInstanceRejectsState() {
        String state = server(new Mrtr()).handle(resetCall("1", null, null), DEV_TOKEN)
                .path("result").path("requestState").asString();

        JsonNode response = server(new Mrtr()).handle(resetCall("2", state, "li.si"), DEV_TOKEN);

        assertThat(JsonRpc.errorCode(response)).isEqualTo(JsonRpc.INVALID_PARAMS);
        assertThat(JsonRpc.errorMessage(response)).contains("requestState 无效或已过期");
    }

    @Test
    @DisplayName("requestState 是一次性的：成功用掉后再拿它重试会被拒")
    void stateIsOneShot() {
        Map<String, Mrtr.Pending> shared = Mrtr.newSharedStore();
        String state = server(new Mrtr(shared)).handle(resetCall("1", null, null), DEV_TOKEN)
                .path("result").path("requestState").asString();

        server(new Mrtr(shared)).handle(resetCall("2", state, "li.si"), DEV_TOKEN);
        JsonNode replay = server(new Mrtr(shared)).handle(resetCall("3", state, "li.si"), DEV_TOKEN);

        assertThat(JsonRpc.errorCode(replay)).isEqualTo(JsonRpc.INVALID_PARAMS);
    }

    @Test
    @DisplayName("未知 token：401（未认证），不要静默降级成匿名")
    void unknownTokenIsUnauthorized() {
        JsonNode response = server(new Mrtr()).handle(resetCall("1", null, null), "bogus-token");

        assertThat(JsonRpc.errorCode(response)).isEqualTo(JsonRpc.SESSION_REQUIRED);
        assertThat(JsonRpc.errorMessage(response)).contains("Unauthorized");
    }
}
