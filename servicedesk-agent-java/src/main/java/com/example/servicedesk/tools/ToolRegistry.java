package com.example.servicedesk.tools;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;

/**
 * 工具注册表：名字 → 工具。
 *
 * <p>一条重要的设计：**工具执行出错时返回字符串，而不是抛异常**。
 * 因为错误信息要回喂给模型，让它自己纠错（比如换个参数再调）；
 * 抛异常会让整个对话中断，模型连改的机会都没有。
 */
public final class ToolRegistry {

    private final Map<String, ToolSpec> tools = new LinkedHashMap<>();
    private final JsonMapper mapper = JsonMapper.builder().build();

    public ToolRegistry register(ToolSpec spec) {
        tools.put(spec.name(), spec);
        return this;
    }

    public List<ToolSpec> all() {
        return List.copyOf(tools.values());
    }

    /** 注意：返回的是"给模型看的结果"，不是异常。 */
    public String execute(String name, String argumentsJson) {
        ToolSpec spec = tools.get(name);
        if (spec == null) {
            return "错误：不存在名为 " + name + " 的工具，可用工具: " + tools.keySet();
        }
        try {
            JsonNode args = argumentsJson == null || argumentsJson.isBlank()
                    ? JsonNodeFactory.instance.objectNode()
                    : mapper.readTree(argumentsJson);
            return spec.executor().apply(args);
        } catch (JacksonException e) {
            return "错误：参数不是合法 JSON（" + firstLine(e.getMessage()) + "），请按 schema 重新给出参数";
        } catch (RuntimeException e) {
            return "错误：工具执行失败（" + e.getClass().getSimpleName() + "），请检查参数或稍后重试";
        }
    }

    private static String firstLine(String message) {
        if (message == null) {
            return "无消息";
        }
        int index = message.indexOf('\n');
        return index < 0 ? message : message.substring(0, index);
    }

    /** 演示用的两个业务工具：查资产、查权限。真实场景里它们会去调 CMDB / IAM。 */
    public static ToolRegistry demoRegistry() {
        ToolRegistry registry = new ToolRegistry();

        Map<String, Object> assetParams = Map.of(
                "type", "object",
                "properties", Map.of("assetId", Map.of("type", "string", "description", "资产编号，例如 NB-2041")),
                "required", List.of("assetId"),
                "additionalProperties", false);

        registry.register(new ToolSpec(
                "query_asset",
                "按资产编号查询资产台账：归属人、型号、状态、保修到期时间。当用户问到某台设备时使用。",
                assetParams,
                args -> {
                    String assetId = args.path("assetId").asString("");
                    if (assetId.isBlank()) {
                        throw new IllegalArgumentException("assetId 为空");
                    }
                    if (!"NB-2041".equalsIgnoreCase(assetId)) {
                        return "资产 " + assetId + "：台账中未找到，可能编号有误。";
                    }
                    return "资产 NB-2041：ThinkPad X1 Carbon，归属 zhang.san，状态 在用，保修至 2027-03。";
                }));

        Map<String, Object> permissionParams = Map.of(
                "type", "object",
                "properties", Map.of(
                        "userId", Map.of("type", "string", "description", "账号，例如 zhang.san"),
                        "role", Map.of("type", "string", "description", "角色名，例如 vpn-reset")),
                "required", List.of("userId", "role"),
                "additionalProperties", false);

        registry.register(new ToolSpec(
                "query_permission",
                "查询某个账号是否拥有指定角色。当用户问到自己/他人有没有某项权限时使用。",
                permissionParams,
                args -> {
                    String userId = args.path("userId").asString("");
                    String role = args.path("role").asString("");
                    if (role.isBlank()) {
                        return "错误：缺少 role 参数，无法判断权限。";
                    }
                    if ("zhang.san".equals(userId) && "vpn-reset".equals(role)) {
                        return "zhang.san 拥有 vpn-reset（授予 2026-11-02，来源 服务台组）。";
                    }
                    return userId + " 没有 " + role + "，需在 IAM 申请并由主管审批。";
                }));

        // 2.6 起加入的高危工具：**必须**带审批人；没有就在协议层走 MRTR，而不是靠模型自觉。
        Map<String, Object> resetParams = Map.of(
                "type", "object",
                "properties", Map.of(
                        "userId", Map.of("type", "string", "description", "要重置的账号"),
                        "approver", Map.of("type", "string", "description", "审批人账号（必填）")),
                "required", List.of("userId", "approver"),
                "additionalProperties", false);

        registry.register(new ToolSpec(
                "reset_vpn_password",
                "重置某个账号的 VPN 凭据。高危操作，必须提供审批人；仅限持有 ticket:write 的调用者。",
                resetParams,
                args -> {
                    String userId = args.path("userId").asString("");
                    String approver = args.path("approver").asString("");
                    if (userId.isBlank() || approver.isBlank()) {
                        throw new IllegalArgumentException("缺少 userId 或 approver");
                    }
                    return "已为 " + userId + " 提交凭据重置，审批人 " + approver + "，单号 RST-2026-0001。";
                }));

        registry.register(knowledgeSearch());
        return registry;
    }

    /** 2.7 起加入的第三个只读工具：知识检索。用来演示"适配器把远端工具接进来"。 */
    public static ToolSpec knowledgeSearch() {
        Map<String, Object> params = Map.of(
                "type", "object",
                "properties", Map.of("query", Map.of("type", "string", "description", "检索关键词")),
                "required", List.of("query"),
                "additionalProperties", false);
        return new ToolSpec(
                "search_knowledge",
                "在 IT 知识库中检索操作步骤与规范。当用户问「怎么操作」「步骤」「流程」时使用。",
                params,
                args -> {
                    String query = args.path("query").asString("");
                    if (query.isBlank()) {
                        return "错误：缺少 query 参数。";
                    }
                    return "知识库命中（vpn.md > 密码重置流程）：重置 VPN 密码分三步，"
                            + "第一步登录门户，第二步选择重置凭据，第三步手机验证码确认。";
                });
    }

    /** 便于日志：工具名列表。 */
    public List<String> names() {
        return new ArrayList<>(tools.keySet());
    }
}
