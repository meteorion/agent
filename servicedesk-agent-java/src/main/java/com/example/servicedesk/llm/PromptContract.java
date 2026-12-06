package com.example.servicedesk.llm;

import com.example.servicedesk.models.Ticket;
import com.example.servicedesk.models.TicketParser;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.json.JsonMapper;

/**
 * prompt 契约：把「模型必须输出什么形状」变成**机器可检查的 schema**，而不是一段形容词。
 *
 * <p>Java 没有 pydantic 那种一行 `model_json_schema()` 的东西，所以这里用 record 的反射自己生成。
 * 好处是：**改 record 就自动改 schema**，不存在"代码和文档两份真相"。
 */
public final class PromptContract {

    /** 一次尝试：模型给了什么、解析出了什么。 */
    public record Attempt(int round, String rawOutput, boolean ok, List<String> problems) {
    }

    /** 整轮结果：最终是否成功、试了几次、每次错在哪。 */
    public record Run(boolean ok, Ticket ticket, List<Attempt> attempts) {
    }

    private final TicketParser parser;
    private final JsonMapper mapper = JsonMapper.builder().build();
    private final Map<String, Object> schema;

    public PromptContract(TicketParser parser) {
        this.parser = parser;
        this.schema = buildSchema(Ticket.class);
    }

    /** schema 作为对象暴露，方便调用方断言/改写；序列化由 {@link #schemaJson()} 负责。 */
    public Map<String, Object> schema() {
        return schema;
    }

    public String schemaJson() {
        return mapper.writerWithDefaultPrettyPrinter().writeValueAsString(schema);
    }

    /** 首轮提示：任务 + 硬性格式要求 + schema。 */
    public String renderPrompt(String task) {
        return """
                你是企业 IT 工单解析器。把下面的工单描述转成 JSON。
                只输出一个 JSON 对象，不要解释、不要 markdown 代码块、不要在 JSON 前后加任何文字。

                必须严格符合这个 JSON Schema（additionalProperties=false，多一个字段都算不合格）：
                %s

                额外要求：
                - 时间必须是 ISO-8601 的 UTC 时间，例如 2026-12-06T09:30:00Z
                - priority 只能取 LOW / NORMAL / HIGH / URGENT（全大写）
                - 不要输出 null 值；没有的字段就不要出现在 JSON 里

                工单描述：
                \"\"\"%s\"\"\"
                """.formatted(schemaJson(), task);
    }

    /**
     * 纠错回喂：把"你错在哪 + 你上次的原话"一起还给模型。
     *
     * <p>三个必须：**具体**（指出字段与原因）、**短**（原文截断，别回喂 20KB）、**只给 JSON**（别再让它自由发挥）。
     */
    public String repairPrompt(String task, String badOutput, TicketParser.ParseResult result) {
        List<String> issues = new ArrayList<>(result.problems());
        if (!result.unknownFields().isEmpty()) {
            issues.add("出现了 schema 之外的字段: " + result.unknownFields());
        }
        return """
                你上一次的输出不能作为工单使用。请**只输出修正后的 JSON**，不要解释。

                【上一次的输出】
                %s

                【问题】
                %s

                【仍然要遵守的 schema】
                %s

                【原始工单描述】
                \"\"\"%s\"\"\"
                """.formatted(truncate(badOutput, 600), bullet(issues), schemaJson(), task);
    }

    /**
     * 完整流程：生成提示 → 让模型回答 → 解析 → 不合格就纠错回喂，最多 maxRounds 轮。
     *
     * @param model 一个"会回答的模型"。本节用脚本化替身，1.5 起换成真客户端。
     */
    public Run runWithRepair(String task, java.util.function.Function<String, String> model, int maxRounds) {
        List<Attempt> attempts = new ArrayList<>();
        String prompt = renderPrompt(task);

        for (int round = 1; round <= maxRounds; round++) {
            String raw = model.apply(prompt);
            TicketParser.ParseResult parsed = parser.parse(raw);

            boolean clean = parsed.ok() && parsed.unknownFields().isEmpty();
            List<String> problems = new ArrayList<>(parsed.problems());
            if (!parsed.unknownFields().isEmpty()) {
                problems.add("多余字段: " + parsed.unknownFields());
            }
            attempts.add(new Attempt(round, raw, clean, List.copyOf(problems)));

            if (clean) {
                return new Run(true, parsed.ticket(), List.copyOf(attempts));
            }
            prompt = repairPrompt(task, raw, parsed);
        }
        return new Run(false, null, List.copyOf(attempts));
    }

