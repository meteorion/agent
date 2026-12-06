package com.example.servicedesk.rag;

import com.example.servicedesk.llm.Tokens;

/**
 * 离线的确定性"嵌入"：不调任何 API，同一段文本永远得到同一个向量。
 *
 * <p>它用的是**特征哈希（feature hashing）**：把每个 token 和相邻 token 对，哈希到一个固定维度的位置上。
 * 这不是"真语义向量"——它不懂同义词，也不懂语序——但足以演示检索链路，并让结果可复现。
 *
 * <p>为什么用确定性替身而不是真 embedding API：M1 的目标是"零成本跑通全链路"。
 * 换真模型时，只要实现同一个接口，其余代码一行不用改。
 */
public final class HashEmbeddingModel {

    /** 维度。太小会大量碰撞，太大在内存里占地方；256 是演示够用的折中。 */
    public static final int DEFAULT_DIM = 256;

    private final int dim;

    public HashEmbeddingModel() {
        this(DEFAULT_DIM);
    }

    public HashEmbeddingModel(int dim) {
        if (dim <= 0) {
            throw new IllegalArgumentException("维度必须为正: " + dim);
        }
        this.dim = dim;
    }

    public int dim() {
        return dim;
    }

    public float[] embed(String text) {
        float[] vector = new float[dim];
        int[] ids = Tokens.tokenIds(text);
        for (int i = 0; i < ids.length; i++) {
            add(vector, ids[i], 1.0f);                                  // 单 token
            if (i + 1 < ids.length) {
                add(vector, ids[i] * 31 + ids[i + 1], 0.5f);            // 相邻 token 对，带一点语序信息
            }
        }
        normalize(vector);
        return vector;
    }

    /** 两个哈希：一个定位置，一个定正负——这是特征哈希避免"只增不减"偏置的标准做法。 */
    private void add(float[] vector, int key, float weight) {
        int position = Math.floorMod(mix(key), dim);
        int sign = (mix(key ^ 0x9E3779B9) & 1) == 0 ? 1 : -1;
        vector[position] += sign * weight;
    }

    private static int mix(int value) {
        int x = value * 0x9E3779B1;
        x ^= x >>> 16;
        x *= 0x85EBCA6B;
        x ^= x >>> 13;
        return x;
    }

    private static void normalize(float[] vector) {
        double sum = 0;
        for (float v : vector) {
            sum += (double) v * v;
        }
        if (sum == 0) {
            return;
        }
        float norm = (float) Math.sqrt(sum);
        for (int i = 0; i < vector.length; i++) {
            vector[i] /= norm;
        }
    }

    public static double cosine(float[] a, float[] b) {
        if (a.length != b.length) {
            throw new IllegalArgumentException("维度不一致: " + a.length + " vs " + b.length);
        }
        double dot = 0;
        double na = 0;
        double nb = 0;
        for (int i = 0; i < a.length; i++) {
            dot += (double) a[i] * b[i];
            na += (double) a[i] * a[i];
            nb += (double) b[i] * b[i];
        }
        if (na == 0 || nb == 0) {
            return 0;
        }
        return dot / (Math.sqrt(na) * Math.sqrt(nb));
    }
}
