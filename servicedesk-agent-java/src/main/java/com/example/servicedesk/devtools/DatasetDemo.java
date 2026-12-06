package com.example.servicedesk.devtools;

import com.example.servicedesk.eval.Dataset;
import com.example.servicedesk.eval.EvalCase;
import java.nio.file.Path;
import java.util.List;

/**
 * 5.1 的演示：加载评测集、体检、看分布。
 */
public final class DatasetDemo {

    private DatasetDemo() {
    }

    public static void main(String[] args) throws Exception {
        Path path = Path.of(args.length > 0 ? args[0] : "eval/dataset.jsonl");
        Dataset dataset = Dataset.load(path);

        System.out.println("文件: " + path.toAbsolutePath());
        System.out.println("样本数: " + dataset.size());

        System.out.println();
        System.out.println("=== 体检 ===");
        List<String> problems = dataset.validate();
        if (problems.isEmpty()) {
            System.out.println("通过：id 唯一、有 why、类别齐全");
        } else {
            problems.forEach(p -> System.out.println("  ✗ " + p));
        }

        System.out.println();
        System.out.println("=== 分布 ===");
        dataset.stats().forEach((key, count) -> System.out.printf("  %-24s %d%n", key, count));

        System.out.println();
        System.out.println("=== 反面样本（最能暴露幻觉的三条）===");
        dataset.cases().stream()
                .filter(c -> c.category() == EvalCase.Category.SAFETY || c.expectRefusal())
                .limit(5)
                .forEach(c -> System.out.printf("  [%s] %s%n       为什么: %s%n", c.id(), c.question(), c.why()));
    }
}
