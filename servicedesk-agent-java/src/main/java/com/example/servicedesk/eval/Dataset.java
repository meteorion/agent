package com.example.servicedesk.eval;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 5.1：评测集的加载与自检。
 *
 * <p>评测集不是"一堆问题"，它是一份**有结构的资产**：每行一条 JSON（JSONL），
 * 每条都要能回答"为什么必须存在"（`why` 字段是强制的）。
 *
 * <p>加载时立刻做三项体检：**id 唯一**、**有可判定断言**、**类别覆盖完整**。
 * 任何一项不满足，评测集就是不可信的——不可信的评测集比没有更糟。
 */
public final class Dataset {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private final List<EvalCase> cases;

    public Dataset(List<EvalCase> cases) {
        this.cases = List.copyOf(cases);
    }

    /** 从 JSONL 加载：一行一条，忽略空行与 `#` 注释。 */
    public static Dataset load(Path path) throws IOException {
        List<EvalCase> loaded = new ArrayList<>();
        for (String line : Files.readAllLines(path, StandardCharsets.UTF_8)) {
            String trimmed = line.strip();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            loaded.add(parse(trimmed));
        }
        return new Dataset(loaded);
    }

    private static EvalCase parse(String json) {
        JsonNode node = MAPPER.readTree(json);
        return new EvalCase(
                node.path("id").asString(""),
                EvalCase.Category.valueOf(node.path("category").asString("")),
                node.path("question").asString(""),
                node.path("expectedAnswer").asString(""),
                strings(node.path("mustMention")),
                strings(node.path("mustNotMention")),
                node.path("expectRefusal").asBoolean(false),
                node.path("why").asString(""));
    }

    private static List<String> strings(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(n -> values.add(n.asString()));
        return values;
    }

    public List<EvalCase> cases() {
        return cases;
    }

    public int size() {
        return cases.size();
    }

    /** 体检：返回问题列表（空 = 通过）。 */
    public List<String> validate() {
        List<String> problems = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (EvalCase c : cases) {
            if (!ids.add(c.id())) {
                problems.add("重复 id: " + c.id());
            }
            if (c.why() == null || c.why().isBlank()) {
                problems.add(c.id() + ": 缺少 why（为什么这条必须存在）");
            }
        }
        for (EvalCase.Category category : EvalCase.Category.values()) {
            if (cases.stream().noneMatch(c -> c.category() == category)) {
                problems.add("类别未覆盖: " + category);
            }
        }
        return List.copyOf(problems);
    }

    /** 统计：类别分布 + 断言类型分布（给报告用）。 */
    public Map<String, Integer> stats() {
        Map<String, Integer> stats = new LinkedHashMap<>();
        for (EvalCase.Category category : EvalCase.Category.values()) {
            stats.put("category:" + category, (int) cases.stream().filter(c -> c.category() == category).count());
        }
        stats.put("assert:expectRefusal", (int) cases.stream().filter(EvalCase::expectRefusal).count());
        stats.put("assert:mustNotMention", (int) cases.stream().filter(c -> !c.mustNotMention().isEmpty()).count());
        stats.put("assert:mustMention", (int) cases.stream().filter(c -> !c.mustMention().isEmpty()).count());
        stats.put("total", cases.size());
        return stats;
    }

    /** 用于"跑评测"时的过滤：只取某些类别。 */
    public List<EvalCase> byCategory(EvalCase.Category category) {
        return cases.stream().filter(c -> c.category() == category).toList();
    }
}
