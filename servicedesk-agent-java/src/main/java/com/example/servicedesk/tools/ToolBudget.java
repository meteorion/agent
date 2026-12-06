package com.example.servicedesk.tools;

import com.example.servicedesk.llm.Tokens;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import tools.jackson.databind.json.JsonMapper;

/**
 * 工具定义本身要花多少钱？— 本节把"N×M 集成地狱"从一句话变成一个数。
 *
 * <p>每多接一个业务系统，`tools` 数组就多几条定义；每条定义都要进每一次请求的 prompt。
 * 所以"多接几个系统"不是零成本，它**按 token 收费，而且每轮都收**。
 */
public final class ToolBudget {

    /** 一个采样点：接了几个系统、总共几个工具、tools 段占多少 token、占窗口百分比。 */
    public record Point(int systems, int toolsPerSystem, int toolCount, int tokens, double percentOfWindow) {
        public boolean overBudget() {
            return percentOfWindow >= 100.0;
        }
    }

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private ToolBudget() {
    }

    /**
     * 计算一批工具的 `tools` 数组（即发给模型的那段 JSON）占多少 token。
     * 注意：这里只算 **定义**，不含 messages 与工具结果——真实请求里它们还要再叠加。
     */
    public static int toolsTokens(List<ToolSpec> specs) {
        List<Map<String, Object>> shapes = new ArrayList<>(specs.size());
        for (ToolSpec spec : specs) {
            shapes.add(spec.toOpenAiTool());
        }
        return Tokens.count(MAPPER.writeValueAsString(shapes));
    }

    /** 接入曲线：系统数从 1 到 maxSystems，每个系统 toolsPerSystem 个工具。 */
    public static List<Point> curve(int maxSystems, int toolsPerSystem, int windowTokens) {
        List<Point> points = new ArrayList<>();
        for (int systems = 1; systems <= maxSystems; systems++) {
            List<ToolSpec> specs = syntheticCatalog(systems, toolsPerSystem);
            int tokens = toolsTokens(specs);
            points.add(new Point(systems, toolsPerSystem, specs.size(), tokens,
                    tokens * 100.0 / windowTokens));
        }
        return points;
    }

    /** 造一批"看起来像真的"工具定义：描述 30 字左右、2 个参数——与线上真实工具的体量接近。 */
    public static List<ToolSpec> syntheticCatalog(int systems, int toolsPerSystem) {
        List<ToolSpec> specs = new ArrayList<>();
        Function<tools.jackson.databind.JsonNode, String> noop = args -> "ok";
        for (int s = 1; s <= systems; s++) {
            for (int t = 1; t <= toolsPerSystem; t++) {
                specs.add(new ToolSpec(
                        "sys%02d_op%02d".formatted(s, t),
                        "系统 %d 的第 %d 个操作：查询或变更该系统中的对应对象。当用户提到该系统相关关键词时使用。"
                                .formatted(s, t),
                        Map.of(
                                "type", "object",
                                "properties", Map.of(
                                        "id", Map.of("type", "string", "description", "对象编号"),
                                        "detail", Map.of("type", "boolean", "description", "是否返回详情")),
                                "required", List.of("id"),
                                "additionalProperties", false),
                        noop));
            }
        }
        return specs;
    }

    /**
     * 集成成本：N 个 Agent、M 个系统。
     *
     * <p>不用协议时每个 Agent 都要对接每个系统 = N×M 套适配；用 MCP 后
     * 每个系统实现一次 Server（M 套），每个 Agent 实现一次 Client（N 套）。
     */
    public static int integrationsWithoutProtocol(int agents, int systems) {
        return agents * systems;
    }

    public static int integrationsWithProtocol(int agents, int systems) {
        return agents + systems;
    }
}
