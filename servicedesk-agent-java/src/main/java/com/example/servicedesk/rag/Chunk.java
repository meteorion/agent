package com.example.servicedesk.rag;

import java.util.List;

/**
 * 一个可检索的片段。
 *
 * <p>{@code headingPath} 不是装饰：1.8 要给用户「来自《VPN 接入规范》» 密码重置流程」这样的引用，
 * 而切分之后原文的层级关系就丢了——**必须在切的时候就把元数据带上**，事后再补是补不回来的。
 */
public record Chunk(
        String docId,
        String headingPath,
        int index,
        String text,
        int tokenCount) {

    /** 便于日志与断言的一行摘要。 */
    public String summary(int maxChars) {
        String flat = text.replace('\n', ' ');
        String head = flat.length() <= maxChars ? flat : flat.substring(0, maxChars) + "…";
        return "%s#%d [%s] %d tokens: %s".formatted(docId, index, headingPath, tokenCount, head);
    }

    /** 切分器的统一返回：片段列表。 */
    public record SplitResult(List<Chunk> chunks) {
        public int totalTokens() {
            return chunks.stream().mapToInt(Chunk::tokenCount).sum();
        }
    }
}
