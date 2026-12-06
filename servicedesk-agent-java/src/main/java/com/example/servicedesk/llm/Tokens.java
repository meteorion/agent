package com.example.servicedesk.llm;

import com.knuddels.jtokkit.Encodings;
import com.knuddels.jtokkit.api.Encoding;
import com.knuddels.jtokkit.api.EncodingResult;
import com.knuddels.jtokkit.api.ModelType;

/**
 * 真正的 token 计数：用 BPE 分词器，不再用"4 字符 1 token"的土办法。
 *
 * <p>为什么必须换：中文一个字可能就是 1 个 token，也可能是 2~3 个；英文一个单词可能是 1 个 token，
 * 也可能被切成 3 个。用字符数估算，在中文场景能差出 40% 以上——而这个误差直接乘以单价，
 * 就是你月底的账单。
 *
 * <p>{@link ModelType#GPT_4O} 对应 o200k_base 词表；换模型时词表可能要跟着换，
 * 因为不同模型的切分规则不同（同名文本在不同词表下的 token 数不一样）。
 */
public final class Tokens {

    private static final Encoding ENCODING =
            Encodings.newDefaultEncodingRegistry().getEncodingForModel(ModelType.GPT_4O);

    private Tokens() {
    }

    /** 词表名字，例如 o200k_base。它决定了同一段文字会数出多少 token。 */
    public static String encodingName() {
        return ENCODING.getName();
    }

    public static int count(String text) {
        return text == null || text.isEmpty() ? 0 : ENCODING.countTokens(text);
    }

    /** 文本 → token id 数组。切分器靠它按 token 边界切片，而不是按字符猜。 */
    public static int[] tokenIds(String text) {
        if (text == null || text.isEmpty()) {
            return new int[0];
        }
        return ENCODING.encode(text).toArray();
    }

    /** token id 数组 → 文本。切完再解码，保证不会切出半个 UTF-8 字符。 */
    public static String decode(int[] ids) {
        if (ids == null || ids.length == 0) {
            return "";
        }
        com.knuddels.jtokkit.api.IntArrayList list = new com.knuddels.jtokkit.api.IntArrayList(ids.length);
        for (int id : ids) {
            list.add(id);
        }
        return ENCODING.decode(list);
    }

    /**
     * 按 token 上限截断文本。
     *
     * <p>注意：返回的是"解码回来的字符串"，它**可能比原文本短、且末尾刚好断在词中间**——
     * 这正是 §6 要展示的现象。不要拿截断后的文本当"完整句子的前缀"用。
     */
    public static String truncate(String text, int maxTokens) {
        if (text == null || text.isEmpty() || maxTokens <= 0) {
            return "";
        }
        EncodingResult result = ENCODING.encode(text, maxTokens);
        return ENCODING.decode(result.getTokens());
    }

    /** 1.3 的土办法，保留下来只为对照：ASCII 4 字符 1 token，非 ASCII 1 字符 1 token。 */
    public static int naiveCount(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        double tokens = 0;
        for (int i = 0; i < text.length(); i++) {
            tokens += text.charAt(i) < 128 ? 0.25 : 1.0;
        }
        return Math.max(1, (int) Math.ceil(tokens));
    }

    /** 土办法相对真实值的误差百分比（正数表示高估）。 */
    public static double naiveErrorPercent(String text) {
        int real = count(text);
        if (real == 0) {
            return 0;
        }
        return (naiveCount(text) - real) * 100.0 / real;
    }
}
