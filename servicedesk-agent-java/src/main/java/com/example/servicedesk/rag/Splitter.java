package com.example.servicedesk.rag;

import com.example.servicedesk.llm.Tokens;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 把一篇 Markdown 切成"能独立回答一个问题"的块。
 *
 * <p>三个设计决定，都是被检索效果逼出来的：
 * <ol>
 *   <li>按 <b>token</b> 而不是字符计数——只有 token 是模型的计价与窗口单位（1.3b）；</li>
 *   <li>优先在 <b>结构边界</b>（标题 → 段落 → 句子）切，切不动了才硬切——一条规则被劈成两半，
 *       检索时就只能捞到半条，答非所问由此而来；</li>
 *   <li>切的时候就带上 <b>标题路径</b>——事后补不回来（1.8 的引用要靠它）。</li>
 * </ol>
 */
public final class Splitter {

    /**
     * @param maxTokens     单块上限（含重叠部分）
     * @param overlapTokens 相邻块的重叠 token 数：切在句子中间时用它兜住上下文
     * @param minTokens     小于这个值的尾巴块并入前一块，避免产生一堆"碎屑块"
     */
    public record Config(int maxTokens, int overlapTokens, int minTokens) {
        public static Config defaults() {
            return new Config(120, 20, 30);
        }
    }

    private record Section(String headingPath, String body) {
    }

    private static final Pattern HEADING = Pattern.compile("^(#{1,6})\\s+(.*)$");
    private static final Pattern SENTENCE_END = Pattern.compile("(?<=[。！？；!?;\\n])");

    private final Config config;

    public Splitter(Config config) {
        this.config = config;
    }

    public Splitter() {
        this(Config.defaults());
    }

    public Chunk.SplitResult split(String docId, String markdown) {
        List<Chunk> chunks = new ArrayList<>();
        for (Section section : parseSections(markdown)) {
            splitSection(docId, section, chunks);
        }
        List<Chunk> normalized = mergeDust(chunks);
        List<Chunk> indexed = new ArrayList<>(normalized.size());
        for (int i = 0; i < normalized.size(); i++) {
            Chunk chunk = normalized.get(i);
            indexed.add(new Chunk(chunk.docId(), chunk.headingPath(), i, chunk.text(), chunk.tokenCount()));
        }
        return new Chunk.SplitResult(List.copyOf(indexed));
    }

    /** 按 Markdown 标题切节，并维护"父 > 子"的标题路径。 */
    private static List<Section> parseSections(String markdown) {
        List<Section> sections = new ArrayList<>();
        List<String> headings = new ArrayList<>();   // 按层级存放，index = level-1
        StringBuilder body = new StringBuilder();
        String currentPath = "（正文）";

        for (String line : markdown.split("\n", -1)) {
            Matcher matcher = HEADING.matcher(line);
            if (matcher.matches()) {
                // 遇到新标题：先把上一节收掉
                if (!body.toString().isBlank()) {
                    sections.add(new Section(currentPath, body.toString()));
                    body.setLength(0);
                }
                int level = matcher.group(1).length();
                while (headings.size() >= level) {
                    headings.remove(headings.size() - 1);
                }
                headings.add(matcher.group(2).strip());
                currentPath = String.join(" > ", headings);
            } else {
                body.append(line).append('\n');
            }
        }
        if (!body.toString().isBlank()) {
            sections.add(new Section(currentPath, body.toString()));
        }
        return sections;
    }

    private void splitSection(String docId, Section section, List<Chunk> out) {
        List<Unit> units = toUnits(section.body());

        StringBuilder buffer = new StringBuilder();
        int bufferTokens = 0;
        String carryOverlap = "";

        for (Unit unit : units) {
            // 单个单元就超上限：先冲掉缓冲，再把它按 token 硬切成多块
            if (unit.tokens() > config.maxTokens()) {
                flush(docId, section.headingPath(), buffer, out);
                buffer.setLength(0);
                bufferTokens = 0;
                carryOverlap = "";

                for (String piece : hardSplit(unit.text(), config.maxTokens())) {
                    out.add(new Chunk(docId, section.headingPath(), -1, piece, Tokens.count(piece)));
                }
                continue;
            }

            if (bufferTokens + unit.tokens() > config.maxTokens() && bufferTokens > 0) {
                String emitted = buffer.toString();
                flush(docId, section.headingPath(), buffer, out);
                carryOverlap = tailTokens(emitted, config.overlapTokens());
                buffer.setLength(0);
                buffer.append(carryOverlap);
                bufferTokens = Tokens.count(carryOverlap);
            }
            buffer.append(unit.text());
            bufferTokens += unit.tokens();
        }
        flush(docId, section.headingPath(), buffer, out);
    }

    private static void flush(String docId, String headingPath, StringBuilder buffer, List<Chunk> out) {
        String text = buffer.toString().strip();
        if (text.isBlank()) {
            return;
        }
        out.add(new Chunk(docId, headingPath, -1, text, Tokens.count(text)));
    }

    /** 段落优先，段落超长再拆句子；单位保留结尾标点，拼回去不会丢字。 */
    private List<Unit> toUnits(String body) {
        List<Unit> units = new ArrayList<>();
        for (String paragraph : body.split("\n\\s*\n")) {
            String stripped = paragraph.strip();
            if (stripped.isEmpty()) {
                continue;
            }
            int paragraphTokens = Tokens.count(stripped);
            if (paragraphTokens <= config.maxTokens()) {
                units.add(new Unit(stripped + "\n\n", paragraphTokens));
                continue;
            }
            for (String sentence : splitSentences(stripped)) {
                units.add(new Unit(sentence, Tokens.count(sentence)));
            }
        }
        return units;
    }

    private static List<String> splitSentences(String paragraph) {
        List<String> sentences = new ArrayList<>();
        for (String part : SENTENCE_END.split(paragraph)) {
            if (!part.isBlank()) {
                sentences.add(part);
            }
        }
        return sentences;
    }

    /** 没有任何边界的超长文本：纯按 token 窗口切（这是最后手段，不是首选）。 */
    public static List<String> hardSplit(String text, int maxTokens) {
        List<String> pieces = new ArrayList<>();
        int[] ids = Tokens.tokenIds(text);
        int from = 0;
        while (from < ids.length) {
            int to = Math.min(ids.length, from + maxTokens);
            int[] slice = java.util.Arrays.copyOfRange(ids, from, to);
            pieces.add(Tokens.decode(slice));
            from = to;
        }
        return pieces;
    }

    /** 取文本末尾不超过 n 个 token 的部分，用作重叠。 */
    static String tailTokens(String text, int n) {
        if (n <= 0) {
            return "";
        }
        int[] ids = Tokens.tokenIds(text);
        if (ids.length <= n) {
            return text;
        }
        return Tokens.decode(java.util.Arrays.copyOfRange(ids, ids.length - n, ids.length));
    }

    /** 尾巴太短就并回前一块：检索时"10 tokens 的块"既没上下文又占位置。 */
    private List<Chunk> mergeDust(List<Chunk> chunks) {
        List<Chunk> result = new ArrayList<>(chunks);
        for (int i = result.size() - 1; i > 0; i--) {
            Chunk last = result.get(i);
            if (last.tokenCount() >= config.minTokens()) {
                break;
            }
            Chunk previous = result.get(i - 1);
            String merged = previous.text() + "\n" + last.text();
            result.set(i - 1, new Chunk(previous.docId(), previous.headingPath(), -1, merged, Tokens.count(merged)));
            result.remove(i);
        }
        return result;
    }

    private record Unit(String text, int tokens) {
    }
}
