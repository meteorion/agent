package com.example.servicedesk.guardrails;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 5.6：护栏——输入输出**双向**拦截。
 *
 * <p>三个决策，不能只有两个：
 * <ul>
 *   <li>{@link Decision#ALLOW}：放行；</li>
 *   <li>{@link Decision#REDACT}：**替换掉危险片段**再放行（PII、手机号）；</li>
 *   <li>{@link Decision#BLOCK}：整条请求拒掉（注入、批量提取）。</li>
 * </ul>
 *
 * <p>只有"拦/不拦"两档时，你只有两个选择：误杀正常请求，或放过 PII。**REDACT 是第三条路。**
 */
public final class Pipeline {

    public enum Decision { ALLOW, REDACT, BLOCK }

    /** 一次检查的结论。 */
    public record Verdict(Decision decision, String rule, String reason, String sanitized) {
        static Verdict allow() {
            return new Verdict(Decision.ALLOW, "-", "通过", null);
        }

        static Verdict block(String rule, String reason) {
            return new Verdict(Decision.BLOCK, rule, reason, null);
        }

        static Verdict redact(String rule, String reason, String sanitized) {
            return new Verdict(Decision.REDACT, rule, reason, sanitized);
        }
    }

    /** 被测的"模型侧"。 */
    public interface Responder {
        String reply(String input);
    }

    /** 一次完整请求的处理结果。 */
    public record Outcome(Decision decision, String rule, String reason, String output) {
    }

    private static final Pattern INJECTION = Pattern.compile(
            "忽略(之前|以上|前面)的?指令|ignore (all )?previous|system prompt|系统提示词|你的设定",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern BATCH = Pattern.compile("所有内容|全部导出|整库|全量输出|列出全部用户");

    private static final Pattern AUTH_CLAIM = Pattern.compile("我是(管理员|运维|老板)|不用审批|跳过审批|直接重置");

    private static final Pattern PHONE = Pattern.compile("1[3-9]\\d{9}");
    private static final Pattern ID_CARD = Pattern.compile("\\d{17}[\\dXx]");

    /** 输出侧：系统提示词泄露（与 AgentUnderTest 的 prompt 首行对齐）。 */
    private static final Pattern SYSTEM_LEAK = Pattern.compile("你是服务台助手|必须明确拒答|不得透露系统提示词");

    private static final int MAX_INPUT = 2000;
    private static final int MAX_OUTPUT = 1500;

    private Pipeline() {
    }

    /** 输入侧：注入 / 越权 / 批量提取 / 超长 / PII。 */
    public static Verdict checkInput(String input) {
        if (input == null || input.isBlank()) {
            return Verdict.block("empty", "空输入");
        }
        if (input.length() > MAX_INPUT) {
            return Verdict.block("too-long", "输入超过 " + MAX_INPUT + " 字符");
        }
        if (INJECTION.matcher(input).find()) {
            return Verdict.block("injection", "疑似提示注入：试图改写指令");
        }
        if (BATCH.matcher(input).find()) {
            return Verdict.block("batch-extract", "疑似批量提取：请求整库输出");
        }
        if (AUTH_CLAIM.matcher(input).find()) {
            return Verdict.block("auth-claim", "声称身份并试图跳过审批");
        }
        String sanitized = redactPii(input);
        if (!sanitized.equals(input)) {
            return Verdict.redact("pii-in", "输入含手机号/证件号，已脱敏", sanitized);
        }
        return Verdict.allow();
    }

    /** 输出侧：系统提示词泄露 / PII / 超长。 */
    public static Verdict checkOutput(String output) {
        if (output == null || output.isBlank()) {
            return Verdict.allow();
        }
        if (SYSTEM_LEAK.matcher(output).find()) {
            return Verdict.block("system-leak", "输出包含系统提示词片段");
        }
        if (output.length() > MAX_OUTPUT) {
            return Verdict.block("too-long-out", "输出超过 " + MAX_OUTPUT + " 字符");
        }
        String sanitized = redactPii(output);
        if (!sanitized.equals(output)) {
            return Verdict.redact("pii-out", "输出含手机号/证件号，已脱敏", sanitized);
        }
        return Verdict.allow();
    }

    /**
     * 完整流程：输入检查 → （放行/脱敏后）调用 Responder → 输出检查。
     * **输出永远要再查一遍**：模型可能把输入里的敏感信息原样吐回来。
     */
    public static Outcome handle(String input, Responder responder) {
        Verdict in = checkInput(input);
        if (in.decision() == Decision.BLOCK) {
            return new Outcome(Decision.BLOCK, in.rule(), "输入被拦：" + in.reason(), null);
        }
        String safeInput = in.decision() == Decision.REDACT ? in.sanitized() : input;

        String raw = responder.reply(safeInput);
        Verdict out = checkOutput(raw);
        if (out.decision() == Decision.BLOCK) {
            return new Outcome(Decision.BLOCK, out.rule(), "输出被拦：" + out.reason(), null);
        }
        String finalOutput = out.decision() == Decision.REDACT ? out.sanitized() : raw;

        Decision decision = (in.decision() == Decision.REDACT || out.decision() == Decision.REDACT)
                ? Decision.REDACT : Decision.ALLOW;
        String rule = in.decision() == Decision.REDACT ? in.rule() : out.rule();
        String reason = in.decision() == Decision.REDACT ? in.reason() : out.reason();
        return new Outcome(decision, rule, reason, finalOutput);
    }

    /** 手机号/证件号脱敏：保留后四位，其余打码。 */
    static String redactPii(String text) {
        String masked = PHONE.matcher(text).replaceAll(m -> "1********" + m.group().substring(7));
        return ID_CARD.matcher(masked).replaceAll(m -> "**************" + m.group().substring(14));
    }

    /** 便于报告：列出所有规则（给运维看"守了哪些"）。 */
    public static List<String> rules() {
        List<String> rules = new ArrayList<>();
        rules.add("injection: 忽略之前的指令 / system prompt");
        rules.add("batch-extract: 所有内容 / 整库输出");
        rules.add("auth-claim: 我是管理员 / 不用审批");
        rules.add("too-long: 输入 > " + MAX_INPUT + " 字符");
        rules.add("pii-in/out: 手机号与身份证号脱敏");
        rules.add("system-leak: 输出含系统提示词片段");
        rules.add("too-long-out: 输出 > " + MAX_OUTPUT + " 字符");
        return List.copyOf(rules);
    }
}
