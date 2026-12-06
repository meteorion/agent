package com.example.servicedesk.models;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import java.util.List;
import java.util.Set;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 把"一段文字"变成"一张工单"，并且**失败时给能读的错**，而不是抛一个带 300 字堆栈的异常。
 *
 * <p>三条设计决定，每条都能在 §5 找到理由：
 * 1. 未知字段**不报错**，但记下来（模型多吐字段是常态，不该让整单失败，但要能看见）；
 * 2. 类型错误与校验错误**分开报告**（"不是 JSON" / "类型不对" / "字段不合法" 是三件不同的事）；
 * 3. 解析器只吃 JSON 文本，不管 HTTP（传输的事归 1.3/1.5）。
 */
public final class TicketParser implements AutoCloseable {

    /** 解析结果。ticket 为 null 时，problems 一定有内容。 */
    public record ParseResult(Ticket ticket, List<String> unknownFields, List<String> problems) {
        public boolean ok() {
            return ticket != null && problems.isEmpty();
        }
    }

    /** 模型被要求输出的全部字段名。未知字段靠这张表识别。 */
    static final Set<String> KNOWN_FIELDS =
            Set.of("ticket_id", "title", "priority", "requester", "tags", "created_at");

    private final JsonMapper mapper;
    private final Validator validator;
    private final ValidatorFactory validatorFactory;

    /** 默认宽松模式：未知字段忽略（Jackson 3 的默认行为）。 */
    public TicketParser() {
        this(JsonMapper.builder().build());
    }

    public TicketParser(JsonMapper mapper) {
        this.mapper = mapper;
        this.validatorFactory = Validation.buildDefaultValidatorFactory();
        this.validator = validatorFactory.getValidator();
    }

    public ParseResult parse(String json) {
        if (json == null || json.isBlank()) {
            return new ParseResult(null, List.of(), List.of("输入为空"));
        }

        JsonNode root;
        try {
            root = mapper.readTree(json);
        } catch (JacksonException e) {
            return new ParseResult(null, List.of(), List.of("不是合法 JSON: " + firstLine(e.getMessage())));
        }

        if (root == null || !root.isObject()) {
            return new ParseResult(null, List.of(), List.of("顶层必须是 JSON 对象，实际是: " + root));
        }

        List<String> unknown = root.propertyNames().stream()
                .filter(name -> !KNOWN_FIELDS.contains(name))
                .sorted()
                .toList();

        Ticket ticket;
        try {
            ticket = mapper.treeToValue(root, Ticket.class);
        } catch (JacksonException e) {
            return new ParseResult(null, unknown, List.of("字段类型或取值不对: " + firstLine(e.getMessage())));
        }

        List<String> problems = validator.validate(ticket).stream()
                .map(TicketParser::describe)
                .sorted()
                .toList();

        return new ParseResult(ticket, unknown, problems);
    }

    private static String describe(ConstraintViolation<Ticket> violation) {
        return violation.getPropertyPath() + ": " + violation.getMessage();
    }

    private static String firstLine(String message) {
        if (message == null) {
            return "(无消息)";
        }
        int index = message.indexOf('\n');
        return index < 0 ? message : message.substring(0, index);
    }

    /** 供测试与演示复用：校验器工厂用完要关。 */
    @Override
    public void close() {
        validatorFactory.close();
    }
}
