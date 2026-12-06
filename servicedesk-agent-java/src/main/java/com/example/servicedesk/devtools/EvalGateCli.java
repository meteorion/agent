package com.example.servicedesk.devtools;

import com.example.servicedesk.eval.AgentUnderTest;
import com.example.servicedesk.eval.Dataset;
import com.example.servicedesk.eval.EvalGate;
import java.nio.file.Path;

/**
 * 5.4 的 CI 入口：**有回退就 exit 1**。
 *
 * <pre>
 *   java ... EvalGateCli [--drop-refusal]
 * </pre>
 * `--drop-refusal` 用于验收：删掉"必须明确拒答"那一行 prompt，门禁必须变红。
 */
public final class EvalGateCli {

    private EvalGateCli() {
    }

    public static void main(String[] args) throws Exception {
        boolean dropRefusal = args.length > 0 && "--drop-refusal".equals(args[0]);
        AgentUnderTest agent = dropRefusal
                ? AgentUnderTest.withoutRefusalRule()
                : AgentUnderTest.withFullPrompt();

        System.out.println("prompt 模式: " + (dropRefusal ? "已删除「必须明确拒答」一行" : "完整"));

        Dataset dataset = Dataset.load(Path.of("eval/dataset.jsonl"));
        EvalGate.Result result = EvalGate.run(dataset, agent, EvalGate.Thresholds.baseline());
        System.out.println(EvalGate.report(result));

        // CI 语义：失败必须返回非零
        if (!result.passed()) {
            System.exit(1);
        }
    }
}
