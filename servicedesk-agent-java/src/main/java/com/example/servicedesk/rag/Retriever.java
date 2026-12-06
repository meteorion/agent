package com.example.servicedesk.rag;

import com.example.servicedesk.llm.Tokens;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 检索 + 重排（rerank）。
 *
 * <p>两段式是本节的核心：
 * <ol>
 *   <li><b>粗排</b>：向量相似度取前 {@code coarseK}（便宜、但不懂精确词）；</li>
 *   <li><b>精排</b>：在这 K 个里用**词法覆盖度**重算分（贵、但懂"vpn-reset 这个词必须出现"）。</li>
 * </ol>
 * 为什么不在全库上做精排：精排要逐条算词法权重，成本随库大小线性涨；
 * 而**先用便宜的筛出候选、再用贵的挑出结果**，是检索系统的通用套路。
 */
public final class Retriever {

    /**
     * @param coarseK        粗排召回数量（喂给精排的候选池）
     * @param finalK         最终返回数量
     * @param lexicalWeight  精排时词法分的权重（0 = 不重排，1 = 完全按词法）
     */
    public record Config(int coarseK, int finalK, double lexicalWeight) {
        public static Config defaults() {
            return new Config(10, 3, 0.6);
        }
    }

    /**
     * 一条最终结果。把两个分数都留着，是为了回答"它凭什么排第一"——线上排查全靠这个。
     */
    public record Hit(
            Chunk chunk,
            double vectorScore,
            double lexicalScore,
            double finalScore,
            int coarseRank,
            boolean rareTermHit) {
    }

    private final HashEmbeddingModel model;
    private final VectorStore store;
    private final Config config;

    public Retriever(HashEmbeddingModel model, VectorStore store, Config config) {
        this.model = model;
        this.store = store;
        this.config = config;
    }

    public Retriever(HashEmbeddingModel model, VectorStore store) {
        this(model, store, Config.defaults());
    }

    /** 建索引：把块编码进向量库。1.8 起由启动流程自动做。 */
    public int index(List<Chunk> chunks) {
        for (Chunk chunk : chunks) {
            store.add(chunk, model.embed(chunk.text()));
        }
        return store.size();
    }

    public List<Hit> retrieve(String query) {
        List<VectorStore.Scored> coarse = store.search(model.embed(query), config.coarseK());
        double[] cosines = coarse.stream().mapToDouble(VectorStore.Scored::score).toArray();

        Map<String, Double> idf = inverseDocumentFrequency();
        Set<String> queryTerms = new HashSet<>(termKeys(query));
        Set<String> rareTerms = rareQueryTerms(queryTerms);

        List<Hit> hits = new ArrayList<>(coarse.size());
        for (int i = 0; i < coarse.size(); i++) {
            Chunk chunk = coarse.get(i).chunk();
            double lexical = lexicalScore(queryTerms, chunk, idf);
            double vector = (cosines[i] + 1.0) / 2.0;          // 余弦可负，映射到 [0,1] 便于加权
            double finalScore = (1 - config.lexicalWeight()) * vector + config.lexicalWeight() * lexical;
            Set<String> chunkTerms = new HashSet<>(termKeys(chunk.text()));
            boolean rareHit = rareTerms.stream().anyMatch(chunkTerms::contains);
            hits.add(new Hit(chunk, cosines[i], lexical, finalScore, i + 1, rareHit));
        }

        hits.sort(java.util.Comparator.comparingDouble(Hit::finalScore).reversed());
        return List.copyOf(hits.subList(0, Math.min(config.finalK(), hits.size())));
    }

    /**
     * 词法覆盖度：查询里的词，在块里出现了多少（按 IDF 加权）。
     *
     * <p>为什么要 IDF：像"的""怎么"这类词到处都是，权重应接近 0；
     * 而 `vpn-reset` 只出现在一两个块里，它一旦命中，几乎就确定了答案所在。
     */
    private double lexicalScore(Set<String> queryTerms, Chunk chunk, Map<String, Double> idf) {
        if (queryTerms.isEmpty()) {
            return 0;
        }
        Set<String> chunkTerms = new HashSet<>(termKeys(chunk.text()));
        double total = 0;
        double matched = 0;
        for (String term : queryTerms) {
            double weight = idf.getOrDefault(term, 1.0);
            total += weight;
            if (chunkTerms.contains(term)) {
                matched += weight;
            }
        }
        return total == 0 ? 0 : matched / total;
    }

    /** 文档频率：某个词出现在多少个块里。 */
    private Map<String, Integer> documentFrequency() {
        Map<String, Integer> df = new HashMap<>();
        for (Chunk chunk : store.allChunks()) {
            for (String term : new HashSet<>(termKeys(chunk.text()))) {
                df.merge(term, 1, Integer::sum);
            }
        }
        return df;
    }

    /**
     * 查询里的"罕见词"：在库里出现次数不超过 N/4 的那些词。
     *
     * <p>为什么证据门要看它：问"公司年会在哪办"时，query 里的"在/办"这类常见字
     * 在资料里到处都有，覆盖率能刷到 0.45；但"公司""年会"这类**内容词**一个都没命中。
     * 只有罕见词命中，才说明用户问的东西**真的在资料里**。
     */
    private Set<String> rareQueryTerms(Set<String> queryTerms) {
        Map<String, Integer> df = documentFrequency();
        int threshold = Math.max(1, store.size() / 4);
        Set<String> rare = new HashSet<>();
        for (String term : queryTerms) {
            if (df.getOrDefault(term, 0) <= threshold) {
                rare.add(term);
            }
        }
        return rare;
    }

    /** IDF：用文档频率换算，log(1 + N/(1+df))，常见词权重趋近 0。 */
    private Map<String, Double> inverseDocumentFrequency() {
        Map<String, Integer> df = documentFrequency();
        int n = Math.max(1, store.size());
        Map<String, Double> idf = new HashMap<>(df.size());
        df.forEach((term, freq) -> idf.put(term, Math.log(1.0 + (double) n / (1 + freq))));
        return idf;
    }

    /** 词的字符串形式：直接用 token id，避免再做一次分词。 */
    private static List<String> termKeys(String text) {
        int[] ids = Tokens.tokenIds(text);
        List<String> keys = new ArrayList<>(ids.length);
        for (int id : ids) {
            keys.add(Integer.toString(id));
        }
        return keys;
    }
}
