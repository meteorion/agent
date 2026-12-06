package com.example.servicedesk.mcp;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * MRTR（多轮往返，Multi-Round Trip Request）的服务端状态机。
 *
 * <p>场景：工具要的参数还没齐（例如"重置密码"必须填审批人）。
 * Server 不猜、也不抛错，而是返回 {@code resultType: "input_required"} + **要什么** + **一个 requestState**；
 * Client 补齐后**重发原请求**，带上 {@code inputResponses} 与同一个 {@code requestState}。
 *
 * <p>关键设计：requestState 是**服务端签发的 opaque 串**，状态存在外部存储（这里注入 Map）。
 * 如果把"缺什么"记在实例字段里，换实例就丢——2.3 的老毛病。
 */
public final class Mrtr {

    /** 一条"我还缺什么"的说明。 */
    public record InputRequest(String id, String prompt, String schemaType) {
    }

    /** 挂起的请求：缺哪个字段、原始工具调用是什么。 */
    public record Pending(String tool, String argumentsJson, List<InputRequest> requests) {
    }

    private final Map<String, Pending> pending;

    public Mrtr() {
        this(new ConcurrentHashMap<>());
    }

    public Mrtr(Map<String, Pending> pending) {
        this.pending = pending;
    }

    /** 外部存储的实例池共用一个 Map 时，才能在任意实例上恢复挂起请求。 */
    public static Map<String, Pending> newSharedStore() {
        return new ConcurrentHashMap<>();
    }

    public String create(String tool, String argumentsJson, List<InputRequest> requests) {
        String state = "mrtr-" + UUID.randomUUID().toString().substring(0, 8);
        pending.put(state, new Pending(tool, argumentsJson, List.copyOf(requests)));
        return state;
    }

    public Pending get(String state) {
        return pending.get(state);
    }

    public void complete(String state) {
        pending.remove(state);
    }

    public int pendingCount() {
        return pending.size();
    }

    /** 构造 `resultType: input_required` 的结果体。 */
    public static ObjectNode inputRequiredResult(String tool, String requestState, String inputId,
                                                 String prompt, String schemaType, boolean authenticated) {
        ObjectNode result = JsonNodeFactory.instance.objectNode();
        result.put("resultType", "input_required");
        result.put("requestState", requestState);
        ObjectNode required = result.putObject("inputRequired");
        ObjectNode request = required.putArray("inputRequests").addObject();
        request.put("id", inputId);
        request.put("prompt", prompt);
        ObjectNode schema = request.putObject("schema");
        schema.put("type", schemaType);

        ObjectNode content = result.putArray("content").addObject();
        content.put("type", "text");
        content.put("text", "还缺信息才能继续：" + prompt);
        result.put("isError", false);
        result.put("authState", authenticated ? "authenticated" : "unauthenticated");
        result.put("resultTypeHint", "客户端应补齐 inputResponses 后重发同一请求");
        return result;
    }

    /** 便于日志：当前挂起请求的工具分布。 */
    public Map<String, Integer> pendingByTool() {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (Pending value : pending.values()) {
            counts.merge(value.tool(), 1, Integer::sum);
        }
        return counts;
    }

    public static List<InputRequest> singlePrompt(String id, String prompt) {
        List<InputRequest> requests = new ArrayList<>();
        requests.add(new InputRequest(id, prompt, "string"));
        return requests;
    }
}
