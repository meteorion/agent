package com.example.servicedesk.memory;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 4.5：长期记忆（跨会话）——语义 + 情景 + 遗忘。
 *
 * <p>两种记忆的**合并规则不同**（和 3.2 的 reducer 一个道理）：
 * <ul>
 *   <li><b>语义记忆</b>（偏好/事实）：同一 `subject` 只留最新一条 → **覆盖**；</li>
 *   <li><b>情景记忆</b>（发生过什么）：追加，靠 TTL 过期 → **追加 + 过期**。</li>
 * </ul>
 *
 * <p>没有遗忘的记忆系统 = 污染源：删除权（用户要求删、记错了要改正）与过期（情景会过时）
 * 必须和"记住"成对设计。
 */
public final class LongTermMemory {

    public enum Kind { SEMANTIC, EPISODIC }

    public record Entry(
            String id,
            Kind kind,
            String subject,
            String text,
            Instant createdAt,
            Duration ttl) {

        boolean expired(Instant now) {
            return ttl != null && createdAt.plus(ttl).isBefore(now);
        }
    }

    /** 召回结果：命中的条目 + 打分（便于解释"为什么想起这条"）。 */
    public record Recall(Entry entry, int score) {
    }

    private final Map<String, Entry> byId = new LinkedHashMap<>();

    /** 语义记忆的键：`subject` 唯一（同主体只留最新）。 */
    private static String semanticKey(String subject) {
        return "semantic:" + subject.toLowerCase(Locale.ROOT);
    }

    /** 记住一个偏好/事实：同 subject 覆盖。 */
    public Entry rememberFact(String subject, String text, Duration ttl) {
        String id = semanticKey(subject);
        Entry entry = new Entry(id, Kind.SEMANTIC, subject, text, Instant.now(), ttl);
        byId.put(id, entry);
        return entry;
    }

    /** 记住一个事件：追加，可带 TTL。 */
    public Entry rememberEvent(String subject, String text, Duration ttl) {
        String id = "episodic:" + UUID.randomUUID().toString().substring(0, 8);
        Entry entry = new Entry(id, Kind.EPISODIC, subject, text, Instant.now(), ttl);
        byId.put(id, entry);
        return entry;
    }

    /** 忘记：按 id 删除。**删除权是记忆系统的一等公民。** */
    public boolean forget(String id) {
        return byId.remove(id) != null;
    }

    /** 惰性过期：查询前清掉过期的情景记忆。 */
    public int expire(Instant now) {
        int before = byId.size();
        byId.entrySet().removeIf(e -> e.getValue().expired(now));
        return before - byId.size();
    }

    /**
     * 召回：按"关键词重叠"打分（确定性，便于断言）。
     * 分数为 0 的条目不返回——**宁可少想起来，也别想起无关的**。
     */
    public List<Recall> recall(String query, Instant now, int limit) {
        expire(now);
        String q = query.toLowerCase(Locale.ROOT);
        List<Recall> hits = new ArrayList<>();
        for (Entry entry : byId.values()) {
            int score = overlap(q, entry.text().toLowerCase(Locale.ROOT))
                    + (q.contains(entry.subject().toLowerCase(Locale.ROOT)) ? 2 : 0);
            if (score > 0) {
                hits.add(new Recall(entry, score));
            }
        }
        hits.sort((a, b) -> Integer.compare(b.score(), a.score()));
        return hits.size() <= limit ? List.copyOf(hits) : List.copyOf(hits.subList(0, limit));
    }

    /** 语义记忆读取：给"第二次来"的场景直接用。 */
    public Optional<Entry> fact(String subject) {
        return Optional.ofNullable(byId.get(semanticKey(subject)));
    }

    public int size() {
        return byId.size();
    }

    public long countByKind(Kind kind) {
        return byId.values().stream().filter(e -> e.kind() == kind).count();
    }

    /** 粗略的词重叠：按非字母数字切分，交集大小即为分数。 */
    private static int overlap(String query, String text) {
        int score = 0;
        for (String token : query.split("[^\\p{IsHan}a-z0-9]+")) {
            if (token.length() >= 2 && text.contains(token)) {
                score++;
            }
        }
        return score;
    }
}