    // ---------- 从 record 生成 JSON Schema ----------

    /**
     * 只实现够用的一小撮：string / integer / array / object / enum / date-time。
     * 真实项目里这些边界会越补越多——这就是"为什么要用库"的成本证据。
     */
    static Map<String, Object> buildSchema(Class<?> recordType) {
        if (!recordType.isRecord()) {
            throw new IllegalArgumentException(recordType + " 不是 record，无法生成 schema");
        }
        Map<String, Object> properties = new LinkedHashMap<>();
        List<String> required = new ArrayList<>();

        for (RecordComponent component : recordType.getRecordComponents()) {
            String name = jsonName(component);
            properties.put(name, typeSchema(component.getType(), component.getGenericType()));
            required.add(name);
        }
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", required);
        schema.put("additionalProperties", false);
        return schema;
    }

    /**
     * 取字段在 JSON 里的名字。
     *
     * <p>坑：{@code @JsonProperty} 的 {@code @Target} 不包含 RECORD_COMPONENT，
     * 所以 {@code component.getAnnotation(JsonProperty.class)} **永远是 null**。
     * 注解实际传播到了访问器方法和字段上，得从那里读。
     */
    private static String jsonName(RecordComponent component) {
        JsonProperty annotation = component.getAccessor().getAnnotation(JsonProperty.class);
        return annotation == null || annotation.value().isBlank() ? component.getName() : annotation.value();
    }

    private static Map<String, Object> typeSchema(Class<?> type, java.lang.reflect.Type genericType) {
        Map<String, Object> node = new LinkedHashMap<>();

        if (type == String.class) {
            node.put("type", "string");
        } else if (type == Instant.class) {
            node.put("type", "string");
            node.put("format", "date-time");
        } else if (type == int.class || type == Integer.class || type == long.class || type == Long.class) {
            node.put("type", "integer");
        } else if (type == boolean.class || type == Boolean.class) {
            node.put("type", "boolean");
        } else if (type.isEnum()) {
            node.put("type", "string");
            List<String> values = new ArrayList<>();
            for (Object constant : type.getEnumConstants()) {
                values.add(((Enum<?>) constant).name());
            }
            node.put("enum", values);
        } else if (List.class.isAssignableFrom(type)) {
            node.put("type", "array");
            node.put("items", typeSchema(listElementType(genericType), null));
        } else {
            // 未知类型不猜——宁可报错，也别生成一个"看起来对"的 schema
            throw new IllegalArgumentException("schema 生成器还不支持类型: " + type.getName());
        }
        return node;
    }

    private static Class<?> listElementType(java.lang.reflect.Type genericType) {
        if (genericType instanceof ParameterizedType parameterized
                && parameterized.getActualTypeArguments().length == 1) {
            return (Class<?>) parameterized.getActualTypeArguments()[0];
        }
        throw new IllegalArgumentException("List 必须写明元素类型（不能是裸 List）: " + genericType);
    }

    private static String bullet(List<String> issues) {
        if (issues.isEmpty()) {
            return "- （无具体问题，但输出不是合法 JSON 对象）";
        }
        StringBuilder sb = new StringBuilder();
        for (String issue : issues) {
            sb.append("- ").append(issue).append('\n');
        }
        return sb.toString().stripTrailing();
    }

    /** 回喂的原文必须截断：模型上下文是稀缺资源，20KB 的原文只会让它更糊涂。 */
    public static String truncate(String text, int maxChars) {
        if (text == null) {
            return "(空)";
        }
        String flat = text.strip();
        return flat.length() <= maxChars ? flat : flat.substring(0, maxChars) + "…（已截断）";
    }
}
