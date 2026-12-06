package com.example.servicedesk.rag;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.servicedesk.llm.Tokens;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 1.6 的验收：块不超限、规则不断裂、元数据不丢、重叠真的存在、硬切不丢字。
 */
class SplitterTest {

    private static final String RULE =
            "错误码 691 表示用户名或密码错误。同一账号连续 3 次失败会被锁定 15 分钟，锁定期间不要反复尝试。";

    private static final String DOC = """
            # VPN 接入规范

            ## 密码重置流程

            重置 VPN 密码分三步：第一步登录自助服务门户；第二步在「账号安全」中选择重置凭据；第三步用手机验证码确认。

            如果第二步提示无权限，需要主管在 IAM 中授予 vpn-reset 角色。授权通常 5 分钟内生效。

            ## 常见错误码

            %s

            错误码 721 表示无法联系认证服务器。请先确认是否连接了公司内网。
            """.formatted(RULE);

    private final Splitter splitter = new Splitter(new Splitter.Config(120, 20, 30));

    @Test
    @DisplayName("每个块都不超过上限（含合并后的尾巴，所以允许 minTokens 的余量）")
    void chunksRespectTokenLimit() {
        Chunk.SplitResult result = splitter.split("vpn.md", DOC);

        assertThat(result.chunks()).isNotEmpty();
        assertThat(result.chunks())
                .allSatisfy(chunk -> assertThat(chunk.tokenCount())
                        .isLessThanOrEqualTo(120 + 30));
    }

    @Test
    @DisplayName("一条完整规则必须留在同一个块里")
    void ruleStaysIntact() {
        Chunk.SplitResult result = splitter.split("vpn.md", DOC);

        assertThat(result.chunks().stream().map(Chunk::text))
                .anyMatch(text -> text.contains(RULE));
    }

    @Test
    @DisplayName("标题路径被保留成元数据，而不是丢掉")
    void headingPathIsPreserved() {
        Chunk.SplitResult result = splitter.split("vpn.md", DOC);

        assertThat(result.chunks()).allSatisfy(chunk -> {
            assertThat(chunk.docId()).isEqualTo("vpn.md");
            assertThat(chunk.headingPath()).startsWith("VPN 接入规范 >");
        });
        assertThat(result.chunks()).extracting(Chunk::headingPath)
                .contains("VPN 接入规范 > 密码重置流程", "VPN 接入规范 > 常见错误码");
    }

    @Test
    @DisplayName("块内最大 token 数明显小于源文档（标题与空行变成了元数据）")
    void metadataDoesNotConsumeTokens() {
        Chunk.SplitResult result = splitter.split("vpn.md", DOC);

        assertThat(result.totalTokens()).isLessThan(Tokens.count(DOC));
        assertThat(result.chunks())
                .allSatisfy(chunk -> assertThat(chunk.tokenCount()).isLessThan(Tokens.count(DOC)));
    }

    @Test
    @DisplayName("同一节内被切开时，下一块开头带着上一块的尾部（重叠）")
    void overlapCarriesContext() {
        StringBuilder body = new StringBuilder("# T\n\n## S\n\n");
        for (int i = 0; i < 8; i++) {
            body.append("这是第 ").append(i).append(" 段说明，用来把这一节撑到必须切开。\n\n");
        }
        Splitter small = new Splitter(new Splitter.Config(60, 12, 20));

        List<Chunk> chunks = small.split("long.md", body.toString()).chunks();

        assertThat(chunks.size()).isGreaterThan(1);
        for (int i = 1; i < chunks.size(); i++) {
            String tail = Splitter.tailTokens(chunks.get(i - 1).text(), 12);
            assertThat(tail).isNotBlank();
            assertThat(chunks.get(i).text()).as("第 %d 块应带上上一块的尾部", i).contains(tail.strip());
        }
    }

    @Test
    @DisplayName("没有标点的超长文本硬切后拼回去一个字不少")
    void hardSplitLosesNothing() {
        String wall = "无标点长文本".repeat(80);

        List<String> pieces = Splitter.hardSplit(wall, 40);

        assertThat(pieces.size()).isGreaterThan(1);
        assertThat(pieces).allSatisfy(piece -> assertThat(Tokens.count(piece)).isLessThanOrEqualTo(40));
        assertThat(String.join("", pieces)).isEqualTo(wall);
    }

    @Test
    @DisplayName("空文档不产生任何块")
    void emptyDocument() {
        assertThat(splitter.split("empty.md", "   \n\n  ").chunks()).isEmpty();
    }
}
