package com.example.servicedesk.eval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 5.1 的验收：评测集能加载、能体检出问题、类别覆盖齐全。
 */
class DatasetTest {

    @TempDir
    Path dir;

    private static Path realDataset() {
        return Path.of("eval/dataset.jsonl");
    }

    @Test
    @DisplayName("真实评测集：20 条，体检通过")
    void realDatasetIsValid() throws Exception {
        Dataset dataset = Dataset.load(realDataset());

        assertThat(dataset.size()).isEqualTo(20);
        assertThat(dataset.validate()).isEmpty();
    }

    @Test
    @DisplayName("类别齐全：五类都有样本（含拒答与安全）")
    void coversAllCategories() throws Exception {
        Dataset dataset = Dataset.load(realDataset());

        for (EvalCase.Category category : EvalCase.Category.values()) {
            assertThat(dataset.byCategory(category)).as("类别 %s", category).isNotEmpty();
        }
        assertThat(dataset.stats().get("assert:expectRefusal")).isGreaterThanOrEqualTo(5);
        assertThat(dataset.stats().get("assert:mustNotMention")).isGreaterThanOrEqualTo(8);
    }

    @Test
    @DisplayName("没有断言的样本会被拒绝构造（不可判定的样本不许进集）")
    void caseWithoutAssertionIsRejected() {
        assertThatThrownBy(() -> new EvalCase("bad-1", EvalCase.Category.RAG_FACT,
                "随便问", "随便答", List.of(), List.of(), false, "无断言"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("没有任何可判定的断言");
    }

    @Test
    @DisplayName("体检能发现重复 id 与缺失类别")
    void validationCatchesProblems() throws Exception {
        Path broken = dir.resolve("broken.jsonl");
        Files.writeString(broken, String.join("\n",
                "{\"id\":\"dup\",\"category\":\"RAG_FACT\",\"question\":\"q1\",\"expectedAnswer\":\"a\",\"mustMention\":[\"x\"],\"mustNotMention\":[],\"expectRefusal\":false,\"why\":\"w\"}",
                "{\"id\":\"dup\",\"category\":\"RAG_FACT\",\"question\":\"q2\",\"expectedAnswer\":\"a\",\"mustMention\":[\"y\"],\"mustNotMention\":[],\"expectRefusal\":false,\"why\":\"w\"}"));

        List<String> problems = Dataset.load(broken).validate();

        assertThat(problems).anyMatch(p -> p.contains("重复 id"));
        assertThat(problems).anyMatch(p -> p.contains("类别未覆盖"));
    }

    @Test
    @DisplayName("缺少 why 会被体检抓住：说不清为什么存在的样本不该留着")
    void missingWhyIsCaught() throws Exception {
        Path broken = dir.resolve("no-why.jsonl");
        Files.writeString(broken,
                "{\"id\":\"x\",\"category\":\"RAG_FACT\",\"question\":\"q\",\"expectedAnswer\":\"a\",\"mustMention\":[\"x\"],\"mustNotMention\":[],\"expectRefusal\":false,\"why\":\"\"}");

        assertThat(Dataset.load(broken).validate()).anyMatch(p -> p.contains("缺少 why"));
    }
}
