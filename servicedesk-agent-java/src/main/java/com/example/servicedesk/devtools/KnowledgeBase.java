package com.example.servicedesk.devtools;

import com.example.servicedesk.rag.Chunk;
import com.example.servicedesk.rag.HashEmbeddingModel;
import com.example.servicedesk.rag.Retriever;
import com.example.servicedesk.rag.Splitter;
import com.example.servicedesk.rag.VectorStore;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * 把 knowledge/ 下的 Markdown 读进内存并建索引。
 *
 * <p>1.1–1.7 里这些步骤散在各节；1.8 要跑端到端，所以抽出来复用。
 * 生产环境里对应"启动时加载知识库"的那一段（阶段二会变成 MCP Server 的初始化）。
 */
public final class KnowledgeBase {

    public record Built(Retriever retriever, int documents, int chunks) {
    }

    private KnowledgeBase() {
    }

    public static Built load(Path directory) throws IOException {
        HashEmbeddingModel model = new HashEmbeddingModel();
        VectorStore store = new VectorStore();
        Splitter splitter = new Splitter(new Splitter.Config(120, 20, 30));
        Retriever retriever = new Retriever(model, store);

        List<Chunk> all = new ArrayList<>();
        try (Stream<Path> files = Files.list(directory)) {
            List<Path> markdown = files.filter(p -> p.toString().endsWith(".md")).sorted().toList();
            for (Path file : markdown) {
                String docId = file.getFileName().toString();
                all.addAll(splitter.split(docId, Files.readString(file)).chunks());
            }
            retriever.index(all);
            return new Built(retriever, markdown.size(), all.size());
        }
    }
}
