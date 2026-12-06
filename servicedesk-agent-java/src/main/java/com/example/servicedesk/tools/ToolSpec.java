package com.example.servicedesk.tools;

import java.util.Map;
import java.util.function.Function;
import tools.jackson.databind.JsonNode;

/**
 * 一个可被模型调用的工具：**描述 + 参数 schema + 真正干活的函数**。
 *
 * <p>为什么描述和实现放在一起：工具描述就是 prompt（2.1 的核心结论）。
 * 描述写得含糊，模型就会挑错工具或填错参数——而你得为此改 prompt。
 */
public record ToolSpec(
        String name,
        String description,
        Map<String, Object> parameters,
        Function<JsonNode, String> executor) {

    /** OpenAI 兼容的 tools 数组元素：{ type: "function", function: {...} }。 */
    public Map<String, Object> toOpenAiTool() {
        return Map.of("type", "function", "function", Map.of(
                "name", name,
                "description", description,
                "parameters", parameters));
    }
}
