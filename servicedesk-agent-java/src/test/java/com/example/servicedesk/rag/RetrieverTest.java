package com.example.servicedesk.rag;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 1.7 的验收：向量可复现、检索有序、重排真的能纠正粗排。
 *
 * <p>本类的断言依赖固定的语料（vpn.md / iam.md）与确定性的哈希嵌入，
 * 所以"某句话排第一"是可以断言的。换成真 embedding 模型后，这些断言必须改成"相对比较"。
 */
class RetrieverTest {

    private static final String VPN = """
            # VPN 接入规范

            ## 密码重置流程

            重置 VPN 密码分三步：第一步登录自助服务门户；第二步在「账号安全」中选择重置凭据。

            ## 常见错误码

            错误码 691 表示用户名或密码错误。同一账号连续 3 次失败会被锁定 15 分钟。

            错误码 721 表示无法联系认证服务器。请先确认是否连接了公司内网或代理。
            """;

    private static final String IAM = """
            # IAM 权限规范

            ## 角色申请

            所有生产系统权限必须通过 IAM 申请，审批人为直属主管。

            ## 常见角色

            vpn-reset 允许重置他人 VPN 凭据，仅限 IT 服务台成员持有。
            """;

    private HashEmbeddingModel model;
    private VectorStore store;
    private Retriever reranked;
    private Retriever plain;

    @BeforeEach
    void setUp() {
        model = new HashEmbeddingModel();
        store = new VectorStore();
        Splitter splitter = new Splitter(new Splitter.Config(120, 20, 30));

        List<Chunk> chunks = new java.util.ArrayList<>();
        chunks.addAll(splitter.split("vpn.md", VPN).chunks());
        chunks.addAll(splitter.split("iam.md", IAM).chunks());

        reranked = new Retriever(model, store, new Retriever.Config(10, 3, 0.6));
        reranked.index(chunks);
        plain = new Retriever(model, store, new Retriever.Config(10, 5, 0.0));
    }

    @Test
    @DisplayName("同一段文本永远得到同一个向量，且已归一化")
    void embeddingIsDeterministicAndNormalized() {
        float[] a = model.embed("错误码 691 表示用户名或密码错误");
        float[] b = model.embed("错误码 691 表示用户名或密码错误");

        assertThat(a).containsExactly(b);
        double norm = 0;
        for (float v : a) {
            norm += (double) v * v;
        }
        assertThat(Math.sqrt(norm)).isCloseTo(1.0, org.assertj.core.data.Offset.offset(1e-6));
        assertThat(HashEmbeddingModel.cosine(a, a)).isCloseTo(1.0, org.assertj.core.data.Offset.offset(1e-6));
    }

    @Test
    @DisplayName("相关文本的余弦高于不相关文本")
    void similarTextsScoreHigher() {
        float[] query = model.embed("错误码 691 锁定 15 分钟");
        float[] related = model.embed("错误码 691 表示用户名或密码错误，连续 3 次失败锁定 15 分钟");
        float[] unrelated = model.embed("vpn-reset 允许重置他人 VPN 凭据");

        assertThat(HashEmbeddingModel.cosine(query, related))
                .isGreaterThan(HashEmbeddingModel.cosine(query, unrelated));
    }

    @Test
    @DisplayName("向量库按相似度降序返回，且不超过 topK")
    void searchIsOrderedAndBounded() {
        List<VectorStore.Scored> hits = store.search(model.embed("错误码 691"), 3);

        assertThat(hits).hasSize(3);
        assertThat(hits).isSortedAccordingTo(
                java.util.Comparator.comparingDouble(VectorStore.Scored::score).reversed());
    }

    @Test
    @DisplayName("关闭重排时，最终顺序与粗排完全一致")
    void zeroLexicalWeightKeepsCoarseOrder() {
        List<Retriever.Hit> hits = plain.retrieve("如何申请 vpn-reset 角色");

        assertThat(hits).isNotEmpty();
        assertThat(hits).extracting(Retriever.Hit::coarseRank).isSorted();
    }

    @Test
    @DisplayName("粗排错了、精排纠正：近乎零余弦的块被词法提到第一")
    void rerankCanPromoteZeroCosineChunk() {
        String query = "720 报错连不上认证服务器";

        List<Retriever.Hit> coarse = plain.retrieve(query);
        List<Retriever.Hit> fine = reranked.retrieve(query);

        // 粗排第一其实和问题无关（IAM 的角色说明）
        assertThat(coarse.get(0).chunk().docId()).isEqualTo("iam.md");

        // 精排第一：含"错误码 / 认证服务器"的那块，它的向量分极低
        assertThat(fine.get(0).chunk().headingPath()).contains("常见错误码");
        assertThat(fine.get(0).vectorScore()).isLessThan(0.1);
        assertThat(fine.get(0).lexicalScore()).isPositive();
    }

    @Test
    @DisplayName("最终结果不超过 finalK")
    void finalKLimitsResults() {
        assertThat(reranked.retrieve("权限").size()).isLessThanOrEqualTo(3);
    }
}
