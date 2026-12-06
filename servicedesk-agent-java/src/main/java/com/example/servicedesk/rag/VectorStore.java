package com.example.servicedesk.rag;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 内存向量库：存块 + 向量，按余弦相似度召回。
 *
 * <p>真实项目用 Qdrant / pgvector（Spring AI 的 `VectorStore` 抽象），但**检索的语义一模一样**：
 * 把查询编码成向量，算相似度，取前 K 个。差别只在"谁来算、在哪算"。
 */
public final class VectorStore {

    /** 一条召回结果：块 + 相似度。 */
    public record Scored(Chunk chunk, double score) {
    }

    private final List<Chunk> chunks = new ArrayList<>();
    private final List<float[]> vectors = new ArrayList<>();

    public void add(Chunk chunk, float[] vector) {
        chunks.add(chunk);
        vectors.add(vector);
    }

    public int size() {
        return chunks.size();
    }

    /** 只读视图：重排需要扫全库统计词频（演示规模够用，生产应预建倒排）。 */
    public List<Chunk> allChunks() {
        return List.copyOf(chunks);
    }

    /** 朴素的线性扫描。几千块以内够用；上万块就该换索引了（见 §2.4）。 */
    public List<Scored> search(float[] query, int topK) {
        List<Scored> all = new ArrayList<>(chunks.size());
        for (int i = 0; i < chunks.size(); i++) {
            all.add(new Scored(chunks.get(i), HashEmbeddingModel.cosine(query, vectors.get(i))));
        }
        all.sort(Comparator.comparingDouble(Scored::score).reversed());
        return List.copyOf(all.subList(0, Math.min(topK, all.size())));
    }
}
