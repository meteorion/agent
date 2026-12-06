package com.example.servicedesk.devtools;

import com.example.servicedesk.llm.Tokens;
import com.example.servicedesk.rag.Chunk;
import com.example.servicedesk.rag.Splitter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 1.6 的演示：同一篇文档，三种切法。
 *
 * <p>判据只有一条——**那条"连续 3 次失败会锁定 15 分钟"的规则，还能不能完整地落在同一个块里？**
 * 检索捞到半条规则，比捞不到更糟。
 */
public final class SplitDemo {

    private static final String RULE =
            "错误码 691 表示用户名或密码错误。同一账号连续 3 次失败会被锁定 15 分钟，锁定期间不要反复尝试。";

    private SplitDemo() {
    }

    public static void main(String[] args) throws Exception {
        String doc = Files.readString(Path.of("src/main/resources/knowledge/vpn.md"));
        System.out.println("源文档: knowledge/vpn.md，共 " + doc.length() + " 字符 / "
                + Tokens.count(doc) + " tokens");

        System.out.println();
        System.out.println("=== A：按 200 字符硬切（最常见的错误做法）===");
        List<String> byChars = charSplit(doc, 200);
        System.out.println("块数: " + byChars.size());
        for (int i = 0; i < byChars.size(); i++) {
            String text = byChars.get(i);
            System.out.printf("  #%d %d 字符 / %d tokens: %s…%n",
                    i, text.length(), Tokens.count(text), head(text));
        }
        reportRule(byChars);

        System.out.println();
        System.out.println("=== B：按 120 token 硬切（换了单位，但没换思路）===");
        List<String> byTokens = Splitter.hardSplit(doc, 120);
        System.out.println("块数: " + byTokens.size());
        for (int i = 0; i < byTokens.size(); i++) {
            String text = byTokens.get(i);
            System.out.printf("  #%d %d tokens: %s…%n", i, Tokens.count(text), head(text));
        }
        reportRule(byTokens);

        System.out.println();
        System.out.println("=== C：结构感知（标题 → 段落 → 句子，带重叠与元数据）===");
        Splitter splitter = new Splitter(new Splitter.Config(120, 20, 30));
        Chunk.SplitResult result = splitter.split("vpn.md", doc);
        System.out.println("块数: " + result.chunks().size() + "，总 tokens: " + result.totalTokens());
        for (Chunk chunk : result.chunks()) {
            System.out.println("  " + chunk.summary(48));
        }
        reportRule(result.chunks().stream().map(Chunk::text).toList());

        System.out.println();
        System.out.println("=== 对照表 ===");
        System.out.printf("%-18s %-6s %-10s %-12s%n", "策略", "块数", "块内最大", "规则完整");
        System.out.printf("%-18s %-6d %-10s %-12s%n", "A 字符硬切", byChars.size(),
                maxTokens(byChars) + " tokens", containsRule(byChars));
        System.out.printf("%-18s %-6d %-10s %-12s%n", "B token 硬切", byTokens.size(),
                maxTokens(byTokens) + " tokens", containsRule(byTokens));
        System.out.printf("%-18s %-6d %-10s %-12s%n", "C 结构感知", result.chunks().size(),
                result.chunks().stream().mapToInt(Chunk::tokenCount).max().orElse(0) + " tokens",
                containsRule(result.chunks().stream().map(Chunk::text).toList()));
    }

    private static void reportRule(List<String> pieces) {
        boolean ok = containsRule(pieces);
        System.out.println("  规则完整性: " + ok
                + (ok ? "" : "  ← 这条规则被劈开了，检索只能捞到半条"));
    }

    private static boolean containsRule(List<String> pieces) {
        return pieces.stream().anyMatch(piece -> piece.contains(RULE));
    }

    private static int maxTokens(List<String> pieces) {
        return pieces.stream().mapToInt(Tokens::count).max().orElse(0);
    }

    private static String head(String text) {
        String flat = text.replace('\n', ' ').strip();
        return flat.length() <= 40 ? flat : flat.substring(0, 40) + "…";
    }

    /** 演示用的"坏切法"：不管结构，按字符数咔嚓。 */
    static List<String> charSplit(String text, int size) {
        List<String> pieces = new ArrayList<>();
        for (int i = 0; i < text.length(); i += size) {
            pieces.add(text.substring(i, Math.min(text.length(), i + size)));
        }
        return pieces;
    }
}
