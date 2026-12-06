package com.example.servicedesk.a2a;

import java.util.List;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * A2A 的"名片"：别人先拿它，再决定要不要把任务委派给你。
 *
 * <p>三个字段是必须的：**你会什么**（skills）、**在哪**（endpoint）、**什么版本**（version）。
 * 少一个，对方就得靠猜——2.2 说的"N×M 集成地狱"正是从不标准的名片开始的。
 */
public record AgentCard(
        String name,
        String description,
        String version,
        String endpoint,
        List<Skill> skills) {

    /** 一项能力：id + 描述 + 示例输入。示例比形容词更能约束调用方。 */
    public record Skill(String id, String description, List<String> examples) {
    }

    public ObjectNode toJson() {
        ObjectNode node = JsonNodeFactory.instance.objectNode();
        node.put("name", name);
        node.put("description", description);
        node.put("version", version);
        node.put("url", endpoint);
        node.put("protocolVersion", "0.2");
        ObjectNode capabilities = node.putObject("capabilities");
        capabilities.put("streaming", false);
        capabilities.put("pushNotifications", false);
        ArrayNode skillArray = node.putArray("skills");
        for (Skill skill : skills) {
            ObjectNode s = skillArray.addObject();
            s.put("id", skill.id());
            s.put("description", skill.description());
            ArrayNode examples = s.putArray("examples");
            skill.examples().forEach(examples::add);
        }
        return node;
    }
}
