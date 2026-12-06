package com.example.servicedesk.devtools;

import com.example.servicedesk.llm.Tokens;
import com.example.servicedesk.rag.Chunk;
import com.example.servicedesk.rag.HashEmbeddingModel;
import com.example.servicedesk.rag.Retriever;
import com.example.servicedesk.rag.Splitter;
import com.example.servicedesk.rag.VectorStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 1.7 的演示：同一批块，两种检索——只看向量相似度 vs 加一层词法重排。
 *
 * <p>要回答的尖锐问题是：**"相似度高的块，凭什么说它相关？"**
 */
public final class RetrievalDemo {

    private RetrievalDemo() {
    }

    public static void main(String[] args) throws Exception {
        HashEmbeddingModel model = new HashEmbeddingModel();
        VectorStore store = new VectorStore();
        Splitter splitter = new Splitter(new Splitter.Config(120, 20, 30));

        List<Chunk> chunks = new ArrayList<>();
        for (String doc : List.of("vpn.md", "iam.md")) {
            String text = Files.readString(Path.of("src/main/resources/knowledge/" + doc));
            chunks.addAll(splitter.split(doc, text).chunks());
        }

        Retriever reranked = new Retriever(model, store, new Retriever.Config(10, 3, 0.6));
        int indexed = reranked.index(chunks);
        Retriever plain = new Retriever(model, store, new Retriever.Config(10, 5, 0.0));

        System.out.printf("索引: %d 块, 维度 %d, 词表 %s%n%n",
                indexed, model.dim(), Tokens.encodingName());

        ask(plain, reranked, "691 错误码锁定多久，期间能反复试吗");
        ask(plain, reranked, "怎么申请 vpn-reset 角色");
        ask(plain, reranked, "客户端版本要求");
        ask(plain, reranked, "720 报错连不上认证服务器");
    }

    private static void ask(Retriever plain, Retriever reranked, String query) {
        System.out.println("========================================");
        System.out.println("查询: " + query);
        System.out.println("----------------------------------------");
        System.out.println("[A] 只按向量相似度（top-5）");
        List<Retriever.Hit> coarse = plain.retrieve(query);
        for (int i = 0; i < coarse.size(); i++) {
            Retriever.Hit hit = coarse.get(i);
            System.out.printf("  %d. %-28s cos=%.3f  %s%n",
                    i + 1, shortHeading(hit.chunk()), hit.vectorScore(), head(hit.chunk().text()));
        }

        System.out.println();
        System.out.println("[B] 向量粗排 → 词法精排（top-3）");
        List<Retriever.Hit> fine = reranked.retrieve(query);
        for (int i = 0; i < fine.size(); i++) {
            Retriever.Hit hit = fine.get(i);
            System.out.printf("  %d. %-28s cos=%.3f lex=%.3f final=%.3f 粗排第%d  %s%n",
                    i + 1, shortHeading(hit.chunk()), hit.vectorScore(), hit.lexicalScore(),
                    hit.finalScore(), hit.coarseRank(), head(hit.chunk().text()));
        }

        String before = coarse.isEmpty() ? "-" : shortHeading(coarse.get(0).chunk());
        String after = fine.isEmpty() ? "-" : shortHeading(fine.get(0).chunk());
        System.out.println();
        System.out.println("  top-1 变化: " + before + "  →  " + after
                + (before.equals(after) ? "（未变）" : "（重排改变了结果）"));
        System.out.println();
    }

    private static String shortHeading(Chunk chunk) {
        String path = chunk.headingPath();
        int idx = path.lastIndexOf(" > ");
        return chunk.docId() + ":" + (idx >= 0 ? path.substring(idx + 3) : path);
    }

    private static String head(String text) {
        String flat = text.replace('\n', ' ').strip();
        return flat.length() <= 34 ? flat : flat.substring(0, 34) + "…";
    }
}
