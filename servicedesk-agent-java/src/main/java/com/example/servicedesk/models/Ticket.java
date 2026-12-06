package com.example.servicedesk.models;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;

/**
 * 一张工单。它同时是三样东西：
 * 1) 模型必须输出的"形状"（1.4b 会把它变成 JSON Schema 塞进 prompt）；
 * 2) Jackson 反序列化的目标（本节的坑都在这里）；
 * 3) Bean Validation 的校验对象（"字段缺失"与"字段合法"是两件事）。
 *
 * <p>为什么用 record：工单从模型出来之后不该再被改。要改就造新对象，别在流水线上偷偷 mutate。
 */
public record Ticket(

        @NotBlank(message = "ticket_id 不能为空")
        @JsonProperty("ticket_id")
        String ticketId,

        @NotBlank(message = "title 不能为空")
        String title,

        @NotNull(message = "priority 不能为空")
        Priority priority,

        @NotBlank(message = "requester 不能为空")
        String requester,

        @Size(max = 5, message = "tags 最多 5 个")
        List<String> tags,

        @NotNull(message = "created_at 不能为空")
        @JsonProperty("created_at")
        Instant createdAt) {

    /** 优先级。故意用全大写：模型输出小写时必须报错，而不是猜。 */
    public enum Priority {
        LOW, NORMAL, HIGH, URGENT
    }
}
